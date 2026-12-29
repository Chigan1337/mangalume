package com.mangalume.reader.ai

import android.content.SharedPreferences
import com.mangalume.reader.SearchScope
import com.mangalume.reader.SourceRepository
import com.mangalume.reader.core.CoreRepository
import com.mangalume.reader.data.ADULT_FILTER_TAG_IDS
import com.mangalume.reader.data.FilterDto
import com.mangalume.reader.data.RatingAggregateDto
import com.mangalume.reader.data.TagInfo
import com.mangalume.reader.data.isAdultContent
import com.mangalume.reader.data.sanitized
import com.mangalume.reader.enabledVisible
import com.mangalume.reader.isTimeoutFailure
import com.mangalume.reader.lang.LanguagePreferences
import com.mangalume.reader.lang.sourceMatchesLanguage
import com.mangalume.reader.lang.titlesMatchingLanguage
import com.mangalume.reader.ratings.RATINGS_AGGREGATE_MAX_BATCH
import com.mangalume.reader.ratings.hasAverageAcrossSources
import com.mangalume.reader.ratings.toRatingQuery
import com.mangalume.reader.selectSourcesForSearch
import com.mangalume.reader.sources.NativeFilterRequest
import com.mangalume.reader.sources.SourcePageResult
import com.mangalume.reader.sources.SourcesFacade
import com.mangalume.reader.sources.TitleDto
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

enum class AiPhase { IDLE, PLANNING, SEARCHING, RANKING, DONE, ERROR }

data class AiWebStatus(
    val enabled: Boolean = true,
    val used: Boolean = false,
    val unavailable: Boolean = false,
    val providers: List<String> = emptyList(),
    val mentionCount: Int = 0,
)

data class AiSearchState(
    val query: String = "",
    val phase: AiPhase = AiPhase.IDLE,
    val plan: AiSearchPlan? = null,
    /** Local/playable results (provisional while SEARCHING/RANKING, final in DONE). */
    val items: List<AiResultItem> = emptyList(),
    /** Web-discovered titles that are not available in any enabled source (never fake playable cards). */
    val webOnly: List<AiWebTitle> = emptyList(),
    val web: AiWebStatus = AiWebStatus(),
    val webSummary: String? = null,
    val extraQueries: List<String> = emptyList(),
    val cacheHit: Boolean = false,
    val startedAt: Long = 0L,
    val rankingUsedLlm: Boolean = false,
    val liveDone: Boolean = false,
    val liveFound: Int = 0,
    val liveTotal: Int = 0,
    val candidatesCount: Int = 0,
    val ratings: Map<String, RatingAggregateDto> = emptyMap(),
    val error: String? = null,
    val errorKind: AiErrorKind? = null,
    val updatedAt: Long = 0L,
) {
    val isBusy: Boolean get() = phase == AiPhase.PLANNING || phase == AiPhase.SEARCHING || phase == AiPhase.RANKING

    /** Stage caption shown by the thinking card. */
    val stageLabel: String
        get() = when (phase) {
            AiPhase.PLANNING -> "ИИ понимает запрос…"
            AiPhase.SEARCHING -> if (web.enabled) "Ищу в каталоге, источниках и в сети…" else "Ищу по каталогу и источникам…"
            AiPhase.RANKING -> "Подбираю лучшее…"
            AiPhase.DONE -> "Готово"
            AiPhase.ERROR -> "Не удалось выполнить поиск"
            AiPhase.IDLE -> ""
        }

    /** 0 = planning, 1 = searching, 2 = ranking, 3 = done. */
    val stageIndex: Int
        get() = when (phase) {
            AiPhase.PLANNING -> 0
            AiPhase.SEARCHING -> 1
            AiPhase.RANKING -> 2
            AiPhase.DONE -> 3
            else -> 0
        }
}

/**
 * Agent-style AI search controller:
 *   A) LLM intent plan (cached in memory + prefs),
 *   B) concurrent local catalog (instant) + live source fan-out + keyless web research,
 *      web-discovered titles resolved against enabled sources,
 *   C) LLM synthesis/ranking over validated candidate ids (bounded, graceful fallback),
 *      plus one batched ratings.aggregate call.
 */
