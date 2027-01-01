package com.mangalume.reader

import com.mangalume.reader.core.CoreRepository
import com.mangalume.reader.data.FilterDto
import com.mangalume.reader.data.TagInfo
import com.mangalume.reader.data.buildAliasIndex
import com.mangalume.reader.data.compileNativeFilters
import com.mangalume.reader.data.friendlyMessage
import com.mangalume.reader.data.isAdultContent
import com.mangalume.reader.data.pagesPerNativeVariant
import com.mangalume.reader.data.ratingValue
import com.mangalume.reader.data.sanitized
import com.mangalume.reader.lang.LANGUAGE_ALL
import com.mangalume.reader.lang.LanguagePreferences
import com.mangalume.reader.lang.searchLanguageLabel
import com.mangalume.reader.lang.selectLanguageSources
import com.mangalume.reader.lang.titlesMatchingLanguage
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
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

enum class SearchScope(val label: String) {
    PINNED("Закреплённые"),
    ALL("Все проверенные"),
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
    /** Number of deep catalog matches merged into [items] (from the local index, before live hits). */
    val catalogCount: Int = 0,
    /** Selected sources that were skipped because of unhealthy/cooldown state or the per-search cap. */
    val skippedUnhealthy: Int = 0,
    /** True when the overall search budget elapsed before every attempted source was checked. */
    val budgetExceeded: Boolean = false,
    /** True when no source matched the requested search language, so all selected sources were searched. */
    val languageFallback: Boolean = false,
    /** True when PINNED had no visible sources and the search fell back to ALL. */
    val scopeFallback: Boolean = false,
) {
    val isZeroResult: Boolean get() = finished && items.isEmpty()
}

/** Result of health/limit filtering before a search fan-out starts. */
internal data class SourceSelection(
    val attempted: List<SourceDto>,
    val skipped: Int,
)

/** Result of resolving the requested scope against the currently visible sources. */
internal data class ScopeSourceSelection(
    val effectiveScope: SearchScope,
    val sources: List<SourceDto>,
    val scopeFallback: Boolean,
)

/**
 * Resolves the visible source pool for [selectedScope]. PINNED keeps working normally whenever at least one
 * pinned source is visible; when PINNED is empty while ALL has visible enabled sources (for example after the
 * user disabled every non-adult source and the remaining 18+ sources are unpinned), the search falls back to
 * ALL instead of reporting "no pinned sources" and showing nothing.
 */
internal fun resolveScopeSources(
    selectedScope: SearchScope,
    pinnedVisible: List<SourceDto>,
    allVisible: List<SourceDto>,
): ScopeSourceSelection = when {
    selectedScope == SearchScope.PINNED && pinnedVisible.isEmpty() && allVisible.isNotEmpty() ->
        ScopeSourceSelection(SearchScope.ALL, allVisible, scopeFallback = true)
    selectedScope == SearchScope.PINNED ->
        ScopeSourceSelection(SearchScope.PINNED, pinnedVisible, scopeFallback = false)
    else ->
        ScopeSourceSelection(SearchScope.ALL, allVisible, scopeFallback = false)
}

/**
 * Builds the user-facing selection notice for one search, or null when nothing needs explaining.
 * Pure so the fallback wording and priorities stay unit-tested independently of the coroutine fan-out.
 */
