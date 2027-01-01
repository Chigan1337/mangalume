package com.mangalume.reader.update

import android.content.SharedPreferences
import com.mangalume.reader.SourceHealthStore
import com.mangalume.reader.SourceRepository
import com.mangalume.reader.SourcesUiState
import com.mangalume.reader.core.CoreRepository
import com.mangalume.reader.data.UpdatesInboxItem
import com.mangalume.reader.data.chapterDisplayTitle
import com.mangalume.reader.data.isAdultContent
import com.mangalume.reader.data.readingOrderChapters
import com.mangalume.reader.sources.SourcesFacade
import com.mangalume.reader.sources.TitleDto
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/*
 * Worker-safe library inbox checker (v0.9.0).
 *
 * Mirrors AppViewModel.syncLibraryInbox(): same visibility rules (18+ mode + adult sources), same snapshot pipeline
 * (facade.chapters -> readingOrderChapters -> core.updatesSync), silent per-title failures and no health penalties.
 * It only differs where a background job must be bounded: up to 40 library titles instead of 12, a per-call timeout
 * (so one hung parser cannot hold a concurrency slot for the whole run) and an overall 8-minute budget.
 *
 * Pure helpers (selection, inbox visibility, diff) are top-level and covered by ChapterInboxCheckerTest.
 */

/** Maximum number of library titles snapshotted per background check. */
const val DEFAULT_MAX_INBOX_TITLES: Int = 40

/** Titles fetched in parallel (same fan-out as the foreground inbox check). */
const val DEFAULT_INBOX_CONCURRENCY: Int = 3

/** Overall budget of one background check (WorkManager gives a worker ~10 minutes). */
const val DEFAULT_INBOX_TOTAL_BUDGET_MS: Long = 8 * 60_000L

/** Per-title `facade.chapters` timeout; keeps worst case (40 titles / 3 lanes * 30 s = 420 s) inside the budget. */
const val DEFAULT_INBOX_PER_CALL_TIMEOUT_MS: Long = 30_000L

/** How long the checker waits for SourceRepository.load() before giving up on this run. */
private const val SOURCES_LOAD_WAIT_MS: Long = 20_000L

/** One chapter that appeared in the library inbox and has not been announced yet. */
data class NewChapter(
    val titleKey: String,
    val titleName: String,
    val sourceId: String,
    val chapterKey: String,
    val chapterName: String,
    val isAdult: Boolean,
)

/**
 * Outcome of [ChapterInboxChecker.check].
 *
 * [newChapters] — un-announced visible chapters (empty when [isBaseline] is true or nothing is new);
 * [inboxCount] — visible un-acked chapters currently in the core inbox;
 * [checkedTitles] — library titles processed (snapshot attempt finished, success or not);
 * [errors] — failed/timeout titles plus failed source-load / library / inbox reads;
 * [isBaseline] — this run only recorded the current inbox as seen and must not notify;
 * [timedOut] — the overall budget cut the chapter snapshot short;
 * [loadedTitles] — titles whose chapter list was actually fetched and synced (≤ [checkedTitles]).
 */
data class NewChaptersResult(
    val newChapters: List<NewChapter> = emptyList(),
    val inboxCount: Int = 0,
    val checkedTitles: Int = 0,
    val errors: Int = 0,
    val isBaseline: Boolean = false,
    val timedOut: Boolean = false,
    val loadedTitles: Int = 0,
)

// -------------------------------------------------------------------------------------------------
// Pure helpers (no Android runtime dependencies; covered by ChapterInboxCheckerTest)
// -------------------------------------------------------------------------------------------------

/**
 * Picks the library titles to snapshot: visible under the current 18+ mode (no adult content and no adult source
 * when 18+ is off), non-blank key/source, healthy/searchable source only, deduplicated by key. Ongoing titles go
 * first (they are the ones that actually get new chapters); the sort is stable, so the library order (newest added
 * first) is kept inside both groups. At most [maxTitles] titles are returned.
 */
