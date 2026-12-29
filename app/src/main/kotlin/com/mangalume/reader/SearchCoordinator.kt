package com.mangalume.reader

import com.mangalume.reader.core.CoreRepository
import com.mangalume.reader.data.FilterDto
import com.mangalume.reader.data.TagInfo
import com.mangalume.reader.data.buildAliasIndex
import com.mangalume.reader.data.friendlyMessage
import com.mangalume.reader.data.isAdultContent
import com.mangalume.reader.data.ratingValue
import com.mangalume.reader.data.sanitized
import com.mangalume.reader.languageCode
import com.mangalume.reader.sources.NativeFilterRequest
import com.mangalume.reader.sources.SourceDto
import com.mangalume.reader.sources.SourcesFacade
import com.mangalume.reader.sources.TitleDto
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

enum class SearchScope(val label: String) {
    PINNED("Закреплённые"),
    ALL("Все включённые"),
}

enum class SourceSearchStatus {
    QUEUED, SEARCHING, DONE, EMPTY, ERROR, UNSUPPORTED
}

data class SourceSearchState(
    val sourceId: String,
    val sourceName: String,
    val status: SourceSearchStatus = SourceSearchStatus.QUEUED,
    val found: Int = 0,
    val unverified: Int = 0,
    val rejected: Int = 0,
    val candidates: Int = 0,
    val pagesFetched: Int = 0,
    val message: String? = null,
) {
    val isTerminal: Boolean
        get() = status == SourceSearchStatus.DONE || status == SourceSearchStatus.EMPTY ||
            status == SourceSearchStatus.ERROR || status == SourceSearchStatus.UNSUPPORTED

    val isError: Boolean
        get() = status == SourceSearchStatus.ERROR || status == SourceSearchStatus.UNSUPPORTED
}

data class SearchState(
    val requestId: Long = 0L,
    val query: String = "",
    val filter: FilterDto = FilterDto(),
    val scope: SearchScope = SearchScope.PINNED,
    val active: Boolean = false,
    val finished: Boolean = false,
    val fromCache: Boolean = false,
    val cachedCount: Int = 0,
    val liveCount: Int = 0,
    val items: List<TitleDto> = emptyList(),
    val totalSelected: Int = 0,
    val sourcesDone: Int = 0,
    val perSource: List<SourceSearchState> = emptyList(),
    val errorCount: Int = 0,
    val rejectedTotal: Int = 0,
    val unverifiedTotal: Int = 0,
    val indexSize: Int = 0,
    val message: String? = null,
    val error: String? = null,
    val startedAt: Long = 0L,
    val finishedAt: Long = 0L,
) {
    val isZeroResult: Boolean get() = finished && items.isEmpty()
}

/**
 * Orchestrates multi-source search:
 *  - instant cached results from the local Rust index (catalog.search)
 *  - parallel fan-out over selected sources (max 4 concurrent)
 *  - strict filter verification through Rust filter.evaluate
 *  - progressive state emission + honest per-source coverage
 */
