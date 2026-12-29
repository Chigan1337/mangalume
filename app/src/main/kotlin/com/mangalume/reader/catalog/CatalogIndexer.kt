package com.mangalume.reader.catalog

import com.mangalume.reader.core.CoreRepository
import com.mangalume.reader.data.IndexSourceStateDto
import com.mangalume.reader.data.TagInfo
import com.mangalume.reader.sources.NativeFilterRequest
import com.mangalume.reader.sources.RawTagDto
import com.mangalume.reader.sources.SourceDto
import com.mangalume.reader.sources.SourcePageResult
import com.mangalume.reader.sources.SourcesFacade
import com.mangalume.reader.sources.TitleDto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.coroutineContext

/**
 * Progress of the deep catalog indexer. Public contract used by AppViewModel/SearchScreen/SourcesScreen.
 */
data class CatalogIndexProgress(
    val active: Boolean = false,
    val language: String? = "ru",
    val doneSources: Int = 0,
    val totalSources: Int = 0,
    val indexedTitles: Int = 0,
    val currentSource: String? = null,
    val phase: String = "",
    val lastIndexedAt: Long = 0L,
    val message: String? = null,
)

/**
 * How a manual "refresh catalog" run indexes its selected sources (see [planCatalogRefresh]): either the fast
 * incremental [refresh] pass (`deep = false`, newest pages only) or a full deep build ([full]).
 */
internal data class CatalogRefreshPlan(
    val full: List<SourceDto> = emptyList(),
    val refresh: List<SourceDto> = emptyList(),
) {
    val isEmpty: Boolean get() = full.isEmpty() && refresh.isEmpty()
    val isRefreshOnly: Boolean get() = full.isEmpty() && refresh.isNotEmpty()
}

/**
 * Pure mode decision for a manual catalog update ("Обновить каталог"):
 * - sources that already have their own full index (`lastFullAt > 0` in [status], matching
 *   `source.id.ifBlank { source.name }` — the same key passed to `core.indexMark`) get the fast incremental
 *   newest-only refresh (`deep = false`, 2 pages each, seconds);
 * - sources WITHOUT a full index (fresh install/empty catalog, or a newly added source such as MANGALIB in
 *   v0.4.0) get a full deep build of just those sources in the same run (refresh phase first, deep phase after);
 * - [forceFull] = true forces a full deep rebuild of every selected source (old behaviour).
 */
internal fun planCatalogRefresh(
    sources: List<SourceDto>,
    status: List<IndexSourceStateDto>,
    forceFull: Boolean = false,
): CatalogRefreshPlan {
    if (sources.isEmpty()) return CatalogRefreshPlan()
    if (forceFull) return CatalogRefreshPlan(full = sources.toList(), refresh = emptyList())
    val fullIndexedKeys = status.filter { it.lastFullAt > 0L }.mapTo(HashSet()) { it.sourceId }
    val (full, refresh) = sources.partition { it.id.ifBlank { it.name } !in fullIndexedKeys }
    return CatalogRefreshPlan(full = full, refresh = refresh)
}

/**
 * Deep local-catalog indexer for MangaLume v0.3.0.
 *
 * Two modes:
 * - `deep = true` (**full**): per source walks several pages of `sort = popularity`, then `sort = newest`, then
 *   native tag passes for [DEFAULT_TAG_IDS] + `tagIds` (single canonical tag per pass, mapped to the source's
 *   native tag). Everything is deduped by `TitleDto.key` and upserted into the Rust catalog via
 *   `core.catalogIndex` in batches of up to 100. On completion each source is recorded with
 *   `core.indexMark(sourceId, "full", ..., indexedCount = uniqueTitlesForThatSource)`.
 * - `deep = false` (**incremental refresh**): only `sort = newest` pages 0..1 for the given sources (intended for
 *   sources that contain a title the user has read/opened), no tag passes; recorded with
 *   `core.indexMark(sourceId, "refresh", ...)`.
 *
 * Catalog rows and per-source metadata live in SQLite, so subsequent launches only need refresh mode and never
 * have to re-index everything.
 *
 * Robustness:
 * - source errors never crash the run (the failing source is marked with a short error and skipped);
 * - pages stop on empty result, error, identical page keys or two pages in a row without new keys;
 * - a tag pass is skipped when the source has no matching native tag (`nativeFiltersApplied == false`) or when its
 *   first page is identical to the popular first page (source ignores the tag filter — e.g. MANGABUFF, see
 *   docs/CATALOG_DEEP_AUDIT.md); in that case remaining tag passes for the source are skipped too;
 * - tag-pass results get the matched native tag merged into `tags` so sparse list cards (Grouple: 2-3 genres on
 *   the card only) still satisfy strict canonical tag filters in `catalog.search` / `filter.evaluate`;
 * - cancellation is checked before every page and batch; a cancelled source is never marked as success.
 */