internal fun searchSelectionMessage(
    sourceLoadError: String?,
    selectedScope: SearchScope,
    scopeFallback: Boolean,
    poolSize: Int,
    languageFallback: Boolean,
    wantedLanguage: String,
    languageSkipped: Int,
    attemptedEmpty: Boolean,
    skipped: Int,
    skippedNotHealthy: Int,
    skippedByCap: Int,
    maxAll: Int = SearchCoordinator.MAX_ALL_SOURCES_PER_SEARCH,
): String? {
    val languageLabel = searchLanguageLabel(wantedLanguage)
    return when {
        poolSize == 0 && sourceLoadError != null ->
            "Не удалось загрузить список источников: $sourceLoadError"
        poolSize == 0 && selectedScope == SearchScope.PINNED ->
            "Нет закреплённых источников. Закрепите источники в разделе «Источники» или выберите «Все проверенные»."
        poolSize == 0 ->
            "Нет включённых источников. Включите источники в разделе «Источники»."
        attemptedEmpty -> buildString {
            append("Нет доступных источников: $skipped пропущено (кулдаун после ошибок). Сбросьте здоровье в разделе «Источники» или включите проверенные.")
            if (languageFallback) {
                append(" Язык «$languageLabel»: подходящих источников нет — рассматривались все выбранные источники.")
            }
        }
        languageFallback || scopeFallback || skipped > 0 || languageSkipped > 0 -> buildString {
            if (languageFallback) {
                if (scopeFallback) {
                    append("Язык «$languageLabel»: подходящих источников нет — ищу по всем проверенным источникам ($poolSize). ")
                } else {
                    append("Язык «$languageLabel»: подходящих источников нет — ищу по всем выбранным источникам ($poolSize). ")
                }
            } else if (scopeFallback) {
                append("Закреплённых источников нет — ищу по всем проверенным источникам ($poolSize). ")
            }
            if (skipped > 0) {
                append("Пропущено проблемных источников: $skipped")
                val reasons = ArrayList<String>()
                if (skippedNotHealthy > 0) reasons.add("кулдаун/не проверены: $skippedNotHealthy")
                if (skippedByCap > 0) reasons.add("сверх лимита $maxAll за поиск: $skippedByCap")
                if (reasons.isNotEmpty()) append(" (${reasons.joinToString(", ")})")
                append(". ")
            }
            if (languageSkipped > 0) {
                append("Язык «$languageLabel»: не участвуют источники других языков: $languageSkipped.")
            }
        }.trim()
        else -> null
    }
}

/**
 * Fan-out timing policy for one live search. Pure data so the wave/budget math is unit-testable:
 * worst case for 16 sources in ALL scope is `ceil(16 / 8) * 15 s = 30 s`, inside the 40 s budget.
 */
internal data class SearchFanOutPolicy(
    val concurrency: Int,
    val perSourceTimeoutMs: Long,
    val budgetMs: Long,
    val maxPages: Int,
) {
    /** Number of worker waves (ceil) required to dispatch [sourceCount] sources. */
    fun waves(sourceCount: Int): Int {
        if (sourceCount <= 0 || concurrency <= 0) return 0
        return (sourceCount + concurrency - 1) / concurrency
    }

    /** Worst-case elapsed time when every source burns its full per-source timeout. */
    fun worstCaseMs(sourceCount: Int): Long = waves(sourceCount).toLong() * perSourceTimeoutMs
}

/** Selects the worker pool, per-source timeout, overall budget and page cap for a search. */
internal fun searchFanOutPolicy(scope: SearchScope, discover: Boolean): SearchFanOutPolicy {
    val maxPages = when {
        discover -> 1
        scope == SearchScope.PINNED -> SearchCoordinator.PINNED_MAX_PAGES
        else -> SearchCoordinator.ALL_MAX_PAGES
    }
    return if (scope == SearchScope.PINNED) {
        SearchFanOutPolicy(
            concurrency = SearchCoordinator.PINNED_CONCURRENCY,
            perSourceTimeoutMs = SearchCoordinator.PINNED_TIMEOUT_MS,
            budgetMs = SearchCoordinator.SEARCH_BUDGET_MS,
            maxPages = maxPages,
        )
    } else {
        SearchFanOutPolicy(
            concurrency = SearchCoordinator.ALL_CONCURRENCY,
            perSourceTimeoutMs = SearchCoordinator.ALL_TIMEOUT_MS,
            budgetMs = SearchCoordinator.SEARCH_BUDGET_MS,
            maxPages = maxPages,
        )
    }
}

