package com.mangalume.reader.update

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ListenableWorker.Result
import androidx.work.WorkerParameters
import com.mangalume.reader.MangaLumeApplication
import java.time.LocalDateTime
import kotlinx.coroutines.CancellationException

/**
 * WorkManager worker for the background new-chapter check (v0.9.0).
 *
 * Flow: master switch off -> cancel leftover work + success; quiet hours (periodic runs only) -> skip + success;
 * otherwise run [ChapterInboxChecker] with `markNewAsNotified = true` (announced keys are persisted before the
 * notification is posted, so a batch is never replayed), post [ChapterNotifier] notifications when the run was not
 * the first-run baseline, and finish. Unexpected failures are logged by type only and end with success to avoid
 * crash/retry loops; a run that could not load anything (sources/library/inbox) is retried at most once.
 */
class ChapterCheckWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val context = applicationContext
        return try {
            val app = context as? MangaLumeApplication ?: return Result.success()
            val container = app.container
            val prefs = container.prefs
            if (!NotificationPrefs.isEnabled(prefs)) {
                // Self-heal: drop any leftover periodic work when notifications were turned off.
                ChapterCheckScheduler.cancel(context)
                return Result.success()
            }
            val manual = inputData.getBoolean(KEY_MANUAL, false)
            if (!manual && NotificationPrefs.isQuietNow(prefs, currentLocalHour())) {
                // Quiet hours: skip this run entirely (no network, no notifications) and wake up once at
                // the end of the quiet window, so a periodic run inside the window is not lost for a day.
                ChapterCheckScheduler.scheduleQuietWake(context, prefs)
                return Result.success()
            }
            val checker = ChapterInboxChecker(
                core = container.core,
                facade = container.facade,
                sources = container.sourceRepository,
                healthStore = container.healthStore,
                prefs = prefs,
            )
            // Persist announced keys in the Worker right before posting (at-most-once), after re-checking that
            // notifications are still enabled and quiet hours have not started while the check was running.
            val result = checker.check(markNewAsNotified = false)
            if (!NotificationPrefs.isEnabled(prefs)) return Result.success()
            NotificationPrefs.setLastCheckAt(prefs, System.currentTimeMillis())
            if (!result.isBaseline && result.newChapters.isNotEmpty()) {
                val quietNow = !manual && NotificationPrefs.isQuietNow(prefs, currentLocalHour())
                if (quietNow) {
                    // The check crossed into quiet hours: leave the keys unannounced and retry after quiet ends.
                    ChapterCheckScheduler.scheduleQuietWake(context, prefs)
                } else {
                    NotificationPrefs.addNotified(
                        prefs,
                        result.newChapters.map { notifiedChapterKey(it.titleKey, it.chapterKey) },
                    )
                    ChapterNotifier.notifyNewChapters(context, result.newChapters, result.inboxCount)
                }
            }
            val nothingLoaded = result.loadedTitles == 0 && result.errors > 0 && !result.isBaseline
            if (nothingLoaded && runAttemptCount < MAX_RETRY_ATTEMPTS) {
                Result.retry()
            } else {
                Result.success()
            }
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            // Never let a background check crash-loop; log the exception type only (no title names / keys).
            Log.w(TAG, "Chapter check failed: ${t.javaClass.simpleName}")
            Result.success()
        }
    }

    companion object {
        /** Input-data flag set by [ChapterCheckScheduler.runNow]: manual checks bypass quiet hours. */
        const val KEY_MANUAL = "manual"
        private const val TAG = "ChapterCheckWorker"
        private const val MAX_RETRY_ATTEMPTS = 1

        /** Local wall-clock hour (0..23) used for the quiet-hours check; falls back to midday if the clock fails. */
        fun currentLocalHour(): Int = runCatching { LocalDateTime.now().hour }.getOrDefault(12)
    }
}