fun selectLibraryTitlesForCheck(
    library: List<TitleDto>,
    adultEnabled: Boolean,
    adultSourceLookup: (String) -> Boolean = { false },
    maxTitles: Int = DEFAULT_MAX_INBOX_TITLES,
    isSourceSearchable: (String) -> Boolean = { true },
    offset: Int = 0,
): List<TitleDto> {
    if (maxTitles <= 0) return emptyList()
    val all = eligibleLibraryTitlesForCheck(library, adultEnabled, adultSourceLookup, isSourceSearchable)
    if (all.isEmpty()) return emptyList()
    val start = ((offset % all.size) + all.size) % all.size
    val rotated = if (start == 0) all else all.drop(start) + all.take(start)
    return rotated.take(maxTitles)
}

/**
 * All library titles eligible for a background/foreground inbox check, ordered ongoing-first and
 * stable within each group. Shared with [selectLibraryTitlesForCheck] so the caller can rotate the
 * window across checks without starving titles beyond the per-run cap.
 */
fun eligibleLibraryTitlesForCheck(
    library: List<TitleDto>,
    adultEnabled: Boolean,
    adultSourceLookup: (String) -> Boolean = { false },
    isSourceSearchable: (String) -> Boolean = { true },
): List<TitleDto> {
    val visible = library.asSequence()
        .filter { it.key.isNotBlank() && it.sourceId.isNotBlank() }
        .filter { adultEnabled || (!it.isAdultContent() && !adultSourceLookup(it.sourceId)) }
        .filter { isSourceSearchable(it.sourceId) }
        .distinctBy { it.key }
        .toList()
    return visible.sortedBy { if (it.state.equals("ONGOING", ignoreCase = true)) 0 else 1 }
}

/** Same visibility rule as AppViewModel.filterInboxItems(): non-empty title key/chapters and 18+ gating. */
fun filterVisibleInboxItems(
    items: List<UpdatesInboxItem>,
    adultEnabled: Boolean,
    adultSourceLookup: (String) -> Boolean = { false },
): List<UpdatesInboxItem> = items.filter { item ->
    val title = item.title
    title.key.isNotBlank() && item.newChapters.isNotEmpty() &&
        (adultEnabled || (!title.isAdultContent() && !adultSourceLookup(title.sourceId)))
}

/**
 * Chapters of [items] whose `titleKey|chapterKey` is not in [notified], in inbox order.
 * Items are expected to be already filtered for visibility; adult titles (18+ content or adult source) are flagged
 * so the notifier can keep their wording neutral.
 */
fun diffNewChapters(
    items: List<UpdatesInboxItem>,
    notified: Set<String>,
    adultSourceLookup: (String) -> Boolean = { false },
): List<NewChapter> {
    val out = ArrayList<NewChapter>()
    val seen = HashSet<String>()
    for (item in items) {
        val title = item.title
        if (title.key.isBlank()) continue
        val adult = title.isAdultContent() || adultSourceLookup(title.sourceId)
        for (chapter in item.newChapters) {
            if (chapter.key.isBlank()) continue
            val key = notifiedChapterKey(title.key, chapter.key)
            if (key in notified || !seen.add(key)) continue
            out.add(
                NewChapter(
                    titleKey = title.key,
                    titleName = title.title.ifBlank { title.key },
                    sourceId = title.sourceId,
                    chapterKey = chapter.key,
                    chapterName = chapterDisplayTitle(chapter),
                    isAdult = adult,
                )
            )
        }
    }
    return out
}

// -------------------------------------------------------------------------------------------------
// Checker
// -------------------------------------------------------------------------------------------------

/**
 * Reusable background library inbox checker. Never throws for ordinary failures (source load, core I/O, parser
 * errors/timeouts); only coroutine cancellation propagates. Health stats are read ([SourceHealthStore.isSearchable])
 * but never mutated: a background run must not put healthy sources into cooldown.
 */