/**
 * True when a failed source outcome should be treated as a soft timeout rather than a hard network failure:
 * either the coordinator's per-source `withTimeoutOrNull` fired ([wasTimeout]) or the parser/HTTP layer reported a
 * timeout (e.g. OkHttp call timeout mapped to "источник не ответил вовремя").
 */
internal fun isTimeoutFailure(wasTimeout: Boolean, message: String?): Boolean {
    if (wasTimeout) return true
    val m = message?.lowercase(Locale.ROOT) ?: return false
    return "таймаут" in m || "timeout" in m || "timed out" in m || "не ответил вовремя" in m
}

/**
 * Chooses which sources a search actually contacts.
 *  - PINNED: every (non-broken) pinned source is attempted, even if its health is currently poor.
 *  - ALL: only healthy/searchable sources are attempted (RU first, then pinned, then the rest), capped at
 *    [maxAll]; skipped sources are counted in [SourceSelection.skipped].
 */
internal fun selectSourcesForSearch(
    candidates: List<SourceDto>,
    pinnedIds: Set<String>,
    scope: SearchScope,
    isSearchable: (String) -> Boolean,
    maxAll: Int = SearchCoordinator.MAX_ALL_SOURCES_PER_SEARCH,
): SourceSelection {
    val unique = candidates.distinctBy { it.id }
    val nonBroken = unique.filter { !it.isBroken }
    val brokenSkipped = unique.size - nonBroken.size
    val sorted = nonBroken.sortedWith(
        compareBy<SourceDto>(
            { if (it.languageCode() == "ru") 0 else 1 },
            // Within non-RU sources, pinned ones come before the rest; RU order is preserved as given.
            { if (it.languageCode() != "ru" && scope == SearchScope.ALL && it.id in pinnedIds) 0 else 1 },
        )
    )
    if (scope == SearchScope.PINNED) return SourceSelection(sorted, brokenSkipped)
    val healthy = sorted.filter { isSearchable(it.id) }
    var skipped = brokenSkipped + (sorted.size - healthy.size)
    val attempted = if (healthy.size > maxAll) {
        skipped += healthy.size - maxAll
        healthy.take(maxAll)
    } else {
        healthy
    }
    return SourceSelection(attempted, skipped)
}

/** Round-robin interleave of live per-source results so every responding source is represented near the top. */
internal fun roundRobinLiveItems(
    sourceIds: List<String>,
    resultsBySource: Map<String, List<TitleDto>>,
    limit: Int = SearchCoordinator.MAX_LIVE_ITEMS,
): List<TitleDto> {
    if (sourceIds.isEmpty() || limit <= 0) return emptyList()
    val lists = sourceIds.map { resultsBySource[it].orEmpty() }
    if (lists.all { it.isEmpty() }) return emptyList()
    val live = ArrayList<TitleDto>()
    val seen = HashSet<String>()
    var row = 0
    var progressed = true
    while (live.size < limit && progressed) {
        progressed = false
        for (list in lists) {
            val item = list.getOrNull(row) ?: continue
            progressed = true
            if (seen.add(item.key)) {
                live.add(item)
                if (live.size >= limit) break
            }
        }
        row++
    }
    return live
}

/**
 * Language-filters the cached base catalog for the very first publish, before the source catalog is loaded.
 * When source locales are already known ([sourcesLoaded]) the exact source-locale filter is used. At a cold
 * start source locales are unknown, so [titlesMatchingLanguage] falls back to its script/unknown heuristic
 * (with a null locale every title is treated as coming from an ambiguous source: Cyrillic/kana/Hangul/Han
 * decide, Latin is UNKNOWN -> kept only in non-strict mode or strict English). This keeps wrong-language rows
 * out of the initial results during the up-to-15-second wait for sources.
 */
internal fun filterBaseCatalogForLanguage(
    items: List<TitleDto>,
    sourcesLoaded: Boolean,
    sourceLocale: (String) -> String?,
    wantedLanguage: String,
    strict: Boolean,
): List<TitleDto> {
    if (wantedLanguage == LANGUAGE_ALL) return items
    return if (sourcesLoaded) {
        titlesMatchingLanguage(items, sourceLocale, wantedLanguage, strict)
    } else {
        titlesMatchingLanguage(items, { _ -> null }, wantedLanguage, strict)
    }
}