class AiSearchController(
    private val scope: CoroutineScope,
    private val core: CoreRepository,
    private val facade: SourcesFacade,
    private val sources: SourceRepository,
    private val prefs: SharedPreferences,
    private val client: AiClient = AiClient(),
    private val webResearcher: AiWebResearcher = AiWebResearcher(),
    private val defaults: AiDefaults = AiDefaults.fromBuildConfig(),
) {
    private val healthStore = sources.healthStore

    private val _config = MutableStateFlow(AiConfigStore.load(prefs, defaults))
    val config: StateFlow<AiConfig> = _config.asStateFlow()

    private val _history = MutableStateFlow(AiConfigStore.loadHistory(prefs))
    val history: StateFlow<List<String>> = _history.asStateFlow()

    private val _state = MutableStateFlow(AiSearchState(web = AiWebStatus(enabled = _config.value.webSearchEnabled)))
    val state: StateFlow<AiSearchState> = _state.asStateFlow()

    private val requestCounter = AtomicLong(0L)

    @Volatile
    private var searchJob: Job? = null

    private val planMemoryLock = Any()
    private val planMemory = LinkedHashMap<String, AiSearchPlan>()

    private var cachedTags: List<TagInfo>? = null
    private val tagsMutex = Mutex()

    // ------------------------------------------------------------------ config / history

    fun updateConfig(config: AiConfig) {
        cancelActive()
        AiConfigStore.save(prefs, config.normalized(), defaults)
        val loaded = AiConfigStore.load(prefs, defaults)
        _config.value = loaded
        _state.update { s ->
            if (s.phase == AiPhase.IDLE || s.phase == AiPhase.DONE || s.phase == AiPhase.ERROR) {
                s.copy(web = s.web.copy(enabled = loaded.webSearchEnabled))
            } else s
        }
    }

    fun resetConfig(): AiConfig {
        cancelActive()
        AiConfigStore.reset(prefs)
        val loaded = AiConfigStore.load(prefs, defaults)
        _config.value = loaded
        _state.update { it.copy(web = it.web.copy(enabled = loaded.webSearchEnabled)) }
        return loaded
    }

    fun resetConfigToDefaults(): AiConfig = resetConfig()

    suspend fun testConnection(config: AiConfig): AiConnectionCheck = client.checkConnection(config.normalized())

    fun clearHistory() {
        _history.value = AiConfigStore.clearHistory(prefs)
    }

    fun removeHistory(query: String) {
        val updated = _history.value.filterNot { it.equals(query, ignoreCase = true) }
        AiConfigStore.saveHistory(prefs, updated)
        _history.value = AiConfigStore.loadHistory(prefs)
    }

    // ------------------------------------------------------------------ public search API

    fun search(
        rawQuery: String,
        adultAllowed: Boolean,
        language: String,
        forcePlanRefresh: Boolean = false,
        providedTags: List<TagInfo> = emptyList(),
    ) {
        val clean = AiJson.collapseWhitespace(rawQuery).take(AiIntentParser.MAX_RAW_QUERY_LENGTH)
        if (clean.isEmpty()) return
        val previous = searchJob
        val id = requestCounter.incrementAndGet()
        previous?.cancel()
        _history.value = AiConfigStore.recordHistory(prefs, clean)
        val cfg = _config.value.normalized()
        val now = System.currentTimeMillis()
        _state.value = AiSearchState(
            query = clean,
            phase = AiPhase.PLANNING,
            web = AiWebStatus(enabled = cfg.webSearchEnabled),
            startedAt = now,
            updatedAt = now,
        )
        searchJob = scope.launch {
            runSearchJob(
                id = id,
                rawQuery = clean,
                adultAllowed = adultAllowed,
                language = language,
                config = cfg,
                forcePlanRefresh = forcePlanRefresh,
                providedTags = providedTags,
            )
        }
    }

    /** Cancels the active search and its in-flight OkHttp calls; already found items stay visible. */
    fun cancel() {
        requestCounter.incrementAndGet()
        val job = searchJob
        searchJob = null
        job?.cancel()
        _state.update { s ->
            if (!s.isBusy) s
            else s.copy(
                phase = if (s.items.isNotEmpty() || s.webOnly.isNotEmpty() || s.plan != null) AiPhase.DONE else AiPhase.IDLE,
                error = null,
                errorKind = null,
                updatedAt = System.currentTimeMillis(),
            )
        }
    }

    /** «Изменить запрос»: stop any work and return to the hero/input state. */
    fun resetToIdle(keepQuery: Boolean = true) {
        requestCounter.incrementAndGet()
        val job = searchJob
        searchJob = null
        job?.cancel()
        val query = if (keepQuery) _state.value.query else ""
        _state.value = AiSearchState(
            query = query,
            phase = AiPhase.IDLE,
            web = AiWebStatus(enabled = _config.value.webSearchEnabled),
        )
    }

    /** Called when 18+ mode is switched off: cancel work and strip adult items from any displayed state. */
    fun onAdultDisabled() {
        cancel()
        val adultSources = sources.state.value.sources.filter { it.isAdult }.map { it.id }.toSet()
        _state.update { s ->
            val safeItems = s.items.filter { !it.title.isAdultContent() && it.title.sourceId !in adultSources }
            val safeKeys = safeItems.map { it.title.key }.toSet()
            val plan = s.plan?.let { p ->
                p.copy(
                    includeTags = p.includeTags.filter { it !in ADULT_FILTER_TAG_IDS },
                    excludeTags = p.excludeTags.filter { it !in ADULT_FILTER_TAG_IDS },
                )
            }
            s.copy(
                items = safeItems,
                webOnly = s.webOnly.filter { !looksAdultMention(it) },
                plan = plan,
                ratings = s.ratings.filterKeys { it in safeKeys },
                webSummary = null,
            )
        }
    }

    // ------------------------------------------------------------------ orchestration

    private suspend fun runSearchJob(
        id: Long,
        rawQuery: String,
        adultAllowed: Boolean,
        language: String,
        config: AiConfig,
        forcePlanRefresh: Boolean,
        providedTags: List<TagInfo>,
    ) {
        try {
            val tags = resolveTags(providedTags)
            val cacheKey = AiIntentParser.planCacheKey(rawQuery, adultAllowed, language)
            val cachedPlan = if (forcePlanRefresh) null else getCachedPlan(cacheKey)
            val plan: AiSearchPlan
            var cacheHit = false
            if (cachedPlan != null) {
                plan = cachedPlan
                cacheHit = true
            } else {
                if (!config.isConfigured) {
                    throw AiException(
                        AiErrorKind.CONFIG,
                        "Не задан API-ключ для ИИ. Откройте настройки ИИ и укажите ключ.",
                    )
                }
                val messages = AiPrompt.planMessages(
                    rawQuery = rawQuery,
                    tags = tags,
                    adultAllowed = adultAllowed,
                    language = language,
                    webSearchEnabled = config.webSearchEnabled,
                )
                val result = withTimeoutOrNull(PLAN_TIMEOUT_MS) {
                    client.chat(
                        config = config,
                        messages = messages,
                        temperature = 0.25,
                        maxTokens = PLAN_MAX_TOKENS,
                        jsonMode = true,
                    )
                } ?: throw AiException(
                    AiErrorKind.TIMEOUT,
                    "ИИ не ответил вовремя при разборе запроса. Проверьте интернет и попробуйте ещё раз.",
                )
                if (!isCurrent(id)) return
                plan = AiIntentParser.parsePlan(result.content, rawQuery, tags, adultAllowed)
                putCachedPlan(cacheKey, plan)
            }
            if (!isCurrent(id)) return

            val adultSourceIds = if (adultAllowed) emptySet() else loadAdultSourceIds()

            // Instant plan publish: UI shows parsed criteria while catalog/live/web run concurrently.
            _state.update { s ->
                if (!isCurrent(id)) s
                else s.copy(
                    phase = AiPhase.SEARCHING,
                    plan = plan,
                    cacheHit = cacheHit,
                    web = AiWebStatus(enabled = config.webSearchEnabled),
                    updatedAt = System.currentTimeMillis(),
                )
            }

            val poolLock = Any()
            val pool = LinkedHashMap<String, LocalCandidate>()
            fun addToPool(items: List<Pair<TitleDto, AiOrigin>>) {
                if (items.isEmpty()) return
                synchronized(poolLock) {
                    for ((title, origin) in items) {
                        if (title.key.isBlank() || !isTitleVisible(title, adultAllowed, adultSourceIds)) continue
                        val prev = pool[title.key]
                        if (prev == null) {
                            pool[title.key] = LocalCandidate(title, origin)
                        } else if (originPriority(origin) > originPriority(prev.origin)) {
                            pool[title.key] = prev.copy(origin = origin)
                        }
                    }
                }
            }
            fun poolSnapshot(): List<LocalCandidate> = synchronized(poolLock) { pool.values.toList() }

            val publishLock = Mutex()
            val liveTotal = AtomicInteger(0)
            val liveFound = AtomicInteger(0)
            val liveDone = AtomicBoolean(false)

            suspend fun publishProvisional() {
                publishLock.withLock {
                    if (!isCurrent(id)) return@withLock
                    val ranked = AiRanking.rankLocalTitles(poolSnapshot(), plan, rawQuery, tags)
                    val items = rankToResultItems(ranked.take(AiRanking.MAX_LOCAL_RESULTS))
                    _state.update { s ->
                        if (!isCurrent(id) || s.phase == AiPhase.DONE || s.phase == AiPhase.ERROR) s
                        else s.copy(
                            items = items,
                            liveDone = liveDone.get(),
                            liveFound = liveFound.get(),
                            liveTotal = liveTotal.get(),
                            candidatesCount = maxOf(s.candidatesCount, ranked.size),
                            updatedAt = System.currentTimeMillis(),
                        )
                    }
                }
            }

            publishProvisional()

            val webEnabled = config.webSearchEnabled
            coroutineScope {
                val webDeferred = async {
                    if (!webEnabled) return@async null
                    try {
                        webResearcher.research(rawQuery, plan, adultAllowed, language)
                    } catch (c: CancellationException) {
                        throw c
                    } catch (_: Throwable) {
                        WebSearchOutcome()
                    }
                }
                val liveDeferred = async {
                    runLiveSearch(
                        id = id,
                        plan = plan,
                        rawQuery = rawQuery,
                        adultAllowed = adultAllowed,
                        language = language,
                        adultSourceIds = adultSourceIds,
                        liveTotal = liveTotal,
                        liveFound = liveFound,
                        onSourceFound = { found ->
                            addToPool(found.map { it to AiOrigin.LIVE })
                            publishProvisional()
                        },
                    )
                }

                // Local catalog is instant: run it on this coroutine, then publish immediately.
                val catalog = runCatalogStage(id, rawQuery, plan, adultAllowed, language, tags, adultSourceIds)
                addToPool(catalog.map { it to AiOrigin.CATALOG })
                publishProvisional()

                // The live fan-out is bounded (one wave, 8 sources, 4.5 s per source, 7 s budget).
                liveDeferred.await()
                liveDone.set(true)
                publishProvisional()

                val webOutcome = webDeferred.await()
                if (!isCurrent(id)) return@coroutineScope

                val webUsed = webEnabled && webOutcome != null && webOutcome.providersOk.isNotEmpty()
                val mentions = if (webUsed) webOutcome?.mentions.orEmpty() else emptyList()
                val providers = if (webUsed) webOutcome?.providersOk.orEmpty() else emptyList()
                val webUnavailable = webEnabled && !webUsed
                val webStatus = AiWebStatus(
                    enabled = webEnabled,
                    used = webUsed,
                    unavailable = webUnavailable,
                    providers = providers,
                    mentionCount = if (webUsed) mentions.size else 0,
                )
                _state.update { s ->
                    if (!isCurrent(id)) s else s.copy(web = webStatus, updatedAt = System.currentTimeMillis())
                }

                // Rank web findings; resolve web-discovered titles against enabled sources (bounded).
                val rankedWebAll = if (webUsed) AiRanking.rankWebMentions(mentions, plan, rawQuery, tags) else emptyList()
                if (webUsed) {
                    val poolNow = poolSnapshot()
                    val unresolved = rankedWebAll.filter { ranked ->
                        ranked.mention.kind == WebMentionKind.TITLE && matchMentionToPool(ranked.mention, poolNow) == null
                    }
                    if (unresolved.isNotEmpty()) {
                        val resolved = resolveWebMentions(
                            id = id,
                            mentions = unresolved,
                            adultAllowed = adultAllowed,
                            language = language,
                            adultSourceIds = adultSourceIds,
                        )
                        if (resolved.isNotEmpty() && isCurrent(id)) {
                            addToPool(resolved.map { (title, _) -> title to AiOrigin.WEB_RESOLVED })
                            publishProvisional()
                        }
                    }
                }

                // Final local ranking over catalog + live + web-resolved titles.
                val rankedLocal = AiRanking.rankLocalTitles(poolSnapshot(), plan, rawQuery, tags)
                val matchedWebByLocalKey = HashMap<String, MutableList<WebMention>>()
                val matchedLocalByMentionId = HashMap<String, String>()
                for (mention in mentions) {
                    val local = matchMentionToRanked(mention, rankedLocal)
                    if (local != null) {
                        matchedLocalByMentionId[mention.id] = local.title.key
                        matchedWebByLocalKey.getOrPut(local.title.key) { ArrayList() }.add(mention)
                    }
                }
                val unmatchedStructured = rankedWebAll.filter { ranked ->
                    ranked.mention.kind == WebMentionKind.TITLE && ranked.mention.id !in matchedLocalByMentionId
                }
                val llmCandidates = AiRanking.buildLlmCandidates(
                    local = rankedLocal,
                    webStructured = unmatchedStructured,
                    matchedWebByLocalKey = matchedWebByLocalKey,
                    tags = tags,
                )
                val webContext = if (webUsed) AiRanking.buildWebContext(mentions) else ""
                val validIds = llmCandidates.map { it.id }.toSet()

                // Publish refined provisional list (includes web-resolved titles) and switch to "Подбираю лучшее…".
                val provisional = rankToResultItems(rankedLocal.take(AiRanking.MAX_LOCAL_RESULTS))
                _state.update { s ->
                    if (!isCurrent(id)) s
                    else s.copy(
                        phase = AiPhase.RANKING,
                        plan = plan,
                        items = provisional,
                        web = webStatus,
                        liveDone = true,
                        liveFound = liveFound.get(),
                        liveTotal = liveTotal.get(),
                        candidatesCount = llmCandidates.size,
                        updatedAt = System.currentTimeMillis(),
                    )
                }

                // Synthesis LLM call + ratings aggregation run concurrently; both fail gracefully.
                var ranking: AiRankingResult? = null
                var ratings: Map<String, RatingAggregateDto> = emptyMap()
                coroutineScope {
                    val rankDeferred = async {
                        if (llmCandidates.isEmpty() || !config.isConfigured) return@async null
                        try {
                            val messages = AiPrompt.rankingMessages(
                                rawQuery = rawQuery,
                                plan = plan,
                                candidatesJson = AiRanking.encodeLlmCandidates(llmCandidates),
                                adultAllowed = adultAllowed,
                                webUsed = webUsed,
                                providers = providers,
                                webContext = webContext,
                            )
                            val result = withTimeoutOrNull(RANKING_TIMEOUT_MS) {
                                client.chat(
                                    config = config,
                                    messages = messages,
                                    temperature = 0.2,
                                    maxTokens = RANKING_MAX_TOKENS,
                                    jsonMode = true,
                                )
                            }
                            if (result == null) null else AiRanking.parseRankingResult(result.content, validIds)
                        } catch (c: CancellationException) {
                            throw c
                        } catch (_: Throwable) {
                            null
                        }
                    }
                    val ratingsDeferred = async {
                        loadRatings(rankedLocal.take(40).map { it.title })
                    }
                    ranking = rankDeferred.await()
                    ratings = ratingsDeferred.await()
                }
                if (!isCurrent(id)) return@coroutineScope

                val selection = AiRanking.assembleFinalResults(
                    rankedLocal = rankedLocal,
                    rankedWeb = unmatchedStructured,
                    ranking = ranking,
                    maxLocal = AiRanking.MAX_LOCAL_RESULTS,
                    maxWeb = AiRanking.MAX_WEB_ONLY,
                )
                val finalItems = selection.items.filter { adultAllowed || isTitleVisible(it.title, adultAllowed, adultSourceIds) }
                val finalWebOnly = if (adultAllowed) selection.webOnly else selection.webOnly.filter { !looksAdultMention(it) }
                val finalWeb = webStatus.copy(
                    used = webUsed,
                    unavailable = webUnavailable,
                    providers = providers,
                    mentionCount = if (webUsed) mentions.size else 0,
                )
                val webSummary = if (webUsed) ranking?.webSummary?.takeIf { it.isNotBlank() } else null
                _state.update { s ->
                    if (!isCurrent(id)) s
                    else s.copy(
                        phase = AiPhase.DONE,
                        plan = plan,
                        items = finalItems,
                        webOnly = finalWebOnly,
                        web = finalWeb,
                        webSummary = webSummary,
                        extraQueries = selection.extraQueries,
                        cacheHit = cacheHit,
                        rankingUsedLlm = selection.usedLlmOrder,
                        liveDone = true,
                        liveFound = liveFound.get(),
                        liveTotal = liveTotal.get(),
                        candidatesCount = llmCandidates.size,
                        ratings = ratings,
                        error = null,
                        errorKind = null,
                        updatedAt = System.currentTimeMillis(),
                    )
                }
            }
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            if (isCurrent(id)) {
                val error = mapAiNetworkError(t)
                _state.update { s ->
                    if (!isCurrent(id)) s
                    else s.copy(
                        phase = AiPhase.ERROR,
                        error = error.message ?: "Не удалось выполнить ИИ-поиск. Попробуйте ещё раз.",
                        errorKind = error.kind,
                        updatedAt = System.currentTimeMillis(),
                    )
                }
            }
        }
    }

    // ------------------------------------------------------------------ stage B helpers

    private suspend fun runCatalogStage(
        id: Long,
        rawQuery: String,
        plan: AiSearchPlan,
        adultAllowed: Boolean,
        language: String,
        tags: List<TagInfo>,
        adultSourceIds: Set<String>,
    ): List<TitleDto> {
        val terms = AiIntentParser.catalogSearchTerms(plan, rawQuery)
        val filter = AiIntentParser.filterForPlan(plan, adultAllowed)
        val collected = LinkedHashMap<String, TitleDto>()

        suspend fun runTerms(termFilter: FilterDto, maxTerms: Int) {
            for (term in terms.take(maxTerms)) {
                if (!isCurrent(id)) return
                val response = try {
                    withContext(Dispatchers.IO) {
                        core.catalogSearch(
                            query = term,
                            filter = termFilter,
                            limit = CATALOG_PAGE_LIMIT,
                            offset = 0,
                            includeAdult = adultAllowed,
                        )
                    }
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Throwable) {
                    null
                }
                response?.items?.forEach { title ->
                    if (title.key.isNotBlank() && isTitleVisible(title, adultAllowed, adultSourceIds)) {
                        collected.putIfAbsent(title.key, title)
                    }
                }
            }
        }

        // Pass 1: strict plan filter (include tags + exclude tags) for all terms.
        runTerms(filter, terms.size)
        // Pass 2: FTS query matches without requiring every include tag (ranking applies the tags).
        if (collected.size < 24) {
            runTerms(
                filter.copy(includeTags = emptyList(), tagMode = "all", sort = "relevance"),
                terms.size,
            )
        }
        // Pass 3: browse popular titles matching the top include tags if FTS recall is still tiny.
        if (collected.size < 12 && plan.includeTags.isNotEmpty() && isCurrent(id)) {
            val browseFilter = filter.copy(
                includeTags = plan.includeTags.take(3),
                tagMode = "any",
                sort = if (plan.sort == "relevance") "rating" else plan.sort,
            )
            val response = try {
                withContext(Dispatchers.IO) {
                    core.catalogSearch("", browseFilter, CATALOG_BROWSE_LIMIT, 0, includeAdult = adultAllowed)
                }
            } catch (c: CancellationException) {
                throw c
            } catch (_: Throwable) {
                null
            }
            response?.items?.forEach { title ->
                if (title.key.isNotBlank() && isTitleVisible(title, adultAllowed, adultSourceIds)) {
                    collected.putIfAbsent(title.key, title)
                }
            }
        }

        // Respect content-language separation, exactly like regular search.
        val srcState = sources.state.value
        val localeOf: (String) -> String? = { sourceId -> srcState.sources.firstOrNull { it.id == sourceId }?.locale }
        val strict = LanguagePreferences.searchSettings(prefs).strict
        return titlesMatchingLanguage(collected.values.toList(), localeOf, language, strict)
            .filter { isTitleVisible(it, adultAllowed, adultSourceIds) }
    }

    private suspend fun runLiveSearch(
        id: Long,
        plan: AiSearchPlan,
        rawQuery: String,
        adultAllowed: Boolean,
        language: String,
        adultSourceIds: Set<String>,
        liveTotal: AtomicInteger,
        liveFound: AtomicInteger,
        onSourceFound: suspend (List<TitleDto>) -> Unit,
    ): Int {
        withTimeoutOrNull(SOURCES_WAIT_MS) { sources.state.first { it.loaded || it.error != null } }
        if (!isCurrent(id)) return 0
        val srcState = sources.state.value
        if (!srcState.loaded || srcState.error != null) {
            liveTotal.set(0)
            return 0
        }
        val strict = LanguagePreferences.searchSettings(prefs).strict
        val languageSources = srcState.enabledVisible(adultAllowed)
            .filter { sourceMatchesLanguage(it.locale, language, strict) }
        val selection = selectSourcesForSearch(
            candidates = languageSources,
            pinnedIds = srcState.pinnedIds,
            scope = SearchScope.ALL,
            isSearchable = { healthStore.isSearchable(it) },
        )
        val attempted = selection.attempted.take(AI_LIVE_SOURCES)
        liveTotal.set(attempted.size)
        val query = (plan.queries.firstOrNull() ?: rawQuery).trim().take(80)
        if (attempted.isEmpty() || query.isBlank()) return 0
        val nativeFilter = NativeFilterRequest(query = query, sort = "relevance")
        val nextIndex = AtomicInteger(0)
        val workers = minOf(AI_LIVE_CONCURRENCY, attempted.size)
        withTimeoutOrNull(AI_LIVE_BUDGET_MS) {
            coroutineScope {
                repeat(workers) {
                    launch {
                        while (isCurrent(id)) {
                            val index = nextIndex.getAndIncrement()
                            if (index >= attempted.size) break
                            val src = attempted[index]
                            val startedAt = System.currentTimeMillis()
                            var hardError: String? = null
                            val page: SourcePageResult? = try {
                                withTimeoutOrNull(AI_LIVE_PER_SOURCE_TIMEOUT_MS) {
                                    withContext(Dispatchers.IO) {
                                        facade.search(src.id, query, nativeFilter, 0)
                                    }
                                }
                            } catch (c: CancellationException) {
                                throw c
                            } catch (t: Throwable) {
                                hardError = t.message?.takeIf { it.isNotBlank() } ?: "ошибка источника"
                                null
                            }
                            val elapsed = (System.currentTimeMillis() - startedAt).coerceAtLeast(0L)
                            if (page == null) {
                                if (hardError != null) healthStore.recordFailure(src.id, hardError, elapsed)
                                else healthStore.recordTimeout(src.id, elapsed)
                            } else if (page.titles.isEmpty() && page.errors.isNotEmpty()) {
                                val message = page.errors.joinToString("; ")
                                if (isTimeoutFailure(false, message)) healthStore.recordTimeout(src.id, elapsed, message)
                                else healthStore.recordFailure(src.id, message, elapsed)
                            } else {
                                healthStore.recordSuccess(src.id, elapsed)
                            }
                            if (!isCurrent(id)) break
                            val found = page?.titles.orEmpty()
                                .filter { it.key.isNotBlank() && isTitleVisible(it, adultAllowed, adultSourceIds) }
                            if (found.isNotEmpty()) {
                                liveFound.addAndGet(found.size)
                                onSourceFound(found)
                            }
                        }
                    }
                }
            }
        }
        return attempted.size
    }

    /**
     * Tries to resolve top unresolved structured web titles (AniList/Shikimori/Jikan) against the
     * enabled, healthy, language-matching sources via existing facade search (bounded concurrency/budget).
     */
    private suspend fun resolveWebMentions(
        id: Long,
        mentions: List<RankedWeb>,
        adultAllowed: Boolean,
        language: String,
        adultSourceIds: Set<String>,
    ): List<Pair<TitleDto, WebMention>> = coroutineScope {
        val targets = mentions.take(AI_RESOLVE_TITLES)
        if (targets.isEmpty()) return@coroutineScope emptyList()
        if (!sources.state.value.loaded) {
            withTimeoutOrNull(SOURCES_WAIT_MS) { sources.state.first { it.loaded || it.error != null } }
        }
        val srcState = sources.state.value
        if (!srcState.loaded || srcState.error != null) return@coroutineScope emptyList()
        val strict = LanguagePreferences.searchSettings(prefs).strict
        val selected = selectSourcesForSearch(
            candidates = srcState.enabledVisible(adultAllowed).filter { sourceMatchesLanguage(it.locale, language, strict) },
            pinnedIds = srcState.pinnedIds,
            scope = SearchScope.ALL,
            isSearchable = { healthStore.isSearchable(it) },
        ).attempted.take(AI_RESOLVE_SOURCES)
        if (selected.isEmpty()) return@coroutineScope emptyList()
        val found = ConcurrentHashMap<String, TitleDto>()
        val jobs = ArrayList<Job>()
        val resolvePermits = Semaphore(AI_RESOLVE_CONCURRENCY)
        for (ranked in targets) {
            val mention = ranked.mention
            val query = mention.title.trim().take(80)
            if (query.isBlank()) continue
            for (src in selected) {
                jobs.add(
                    launch {
                        if (!isCurrent(id)) return@launch
                        resolvePermits.withPermit {
                            val page = try {
                                withTimeoutOrNull(AI_RESOLVE_PER_CALL_MS) {
                                    withContext(Dispatchers.IO) {
                                        facade.search(src.id, query, NativeFilterRequest(query = query, sort = "relevance"), 0)
                                    }
                                }
                            } catch (c: CancellationException) {
                                throw c
                            } catch (_: Throwable) {
                                null
                            } ?: return@withPermit
                            val match = page.titles.firstOrNull { title ->
                                title.key.isNotBlank() && isTitleVisible(title, adultAllowed, adultSourceIds) &&
                                    AiRanking.titlesLikelySame(listOf(title.title) + title.altTitles, mention.allTitles)
                            }
                            if (match != null) found.putIfAbsent(mention.id, match)
                        }
                    }
                )
            }
        }
        withTimeoutOrNull(AI_RESOLVE_BUDGET_MS) { jobs.joinAll() }
        jobs.forEach { if (it.isActive) runCatching { it.cancel() } }
        targets.mapNotNull { ranked -> found[ranked.mention.id]?.let { it to ranked.mention } }
    }

    private suspend fun loadRatings(titles: List<TitleDto>): Map<String, RatingAggregateDto> {
        val unique = titles.filter { it.key.isNotBlank() }.distinctBy { it.key }
        if (unique.isEmpty()) return emptyMap()
        return try {
            val aggregates = ArrayList<RatingAggregateDto>(unique.size)
            withContext(Dispatchers.IO) {
                unique.chunked(RATINGS_AGGREGATE_MAX_BATCH).forEach { chunk ->
                    aggregates.addAll(core.ratingsAggregate(chunk.map { it.toRatingQuery() }))
                }
            }
            aggregates.filter { it.hasAverageAcrossSources() }.associateBy { it.key }
        } catch (c: CancellationException) {
            throw c
        } catch (_: Throwable) {
            emptyMap()
        }
    }

    // ------------------------------------------------------------------ cache / tags / small helpers

    private suspend fun resolveTags(provided: List<TagInfo>): List<TagInfo> {
        if (provided.isNotEmpty()) {
            cachedTags = provided
            return provided
        }
        cachedTags?.let { return it }
        return tagsMutex.withLock {
            cachedTags?.let { return@withLock it }
            val loaded = try {
                withContext(Dispatchers.IO) { core.tagsAliases() }
            } catch (c: CancellationException) {
                throw c
            } catch (_: Throwable) {
                emptyList()
            }
            val effective = loaded.ifEmpty { AiTagCatalog.tags }
            cachedTags = effective
            effective
        }
    }

    private fun getCachedPlan(key: String): AiSearchPlan? {
        val inMemory = synchronized(planMemoryLock) { planMemory[key] }
        if (inMemory != null && inMemory.queries.isNotEmpty()) return inMemory
        val stored = AiPlanCache.get(prefs, key) ?: return null
        synchronized(planMemoryLock) {
            planMemory.remove(key)
            planMemory[key] = stored
            while (planMemory.size > 50) {
                val first = planMemory.keys.firstOrNull() ?: break
                planMemory.remove(first)
            }
        }
        return stored
    }

    private fun putCachedPlan(key: String, plan: AiSearchPlan) {
        synchronized(planMemoryLock) {
            planMemory.remove(key)
            planMemory[key] = plan
            while (planMemory.size > 50) {
                val first = planMemory.keys.firstOrNull() ?: break
                planMemory.remove(first)
            }
        }
        AiPlanCache.put(prefs, key, plan)
    }

    private fun cancelActive() {
        requestCounter.incrementAndGet()
        val job = searchJob
        searchJob = null
        job?.cancel()
        _state.update { s ->
            if (!s.isBusy) s
            else s.copy(
                phase = if (s.items.isNotEmpty() || s.webOnly.isNotEmpty() || s.plan != null) AiPhase.DONE else AiPhase.IDLE,
                updatedAt = System.currentTimeMillis(),
            )
        }
    }

    private fun isCurrent(id: Long): Boolean = requestCounter.get() == id

    private fun loadAdultSourceIds(): Set<String> =
        sources.state.value.sources.filter { it.isAdult }.map { it.id }.toSet()

    private fun isTitleVisible(title: TitleDto, adultAllowed: Boolean, adultSourceIds: Set<String>): Boolean =
        adultAllowed || (!title.isAdultContent() && title.sourceId !in adultSourceIds && !sources.isAdultSource(title.sourceId))

    private fun originPriority(origin: AiOrigin): Int = when (origin) {
        AiOrigin.CATALOG -> 3
        AiOrigin.LIVE -> 2
        AiOrigin.WEB_RESOLVED -> 1
    }

    private fun rankToResultItems(ranked: List<RankedLocal>): List<AiResultItem> = ranked.map { r ->
        AiResultItem(
            title = r.title,
            reason = r.reason,
            matchedTags = r.matchedTags,
            origin = r.origin,
            score = r.score,
            webInformed = r.origin == AiOrigin.WEB_RESOLVED,
        )
    }

    private fun matchMentionToPool(mention: WebMention, local: List<LocalCandidate>): LocalCandidate? =
        local.firstOrNull { AiRanking.titlesLikelySame(listOf(it.title.title) + it.title.altTitles, mention.allTitles) }

    private fun matchMentionToRanked(mention: WebMention, rankedLocal: List<RankedLocal>): RankedLocal? =
        rankedLocal.firstOrNull { AiRanking.titlesLikelySame(listOf(it.title.title) + it.title.altTitles, mention.allTitles) }

    private fun looksAdultMention(webTitle: AiWebTitle): Boolean {
        val text = (listOf(webTitle.title, webTitle.altTitle.orEmpty(), webTitle.description.orEmpty(), webTitle.site).joinToString(" ")).lowercase()
        return listOf("hentai", "хентай", "18+", "nsfw", "porn", "эротика", "erotica").any { it in text }
    }

    companion object {
        const val PLAN_TIMEOUT_MS: Long = 25_000L
        const val RANKING_TIMEOUT_MS: Long = 20_000L
        const val PLAN_MAX_TOKENS: Int = 3000
        const val RANKING_MAX_TOKENS: Int = 3600

        const val CATALOG_PAGE_LIMIT: Int = 60
        const val CATALOG_BROWSE_LIMIT: Int = 60

        /** Live fan-out: one wave of 8 sources, 4.5 s per source, 7 s overall budget. */
        const val AI_LIVE_SOURCES: Int = 8
        const val AI_LIVE_CONCURRENCY: Int = 8
        const val AI_LIVE_PER_SOURCE_TIMEOUT_MS: Long = 4_500L
        const val AI_LIVE_BUDGET_MS: Long = 7_000L
        const val SOURCES_WAIT_MS: Long = 2_500L

        /** Resolving web-discovered titles against enabled sources: 4 titles x 4 sources, 4 s budget. */
        const val AI_RESOLVE_TITLES: Int = 4
        const val AI_RESOLVE_SOURCES: Int = 4
        const val AI_RESOLVE_CONCURRENCY: Int = 6
        const val AI_RESOLVE_PER_CALL_MS: Long = 3_000L
        const val AI_RESOLVE_BUDGET_MS: Long = 4_000L
    }
}
