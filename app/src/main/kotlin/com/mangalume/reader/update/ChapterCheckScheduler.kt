package com.mangalume.reader.update

import android.content.Context
import android.content.SharedPreferences
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.Operation
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import java.time.LocalDateTime
import java.util.concurrent.TimeUnit

/**
 * WorkManager entry points for the background new-chapter check (v0.9.0).
 *
 * Settings integration (Wave 2):
 *  - toggle ON  -> [enable] (enables prefs, resets the baseline, schedules the periodic work and runs one immediate
 *                  check that silently records the current inbox — the first run never notifies);
 *  - toggle OFF -> [disable] (disables prefs, cancels the periodic work, clears posted notifications);
 *  - interval changed -> [schedule] (or [sync]); quiet-hours changes need no rescheduling;
 *  - «Проверить сейчас» -> [runNow] (one-off check; notifies about new chapters, bypasses quiet hours; the very first
 *                  run after [NotificationPrefs.setEnabled] only establishes the baseline).
 */
object ChapterCheckScheduler {
    const val WORK_PERIODIC = "chapter_check_periodic"
    const val WORK_NOW = "chapter_check_now"
    const val WORK_QUIET_WAKE = "chapter_check_quiet_wake"
    const val WORK_TAG = "chapter_check"

    /** Flex window of the periodic work: the system may run it up to 15 minutes early (must be >= 5 min). */
    const val FLEX_MINUTES = 15L

    /** Initial backoff delay; WorkManager grows it exponentially (30 s, 60 s, 120 s, ...). */
    const val BACKOFF_SECONDS = 30L

    private val networkConstraints: Constraints = Constraints.Builder()
        .setRequiredNetworkType(NetworkType.CONNECTED)
        .build()

    /** (Re)schedules the unique periodic check with the interval currently stored in [prefs] (6/12/24 h). */
    fun schedule(context: Context, prefs: SharedPreferences) {
        val hours = NotificationPrefs.intervalHours(prefs)
        val request = PeriodicWorkRequestBuilder<ChapterCheckWorker>(
            hours.toLong(),
            TimeUnit.HOURS,
            FLEX_MINUTES,
            TimeUnit.MINUTES,
        )
            .setConstraints(networkConstraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_SECONDS, TimeUnit.SECONDS)
            .addTag(WORK_TAG)
            .build()
        WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
            WORK_PERIODIC,
            ExistingPeriodicWorkPolicy.UPDATE,
            request,
        )
    }

    /** Cancels the periodic check (a running manual check is left alone). */
    fun cancel(context: Context) {
        WorkManager.getInstance(context.applicationContext).cancelUniqueWork(WORK_PERIODIC)
    }

    /** Applies the master switch: schedules when enabled, cancels when disabled. */
    fun sync(context: Context, prefs: SharedPreferences) {
        if (NotificationPrefs.isEnabled(prefs)) schedule(context, prefs) else cancel(context)
    }

    /**
     * Settings toggle ON: turns notifications on (a disabled -> enabled transition resets `notify_baseline_done`),
     * schedules the periodic work and enqueues an immediate baseline check. The first check records the current
     * inbox as seen and does not notify.
     */
    fun enable(context: Context, prefs: SharedPreferences): Operation {
        NotificationPrefs.setEnabled(prefs, true)
        ChapterNotifier.createChannel(context)
        schedule(context, prefs)
        return runNow(context)
    }

    /**
     * Settings toggle OFF: turns notifications off, cancels the periodic work plus any queued manual or
     * quiet-hours wake-up check, and clears posted notifications. A worker that is already running
     * re-checks `isEnabled` before publishing anything, so it cannot post after this returns.
     */
    fun disable(context: Context, prefs: SharedPreferences) {
        NotificationPrefs.setEnabled(prefs, false)
        val wm = WorkManager.getInstance(context.applicationContext)
        wm.cancelUniqueWork(WORK_PERIODIC)
        wm.cancelUniqueWork(WORK_NOW)
        wm.cancelUniqueWork(WORK_QUIET_WAKE)
        ChapterNotifier.cancelAll(context)
    }

    /**
     * Quiet hours skip: enqueues a one-off non-manual check at the end of the current quiet window so a
     * 24 h periodic schedule started inside quiet hours does not stay silent for days. No-op when not
     * currently inside quiet hours or quiet hours are disabled. Uses REPLACE to keep a single wake-up.
     */
    fun scheduleQuietWake(
        context: Context,
        prefs: SharedPreferences,
        now: LocalDateTime = LocalDateTime.now(),
    ) {
        if (!NotificationPrefs.quietEnabled(prefs)) return
        val remaining = quietHoursRemainingMinutes(
            hourOfDay = now.hour,
            minuteOfHour = now.minute,
            startHour = NotificationPrefs.quietStartHour(prefs),
            endHour = NotificationPrefs.quietEndHour(prefs),
        ) ?: return
        val request = OneTimeWorkRequestBuilder<ChapterCheckWorker>()
            .setInitialDelay(remaining.coerceAtLeast(1).toLong(), TimeUnit.MINUTES)
            .setConstraints(networkConstraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_SECONDS, TimeUnit.SECONDS)
            .setInputData(workDataOf(ChapterCheckWorker.KEY_MANUAL to false))
            .addTag(WORK_TAG)
            .build()
        WorkManager.getInstance(context.applicationContext)
            .enqueueUniqueWork(WORK_QUIET_WAKE, ExistingWorkPolicy.REPLACE, request)
    }

    /**
     * Enqueues a one-off immediate check (`chapter_check_now`). KEEP: when a manual check is already queued or
     * running it is reused instead of stacking a second run. Manual runs bypass quiet hours.
     */
    fun runNow(context: Context): Operation {
        val request = OneTimeWorkRequestBuilder<ChapterCheckWorker>()
            .setConstraints(networkConstraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_SECONDS, TimeUnit.SECONDS)
            .setInputData(workDataOf(ChapterCheckWorker.KEY_MANUAL to true))
            .addTag(WORK_TAG)
            .build()
        return WorkManager.getInstance(context.applicationContext)
            .enqueueUniqueWork(WORK_NOW, ExistingWorkPolicy.KEEP, request)
    }
}