/**
 * Merges deep catalog matches with live source hits: catalog matches come first (deduped by key), then live
 * hits that are not already present are appended, capped at [limit].
 */
internal fun mergeCatalogAndLive(
    catalog: List<TitleDto>,
    live: List<TitleDto>,
    limit: Int = SearchCoordinator.MAX_LIVE_ITEMS,
): List<TitleDto> {
    if (limit <= 0 || (catalog.isEmpty() && live.isEmpty())) return emptyList()
    val merged = ArrayList<TitleDto>(minOf(limit, catalog.size + live.size))
    val seen = HashSet<String>(catalog.size + live.size)
    for (item in catalog) {
        if (merged.size >= limit) break
        if (seen.add(item.key)) merged.add(item)
    }
    for (item in live) {
        if (merged.size >= limit) break
        if (seen.add(item.key)) merged.add(item)
    }
    return merged
}

/**
 * Orchestrates multi-source search:
 *  - instant catalog results from the local Rust index (deep matches are never hidden by live hits)
 *  - health-aware fan-out over selected sources with a fixed worker pool (5 pinned / 8 all)
 *  - per-source timeout, overall search budget, health recording and honest per-source coverage
 *  - strict filter verification through Rust filter.evaluate
 *  - progressive state emission; live results are merged into the catalog list
 */