class ChapterInboxChecker(
    private val core: CoreRepository,
    private val facade: SourcesFacade,
    private val sources: SourceRepository,
    private val healthStore: SourceHealthStore,
    private val prefs: SharedPreferences,
) {
    /**
     * Runs one inbox check and returns the chapters that have not been announced yet.
     *
     * The first run after enabling (`notify_baseline_done == false`) marks every chapter currently in the inbox
     * as seen and returns [NewChaptersResult.isBaseline] = true with no new chapters. With [markNewAsNotified]
     * the announced chapters are persisted to `notified_chapters_v1` before returning (at-most-once delivery).
     */
    suspend fun check(
        maxTitles: Int = DEFAULT_MAX_INBOX_TITLES,
        concurrency: Int = DEFAULT_INBOX_CONCURRENCY,
        totalBudgetMs: Long = DEFAULT_INBOX_TOTAL_BUDGET_MS,
        perCallTimeoutMs: Long = DEFAULT_INBOX_PER_CALL_TIMEOUT_MS,
        markNewAsNotified: Boolean = false,
        onProgress: ((checked: Int, total: Int) -> Unit)? = null,
    ): NewChaptersResult {
        var errors = 0

        // 1) Parser catalogue must be loaded: it provides the source list (adult-source flags) and the 18+ switch.
        try {
            if (!sources.state.value.loaded) {
                sources.load()
                withTimeoutOrNull(SOURCES_LOAD_WAIT_MS) { sources.state.first { it.loaded || it.error != null } }
            }
        } catch (c: CancellationException) {
            currentCoroutineContext().ensureActive()
            errors++
        } catch (_: Throwable) {
            errors++
        }
        val state: SourcesUiState = sources.state.value
        if (!state.loaded) {
            return NewChaptersResult(errors = errors.coerceAtLeast(1))
        }
        val adult = sources.adultEnabled.value
        val adultSourceIds: Set<String> = state.sources.asSequence().filter { it.isAdult }.map { it.id }.toSet()
        val adultSourceLookup: (String) -> Boolean = { it in adultSourceIds }

        // 2) Library snapshot (read from the core on every run; the ViewModel's in-memory copy is not needed).
        val library = try {
            withContext(Dispatchers.IO) { core.libraryList() }
        } catch (c: CancellationException) {
            currentCoroutineContext().ensureActive()
            return NewChaptersResult(errors = errors + 1)
        } catch (_: Throwable) {
            return NewChaptersResult(errors = errors + 1)
        }
        val eligible = eligibleLibraryTitlesForCheck(
            library = library,
            adultEnabled = adult,
            adultSourceLookup = adultSourceLookup,
            isSourceSearchable = { healthStore.isSearchable(it) },
        )
        // Cursor is reset to 0 when notifications are switched ON, so baseline starts from the top.
        val offset = NotificationPrefs.checkOffset(prefs)
        val snapshot = selectLibraryTitlesForCheck(
            library = library,
            adultEnabled = adult,
            adultSourceLookup = adultSourceLookup,
            maxTitles = maxTitles,
            isSourceSearchable = { healthStore.isSearchable(it) },
            offset = offset,
        )

        // 3) Snapshot chapters per title (bounded concurrency + per-call timeout + total budget) and record newly
        //    appeared chapters in the core inbox. One broken source must never abort the whole check.
        val checked = AtomicInteger(0)
        val titleErrors = AtomicInteger(0)
        val loadedTitles = AtomicInteger(0)
        val timedOut: Boolean = if (snapshot.isEmpty()) {
            false
        } else {
            val total = snapshot.size
            val budgetMs = totalBudgetMs.coerceAtLeast(1L)
            val callTimeoutMs = perCallTimeoutMs.coerceAtLeast(1L)
            val permits = concurrency.coerceAtLeast(1)
            withTimeoutOrNull(budgetMs) {
                coroutineScope {
                    val semaphore = Semaphore(permits)
                    for (title in snapshot) {
                        launch {
                            semaphore.withPermit {
                                try {
                                    val raw = withTimeoutOrNull(callTimeoutMs) {
                                        withContext(Dispatchers.IO) { facade.chapters(title.sourceId, title) }
                                    }
                                    if (raw == null) {
                                        // Per-call timeout: skip only this title; health is left untouched on purpose.
                                        titleErrors.incrementAndGet()
                                    } else if (raw.isNotEmpty()) {
                                        // Empty parser output is treated like a failed response: skipping updatesSync
                                        // can never wipe the core snapshot (the core guards this too).
                                        withContext(Dispatchers.IO) {
                                            core.updatesSync(title, readingOrderChapters(raw))
                                        }
                                        loadedTitles.incrementAndGet()
                                    }
                                } catch (c: CancellationException) {
                                    // Real cancellation (budget/timeout/worker stop) must propagate; a stray
                                    // CancellationException thrown by a parser only fails this title.
                                    currentCoroutineContext().ensureActive()
                                    titleErrors.incrementAndGet()
                                } catch (_: Throwable) {
                                    titleErrors.incrementAndGet()
                                } finally {
                                    val done = checked.incrementAndGet().coerceAtMost(total)
                                    runCatching { onProgress?.invoke(done, total) }
                                }
                            }
                        }
                    }
                }
            } == null
        }
        val checkedTitles = if (timedOut) checked.get().coerceAtMost(snapshot.size) else snapshot.size
        errors += titleErrors.get()
        val loaded = loadedTitles.get()
        // Rotate the window across checks so libraries larger than maxTitles are fully covered over time
        // (baseline starts at offset 0 and advances too, continuing on the next run if it timed out).
        if (eligible.isNotEmpty() && snapshot.isNotEmpty()) {
            NotificationPrefs.setCheckOffset(prefs, (offset + snapshot.size) % eligible.size)
        }

        // 4) Read the inbox and work out which visible chapters have not been announced yet.
        val allItems = try {
            withContext(Dispatchers.IO) { core.updatesList() }
        } catch (c: CancellationException) {
            currentCoroutineContext().ensureActive()
            return NewChaptersResult(
                checkedTitles = checkedTitles,
                errors = errors + 1,
                timedOut = timedOut,
                loadedTitles = loaded,
            )
        } catch (_: Throwable) {
            return NewChaptersResult(
                checkedTitles = checkedTitles,
                errors = errors + 1,
                timedOut = timedOut,
                loadedTitles = loaded,
            )
        }
        val visibleItems = filterVisibleInboxItems(allItems, adult, adultSourceLookup)
        val visibleKeys = inboxChapterKeys(visibleItems)
        val inboxCount = visibleKeys.size

        if (!NotificationPrefs.baselineDone(prefs)) {
            // First run after enabling: silently remember everything currently in the inbox (adult titles too,
            // so turning 18+ on later never replays the old backlog as a "new chapter" notification).
            // Hold the baseline open when the budget cut the snapshot short or every title failed: the next
            // run continues with the rotated window and only then finalizes the silent baseline.
            val baselineComplete = !timedOut && (titleErrors.get() == 0 || loaded > 0)
            if (baselineComplete) NotificationPrefs.markInboxSeen(prefs, allItems)
            return NewChaptersResult(
                newChapters = emptyList(),
                inboxCount = inboxCount,
                checkedTitles = checkedTitles,
                errors = errors,
                isBaseline = true,
                timedOut = timedOut,
                loadedTitles = loaded,
            )
        }

        val notified = NotificationPrefs.notifiedKeys(prefs).toHashSet()
        val newChapters = diffNewChapters(visibleItems, notified, adultSourceLookup)
        if (markNewAsNotified && newChapters.isNotEmpty()) {
            // Keep previously notified keys that are still in the inbox (hidden adult ones included) and append
            // every visible inbox key, so announced chapters are never announced twice.
            NotificationPrefs.addNotified(prefs, visibleKeys, pruneTo = inboxChapterKeys(allItems).toSet())
        }
        return NewChaptersResult(
            newChapters = newChapters,
            inboxCount = inboxCount,
            checkedTitles = checkedTitles,
            errors = errors,
            isBaseline = false,
            timedOut = timedOut,
            loadedTitles = loaded,
        )
    }
}