class CatalogIndexer(
    private val scope: CoroutineScope,
    private val facade: SourcesFacade,
    private val core: CoreRepository,
) {
    private val _state = MutableStateFlow(CatalogIndexProgress())
    val state: StateFlow<CatalogIndexProgress> = _state.asStateFlow()

    private val jobLock = Any()
    private var job: Job? = null

    /**
     * Monotonic run id guarded by [jobLock]. Each start/cancel bumps it, so a cancelled job that is still
     * unwinding can never overwrite the state of a newer run (cancel -> immediate restart race).
     */
    private var runToken: Long = 0L

    private fun updateIfCurrent(token: Long, transform: (CatalogIndexProgress) -> CatalogIndexProgress) {
        synchronized(jobLock) {
            if (token != runToken) return
            _state.update(transform)
        }
    }

    /**
     * Starts indexing in [scope] on [Dispatchers.IO]. Returns false (no-op) when a run is already active.
     * [deep] = true: full deep indexing; [deep] = false: incremental newest-only refresh.
     */
    fun start(sources: List<SourceDto>, deep: Boolean = true, tagIds: List<String> = emptyList()): Boolean {
        val snapshot = sources.toList()
        synchronized(jobLock) {
            if (job?.isActive == true || _state.value.active) return false
            _state.update {
                it.copy(
                    active = true,
                    language = "ru",
                    doneSources = 0,
                    totalSources = snapshot.size,
                    indexedTitles = 0,
                    currentSource = null,
                    phase = if (deep) PHASE_PREPARE else PHASE_REFRESH,
                    message = null,
                )
            }
            val token = ++runToken
            val launched = scope.launch(Dispatchers.IO) {
                val self = coroutineContext[Job]
                try {
                    val indexed = runIndexing(snapshot, deep, tagIds)
                    updateIfCurrent(token) {
                        it.copy(
                            active = false,
                            doneSources = it.totalSources,
                            indexedTitles = indexed,
                            currentSource = null,
                            phase = PHASE_DONE,
                            lastIndexedAt = System.currentTimeMillis(),
                        )
                    }
                } catch (c: CancellationException) {
                    updateIfCurrent(token) {
                        it.copy(
                            active = false,
                            currentSource = null,
                            phase = PHASE_CANCELLED,
                            message = MESSAGE_CANCELLED,
                        )
                    }
                    throw c
                } catch (t: Throwable) {
                    updateIfCurrent(token) {
                        it.copy(
                            active = false,
                            currentSource = null,
                            phase = PHASE_ERROR,
                            message = shortError(t),
                        )
                    }
                } finally {
                    synchronized(jobLock) {
                        if (job === self) job = null
                    }
                }
            }
            job = launched
            return true
        }
    }

    /**
     * Manual catalog update entry point ("Обновить каталог"): if at least one selected source already has a
     * full index (`lastFullAt > 0` in `core.indexStatus()`), every selected source gets the fast incremental
     * refresh (`deep = false`, newest pages only, seconds instead of several minutes). If none of the selected
     * sources has a full index yet (fresh install / empty catalog), or `core.indexStatus()` fails, every selected
     * source gets a full deep build. [forceFull] = true always rebuilds deeply (old behaviour).
     * Returns false (no-op) when a run is already active. [start] is unchanged.
     */
    fun startRefreshOrFull(
        sources: List<SourceDto>,
        tagIds: List<String> = emptyList(),
        forceFull: Boolean = false,
    ): Boolean {
        val snapshot = sources.toList()
        synchronized(jobLock) {
            if (job?.isActive == true || _state.value.active) return false
            _state.update {
                it.copy(
                    active = true,
                    language = "ru",
                    doneSources = 0,
                    totalSources = snapshot.size,
                    indexedTitles = 0,
                    currentSource = null,
                    phase = if (forceFull) PHASE_PREPARE else PHASE_REFRESH,
                    message = null,
                )
            }
            val token = ++runToken
            val launched = scope.launch(Dispatchers.IO) {
                val self = coroutineContext[Job]
                try {
                    val status = if (forceFull) {
                        emptyList()
                    } else {
                        try {
                            core.indexStatus()
                        } catch (c: CancellationException) {
                            throw c
                        } catch (_: Throwable) {
                            emptyList()
                        }
                    }
                    val plan = planCatalogRefresh(snapshot, status, forceFull)
                    val indexed = runIndexingPlan(plan, tagIds)
                    updateIfCurrent(token) {
                        it.copy(
                            active = false,
                            doneSources = it.totalSources,
                            indexedTitles = indexed,
                            currentSource = null,
                            phase = PHASE_DONE,
                            lastIndexedAt = System.currentTimeMillis(),
                        )
                    }
                } catch (c: CancellationException) {
                    updateIfCurrent(token) {
                        it.copy(
                            active = false,
                            currentSource = null,
                            phase = PHASE_CANCELLED,
                            message = MESSAGE_CANCELLED,
                        )
                    }
                    throw c
                } catch (t: Throwable) {
                    updateIfCurrent(token) {
                        it.copy(
                            active = false,
                            currentSource = null,
                            phase = PHASE_ERROR,
                            message = shortError(t),
                        )
                    }
                } finally {
                    synchronized(jobLock) {
                        if (job === self) job = null
                    }
                }
            }
            job = launched
            return true
        }
    }

    /** Cancels the running job (if any); keeps `lastIndexedAt`, sets active=false and message "Отменено". */
    fun cancel() {
        val current: Job?
        synchronized(jobLock) {
            // Invalidate the old run first: its unwinding coroutine must not touch the state of a newer run.
            runToken++
            current = job
            job = null
        }
        current?.cancel()
        _state.update { s ->
            if (s.active) {
                s.copy(active = false, currentSource = null, phase = PHASE_CANCELLED, message = MESSAGE_CANCELLED)
            } else {
                s
            }
        }
    }

    /**
     * Suspend implementation. Indexes [sources] and returns the number of unique titles sent to the core
     * (unique `TitleDto.key` values seen during this run). `deep = true` is the full index, `deep = false` the
     * incremental newest-only refresh. No-op returning 0 when [sources] is empty.
     */
    suspend fun indexNow(sources: List<SourceDto>, deep: Boolean = true, tagIds: List<String> = emptyList()): Int {
        if (sources.isEmpty()) return 0
        val snapshot = sources.toList()
        _state.update {
            it.copy(
                active = true,
                language = "ru",
                doneSources = 0,
                totalSources = snapshot.size,
                indexedTitles = 0,
                currentSource = null,
                phase = if (deep) PHASE_PREPARE else PHASE_REFRESH,
                message = null,
            )
        }
        return try {
            val indexed = runIndexing(snapshot, deep, tagIds)
            _state.update {
                it.copy(
                    active = false,
                    doneSources = it.totalSources,
                    indexedTitles = indexed,
                    currentSource = null,
                    phase = PHASE_DONE,
                    lastIndexedAt = System.currentTimeMillis(),
                )
            }
            indexed
        } catch (c: CancellationException) {
            _state.update {
                it.copy(
                    active = false,
                    currentSource = null,
                    phase = PHASE_CANCELLED,
                    message = MESSAGE_CANCELLED,
                )
            }
            throw c
        } catch (t: Throwable) {
            _state.update {
                it.copy(active = false, currentSource = null, phase = PHASE_ERROR, message = shortError(t))
            }
            throw t
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Implementation
    // ---------------------------------------------------------------------------------------------

    private suspend fun runIndexing(sources: List<SourceDto>, deep: Boolean, tagIds: List<String>): Int =
        if (deep) runMixedIndexing(emptyList(), sources, tagIds) else runMixedIndexing(sources, emptyList(), tagIds)

    private suspend fun runIndexingPlan(plan: CatalogRefreshPlan, tagIds: List<String>): Int =
        runMixedIndexing(plan.refresh, plan.full, tagIds)

    /**
     * Runs the fast incremental pass ([refreshSources], `deep = false`) first and the deep pass
     * ([fullSources], `deep = true`) afterwards, sharing one title counter and one progress state.
     */
    private suspend fun runMixedIndexing(
        refreshSources: List<SourceDto>,
        fullSources: List<SourceDto>,
        tagIds: List<String>,
    ): Int {
        val anyDeep = fullSources.isNotEmpty()
        val aliasesById: Map<String, TagInfo> = if (anyDeep) {
            try {
                core.tagsAliases().associateBy { it.id }
            } catch (c: CancellationException) {
                throw c
            } catch (_: Throwable) {
                emptyMap()
            }
        } else {
            emptyMap()
        }
        val run = RunContext(
            deep = anyDeep,
            tagIds = if (anyDeep) (tagIds + DEFAULT_TAG_IDS).map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct() else emptyList(),
            aliasesById = aliasesById,
        )
        val done = AtomicInteger(0)
        runPhase(refreshSources, deep = false, run = run, done = done)
        runPhase(fullSources, deep = true, run = run, done = done)
        return run.indexedKeys.size
    }

    private suspend fun runPhase(
        sources: List<SourceDto>,
        deep: Boolean,
        run: RunContext,
        done: AtomicInteger,
    ) {
        if (sources.isEmpty()) return
        coroutineScope {
            val semaphore = Semaphore(SOURCE_CONCURRENCY)
            for (source in sources) {
                launch(Dispatchers.IO) {
                    semaphore.withPermit {
                        coroutineContext.ensureActive()
                        val sourceId = source.id.ifBlank { source.name }
                        val display = source.title.ifBlank { sourceId }
                        publish { it.copy(currentSource = display, phase = if (deep) PHASE_PREPARE else PHASE_REFRESH) }
                        try {
                            if (deep) {
                                indexSourceDeep(run, sourceId, display)
                            } else {
                                indexSourceRefresh(run, sourceId, display)
                            }
                        } catch (c: CancellationException) {
                            throw c
                        } catch (t: Throwable) {
                            // Never crash the whole run because of one source.
                            runCatching {
                                core.indexMark(
                                    sourceId = sourceId,
                                    mode = if (deep) "full" else "refresh",
                                    success = false,
                                    error = shortError(t),
                                )
                            }
                            publish { it.copy(message = "Источник $display: ошибка") }
                        } finally {
                            val finished = done.incrementAndGet()
                            publish { it.copy(doneSources = finished, currentSource = null) }
                        }
                    }
                }
            }
        }
    }

    private suspend fun indexSourceDeep(run: RunContext, sourceId: String, display: String) {
        val profile = profileFor(sourceId)
        val sourceKeys = LinkedHashSet<String>()
        val sourceTitles = HashMap<String, TitleDto>()
        val batch = ArrayList<TitleDto>(BATCH_SIZE)
        var pagesOk = 0
        var firstError: String? = null

        suspend fun flushBatch() {
            if (batch.isEmpty()) return
            coroutineContext.ensureActive()
            val chunk = ArrayList(batch)
            batch.clear()
            try {
                core.catalogIndex(chunk)
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                if (firstError == null) firstError = shortError(t)
            }
        }

        suspend fun accept(title: TitleDto, enrichTag: RawTagDto?): Boolean {
            val key = title.key
            if (key.isBlank()) return false
            var merged = if (enrichTag == null) title else title.copy(tags = mergeTags(title.tags, listOf(enrichTag)))
            val existing = sourceTitles[key]
            if (existing != null) merged = merged.copy(tags = mergeTags(merged.tags, existing.tags))
            val isNew = sourceKeys.add(key)
            sourceTitles[key] = merged
            run.indexedKeys.add(key)
            batch.add(merged)
            if (batch.size >= BATCH_SIZE) flushBatch()
            return isNew
        }

        val options = try {
            facade.filterOptions(sourceId)
        } catch (c: CancellationException) {
            throw c
        } catch (_: Throwable) {
            null
        }

        // --- phase 1: popular ---
        publish { it.copy(currentSource = display, phase = PHASE_POPULAR) }
        val popularPass = paginate(sourceId, NativeFilterRequest(sort = "popularity"), profile.popularPages) { _, result, _ ->
            for (title in result.titles) accept(title, null)
            publish { it.copy(currentSource = display, phase = PHASE_POPULAR, indexedTitles = run.indexedKeys.size) }
            PageAction.CONTINUE
        }
        pagesOk += popularPass.pagesOk
        if (popularPass.error != null && firstError == null) firstError = popularPass.error
        val popularPage0Keys = popularPass.firstPageKeys

        // --- phase 2: newest (skipped when the source has no newest-like sort different from popularity) ---
        val newestIsDistinct = options == null || options.sortOrders.any {
            it.equals("NEWEST", true) || it.equals("ADDED", true) || it.equals("UPDATED", true)
        }
        if (newestIsDistinct) {
            publish { it.copy(currentSource = display, phase = PHASE_NEWEST, indexedTitles = run.indexedKeys.size) }
            val newestPass = paginate(sourceId, NativeFilterRequest(sort = "newest"), profile.newestPages) { _, result, _ ->
                for (title in result.titles) accept(title, null)
                publish { it.copy(currentSource = display, phase = PHASE_NEWEST, indexedTitles = run.indexedKeys.size) }
                PageAction.CONTINUE
            }
            pagesOk += newestPass.pagesOk
            if (newestPass.error != null && firstError == null) firstError = newestPass.error
        }

        // --- phase 3: native tag passes (requested tagIds + RU-relevant defaults) ---
        val nativeTags = options?.tags.orEmpty()
        var tagPagesFetched = 0
        if (nativeTags.isNotEmpty()) {
            var tagsIgnored = false
            for (tagId in run.tagIds) {
                if (tagsIgnored) break
                coroutineContext.ensureActive()
                if (tagPagesFetched >= profile.tagBudgetPages) break
                val aliases = aliasesForTag(tagId, run.aliasesById)
                val nativeTag = findNativeTag(aliases, nativeTags) ?: continue
                val requestedPages = profile.tagPagesById[tagId] ?: profile.tagPages
                val pagesForTag = minOf(requestedPages, profile.tagBudgetPages - tagPagesFetched)
                if (pagesForTag <= 0) break
                val filter = NativeFilterRequest(includeTagAliases = listOf(aliases), sort = "popularity")
                var rejectedOnFirst = false
                val tagPass = paginate(sourceId, filter, pagesForTag) { page, result, _ ->
                    if (!result.nativeFiltersApplied) {
                        // The native tag exists in filterOptions but the source/bridge could not apply it
                        // (e.g. MANGABUFF ignores genre filters) → remaining tag passes would be useless too.
                        rejectedOnFirst = true
                        tagsIgnored = true
                        return@paginate PageAction.REJECT_AND_STOP
                    }
                    if (page == 0 && popularPage0Keys != null && result.titles.isNotEmpty()) {
                        val keys = result.titles.map { it.key }.toSet()
                        if (keys == popularPage0Keys) {
                            // Source ignores this tag filter and just returned the popular page (e.g. MANGABUFF).
                            rejectedOnFirst = true
                            tagsIgnored = true
                            return@paginate PageAction.REJECT_AND_STOP
                        }
                    }
                    for (title in result.titles) accept(title, nativeTag)
                    publish { it.copy(currentSource = display, phase = PHASE_TAGS, indexedTitles = run.indexedKeys.size) }
                    PageAction.CONTINUE
                }
                if (!rejectedOnFirst) tagPagesFetched += tagPass.pagesOk
                if (tagPass.error != null && firstError == null) firstError = tagPass.error
            }
        }

        coroutineContext.ensureActive()
        flushBatch()

        val uniqueForSource = sourceKeys.size
        val failedFatally = pagesOk == 0 && firstError != null
        if (failedFatally) {
            runCatching {
                core.indexMark(
                    sourceId = sourceId,
                    mode = "full",
                    success = false,
                    error = firstError?.take(MAX_ERROR_LEN) ?: "error",
                )
            }
            publish { it.copy(message = "Источник $display: ошибка") }
        } else {
            try {
                core.indexMark(
                    sourceId = sourceId,
                    mode = "full",
                    success = true,
                    indexedCount = uniqueForSource,
                    at = System.currentTimeMillis(),
                    error = null,
                )
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                publish { it.copy(message = "Источник $display: ошибка") }
            }
        }
    }

    private suspend fun indexSourceRefresh(run: RunContext, sourceId: String, display: String) {
        val sourceKeys = LinkedHashSet<String>()
        val sourceTitles = HashMap<String, TitleDto>()
        val batch = ArrayList<TitleDto>(BATCH_SIZE)
        var pagesOk = 0
        var firstError: String? = null

        suspend fun flushBatch() {
            if (batch.isEmpty()) return
            coroutineContext.ensureActive()
            val chunk = ArrayList(batch)
            batch.clear()
            try {
                core.catalogIndex(chunk)
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                if (firstError == null) firstError = shortError(t)
            }
        }

        suspend fun accept(title: TitleDto) {
            val key = title.key
            if (key.isBlank()) return
            val existing = sourceTitles[key]
            val merged = if (existing == null) title else title.copy(tags = mergeTags(title.tags, existing.tags))
            sourceKeys.add(key)
            sourceTitles[key] = merged
            run.indexedKeys.add(key)
            batch.add(merged)
            if (batch.size >= BATCH_SIZE) flushBatch()
        }

        publish { it.copy(currentSource = display, phase = PHASE_REFRESH) }
        val pass = paginate(sourceId, NativeFilterRequest(sort = "newest"), REFRESH_MAX_PAGES) { page, result, newKeys ->
            if (page > 0 && newKeys.isEmpty()) return@paginate PageAction.REJECT_AND_STOP
            for (title in result.titles) accept(title)
            publish { it.copy(currentSource = display, phase = PHASE_REFRESH, indexedTitles = run.indexedKeys.size) }
            PageAction.CONTINUE
        }
        pagesOk += pass.pagesOk
        if (pass.error != null && firstError == null) firstError = pass.error

        coroutineContext.ensureActive()
        flushBatch()

        val failedFatally = pagesOk == 0 && firstError != null
        if (failedFatally) {
            runCatching {
                core.indexMark(
                    sourceId = sourceId,
                    mode = "refresh",
                    success = false,
                    error = firstError?.take(MAX_ERROR_LEN) ?: "error",
                )
            }
            publish { it.copy(message = "Источник $display: ошибка") }
        } else {
            try {
                // A refresh only scans the newest pages, so keep the full-index title count intact.
                core.indexMark(
                    sourceId = sourceId,
                    mode = "refresh",
                    success = true,
                    indexedCount = null,
                    at = System.currentTimeMillis(),
                    error = null,
                )
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                publish { it.copy(message = "Источник $display: ошибка") }
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Paging helper
    // ---------------------------------------------------------------------------------------------

    private enum class PageAction { CONTINUE, STOP_AFTER, REJECT_AND_STOP }

    private class PassResult(
        val pagesOk: Int = 0,
        val received: Int = 0,
        val stop: String = "cap",
        val error: String? = null,
        val firstPageKeys: Set<String>? = null,
    )

    /**
     * Sequential page loop for one request signature. [onPage] accepts/rejects the page and decides whether to
     * stop; [newKeys] are keys of this page not seen earlier in the same pass.
     */
    private suspend fun paginate(
        sourceId: String,
        filter: NativeFilterRequest?,
        maxPages: Int,
        onPage: suspend (page: Int, result: SourcePageResult, newKeys: Set<String>) -> PageAction,
    ): PassResult {
        if (maxPages <= 0) return PassResult(stop = "cap")
        var pagesOk = 0
        var received = 0
        var stop = "cap"
        var error: String? = null
        var firstPageKeys: Set<String>? = null
        var prevKeys: List<String>? = null
        var zeroNewStreak = 0
        val seenInPass = HashSet<String>()
        for (page in 0 until maxPages) {
            coroutineContext.ensureActive()
            val result = try {
                facade.search(sourceId, "", filter, page)
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                stop = "error"
                error = shortError(t)
                break
            }
            if (result.errors.isNotEmpty()) {
                stop = "error"
                error = result.errors.first().take(MAX_ERROR_LEN)
                break
            }
            val titles = result.titles
            if (titles.isEmpty()) {
                stop = "empty"
                break
            }
            val keys = titles.map { it.key }
            if (prevKeys != null && keys == prevKeys) {
                stop = "repeated-page"
                break
            }
            val distinct = keys.toCollection(LinkedHashSet<String>())
            val newKeys = distinct.filterTo(LinkedHashSet<String>()) { it !in seenInPass }
            val action = onPage(page, result, newKeys)
            if (action == PageAction.REJECT_AND_STOP) {
                stop = "rejected"
                break
            }
            pagesOk++
            received += titles.size
            if (page == 0) firstPageKeys = distinct
            seenInPass.addAll(distinct)
            prevKeys = keys
            if (action == PageAction.STOP_AFTER) {
                stop = "stopped"
                break
            }
            if (newKeys.isEmpty()) {
                zeroNewStreak++
                if (zeroNewStreak >= 2) {
                    stop = "no-new-items"
                    break
                }
            } else {
                zeroNewStreak = 0
            }
        }
        return PassResult(pagesOk, received, stop, error, firstPageKeys)
    }

    private class RunContext(
        val deep: Boolean,
        val tagIds: List<String>,
        val aliasesById: Map<String, TagInfo>,
        val indexedKeys: MutableSet<String> = ConcurrentHashMap.newKeySet(),
    )

    private fun publish(transform: (CatalogIndexProgress) -> CatalogIndexProgress) {
        _state.update { current ->
            val next = transform(current)
            // totalSources is fixed for the run; keep it stable even if two sources update concurrently.
            next.copy(totalSources = current.totalSources)
        }
    }

    private fun profileFor(sourceId: String): SourceIndexProfile = SOURCE_PROFILES[sourceId.uppercase()] ?: DEFAULT_PROFILE

    private fun aliasesForTag(tagId: String, byId: Map<String, TagInfo>): List<String> {
        val info = byId[tagId]
        return if (info == null) {
            listOf(tagId)
        } else {
            (listOf(info.id, info.label) + info.aliases).map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        }
    }

    private fun mergeTags(tags: List<RawTagDto>, extra: List<RawTagDto>): List<RawTagDto> {
        if (extra.isEmpty()) return tags
        val out = ArrayList<RawTagDto>(tags.size + extra.size)
        out.addAll(tags)
        for (tag in extra) {
            val normKey = normalizeTagText(tag.key)
            val normTitle = normalizeTagText(tag.title)
            val present = out.any { existing ->
                (normKey.isNotEmpty() && normalizeTagText(existing.key) == normKey) ||
                    (normTitle.isNotEmpty() && normalizeTagText(existing.title) == normTitle)
            }
            if (!present) out.add(tag)
        }
        return out
    }

    private fun normalizeTagText(text: String): String = buildString(text.length) {
        for (ch in text.lowercase().replace('ё', 'е')) {
            if (ch.isLetterOrDigit()) append(ch)
        }
    }

    /** Same exact-normalized matching as the bridge's `findTagForAliases` (earlier aliases win). */
    private fun findNativeTag(aliases: List<String>, available: List<RawTagDto>): RawTagDto? {
        if (aliases.isEmpty() || available.isEmpty()) return null
        val index = HashMap<String, RawTagDto>(available.size * 2)
        for (tag in available) {
            val normTitle = normalizeTagText(tag.title)
            if (normTitle.isNotEmpty()) index.putIfAbsent(normTitle, tag)
            val normKey = normalizeTagText(tag.key)
            if (normKey.isNotEmpty()) index.putIfAbsent(normKey, tag)
        }
        for (alias in aliases) {
            val needle = normalizeTagText(alias)
            if (needle.isEmpty()) continue
            index[needle]?.let { return it }
        }
        return null
    }

    private fun shortError(t: Throwable): String {
        val raw = t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName
        return raw.replace(WHITESPACE, " ").trim().take(MAX_ERROR_LEN).ifEmpty { t.javaClass.simpleName }
    }

    /**
     * Per-source page caps tuned from the live depth audit (docs/CATALOG_DEEP_AUDIT.md): real page sizes and
     * practical catalog sizes differ a lot between sources. [tagPagesById] overrides [tagPages] for the key
     * concepts; [tagBudgetPages] bounds the total tag requests per source.
     */
    private data class SourceIndexProfile(
        val popularPages: Int,
        val newestPages: Int,
        val tagPages: Int,
        val tagBudgetPages: Int = 180,
        val tagPagesById: Map<String, Int> = emptyMap(),
    )

    internal companion object {
        const val PHASE_PREPARE = "Подготовка"
        const val PHASE_POPULAR = "Популярное"
        const val PHASE_NEWEST = "Новинки"
        const val PHASE_TAGS = "Теги"
        const val PHASE_REFRESH = "Обновление"
        const val PHASE_DONE = "Готово"
        const val PHASE_CANCELLED = "Отменено"
        const val PHASE_ERROR = "Ошибка"
        const val MESSAGE_CANCELLED = "Отменено"

        const val BATCH_SIZE = 100
        const val SOURCE_CONCURRENCY = 2
        const val REFRESH_MAX_PAGES = 2
        const val MAX_ERROR_LEN = 140
        val WHITESPACE = Regex("\\s+")

        /**
         * Extra RU-relevant canonical tag ids indexed in deep mode (skipped when a source has no native tag).
         * `erotica` («Эротика») sits next to `ecchi` so its tag pass runs early on every source that exposes
         * the genre natively (SEIMANGA, MANGACHAN, READMANGA_RU, SELFMANGA, ZENMANGA, XCOMIC_RU, MANGABALL_RU);
         * `AppViewModel.DEFAULT_INDEX_TAGS` reuses this exact list.
         */
        internal val DEFAULT_TAG_IDS = listOf(
            "isekai", "fantasy", "romance", "ecchi", "erotica", "harem", "adventure", "action", "comedy", "drama",
            "reincarnation", "system", "magic", "school", "supernatural", "martial-arts", "slice-of-life",
            "shoujo", "shounen", "seinen", "yuri", "yaoi",
        )

        private val DEFAULT_PROFILE = SourceIndexProfile(popularPages = 12, newestPages = 8, tagPages = 8)

        /** Filled after the live depth audit; see docs/CATALOG_DEEP_AUDIT.md for the measured catalog sizes. */
        private val SOURCE_PROFILES: Map<String, SourceIndexProfile> = mapOf(
            // 50/page, >4000 pop and >4000 newest in the probe, union 5327.
            // Budget 200 covers erotica + the previously cut tail tags (shoujo..yaoi) on this sparse-card source.
            "SEIMANGA" to SourceIndexProfile(
                popularPages = 40, newestPages = 24, tagPages = 12, tagBudgetPages = 200,
                tagPagesById = mapOf("isekai" to 12, "ecchi" to 12, "erotica" to 12, "fantasy" to 12, "romance" to 12),
            ),
            // 50/page, >4000 pop and >4000 newest, union 6628.
            "READMANGA_RU" to SourceIndexProfile(
                popularPages = 40, newestPages = 24, tagPages = 12, tagBudgetPages = 200,
                tagPagesById = mapOf("isekai" to 30, "ecchi" to 20, "erotica" to 12, "fantasy" to 12, "romance" to 12),
            ),
            // 50/page, full catalog ends at 3295; newest ordering duplicates popular.
            "SELFMANGA" to SourceIndexProfile(
                popularPages = 30, newestPages = 6, tagPages = 10, tagBudgetPages = 152,
                tagPagesById = mapOf("ecchi" to 4, "erotica" to 8, "fantasy" to 20, "romance" to 20),
            ),
            // sort=popular page 2+ repeats page 1 and tag filters are ignored (upstream parser/site bug).
            "MANGABUFF" to SourceIndexProfile(popularPages = 2, newestPages = 2, tagPages = 2, tagBudgetPages = 4),
            // 20/page, pop 1600+ (cap), newest error after ~24 pages; no native isekai/erotica tag.
            "REMANGA" to SourceIndexProfile(popularPages = 30, newestPages = 12, tagPages = 12, tagBudgetPages = 148),
            // 20/page, pop/newest disjoint (1600+1600), ecchi tag has 414 titles / 22 pages; no native isekai tag.
            "MANGACHAN" to SourceIndexProfile(
                popularPages = 30, newestPages = 20, tagPages = 12, tagBudgetPages = 192,
                tagPagesById = mapOf("ecchi" to 24, "erotica" to 16),
            ),
            // 30/page, union 4703; single-tag API filters (ecchi label is empty), no card tags.
            "ZENMANGA" to SourceIndexProfile(
                popularPages = 30, newestPages = 12, tagPages = 10, tagBudgetPages = 148,
                tagPagesById = mapOf("isekai" to 24, "fantasy" to 16, "romance" to 16),
            ),
            // 36/page, union 4801; multi-tag filter supported; sparse card tags (enriched by tag passes).
            "XCOMIC_RU" to SourceIndexProfile(
                popularPages = 24, newestPages = 12, tagPages = 10, tagBudgetPages = 152,
                tagPagesById = mapOf("ecchi" to 24, "erotica" to 12, "isekai" to 20, "fantasy" to 12, "romance" to 12),
            ),
            // 24/page, full catalog ends at 958; no native tags.
            "TOMILOLIB" to SourceIndexProfile(popularPages = 41, newestPages = 4, tagPages = 8, tagBudgetPages = 40),
            // 20/page, only ALPHABETICAL sort, 1600+ in the probe; no native tags.
            "WAMANGA" to SourceIndexProfile(popularPages = 40, newestPages = 4, tagPages = 8, tagBudgetPages = 40),
            // 24/page, union 3365; full tags on cards (no native erotica tag: skipped for free).
            "DESUME" to SourceIndexProfile(
                popularPages = 24, newestPages = 12, tagPages = 12, tagBudgetPages = 160,
                tagPagesById = mapOf("ecchi" to 24, "isekai" to 30, "fantasy" to 12, "romance" to 12),
            ),
            // 24/page, full catalog ends at 745.
            "MANGABALL_RU" to SourceIndexProfile(popularPages = 32, newestPages = 4, tagPages = 12, tagBudgetPages = 132),
            // 10/page, pop and newest disjoint (800+800 in the probe), filterOptions 404.
            "COMX" to SourceIndexProfile(popularPages = 20, newestPages = 20, tagPages = 4, tagBudgetPages = 8),
            // 10/page, rate-limits with 429; keep the crawl small.
            "SENKURO" to SourceIndexProfile(popularPages = 10, newestPages = 6, tagPages = 6, tagBudgetPages = 42),
            "MANGAPLUSPARSER_RU" to SourceIndexProfile(popularPages = 3, newestPages = 3, tagPages = 4, tagBudgetPages = 16),
            "TWOKINDS_RU" to SourceIndexProfile(popularPages = 2, newestPages = 1, tagPages = 2, tagBudgetPages = 4),
            "TWOKINDS" to SourceIndexProfile(popularPages = 2, newestPages = 1, tagPages = 2, tagBudgetPages = 4),
            // Lists work (63 titles) although filterOptions fails.
            "YAKSHACOMICS" to SourceIndexProfile(popularPages = 5, newestPages = 4, tagPages = 4, tagBudgetPages = 16),
            // v0.4.0: 60/page, fast API lists; filterOptions 403 -> no native tag passes, cards carry no genres.
            "MANGALIB" to SourceIndexProfile(popularPages = 30, newestPages = 12, tagPages = 4, tagBudgetPages = 8),
            // v0.4.0: SlashLib (BL), 60/page but a niche catalogue; filterOptions 403.
            "YAOILIB" to SourceIndexProfile(popularPages = 12, newestPages = 4, tagPages = 4, tagBudgetPages = 8),
            // Popular/newest fail on host; text search only.
            "HENCHAN" to SourceIndexProfile(popularPages = 1, newestPages = 1, tagPages = 2, tagBudgetPages = 4),
            // v0.7.0: Яой-тян (BL, ru) — 20/page, popular/latest/search/pages OK, filterOptions 28 tags.
            "YAOICHAN" to SourceIndexProfile(popularPages = 12, newestPages = 4, tagPages = 8, tagBudgetPages = 32),
        )
    }
}