class SearchCoordinator(
    private val scope: CoroutineScope,
    private val facade: SourcesFacade,
    private val core: CoreRepository,
    private val sources: SourceRepository,
) {
    private val _state = MutableStateFlow(SearchState())
    val state: StateFlow<SearchState> = _state.asStateFlow()

    private var searchJob: Job? = null
    private var requestCounter = 0L

    @Volatile
    private var tags: List<TagInfo> = emptyList()

    @Volatile
    private var aliasIndex: Map<String, TagInfo> = emptyMap()

    fun start(query: String, filter: FilterDto, scope: SearchScope) {
        searchJob?.cancel()
        val id = ++requestCounter
        val q = query.trim()
        val safeFilter = filter.sanitized(sources.adultEnabled.value)
        _state.value = SearchState(
            requestId = id,
            query = q,
            filter = safeFilter,
            scope = scope,
            active = true,
            finished = false,
            startedAt = System.currentTimeMillis(),
        )
        searchJob = this.scope.launch { runSearch(id, q, safeFilter, scope) }
    }

    private suspend fun runSearch(id: Long, query: String, filter: FilterDto, scopeSel: SearchScope) {
        try {
            // 1) instant cached results from the local index
            val cacheRaw = runCatchingIo { core.catalogSearch(query, filter, CACHE_LIMIT) }.getOrNull()
            val cache = cacheRaw?.let { c ->
                if (sources.adultEnabled.value) c else c.copy(items = c.items.filter { !it.isAdultContent() })
            }
            if (id != requestCounter) return
            if (cache != null && cache.items.isNotEmpty()) {
                _state.update { s ->
                    if (s.requestId != id) s else s.copy(
                        items = cache.items,
                        cachedCount = cache.items.size,
                        fromCache = true,
                        indexSize = cache.indexSize,
                    )
                }
            }

            // 2) wait (bounded) for the source catalog
            withTimeoutOrNull(15_000L) { sources.state.first { it.loaded || it.error != null } }
            if (id != requestCounter) return
            val srcState = sources.state.value
            val adult = sources.adultEnabled.value
            // Russian-first ordering (language priority, stable within each group): round-robin results
            // then lead with RU catalogs instead of English-only sources.
            val selected: List<SourceDto> = when (scopeSel) {
                SearchScope.PINNED -> srcState.pinnedVisible(adult)
                SearchScope.ALL -> srcState.enabledVisible(adult)
            }.sortedBy { if (it.languageCode() == "ru") 0 else 1 }
            val selectionMessage = when {
                selected.isEmpty() && srcState.error != null ->
                    "Не удалось загрузить список источников: ${srcState.error}"
                selected.isEmpty() && scopeSel == SearchScope.PINNED ->
                    "Нет закреплённых источников. Закрепите источники в разделе «Источники» или выберите «Все включённые»."
                selected.isEmpty() ->
                    "Нет включённых источников. Включите источники в разделе «Источники»."
                else -> null
            }
            _state.update { s ->
                if (s.requestId != id) s else s.copy(
                    perSource = selected.map { SourceSearchState(it.id, it.name.ifBlank { it.id }) },
                    totalSelected = selected.size,
                    message = selectionMessage,
                )
            }
            if (selected.isEmpty()) {
                _state.update { s ->
                    if (s.requestId == id) s.copy(
                        active = false,
                        finished = true,
                        finishedAt = System.currentTimeMillis(),
                        sourcesDone = 0,
                        errorCount = 0,
                    ) else s
                }
                return
            }

            // 3) compile native filter (alias groups) and fan out
            loadTagsForAliases()
            val nativeFilter = compileNativeFilter(query, filter, tags)
            val hasQuery = query.isNotBlank()
            val constrained = filter.isConstrained()
            val discover = !hasQuery && !constrained
            val maxPages = if (hasQuery || constrained) 2 else 1

            val resultsBySource = ConcurrentHashMap<String, List<TitleDto>>()
            val rejectedTotal = AtomicInteger(0)
            val unverifiedTotal = AtomicInteger(0)

            fun publishSource(update: SourceSearchState) {
                if (id != requestCounter) return
                _state.update { s ->
                    if (s.requestId != id) s
                    else s.copy(perSource = s.perSource.map { if (it.sourceId == update.sourceId) update else it })
                }
            }

            fun publishResults() {
                if (id != requestCounter) return
                _state.update { s ->
                    if (s.requestId != id) return@update s
                    // Round-robin across sources so every source (including 18+ ones late in parser order)
                    // is represented near the top instead of one large catalog filling the whole limit.
                    val live = ArrayList<TitleDto>()
                    val seen = HashSet<String>()
                    val lists = selected.map { resultsBySource[it.id].orEmpty() }
                    var row = 0
                    var progressed = true
                    while (live.size < MAX_LIVE_ITEMS && progressed) {
                        progressed = false
                        for (list in lists) {
                            val item = list.getOrNull(row) ?: continue
                            progressed = true
                            if (seen.add(item.key)) {
                                live.add(item)
                                if (live.size >= MAX_LIVE_ITEMS) break
                            }
                        }
                        row++
                    }
                    val usingCache = live.isEmpty() && s.cachedCount > 0
                    s.copy(
                        items = if (live.isNotEmpty()) live else if (usingCache) s.items else emptyList(),
                        liveCount = live.size,
                        fromCache = usingCache,
                        sourcesDone = s.perSource.count { it.isTerminal },
                        errorCount = s.perSource.count { it.isError },
                        rejectedTotal = rejectedTotal.get(),
                        unverifiedTotal = unverifiedTotal.get(),
                    )
                }
            }

            val timedOut = withTimeoutOrNull(SEARCH_BUDGET_MS) {
                coroutineScope {
                    val semaphore = Semaphore(4)
                    for (src in selected) {
                        launch {
                            semaphore.withPermit {
                                if (id != requestCounter) return@withPermit
                                publishSource(
                                    SourceSearchState(
                                        sourceId = src.id,
                                        sourceName = src.name.ifBlank { src.id },
                                        status = SourceSearchStatus.SEARCHING,
                                    )
                                )
                                val outcome = searchOneSource(
                                    id = id,
                                    src = src,
                                    query = query,
                                    nativeFilter = nativeFilter,
                                    filter = filter,
                                    maxPages = maxPages,
                                    discover = discover,
                                    rejectedTotal = rejectedTotal,
                                    unverifiedTotal = unverifiedTotal,
                                    resultsSink = resultsBySource,
                                )
                                if (id != requestCounter) return@withPermit
                                publishSource(outcome)
                                publishResults()
                            }
                        }
                    }
                }
            } == null

            if (id != requestCounter) return
            if (timedOut) {
                // Large "all sources" searches have a hard budget; unsearched sources are reported honestly.
                _state.update { s ->
                    if (s.requestId != id) s else s.copy(
                        perSource = s.perSource.map {
                            if (it.isTerminal) it
                            else it.copy(status = SourceSearchStatus.ERROR, message = "Не проверено: лимит времени поиска")
                        },
                        message = s.message ?: "Лимит времени поиска: часть источников не проверена",
                    )
                }
            }
            _state.update { s ->
                if (s.requestId != id) s else s.copy(
                    active = false,
                    finished = true,
                    finishedAt = System.currentTimeMillis(),
                    sourcesDone = s.perSource.count { it.isTerminal },
                    errorCount = s.perSource.count { it.isError },
                )
            }
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            if (id == requestCounter) {
                _state.update { s ->
                    if (s.requestId != id) s else s.copy(
                        active = false,
                        finished = true,
                        finishedAt = System.currentTimeMillis(),
                        error = t.friendlyMessage(),
                    )
                }
            }
        }
    }

    private suspend fun searchOneSource(
        id: Long,
        src: SourceDto,
        query: String,
        nativeFilter: NativeFilterRequest,
        filter: FilterDto,
        maxPages: Int,
        discover: Boolean,
        rejectedTotal: AtomicInteger,
        unverifiedTotal: AtomicInteger,
        resultsSink: ConcurrentHashMap<String, List<TitleDto>>,
    ): SourceSearchState {
        val name = src.name.ifBlank { src.id }
        val candidates = LinkedHashMap<String, TitleDto>()
        val messages = ArrayList<String>()
        var pagesFetched = 0
        val filterArg = nativeFilter.takeIf { it.isMeaningful() }

        for (page in 0 until maxPages) {
            if (id != requestCounter) return SourceSearchState(src.id, name, status = SourceSearchStatus.ERROR, message = "Отменено")
            val result = try {
                withContext(Dispatchers.IO) { facade.search(src.id, query, filterArg, page) }
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                if (page == 0) {
                    return SourceSearchState(
                        sourceId = src.id,
                        sourceName = name,
                        status = SourceSearchStatus.ERROR,
                        message = t.friendlyMessage(),
                    )
                }
                break
            }
            if (page == 0) {
                pagesFetched = 1
                if (result.errors.isNotEmpty()) {
                    messages.addAll(result.errors)
                }
                result.titles.forEach { t -> if (t.key.isNotBlank()) candidates.putIfAbsent(t.key, t) }
                if (result.titles.isEmpty() || result.errors.isNotEmpty()) break
                if (maxPages <= 1) break
            } else {
                if (result.errors.isEmpty()) {
                    pagesFetched = page + 1
                    result.titles.forEach { t -> if (t.key.isNotBlank()) candidates.putIfAbsent(t.key, t) }
                }
                break
            }
        }

        if (id != requestCounter) return SourceSearchState(src.id, name, status = SourceSearchStatus.ERROR, message = "Отменено")
        // Adult titles never leak into results while 18+ mode is off, even from general-purpose sources.
        val allowAdult = sources.adultEnabled.value
        val all = candidates.values.filter { allowAdult || !it.isAdultContent() }
        if (all.isEmpty()) {
            val msg = messages.joinToString("; ").takeIf { it.isNotBlank() }
            val status = when {
                msg == null -> SourceSearchStatus.EMPTY
                looksUnsupported(msg) -> SourceSearchStatus.UNSUPPORTED
                else -> SourceSearchStatus.ERROR
            }
            return SourceSearchState(
                sourceId = src.id,
                sourceName = name,
                status = status,
                candidates = 0,
                pagesFetched = pagesFetched,
                message = msg,
            )
        }

        // Grow the local index in the background; never blocks results and never runs for a stale request.
        scope.launch(Dispatchers.IO) {
            if (id != requestCounter) return@launch
            try {
                core.catalogIndex(all)
            } catch (c: CancellationException) {
                throw c
            } catch (_: Throwable) {
            }
        }

        // Strict verification through the Rust filter engine. Never silently drop filters.
        val evaluated = try {
            withContext(Dispatchers.IO) { core.filterEvaluate(all, filter) }
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            return SourceSearchState(
                sourceId = src.id,
                sourceName = name,
                status = SourceSearchStatus.ERROR,
                candidates = all.size,
                pagesFetched = pagesFetched,
                message = "Ошибка проверки фильтров: ${t.friendlyMessage()}",
            )
        }

        val matched = ArrayList<TitleDto>()
        var rejected = 0
        var unverified = 0
        val evaluatedKeys = HashSet<String>()
        for (ev in evaluated) {
            evaluatedKeys.add(ev.title.key)
            when (ev.status.lowercase(Locale.ROOT)) {
                "matched" -> matched.add(ev.title)
                "unverified" -> unverified++
                else -> rejected++
            }
        }
        // Anything the evaluator did not return is treated as rejected, never as matched.
        val missing = all.count { it.key !in evaluatedKeys }
        rejected += missing
        rejectedTotal.addAndGet(rejected)
        unverifiedTotal.addAndGet(unverified)

        val sorted = sortResults(matched, filter.sort, discover)
        if (sorted.isNotEmpty()) resultsSink[src.id] = sorted
        return SourceSearchState(
            sourceId = src.id,
            sourceName = name,
            status = if (sorted.isEmpty()) SourceSearchStatus.EMPTY else SourceSearchStatus.DONE,
            found = sorted.size,
            unverified = unverified,
            rejected = rejected,
            candidates = all.size,
            pagesFetched = pagesFetched,
            message = messages.takeIf { it.isNotEmpty() }?.joinToString("; "),
        )
    }

    private suspend fun loadTagsForAliases() {
        if (tags.isNotEmpty()) return
        val loaded = runCatchingIo { core.tagsAliases() }.getOrNull()
        if (!loaded.isNullOrEmpty()) {
            tags = loaded
            aliasIndex = buildAliasIndex(loaded)
        }
    }

    private fun compileNativeFilter(query: String, filter: FilterDto, tags: List<TagInfo>): NativeFilterRequest {
        val byId = tags.associateBy { it.id }
        fun aliasesFor(tagId: String): List<String> {
            val info = byId[tagId]
            return if (info == null) listOf(tagId)
            else (listOf(info.id, info.label) + info.aliases)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
        }
        // "Any of" (OR) cannot be pushed natively as multiple tags (parsers AND them or drop all
        // but the first), so fetch broader candidates and let the Rust evaluator apply OR exactly.
        val nativeInclude = if (filter.tagMode.equals("any", ignoreCase = true)) {
            emptyList()
        } else {
            filter.includeTags.map { aliasesFor(it) }
        }
        return NativeFilterRequest(
            query = query,
            includeTagAliases = nativeInclude,
            excludeTagAliases = filter.excludeTags.map { aliasesFor(it) },
            includeStates = filter.states,
            includeTypes = filter.types,
            includeContentRatings = filter.contentRatings,
            yearFrom = filter.yearFrom,
            yearTo = filter.yearTo,
            sort = filter.sort,
        )
    }

    private fun sortResults(items: List<TitleDto>, sort: String, discover: Boolean): List<TitleDto> {
        val effective = if (discover && sort == "relevance") "rating" else sort
        return when (effective) {
            "rating", "popularity" -> items.sortedByDescending { ratingValue(it.rating) ?: 0f }
            "alphabetical" -> items.sortedBy { it.title.lowercase(Locale.ROOT) }
            "newest", "updated" -> items.sortedByDescending { it.updatedAt }
            else -> items
        }
    }

    private fun looksUnsupported(message: String): Boolean {
        val m = message.lowercase(Locale.ROOT)
        return m.contains("не поддерж") || m.contains("not support") || m.contains("unsupported") ||
            m.contains("не умеет") || m.contains("поиск недоступен") || m.contains("no search")
    }

    private suspend fun <T> runCatchingIo(block: suspend () -> T): Result<T> = try {
        Result.success(withContext(Dispatchers.IO) { block() })
    } catch (c: CancellationException) {
        throw c
    } catch (t: Throwable) {
        Result.failure(t)
    }

    private fun NativeFilterRequest.isMeaningful(): Boolean =
        query.isNotBlank() || includeTagAliases.isNotEmpty() || excludeTagAliases.isNotEmpty() ||
            includeStates.isNotEmpty() || includeTypes.isNotEmpty() || includeContentRatings.isNotEmpty() ||
            yearFrom != null || yearTo != null || sort != "relevance"

    companion object {
        private const val CACHE_LIMIT = 100
        private const val MAX_LIVE_ITEMS = 240
    private const val SEARCH_BUDGET_MS = 45_000L
    }
}
