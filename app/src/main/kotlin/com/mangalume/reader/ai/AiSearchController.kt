package com.mangalume.reader.ai

import android.content.SharedPreferences
import com.mangalume.reader.SearchScope
import com.mangalume.reader.SourceRepository
import com.mangalume.reader.core.CoreRepository
import com.mangalume.reader.data.FilterDto
import com.mangalume.reader.data.RatingAggregateDto
import com.mangalume.reader.data.TagInfo
import com.mangalume.reader.data.isAdultContent
import com.mangalume.reader.data.sanitized
import com.mangalume.reader.enabledVisible
import com.mangalume.reader.isTimeoutFailure
import com.mangalume.reader.lang.LanguagePreferences
import com.mangalume.reader.lang.LanguageVerdict
import com.mangalume.reader.lang.effectiveSearchLanguageForSources
import com.mangalume.reader.lang.languageVerdict
import com.mangalume.reader.lang.selectLanguageSources
import com.mangalume.reader.lang.titlesMatchingLanguage
import com.mangalume.reader.ratings.RATINGS_AGGREGATE_MAX_BATCH
import com.mangalume.reader.ratings.hasAverageAcrossSources
import com.mangalume.reader.ratings.toRatingQuery
import com.mangalume.reader.selectSourcesForSearch
import com.mangalume.reader.sources.NativeFilterRequest
import com.mangalume.reader.sources.SourcePageResult
import com.mangalume.reader.sources.SourcesFacade
import com.mangalume.reader.sources.TitleDto
import java.util.Locale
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
import kotlinx.coroutines.isActive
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

    private val _history = MutableStateFlow(initialVisibleHistory())
    val history: StateFlow<List<String>> = _history.asStateFlow()

    private val _state = MutableStateFlow(AiSearchState(web = AiWebStatus(enabled = _config.value.webSearchEnabled)))
    val state: StateFlow<AiSearchState> = _state.asStateFlow()

    private val requestCounter = AtomicLong(0L)

    @Volatile
    private var searchJob: Job? = null

    /**
     * Incognito gate (set by AppViewModel): while true, searches never write history, adult history marks,
     * plan memory or the persisted plan cache. Reading existing cached plans is still allowed.
     */
    @Volatile
    private var privateMode: Boolean = false

    /** Enables/disables the incognito no-persistence gate for AI search. */
    fun setPrivateMode(enabled: Boolean) {
        privateMode = enabled
    }

    /** True while the incognito no-persistence gate is active. */
    val isPrivateMode: Boolean
        get() = privateMode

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
        AiAdultHistory.clear(prefs)
        _history.value = AiConfigStore.clearHistory(prefs)
    }

    fun removeHistory(query: String) {
        AiAdultHistory.remove(prefs, query)
        val updated = _history.value.filterNot { it.equals(query, ignoreCase = true) }
        AiConfigStore.saveHistory(prefs, updated)
        _history.value = AiConfigStore.loadHistory(prefs)
    }

    /** History as shown to the user: adult-marked entries stay hidden while 18+ mode is off. */
    private fun initialVisibleHistory(): List<String> {
        val stored = AiConfigStore.loadHistory(prefs)
        if (sources.adultEnabled.value) return stored
        return AiAdultHistory.visibleHistory(stored, AiAdultHistory.load(prefs), adultAllowed = false)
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
        // Snapshot the incognito gate for the whole job: a search started in incognito must not write
        // history, plan cache or catalog entries even if the user exits incognito before it finishes.
        val privateSearch = privateMode
        if (!privateSearch) {
            _history.value = AiConfigStore.recordHistory(prefs, clean)
            if (adultAllowed) AiAdultHistory.markAdult(prefs, clean)
        }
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
                privateSearch = privateSearch,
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

    /** Called when 18+ mode is switched off: cancel work and scrub the AI screen and caches of adult data. */
    fun onAdultDisabled() {
        cancel()
        val adultSources = sources.state.value.sources.filter { it.isAdult }.map { it.id }.toSet()
        // Cached plans created with 18+ allowed (keys contain |a=1|) must not survive in memory or prefs.
        synchronized(planMemoryLock) {
            val iterator = planMemory.keys.iterator()
            while (iterator.hasNext()) {
                if (AiPlanCache.isAdultKey(iterator.next())) iterator.remove()
            }
        }
        AiPlanCache.removeAdult(prefs)
        // History entries recorded while 18+ was allowed are hidden/removed.
        val adultKeys = AiAdultHistory.load(prefs)
        val historyBefore = _history.value
        val visibleHistory = AiAdultHistory.visibleHistory(historyBefore, adultKeys, adultAllowed = false)
        if (visibleHistory.size != historyBefore.size || adultKeys.isNotEmpty()) {
            AiConfigStore.saveHistory(prefs, visibleHistory)
            _history.value = AiConfigStore.loadHistory(prefs)
        }
        AiAdultHistory.clear(prefs)
        _state.update { s ->
            val safeItems = s.items.filter { isTitleVisible(it.title, adultAllowed = false, adultSourceIds = adultSources) }
            val safeWebOnly = s.webOnly.filter { !looksAdultMention(it) }
            val safeKeys = safeItems.map { it.title.key }.toSet()
            s.copy(
                // Reset every plan-derived / query-derived field: plan (titleCandidates, plotKeywords, queries,
                // explanation, titleHints), extraQueries, webSummary, the query text itself.
                query = "",
                // cancel() above already stopped any busy phase (DONE when results/plan existed); keep it.
                phase = s.phase,
                plan = null,
                items = safeItems,
                webOnly = safeWebOnly,
                web = AiWebStatus(enabled = _config.value.webSearchEnabled),
                webSummary = null,
                extraQueries = emptyList(),
                cacheHit = false,
                startedAt = 0L,
                liveDone = false,
                liveFound = 0,
                liveTotal = 0,
                candidatesCount = 0,
                ratings = s.ratings.filterKeys { it in safeKeys },
                error = null,
                errorKind = null,
                updatedAt = System.currentTimeMillis(),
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
        privateSearch: Boolean,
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
                putCachedPlan(cacheKey, plan, privateSearch)
            }
            if (!isCurrent(id)) return

            val adultSourceIds = if (adultAllowed) emptySet() else loadAdultSourceIds()
            // Concrete works recalled by the LLM: up to 20 search names for the top 10 candidates, plus all
            // known names (up to 40) of the same candidates used to fuzzy-match resolved catalog/source/web titles.
            val titleQueries = candidateSearchNames(plan.titleCandidates, AI_TITLE_MAX_CANDIDATES, AI_TITLE_MAX_NAMES)
            val titleMatchNames = candidateMatchNames(plan.titleCandidates, AI_TITLE_MAX_CANDIDATES, AI_TITLE_MAX_MATCH_NAMES)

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
            fun originFor(title: TitleDto, fallback: AiOrigin): AiOrigin =
                if (titleMatchNames.isNotEmpty() && titleMatchesAnyName(title, titleMatchNames)) AiOrigin.AI_TITLE else fallback

            val publishLock = Mutex()
            val liveTotal = AtomicInteger(0)
            val liveFound = AtomicInteger(0)
            val liveDone = AtomicBoolean(false)
            var lastProvisionalPublishAt = 0L

            // Re-ranks the pool and publishes provisional items. High-frequency callbacks (live per-source
            // hits, enrichment) are coalesced to at most one publish per PROVISIONAL_THROTTLE_MS; stage
            // transitions and final publishes pass force = true so no state is left unpublished.
            suspend fun publishProvisional(force: Boolean = false) {
                publishLock.withLock {
                    if (!isCurrent(id)) return@withLock
                    val now = System.currentTimeMillis()
                    if (!shouldPublishProvisional(force, now, lastProvisionalPublishAt, PROVISIONAL_THROTTLE_MS)) {
                        return@withLock
                    }
                    lastProvisionalPublishAt = now
                    val ranked = AiRanking.rankLocalTitles(poolSnapshot(), plan, rawQuery, tags)
                    // Final visibility guard: adult content must never be published while 18+ is off.
                    val visibleRanked = ranked.filter { isTitleVisible(it.title, adultAllowed, adultSourceIds) }
                    val items = rankToResultItems(visibleRanked.take(AiRanking.MAX_LOCAL_RESULTS))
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

            // Lazy description enrichment: ranks the current pool, fetches full details for up to 40 pooled
            // titles (AI_TITLE matches first, then top-ranked titles with missing/short description), merges
            // them into the pool under the same keys and persists the enriched titles to the local catalog
            // (preserveEnriched = true) so future searches reuse the descriptions. Never throws for details
            // errors and never penalises source health.
            suspend fun enrichPoolDescriptions() {
                if (!isCurrent(id)) return
                val ranked = AiRanking.rankLocalTitles(poolSnapshot(), plan, rawQuery, tags)
                if (ranked.isEmpty()) return
                val knownSources = sources.state.value.sources.map { it.id }.toSet()
                val visible = ranked.filter { item ->
                    val t = item.title
                    t.sourceId.isNotBlank() && (knownSources.isEmpty() || t.sourceId in knownSources) &&
                        isTitleVisible(t, adultAllowed, adultSourceIds)
                }
                val targets = AiRanking.selectDescriptionEnrichmentTargets(
                    ranked = visible,
                    maxAiTitles = AI_ENRICH_MAX_AI_TITLES,
                    maxTotal = AI_ENRICH_MAX_TARGETS,
                )
                if (targets.isEmpty() || !isCurrent(id)) return
                val fetched = fetchTitleDetails(id, targets)
                if (fetched.isEmpty() || !isCurrent(id)) return
                val updated = ArrayList<TitleDto>(fetched.size)
                synchronized(poolLock) {
                    for ((key, details) in fetched) {
                        val current = pool[key] ?: continue
                        val merged = mergeEnrichedTitle(current.title, details)
                        if (merged == current.title) continue
                        // Re-check adult visibility after merging: source details may reveal an adult
                        // contentRating while 18+ is off, so never publish or persist such a title.
                        if (!isTitleVisible(merged, adultAllowed, adultSourceIds)) continue
                        pool[key] = current.copy(title = merged)
                        updated.add(merged)
                    }
                }
                if (updated.isEmpty()) return
                val toIndex = updated.filter { isTitleVisible(it, adultAllowed, adultSourceIds) }
                // Incognito: enriched titles are never persisted into the local catalog (neither when the
                // search started in incognito nor when incognito was entered while it was running).
                if (!privateSearch && !privateMode && toIndex.isNotEmpty() && isCurrent(id)) {
                    try {
                        withContext(Dispatchers.IO) { core.catalogIndex(toIndex, preserveEnriched = true) }
                    } catch (c: CancellationException) {
                        throw c
                    } catch (_: Throwable) {
                        // Catalog persistence is best-effort; the in-memory pool is already enriched.
                    }
                }
                publishProvisional()
            }

            publishProvisional(force = true)

            val webEnabled = config.webSearchEnabled
            coroutineScope {
                // PRIMARY stage: resolve the concrete works recalled by the LLM (titleCandidates).
                // Live resolution starts first so its searches get the parser pool ahead of the broad fan-out.
                val titleLiveDeferred = async {
                    if (titleQueries.isEmpty()) return@async emptyList()
                    try {
                        resolveTitleCandidatesLive(
                            id = id,
                            names = liveResolutionNames(plan.titleCandidates, language, AI_TITLE_LIVE_NAMES),
                            matchNames = titleMatchNames,
                            adultAllowed = adultAllowed,
                            language = language,
                            adultSourceIds = adultSourceIds,
                        )
                    } catch (c: CancellationException) {
                        throw c
                    } catch (_: Throwable) {
                        emptyList()
                    }
                }
                val titleCatalogDeferred = async {
                    if (titleQueries.isEmpty()) return@async emptyList()
                    try {
                        resolveTitleCandidatesCatalog(
                            id = id,
                            plan = plan,
                            names = titleQueries,
                            matchNames = titleMatchNames,
                            adultAllowed = adultAllowed,
                            language = language,
                            adultSourceIds = adultSourceIds,
                        )
                    } catch (c: CancellationException) {
                        throw c
                    } catch (_: Throwable) {
                        emptyList()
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
                            if (isCurrent(id)) {
                                addToPool(found.map { it to originFor(it, AiOrigin.LIVE) })
                                publishProvisional()
                            }
                        },
                    )
                }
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

                // Local catalog is instant: run it on this coroutine, then publish immediately.
                val catalog = runCatalogStage(id, rawQuery, plan, adultAllowed, language, adultSourceIds)
                addToPool(catalog.map { it to originFor(it, AiOrigin.CATALOG) })
                publishProvisional(force = true)

                // Publish exact-work resolutions as soon as they arrive (catalog: ~ms, live: <= 5 s budget).
                val resolvedCatalog = titleCatalogDeferred.await()
                if (resolvedCatalog.isNotEmpty() && isCurrent(id)) {
                    addToPool(resolvedCatalog)
                    publishProvisional(force = true)
                }
                val resolvedLive = titleLiveDeferred.await()
                if (resolvedLive.isNotEmpty() && isCurrent(id)) {
                    addToPool(resolvedLive)
                    publishProvisional(force = true)
                }

                // LAZY DESCRIPTION ENRICHMENT: the local catalog stores almost no plot descriptions, so the
                // ranking/synthesis LLM cannot judge plot from them. Fetch full details for the pooled titles
                // (AI_TITLE matches first, then top-ranked candidates) in the background while the live fan-out
                // and web research finish; bounded to <= 5 s worst case and fully failure-tolerant.
                val enrichmentDeferred = async {
                    try {
                        enrichPoolDescriptions()
                    } catch (c: CancellationException) {
                        throw c
                    } catch (_: Throwable) {
                        // Best-effort: the unenriched pool stays valid and the search continues.
                    }
                }

                // The live fan-out is bounded (one wave, 12 sources, 4.5 s per source, 8.5 s budget).
                liveDeferred.await()
                liveDone.set(true)
                publishProvisional(force = true)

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
                    }.sortedByDescending { ranked ->
                        // Exact works recalled by the LLM are resolved against sources first (stable sort).
                        titleMatchNames.isNotEmpty() && mentionMatchesAnyName(ranked.mention, titleMatchNames)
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
                            addToPool(
                                resolved.map { (title, mention) ->
                                    val origin = if (titleMatchNames.isNotEmpty() && mentionMatchesAnyName(mention, titleMatchNames)) {
                                        AiOrigin.AI_TITLE
                                    } else {
                                        originFor(title, AiOrigin.WEB_RESOLVED)
                                    }
                                    title to origin
                                }
                            )
                            publishProvisional(force = true)
                        }
                    }
                }

                // Wait for lazy description enrichment (already running in parallel with live/web waits),
                // then run the final local ranking over enriched catalog + live + web-resolved titles.
                enrichmentDeferred.await()
                if (!isCurrent(id)) return@coroutineScope
                val rankedLocal = AiRanking.rankLocalTitles(poolSnapshot(), plan, rawQuery, tags)
                // Guarantee that every AI_TITLE match (up to 20) reaches synthesis and the fallback list,
                // then fill the rest with top-ranked local candidates.
                val rankedForSynthesis = prioritizeAiTitleMatches(rankedLocal, AI_TITLE_LLM_ENSURE)
                val matchedWebByLocalKey = HashMap<String, MutableList<WebMention>>()
                val matchedLocalByMentionId = HashMap<String, String>()
                for (mention in mentions) {
                    val local = matchMentionToRanked(mention, rankedLocal)
                    if (local != null) {
                        matchedLocalByMentionId[mention.id] = local.title.key
                        matchedWebByLocalKey.getOrPut(local.title.key) { ArrayList() }.add(mention)
                    }
                }
                val unmatchedStructuredRaw = rankedWebAll.filter { ranked ->
                    ranked.mention.kind == WebMentionKind.TITLE && ranked.mention.id !in matchedLocalByMentionId
                }
                // Web mentions that are exact recalled works come first (stable), so they always reach the
                // synthesis candidate list and the «Из сети» fallback.
                val unmatchedStructured = if (titleMatchNames.isEmpty()) unmatchedStructuredRaw
                else unmatchedStructuredRaw.sortedByDescending { mentionMatchesAnyName(it.mention, titleMatchNames) }
                val llmCandidates = AiRanking.buildLlmCandidates(
                    local = rankedForSynthesis,
                    webStructured = unmatchedStructured,
                    matchedWebByLocalKey = matchedWebByLocalKey,
                    tags = tags,
                )
                val webContext = if (webUsed) AiRanking.buildWebContext(mentions) else ""
                val validIds = llmCandidates.map { it.id }.toSet()

                // Publish refined provisional list (includes web-resolved titles) and switch to "Подбираю лучшее…".
                val provisional = rankToResultItems(rankedForSynthesis.take(AiRanking.MAX_LOCAL_RESULTS))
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
                        loadRatings(rankedForSynthesis.take(AI_RATINGS_LIMIT).map { it.title })
                    }
                    ranking = rankDeferred.await()
                    ratings = ratingsDeferred.await()
                }
                if (!isCurrent(id)) return@coroutineScope

                val selection = AiRanking.assembleFinalResults(
                    rankedLocal = rankedForSynthesis,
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

    /**
     * Resolves the LLM's recalled concrete works against the local catalog: one include-tag-free FTS query
     * per candidate name (up to 20, NO includeTags). Hits fuzzy-matching a candidate become [AiOrigin.AI_TITLE];
     * other hits are kept as ordinary [AiOrigin.CATALOG] candidates. Never throws for core errors.
     */
    private suspend fun resolveTitleCandidatesCatalog(
        id: Long,
        plan: AiSearchPlan,
        names: List<String>,
        matchNames: List<String>,
        adultAllowed: Boolean,
        language: String,
        adultSourceIds: Set<String>,
    ): List<Pair<TitleDto, AiOrigin>> {
        if (names.isEmpty() || !isCurrent(id)) return emptyList()
        val filter = FilterDto(excludeTags = plan.excludeTags.distinct(), sort = "relevance")
        val collected = LinkedHashMap<String, Pair<TitleDto, AiOrigin>>()
        for (name in names) {
            if (!isCurrent(id)) break
            val response = try {
                withContext(Dispatchers.IO) {
                    core.catalogSearch(
                        query = name,
                        filter = filter,
                        limit = CATALOG_TITLE_LIMIT,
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
                if (title.key.isBlank() || !isTitleVisible(title, adultAllowed, adultSourceIds)) return@forEach
                val origin = if (matchNames.isNotEmpty() && titleMatchesAnyName(title, matchNames)) {
                    AiOrigin.AI_TITLE
                } else {
                    AiOrigin.CATALOG
                }
                val prev = collected[title.key]
                if (prev == null || originPriority(origin) > originPriority(prev.second)) {
                    collected[title.key] = title to origin
                }
            }
        }
        if (collected.isEmpty() || !isCurrent(id)) return emptyList()
        // Respect content-language separation, exactly like regular catalog search. Wait (bounded) for
        // source locales; if the source catalog still has not loaded, do NOT bypass filtering: fall back
        // to script-based language detection with unknown source locales (keeps ambiguous Latin titles).
        if (!sources.state.value.loaded) {
            withTimeoutOrNull(SOURCES_WAIT_MS) { sources.state.first { it.loaded || it.error != null } }
        }
        if (!isCurrent(id)) return emptyList()
        val srcState = sources.state.value
        val titles = collected.values.map { it.first }
        val languageKeys = if (srcState.loaded) {
            val localeOf: (String) -> String? = { sourceId -> srcState.sources.firstOrNull { it.id == sourceId }?.locale }
            val strict = LanguagePreferences.searchSettings(prefs).strict
            // Graceful fallback shared with regular search: when no visible enabled source matches the wanted
            // language (e.g. only 18+ English/other sources while search language is strict Russian), keep the
            // catalog matches instead of dropping every Latin/foreign title.
            val effective = effectiveSearchLanguageForSources(srcState.enabledVisible(adultAllowed), language, strict)
            titlesMatchingLanguage(titles, localeOf, effective, strict).map { it.key }.toSet()
        } else {
            titlesMatchingLanguageWhenLocalesUnknown(titles, language).map { it.key }.toSet()
        }
        return collected.values.filter { it.first.key in languageKeys }
    }

    /**
     * Resolves the top 4 candidate names against up to 8 enabled visible healthy sources (pinned first),
     * using plain text search without tag filters. Only titles fuzzy-matching a candidate work are returned,
     * always marked [AiOrigin.AI_TITLE]. Failures/timeouts are skipped silently (no health penalties).
     */
    private suspend fun resolveTitleCandidatesLive(
        id: Long,
        names: List<String>,
        matchNames: List<String>,
        adultAllowed: Boolean,
        language: String,
        adultSourceIds: Set<String>,
    ): List<Pair<TitleDto, AiOrigin>> {
        val queries = names.take(AI_TITLE_LIVE_NAMES).map { it.trim().take(80) }.filter { it.isNotBlank() }
        if (queries.isEmpty() || !isCurrent(id)) return emptyList()
        if (!sources.state.value.loaded) {
            withTimeoutOrNull(SOURCES_WAIT_MS) { sources.state.first { it.loaded || it.error != null } }
        }
        if (!isCurrent(id)) return emptyList()
        val srcState = sources.state.value
        if (!srcState.loaded || srcState.error != null) return emptyList()
        val strict = LanguagePreferences.searchSettings(prefs).strict
        val languageSources = selectLanguageSources(srcState.enabledVisible(adultAllowed), language, strict).selected
        val selected = selectSourcesForSearch(
            candidates = languageSources,
            pinnedIds = srcState.pinnedIds,
            scope = SearchScope.ALL,
            isSearchable = { healthStore.isSearchable(it) },
        ).attempted
            .filter { it.id in srcState.enabledIds && !it.isBroken && healthStore.isSearchable(it.id) }
            .sortedBy { if (it.id in srcState.pinnedIds) 0 else 1 }
            .take(AI_TITLE_LIVE_SOURCES)
        if (selected.isEmpty()) return emptyList()
        val found = ConcurrentHashMap<String, TitleDto>()
        val permits = Semaphore(AI_TITLE_LIVE_CONCURRENCY)
        val jobs = ArrayList<Job>()
        // Blocking facade.search calls are launched in the controller scope (NOT as children of the
        // awaiting coroutine), following fetchTitleDetails: after the hard budget we stop waiting and
        // cancel the jobs in finally; a blocking IO call still in flight cannot extend the budget and
        // its late result is discarded/ignored.
        // Name-major order: the primary candidate name hits every selected source in the first wave.
        for (name in queries) {
            for (src in selected) {
                jobs.add(
                    scope.launch {
                        try {
                            if (!isCurrent(id)) return@launch
                            permits.withPermit {
                                if (!isCurrent(id)) return@withPermit
                                val page = try {
                                    withTimeoutOrNull(AI_TITLE_LIVE_PER_CALL_MS) {
                                        withContext(Dispatchers.IO) {
                                            facade.search(src.id, name, null, 0)
                                        }
                                    }
                                } catch (c: CancellationException) {
                                    throw c
                                } catch (_: Throwable) {
                                    null
                                } ?: return@withPermit
                                if (!isCurrent(id)) return@withPermit
                                page.titles.forEach { title ->
                                    if (title.key.isNotBlank() &&
                                        isTitleVisible(title, adultAllowed, adultSourceIds) &&
                                        titleMatchesAnyName(title, matchNames) &&
                                        isCurrent(id)
                                    ) {
                                        found.putIfAbsent(title.key, title)
                                    }
                                }
                            }
                        } catch (c: CancellationException) {
                            throw c
                        } catch (_: Throwable) {
                            // Live title resolution is best-effort; failures/timeouts are ignored silently.
                        }
                    }
                )
            }
        }
        try {
            withTimeoutOrNull(AI_TITLE_LIVE_BUDGET_MS) { jobs.joinAll() }
        } finally {
            cancelJobs(jobs)
        }
        if (!isCurrent(id)) return emptyList()
        return found.values.map { it to AiOrigin.AI_TITLE }
    }

    /** Deduped, sanitized search terms (normalized key ignores case/punctuation/ё), capped at [max] terms. */
    private fun dedupeSearchTerms(raw: List<String>, max: Int, maxLen: Int = 120): List<String> {
        val out = ArrayList<String>()
        val seen = HashSet<String>()
        for (item in raw) {
            val clean = AiIntentParser.sanitizeSearchQuery(item, maxLen)
            if (clean.isEmpty()) continue
            val key = normalizeWebTitle(clean)
            if (key.isNotEmpty() && seen.add(key)) out.add(clean)
            if (out.size >= max) break
        }
        return out
    }

    /**
     * Semantic live queries, most specific first: primary title of the top recalled work, then plot
     * keywords, then plan queries (raw query only as a last resort). Capped at 2.
     */
    private fun semanticLiveQueries(plan: AiSearchPlan, rawQuery: String): List<String> {
        val raw = ArrayList<String>()
        plan.titleCandidates.firstOrNull { it.title.isNotBlank() }?.title?.let { raw.add(it) }
        raw.addAll(plan.plotKeywords)
        raw.addAll(plan.queries)
        val out = dedupeSearchTerms(raw, max = 2, maxLen = 80).toMutableList()
        if (out.isEmpty()) {
            val fallback = AiIntentParser.sanitizeSearchQuery(rawQuery, 80)
            if (fallback.isNotBlank()) out.add(fallback)
        }
        return out
    }

    /**
     * Reorders ranked local candidates so up to [maxAiTitles] [AiOrigin.AI_TITLE] matches come first,
     * followed by the remaining candidates in their ranked order (stable, no duplicates).
     */
    private fun prioritizeAiTitleMatches(ranked: List<RankedLocal>, maxAiTitles: Int): List<RankedLocal> {
        if (ranked.size <= 1 || maxAiTitles <= 0) return ranked
        val aiTitles = ranked.asSequence()
            .filter { it.origin == AiOrigin.AI_TITLE }
            .take(maxAiTitles)
            .toList()
        if (aiTitles.isEmpty() || aiTitles.size == ranked.size) return ranked
        val aiKeys = aiTitles.map { it.title.key }.toHashSet()
        return aiTitles + ranked.filter { it.title.key !in aiKeys }
    }

    /** Appends the explicit FTS5 prefix marker `*` to every token of a stemmed term («огнестрельн оруж» -> «огнестрельн* оруж*»). */
    private fun starredStems(term: String): String =
        term.split(' ').filter { it.isNotBlank() }.joinToString(" ") { "$it*" }

    /**
     * Local catalog retrieval with fallbacks for maximum recall:
     *  Pass 1 (unconditional): FTS over title-candidate names (so recalled works are never crowded out);
     *  Pass 2: FTS over plot keywords + plan queries/title hints/keywords, excludeTags only;
     *  Pass 2b: EXPLICIT FTS5 prefix queries built from stemmed terms («огнестрельн* оруж*» matches
     *           «огнестрельное оружие» / «огнестрельным оружием») plus individual starred plot-keyword
     *           stems (bounded), so inflected Russian forms match without relaxing ordinary search;
     *  Pass 3: tag browse (always when the plan has include tags): combined top include tags + one pass
     *           per top include tag, excludeTags only, CATALOG origin (ranking scores tags separately).
     * Include tags are never applied as hard filters on FTS passes.
     */
    private suspend fun runCatalogStage(
        id: Long,
        rawQuery: String,
        plan: AiSearchPlan,
        adultAllowed: Boolean,
        language: String,
        adultSourceIds: Set<String>,
    ): List<TitleDto> {
        val collected = LinkedHashMap<String, TitleDto>()
        // FTS passes apply only excludeTags + relevance; includeTags are applied by ranking, not by filtering.
        val ftsFilter = FilterDto(excludeTags = plan.excludeTags.distinct(), sort = "relevance")
        val queried = HashSet<String>()

        fun addTitles(items: List<TitleDto>?) {
            items?.forEach { title ->
                if (title.key.isNotBlank() && isTitleVisible(title, adultAllowed, adultSourceIds)) {
                    collected.putIfAbsent(title.key, title)
                }
            }
        }

        suspend fun runFts(terms: List<String>, limit: Int) {
            for (term in terms) {
                if (!isCurrent(id)) return
                val norm = normalizeWebTitle(term)
                val key = if ('*' in term) "$norm*" else norm
                if (key.isNotEmpty() && !queried.add(key)) continue
                val response = try {
                    withContext(Dispatchers.IO) {
                        core.catalogSearch(
                            query = term,
                            filter = ftsFilter,
                            limit = limit,
                            offset = 0,
                            includeAdult = adultAllowed,
                        )
                    }
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Throwable) {
                    null
                }
                addTitles(response?.items)
            }
        }

        // Pass 1: title candidates recalled by the LLM — always runs first, regardless of pool size.
        val titleTerms = candidateSearchNames(plan.titleCandidates, AI_TITLE_MAX_CANDIDATES, AI_TITLE_MAX_NAMES)
        runFts(titleTerms, CATALOG_TITLE_LIMIT)

        // Pass 2: plot keywords + plan queries / title hints / extracted keywords (plain semantic FTS).
        val semanticTerms = dedupeSearchTerms(
            plan.plotKeywords + AiIntentParser.catalogSearchTerms(plan, rawQuery),
            max = AI_SEMANTIC_TERMS_MAX,
        )
        runFts(semanticTerms, CATALOG_PAGE_LIMIT)

        // Pass 2b: stemmed terms with explicit FTS5 prefix syntax (opt-in `stem*`), plus individual
        // significant plot-keyword stems (bounded) for extra recall on inflected forms.
        val stemmedTerms = AiIntentParser.stemmedSearchTerms(plan, rawQuery)
            .map { starredStems(it) }
            .filter { it.isNotBlank() }
            .distinct()
            .take(AI_STEMMED_TERMS_MAX)
        runFts(stemmedTerms, CATALOG_PAGE_LIMIT)
        val plotStemTokens = AiIntentParser.extractKeywords(plan.plotKeywords.joinToString(" "))
            .map { AiIntentParser.russianStemToken(it) }
            .filter { it.length >= 3 }
            .distinct()
            .take(AI_PLOT_STEM_TOKENS_MAX)
            .map(::starredStems)
        runFts(plotStemTokens, CATALOG_PAGE_LIMIT)

        // Pass 3: tag browse, always when the plan has include tags. Local SQLite is fast, so besides the
        // combined top-3-tags browse we also browse each of the top include tags separately.
        if (plan.includeTags.isNotEmpty() && isCurrent(id)) {
            val browseSort = if (plan.sort == "relevance") "rating" else AiIntentParser.normalizeSort(plan.sort)
            val topTags = plan.includeTags.distinct().take(3)
            val browseTagSets = listOf(topTags) + topTags.map { listOf(it) }
            val seenTagSets = HashSet<List<String>>()
            for (tagSet in browseTagSets) {
                if (!isCurrent(id)) break
                if (tagSet.isEmpty() || !seenTagSets.add(tagSet)) continue
                val browseFilter = FilterDto(
                    includeTags = tagSet,
                    excludeTags = plan.excludeTags.distinct(),
                    tagMode = "any",
                    sort = browseSort,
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
                addTitles(response?.items)
            }
        }

        if (!isCurrent(id)) return emptyList()
        // Respect content-language separation, exactly like regular search. Wait (bounded) for source
        // locales; if the source catalog still has not loaded, unknown locales must not throw away
        // titles whose language cannot be determined (e.g. Latin-titled titles from Russian sources):
        // fall back to script detection that keeps UNKNOWN, while still dropping clear MISMATCH.
        if (!sources.state.value.loaded) {
            withTimeoutOrNull(SOURCES_WAIT_MS) { sources.state.first { it.loaded || it.error != null } }
        }
        if (!isCurrent(id)) return emptyList()
        val srcState = sources.state.value
        val titles = collected.values.toList()
        val filtered = if (srcState.loaded) {
            val localeOf: (String) -> String? = { sourceId -> srcState.sources.firstOrNull { it.id == sourceId }?.locale }
            val strict = LanguagePreferences.searchSettings(prefs).strict
            // Same graceful fallback as regular search: relax the title-language filter only when no visible
            // enabled source matches the wanted language; normal users keep strict separation unchanged.
            val effective = effectiveSearchLanguageForSources(srcState.enabledVisible(adultAllowed), language, strict)
            titlesMatchingLanguage(titles, localeOf, effective, strict)
        } else {
            titlesMatchingLanguageWhenLocalesUnknown(titles, language)
        }
        return filtered.filter { isTitleVisible(it, adultAllowed, adultSourceIds) }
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
        val languageSources = selectLanguageSources(srcState.enabledVisible(adultAllowed), language, strict).selected
        val selection = selectSourcesForSearch(
            candidates = languageSources,
            pinnedIds = srcState.pinnedIds,
            scope = SearchScope.ALL,
            isSearchable = { healthStore.isSearchable(it) },
        )
        val attempted = selection.attempted.take(AI_LIVE_SOURCES)
        liveTotal.set(attempted.size)
        // One semantic query per source: top recalled work's title, else plot keywords, else plan queries.
        val query = semanticLiveQueries(plan, rawQuery).firstOrNull().orEmpty().trim().take(80)
        if (attempted.isEmpty() || query.isBlank()) return 0
        val nativeFilter = NativeFilterRequest(query = query, sort = "relevance")
        val nextIndex = AtomicInteger(0)
        val workers = minOf(AI_LIVE_CONCURRENCY, attempted.size)
        val jobs = ArrayList<Job>(workers)
        // Workers are launched in the controller scope (NOT as children of the awaiting coroutine), so the
        // hard AI_LIVE_BUDGET_MS below is respected even when facade.search blocks longer than the budget.
        repeat(workers) {
            jobs.add(
                scope.launch {
                    try {
                        while (isCurrent(id) && isActive) {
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
                            // Leave promptly if the search was cancelled/superseded or this job was cancelled
                            // at budget expiry: no health record and no result publish for late responses.
                            if (!isCurrent(id) || !isActive) break
                            val elapsed = (System.currentTimeMillis() - startedAt).coerceAtLeast(0L)
                            val decision = decideLiveHealth(page, hardError)
                            when (decision.action) {
                                LiveHealthAction.SUCCESS -> healthStore.recordSuccess(src.id, elapsed)
                                LiveHealthAction.TIMEOUT ->
                                    if (decision.message != null) {
                                        healthStore.recordTimeout(src.id, elapsed, decision.message)
                                    } else {
                                        healthStore.recordTimeout(src.id, elapsed)
                                    }
                                LiveHealthAction.FAILURE -> healthStore.recordFailure(src.id, decision.message, elapsed)
                                // Unsupported text search (no search endpoint) is not a source failure:
                                // mirrors SearchCoordinator's UNSUPPORTED status and never penalises health.
                                LiveHealthAction.IGNORE -> Unit
                            }
                            if (!isCurrent(id) || !isActive) break
                            val found = page?.titles.orEmpty()
                                .filter { it.key.isNotBlank() && isTitleVisible(it, adultAllowed, adultSourceIds) }
                            if (found.isNotEmpty()) {
                                if (!isCurrent(id)) break
                                liveFound.addAndGet(found.size)
                                onSourceFound(found)
                            }
                        }
                    } catch (c: CancellationException) {
                        throw c
                    } catch (_: Throwable) {
                        // A live worker failure must never crash the search; health was recorded above.
                    }
                }
            )
        }
        try {
            withTimeoutOrNull(AI_LIVE_BUDGET_MS) { jobs.joinAll() }
        } finally {
            cancelJobs(jobs)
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
    ): List<Pair<TitleDto, WebMention>> {
        val targets = mentions.take(AI_RESOLVE_TITLES)
        if (targets.isEmpty() || !isCurrent(id)) return emptyList()
        if (!sources.state.value.loaded) {
            withTimeoutOrNull(SOURCES_WAIT_MS) { sources.state.first { it.loaded || it.error != null } }
        }
        if (!isCurrent(id)) return emptyList()
        val srcState = sources.state.value
        if (!srcState.loaded || srcState.error != null) return emptyList()
        val strict = LanguagePreferences.searchSettings(prefs).strict
        val languageSources = selectLanguageSources(srcState.enabledVisible(adultAllowed), language, strict).selected
        val selected = selectSourcesForSearch(
            candidates = languageSources,
            pinnedIds = srcState.pinnedIds,
            scope = SearchScope.ALL,
            isSearchable = { healthStore.isSearchable(it) },
        ).attempted.take(AI_RESOLVE_SOURCES)
        if (selected.isEmpty()) return emptyList()
        val found = ConcurrentHashMap<String, TitleDto>()
        val jobs = ArrayList<Job>()
        val resolvePermits = Semaphore(AI_RESOLVE_CONCURRENCY)
        // Same controller-scope job pattern as resolveTitleCandidatesLive/fetchTitleDetails: the awaiting
        // coroutine never waits for a blocking facade.search call past AI_RESOLVE_BUDGET_MS.
        for (ranked in targets) {
            val mention = ranked.mention
            val query = mention.title.trim().take(80)
            if (query.isBlank()) continue
            for (src in selected) {
                jobs.add(
                    scope.launch {
                        try {
                            if (!isCurrent(id)) return@launch
                            resolvePermits.withPermit {
                                if (!isCurrent(id)) return@withPermit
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
                                if (!isCurrent(id)) return@withPermit
                                val match = page.titles.firstOrNull { title ->
                                    title.key.isNotBlank() && isTitleVisible(title, adultAllowed, adultSourceIds) &&
                                        (AiRanking.titlesLikelySame(listOf(title.title) + title.altTitles, mention.allTitles) ||
                                            titleMatchesAnyName(title, mention.allTitles))
                                }
                                if (match != null && isCurrent(id)) found.putIfAbsent(mention.id, match)
                            }
                        } catch (c: CancellationException) {
                            throw c
                        } catch (_: Throwable) {
                            // Web-title resolution is best-effort; failures/timeouts are ignored silently.
                        }
                    }
                )
            }
        }
        try {
            withTimeoutOrNull(AI_RESOLVE_BUDGET_MS) { jobs.joinAll() }
        } finally {
            cancelJobs(jobs)
        }
        if (!isCurrent(id)) return emptyList()
        return targets.mapNotNull { ranked -> found[ranked.mention.id]?.let { it to ranked.mention } }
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

    /**
     * Fetches full details for [targets] concurrently (6 at a time, 2.8 s per call, 5 s overall budget).
     * Returns key -> details for calls that completed in time; errors/timeouts are swallowed silently and
     * never recorded in the health store. Cancellation is rethrown.
     *
     * The per-title calls are launched in the controller [scope] (not as children of the caller) so a
     * slow source that ignores cancellation cannot hold the search past the 5 s budget: after the budget
     * the caller stops waiting and the remaining jobs are cancelled (in-flight blocking IO finishes on its
     * own and its result is discarded because [isCurrent] is checked before publishing).
     */
    private suspend fun fetchTitleDetails(
        id: Long,
        targets: List<TitleDto>,
    ): Map<String, TitleDto> {
        if (targets.isEmpty() || !isCurrent(id)) return emptyMap()
        val found = ConcurrentHashMap<String, TitleDto>()
        val permits = Semaphore(AI_ENRICH_CONCURRENCY)
        val jobs = ArrayList<Job>(targets.size)
        for (base in targets) {
            jobs.add(
                scope.launch {
                    try {
                        if (!isCurrent(id)) return@launch
                        permits.withPermit {
                            if (!isCurrent(id)) return@withPermit
                            val details = withTimeoutOrNull(AI_ENRICH_PER_CALL_MS) {
                                withContext(Dispatchers.IO) { facade.details(base.sourceId, base) }
                            } ?: return@withPermit
                            if (isCurrent(id)) found.putIfAbsent(base.key, details)
                        }
                    } catch (c: CancellationException) {
                        throw c
                    } catch (_: Throwable) {
                        // Details fetch is best-effort; source failures/timeouts are ignored silently.
                    }
                }
            )
        }
        try {
            withTimeoutOrNull(AI_ENRICH_BUDGET_MS) { jobs.joinAll() }
        } finally {
            cancelJobs(jobs)
        }
        return found.toMap()
    }

    /** Cancels still-active controller-scope jobs without joining (a blocking IO call must not extend a budget). */
    private fun cancelJobs(jobs: List<Job>) {
        for (job in jobs) if (job.isActive) runCatching { job.cancel() }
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

    private fun putCachedPlan(key: String, plan: AiSearchPlan, privateSearch: Boolean) {
        // Incognito: never remember the generated plan (neither in memory nor in SharedPreferences).
        // privateSearch covers a search started in incognito that finishes after the user exits it.
        if (privateSearch || privateMode) return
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
        AiOrigin.AI_TITLE -> 4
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
        // The gateway counts reasoning tokens inside max_tokens: live probes of the 8-12 title-candidate plan
        // prompt took 18-23 s and up to ~7k completion tokens (reasoning + JSON), so 10000 tokens / 40 s
        // avoid finish_reason="length" with empty content while keeping headroom.
        const val PLAN_TIMEOUT_MS: Long = 40_000L
        const val RANKING_TIMEOUT_MS: Long = 30_000L
        const val PLAN_MAX_TOKENS: Int = 10000
        const val RANKING_MAX_TOKENS: Int = 9000

        /** Coalesces provisional re-ranking/publishing from high-frequency callbacks (live hits, enrichment). */
        const val PROVISIONAL_THROTTLE_MS: Long = 350L

        const val CATALOG_PAGE_LIMIT: Int = 80
        const val CATALOG_BROWSE_LIMIT: Int = 80

        /** LLM title-candidate resolution: up to 10 candidates, 20 search names, 40 catalog hits per name. */
        const val CATALOG_TITLE_LIMIT: Int = 40
        const val AI_TITLE_MAX_CANDIDATES: Int = 10
        const val AI_TITLE_MAX_NAMES: Int = 20
        const val AI_TITLE_MAX_MATCH_NAMES: Int = 40
        const val AI_SEMANTIC_TERMS_MAX: Int = 14
        const val AI_STEMMED_TERMS_MAX: Int = 6
        const val AI_PLOT_STEM_TOKENS_MAX: Int = 6
        const val AI_TITLE_LLM_ENSURE: Int = 20
        const val AI_RATINGS_LIMIT: Int = 48

        /** Live resolution of LLM title candidates: 4 names x up to 8 sources, 6 concurrent, 3.5 s/call, 6 s budget. */
        const val AI_TITLE_LIVE_SOURCES: Int = 8
        const val AI_TITLE_LIVE_NAMES: Int = 4
        const val AI_TITLE_LIVE_CONCURRENCY: Int = 6
        const val AI_TITLE_LIVE_PER_CALL_MS: Long = 3_500L
        const val AI_TITLE_LIVE_BUDGET_MS: Long = 6_000L

        /** Lazy details fetch before final ranking: <= 40 titles, 6 concurrent, 2.8 s/call, 5 s overall budget. */
        const val AI_ENRICH_MAX_AI_TITLES: Int = 20
        const val AI_ENRICH_MAX_TARGETS: Int = 40
        const val AI_ENRICH_CONCURRENCY: Int = 6
        const val AI_ENRICH_PER_CALL_MS: Long = 2_800L
        const val AI_ENRICH_BUDGET_MS: Long = 5_000L

        /** Live fan-out: one wave of 12 sources, 4.5 s per source, 8.5 s overall budget. */
        const val AI_LIVE_SOURCES: Int = 12
        const val AI_LIVE_CONCURRENCY: Int = 8
        const val AI_LIVE_PER_SOURCE_TIMEOUT_MS: Long = 4_500L
        const val AI_LIVE_BUDGET_MS: Long = 8_500L
        const val SOURCES_WAIT_MS: Long = 2_500L

        /** Resolving web-discovered titles against enabled sources: 4 titles x 4 sources, 4 s budget. */
        const val AI_RESOLVE_TITLES: Int = 4
        const val AI_RESOLVE_SOURCES: Int = 4
        const val AI_RESOLVE_CONCURRENCY: Int = 6
        const val AI_RESOLVE_PER_CALL_MS: Long = 3_000L
        const val AI_RESOLVE_BUDGET_MS: Long = 4_000L
    }
}

// ------------------------------------------------------------------ pure safety helpers (unit-tested)

/** What to record in the source health store after one live search attempt. */
internal enum class LiveHealthAction { SUCCESS, TIMEOUT, FAILURE, IGNORE }

internal data class LiveHealthDecision(val action: LiveHealthAction, val message: String? = null)

/**
 * Mirrors SearchCoordinator's UNSUPPORTED detection: sources whose parser has no text-search endpoint
 * answer with a localised "does not support search" error; that is not a source failure.
 */
internal fun isUnsupportedSearchMessage(message: String): Boolean {
    val m = message.lowercase(Locale.ROOT)
    return m.contains("не поддерж") || m.contains("not support") || m.contains("unsupported") ||
        m.contains("не умеет") || m.contains("поиск недоступен") || m.contains("no search")
}

/**
 * Decides the health-store bookkeeping for one live `facade.search` outcome:
 *  - `page == null`: exception ([hardError] non-null) -> FAILURE, otherwise per-call timeout -> TIMEOUT;
 *  - empty titles with errors: unsupported search -> IGNORE (no penalty), timeout -> TIMEOUT, else FAILURE;
 *  - otherwise (titles returned, or empty without errors) -> SUCCESS.
 */
internal fun decideLiveHealth(page: SourcePageResult?, hardError: String?): LiveHealthDecision = when {
    page == null && hardError != null ->
        if (isUnsupportedSearchMessage(hardError)) LiveHealthDecision(LiveHealthAction.IGNORE, hardError)
        else LiveHealthDecision(LiveHealthAction.FAILURE, hardError)
    page == null -> LiveHealthDecision(LiveHealthAction.TIMEOUT, null)
    page.titles.isEmpty() && page.errors.isNotEmpty() -> {
        val message = page.errors.joinToString("; ")
        when {
            isUnsupportedSearchMessage(message) -> LiveHealthDecision(LiveHealthAction.IGNORE, message)
            isTimeoutFailure(false, message) -> LiveHealthDecision(LiveHealthAction.TIMEOUT, message)
            else -> LiveHealthDecision(LiveHealthAction.FAILURE, message)
        }
    }
    else -> LiveHealthDecision(LiveHealthAction.SUCCESS, null)
}

/**
 * Language filter for catalog stages when source locales are unavailable (source catalog not loaded):
 * script-based verdict with a null source locale, keeping MATCH and UNKNOWN (e.g. Latin-titled titles
 * that may belong to Russian sources) while dropping clear MISMATCH.
 */
internal fun titlesMatchingLanguageWhenLocalesUnknown(titles: List<TitleDto>, wanted: String): List<TitleDto> =
    titles.filter { languageVerdict(it, null, wanted) != LanguageVerdict.MISMATCH }