class SearchCoordinator(
    private val scope: CoroutineScope,
    private val facade: SourcesFacade,
    private val core: CoreRepository,
    private val sources: SourceRepository,
    private val healthStore: SourceHealthStore = sources.healthStore,
    /** Incognito gate: while false (at search start or at write time) live results are not indexed. */
    private val canPersistCatalog: () -> Boolean = { true },
) {
    private val _state = MutableStateFlow(SearchState())
    val state: StateFlow<SearchState> = _state.asStateFlow()

    private var searchJob: Job? = null

    /** Written on the main thread, read by search workers: @Volatile guarantees visibility of cancellation. */
    @Volatile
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
        // Snapshot the privacy gate at search start: a search begun in incognito must not write to the
        // catalog even if the user exits incognito before the live sources answer.
        val allowCatalogIndex = canPersistCatalog()
        searchJob = this.scope.launch { runSearch(id, q, safeFilter, scope, allowCatalogIndex) }
    }

    /**
     * Stops the active search, preserves the items found so far and invalidates late callbacks from the
     * cancelled fan-out (requestCounter is bumped so stale workers cannot publish).
     */
    fun cancel() {
        val job = searchJob
        val wasActive = job?.isActive == true || _state.value.active
        if (!wasActive) {
            searchJob = null
            return
        }
        requestCounter++
        job?.cancel()
        searchJob = null
        _state.update { s ->
            if (!s.active && s.finished) s
            else s.copy(
                active = false,
                finished = true,
                finishedAt = System.currentTimeMillis(),
                message = "Поиск остановлен",
            )
        }
    }

    private suspend fun runSearch(
        id: Long,
        query: String,
        filter: FilterDto,
        scopeSel: SearchScope,
        allowCatalogIndex: Boolean,
    ) {
        try {
            // 1) Instant deep matches from the local index (up to the catalog limit, offset 0).
            val langSettings = LanguagePreferences.searchSettings(sources.prefs)
            val wantedLanguage = langSettings.language
            val strictLanguage = langSettings.strict
            val adultAtStart = sources.adultEnabled.value
            // The adult gate is applied in SQL (before LIMIT/total), so 18+ titles cannot eat the catalog
            // limit or inflate counts while 18+ mode is off. The client-side filter below stays as a safeguard.
            val cacheRaw = runCatchingIo {
                core.catalogSearch(query, filter, CATALOG_LIMIT, includeAdult = adultAtStart)
            }.getOrNull()
            val cache = cacheRaw?.let { c ->
                if (adultAtStart) c else c.copy(items = c.items.filter { !it.isAdultContent() })
            }
            // Keep the raw catalog so the exact source-locale filter can be re-applied once sources load
            // (a Latin-only title from a Russian source is UNKNOWN to the cold-start heuristic but MATCH later).
            val rawCatalog: List<TitleDto> = cache?.items.orEmpty()
                .filter { it.key.isNotBlank() }
                .distinctBy { it.key }
            val preLoadState = sources.state.value
            var baseCatalog: List<TitleDto> = filterBaseCatalogForLanguage(
                items = rawCatalog,
                sourcesLoaded = preLoadState.loaded,
                sourceLocale = { sourceId -> preLoadState.sources.firstOrNull { it.id == sourceId }?.locale },
                wantedLanguage = wantedLanguage,
                strict = strictLanguage,
            )
            if (id != requestCounter) return
            if (cache != null) {
                _state.update { s ->
                    if (s.requestId != id) s else s.copy(
                        items = baseCatalog,
                        catalogCount = baseCatalog.size,
                        cachedCount = baseCatalog.size,
                        fromCache = baseCatalog.isNotEmpty(),
                        indexSize = cache.indexSize,
                    )
                }
            }

            // 2) Wait (bounded) for the source catalog and pick the sources to actually contact.
            withTimeoutOrNull(15_000L) { sources.state.first { it.loaded || it.error != null } }
            if (id != requestCounter) return
            val srcState = sources.state.value
            val adult = sources.adultEnabled.value
            val localeOf: (String) -> String? = { sourceId ->
                srcState.sources.firstOrNull { it.id == sourceId }?.locale
            }
            // Scope selection: PINNED with no visible pinned sources falls back to ALL when enabled sources exist
            // (e.g. after disabling every non-adult source while the remaining 18+ sources are unpinned).
            val scopeSelection = resolveScopeSources(
                selectedScope = scopeSel,
                pinnedVisible = srcState.pinnedVisible(adult),
                allVisible = srcState.enabledVisible(adult),
            )
            val effectiveScope = scopeSelection.effectiveScope
            val scopeFallback = scopeSelection.scopeFallback
            val rawBeforeLanguage: List<SourceDto> = scopeSelection.sources
            // Content-language separation: strict mode keeps only sources of the chosen language; non-strict
            // keeps that language + ambiguous multi-language sources (never other single languages). When the
            // selected pool has sources but none matches the wanted language (e.g. only 18+ English/other gallery
            // sources are enabled while the search language is strict Russian), gracefully search all of them
            // and relax the title-language filter for this run (effectiveLanguage = "all").
            val languageSelection = selectLanguageSources(rawBeforeLanguage, wantedLanguage, strictLanguage)
            val effectiveLanguage = languageSelection.effectiveLanguage
            val languageFallback = languageSelection.fallback
            val rawSelected = languageSelection.selected
            val languageSkipped = languageSelection.skippedByLanguage
            // Recompute from the raw catalog with the real source locales (not from the cold-start pre-filter,
            // which could not know that a Latin-only title belongs to a source of the wanted language).
            baseCatalog = if (effectiveLanguage == LANGUAGE_ALL) {
                rawCatalog
            } else {
                titlesMatchingLanguage(rawCatalog, localeOf, effectiveLanguage, strictLanguage)
            }
            val now = System.currentTimeMillis()
            val selection = selectSourcesForSearch(
                candidates = rawSelected,
                pinnedIds = srcState.pinnedIds,
                scope = effectiveScope,
                isSearchable = { healthStore.isSearchable(it, now) },
            )
            val attempted = selection.attempted
            val skipped = selection.skipped

            // Skip-audit logging: how many language-matched sources were not contacted, by category. Counting
            // over rawSelected keeps the "unhealthy" number honest when a language filter is active.
            val skippedNotHealthy = rawSelected.count { !healthStore.isSearchable(it.id, now) }
            val skippedByCap = (skipped - skippedNotHealthy).coerceAtLeast(0)

            val selectionMessage = searchSelectionMessage(
                sourceLoadError = srcState.error,
                selectedScope = scopeSel,
                scopeFallback = scopeFallback,
                poolSize = rawBeforeLanguage.size,
                languageFallback = languageFallback,
                wantedLanguage = wantedLanguage,
                languageSkipped = languageSkipped,
                attemptedEmpty = attempted.isEmpty(),
                skipped = skipped,
                skippedNotHealthy = skippedNotHealthy,
                skippedByCap = skippedByCap,
            )
            _state.update { s ->
                if (s.requestId != id) s else s.copy(
                    scope = effectiveScope,
                    perSource = attempted.map { SourceSearchState(it.id, it.name.ifBlank { it.id }) },
                    totalSelected = attempted.size,
                    skippedUnhealthy = skipped,
                    message = selectionMessage,
                    items = baseCatalog,
                    catalogCount = baseCatalog.size,
                    cachedCount = baseCatalog.size,
                    fromCache = baseCatalog.isNotEmpty(),
                    languageFallback = languageFallback,
                    scopeFallback = scopeFallback,
                )
            }
            if (attempted.isEmpty()) {
                _state.update { s ->
                    if (s.requestId == id) s.copy(
                        active = false,
                        finished = true,
                        finishedAt = System.currentTimeMillis(),
                        sourcesDone = 0,
                        errorCount = 0,
                        fromCache = baseCatalog.isNotEmpty(),
                        catalogCount = baseCatalog.size,
                    ) else s
                }
                return
            }

            // 3) Compile the native filter (alias groups) and fan out through a fixed worker pool.
            loadTagsForAliases()
            val nativeFilters = compileNativeFilters(query, filter, tags)
            val hasQuery = query.isNotBlank()
            val constrained = filter.isConstrained()
            val discover = !hasQuery && !constrained
            val policy = searchFanOutPolicy(effectiveScope, discover)
            val maxPages = policy.maxPages
            val sourceTimeoutMs = policy.perSourceTimeoutMs
            val workerCount = minOf(policy.concurrency, attempted.size)
            val attemptedIds = attempted.map { it.id }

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
                val live = roundRobinLiveItems(attemptedIds, resultsBySource, MAX_LIVE_ITEMS)
                // The merged cap is larger than the catalog page so live hits from other sources are still
                // appended when the catalog already returned a full page of CATALOG_LIMIT matches.
                val merged = mergeCatalogAndLive(baseCatalog, live, MAX_RESULT_ITEMS)
                val liveEmpty = live.isEmpty()
                _state.update { s ->
                    if (s.requestId != id) return@update s
                    s.copy(
                        items = merged,
                        catalogCount = baseCatalog.size,
                        liveCount = live.size,
                        fromCache = liveEmpty && baseCatalog.isNotEmpty(),
                        sourcesDone = s.perSource.count { it.isTerminal },
                        errorCount = s.perSource.count { it.isError },
                        rejectedTotal = rejectedTotal.get(),
                        unverifiedTotal = unverifiedTotal.get(),
                    )
                }
            }

            val nextIndex = AtomicInteger(0)
            val timedOut = withTimeoutOrNull(policy.budgetMs) {
                coroutineScope {
                    repeat(workerCount) {
                        launch {
                            while (true) {
                                if (id != requestCounter) break
                                val index = nextIndex.getAndIncrement()
                                if (index >= attempted.size) break
                                val src = attempted[index]
                                val name = src.name.ifBlank { src.id }
                                publishSource(
                                    SourceSearchState(
                                        sourceId = src.id,
                                        sourceName = name,
                                        status = SourceSearchStatus.SEARCHING,
                                    )
                                )
                                val startedAt = System.currentTimeMillis()
                                val outcome: SourceSearchState? = try {
                                    withTimeoutOrNull(sourceTimeoutMs) {
                                        searchOneSource(
                                            id = id,
                                            src = src,
                                            query = query,
                                            nativeFilters = nativeFilters,
                                            filter = filter,
                                            maxPages = maxPages,
                                            discover = discover,
                                            rejectedTotal = rejectedTotal,
                                            unverifiedTotal = unverifiedTotal,
                                            resultsSink = resultsBySource,
                                            allowCatalogIndex = allowCatalogIndex,
                                        )
                                    }
                                } catch (c: CancellationException) {
                                    throw c
                                } catch (t: Throwable) {
                                    SourceSearchState(
                                        sourceId = src.id,
                                        sourceName = name,
                                        status = SourceSearchStatus.ERROR,
                                        message = t.friendlyMessage(),
                                    )
                                }
                                val elapsedMs = (System.currentTimeMillis() - startedAt).coerceAtLeast(0L)
                                val wasTimeout = outcome == null
                                val finalOutcome = outcome ?: SourceSearchState(
                                    sourceId = src.id,
                                    sourceName = name,
                                    status = SourceSearchStatus.ERROR,
                                    message = "Источник не ответил вовремя (таймаут)",
                                )
                                if (id != requestCounter) break
                                when (finalOutcome.status) {
                                    SourceSearchStatus.DONE, SourceSearchStatus.EMPTY ->
                                        healthStore.recordSuccess(src.id, elapsedMs)
                                    SourceSearchStatus.ERROR ->
                                        // Timeouts are soft failures: a loaded emulator/network can time out many
                                        // healthy sources in one search, and hiding them for 10 minutes after a
                                        // single flaky search is worse than retrying. Hard errors (DNS/HTTP/parse)
                                        // keep the original 2-strike/10-minute cooldown.
                                        if (isTimeoutFailure(wasTimeout, finalOutcome.message)) {
                                            healthStore.recordTimeout(src.id, elapsedMs)
                                        } else {
                                            healthStore.recordFailure(src.id, finalOutcome.message, elapsedMs)
                                        }
                                    // UNSUPPORTED means the parser has no search endpoint, not that the source is
                                    // dead: keep it healthy for catalog indexing/defaults, just report it honestly.
                                    else -> Unit
                                }
                                publishSource(finalOutcome)
                                publishResults()
                            }
                        }
                    }
                }
            } == null

            if (id != requestCounter) return
            if (timedOut) {
                // Overall budget elapsed: sources that never finished are reported honestly, never as empty.
                _state.update { s ->
                    if (s.requestId != id) return@update s
                    val updatedPer = s.perSource.map {
                        if (it.isTerminal) it
                        else it.copy(status = SourceSearchStatus.ERROR, message = "Не проверено: лимит времени")
                    }
                    val done = updatedPer.count { it.isTerminal }
                    val total = updatedPer.size
                    val summary = buildString {
                        append("Лимит времени: проверено $done из $total. Сузьте область или используйте каталог.")
                        if (s.skippedUnhealthy > 0) append(" Пропущено источников: ${s.skippedUnhealthy}.")
                    }
                    s.copy(
                        perSource = updatedPer,
                        budgetExceeded = true,
                        message = summary,
                        sourcesDone = done,
                        errorCount = updatedPer.count { it.isError },
                    )
                }
                publishResults()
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
        nativeFilters: List<NativeFilterRequest>,
        filter: FilterDto,
        maxPages: Int,
        discover: Boolean,
        rejectedTotal: AtomicInteger,
        unverifiedTotal: AtomicInteger,
        resultsSink: ConcurrentHashMap<String, List<TitleDto>>,
        allowCatalogIndex: Boolean,
    ): SourceSearchState {
        val name = src.name.ifBlank { src.id }
        val candidates = LinkedHashMap<String, TitleDto>()
        val messages = ArrayList<String>()
        var pagesFetched = 0
        val variants = nativeFilters.ifEmpty { listOf(NativeFilterRequest(query = query)) }
        val pagesPerVariant = pagesPerNativeVariant(maxPages, variants.size)

        // One variant normally; in OR mode each include tag is fetched as its own native query (all variants
        // keep the same excludes/states/types/ratings/year), candidates are merged by key and the Rust
        // evaluator applies OR exactly afterwards.
        for (variant in variants) {
            if (id != requestCounter) return SourceSearchState(src.id, name, status = SourceSearchStatus.ERROR, message = "Отменено")
            val filterArg = variant.takeIf { it.isMeaningful() }
            for (page in 0 until pagesPerVariant) {
                if (id != requestCounter) return SourceSearchState(src.id, name, status = SourceSearchStatus.ERROR, message = "Отменено")
                val result = try {
                    withContext(Dispatchers.IO) { facade.search(src.id, query, filterArg, page) }
                } catch (c: CancellationException) {
                    throw c
                } catch (t: Throwable) {
                    if (page == 0 && variants.size == 1) {
                        return SourceSearchState(
                            sourceId = src.id,
                            sourceName = name,
                            status = SourceSearchStatus.ERROR,
                            message = t.friendlyMessage(),
                        )
                    }
                    // Multi-variant (OR): one failing tag query must not discard results of the other variants.
                    messages.add(t.friendlyMessage())
                    break
                }
                if (page == 0) pagesFetched += 1
                if (result.errors.isNotEmpty()) {
                    messages.addAll(result.errors)
                }
                result.titles.forEach { t -> if (t.key.isNotBlank()) candidates.putIfAbsent(t.key, t) }
                // Stop this variant on error, empty page or a page budget of one; otherwise walk its pages
                // (pinned constrained/query searches may use up to PINNED_MAX_PAGES pages per variant).
                if (result.titles.isEmpty() || result.errors.isNotEmpty()) break
                if (page > 0) pagesFetched += 1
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
        // Incognito: neither a search started in incognito nor one still running after entering incognito writes.
        if (allowCatalogIndex && canPersistCatalog()) {
            scope.launch(Dispatchers.IO) {
                if (id != requestCounter) return@launch
                if (!canPersistCatalog()) return@launch
                try {
                    // Live cards are sparse (2-3 tags, often no rating): preserve previously enriched catalog data.
                    core.catalogIndex(all, preserveEnriched = true)
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Throwable) {
                }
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
        /** Deep catalog results fetched up front (catalogCount/cachedCount) and shown before live hits. */
        const val CATALOG_LIMIT = 1000

        /** Maximum number of live items (round-robin across sources) contributed by the live fan-out. */
        const val MAX_LIVE_ITEMS = 1000

        /**
         * Maximum number of merged items (catalog + live) kept in [SearchState.items]. Kept above
         * [CATALOG_LIMIT] so a full catalog page never crowds live hits from other sources out of the list.
         */
        const val MAX_RESULT_ITEMS = 2000

        /**
         * Overall live-search budget. 16 sources with [ALL_CONCURRENCY] = 8 fit in two waves of
         * [ALL_TIMEOUT_MS] = 15 s (30 s worst case); the 40 s cap leaves room for parser init / final publish.
         */
        const val SEARCH_BUDGET_MS = 40_000L

        /** Per-source timeout in PINNED scope (5 workers, up to 4 pages per source). */
        const val PINNED_TIMEOUT_MS = 15_000L

        /**
         * Per-source timeout in ALL scope. Raised from 10 s: the first cold search may still pay a bounded
         * filter-options fetch (4 s) plus the list request, and emulator TLS/parse jitter needs headroom.
         * Timeouts are now recorded as soft failures (see [SourceHealthStore.recordTimeout]).
         */
        const val ALL_TIMEOUT_MS = 15_000L
        const val PINNED_CONCURRENCY = 5
        const val ALL_CONCURRENCY = 8
        const val MAX_ALL_SOURCES_PER_SEARCH = 80
        const val PINNED_MAX_PAGES = 4
        const val ALL_MAX_PAGES = 1
    }
}
