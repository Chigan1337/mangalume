package com.mangalume.reader.update

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.mangalume.reader.MainActivity
import com.mangalume.reader.R

/*
 * Local notifications about new chapters in the user's library (v0.9.0).
 *
 * Channel: "new_chapters" («Новые главы», IMPORTANCE_DEFAULT).
 * Layout: one group; when several titles have news a group summary («Вышли новые главы») plus up to
 * MAX_PER_TITLE_NOTIFICATIONS per-title notifications are posted; a single title posts only its own notification.
 * Adult titles always use neutral wording (no title/chapter name, no cover, no count) + VISIBILITY_PRIVATE with a
 * generic publicVersion, even when 18+ mode is on. When 18+ is off the checker excludes adult titles entirely.
 *
 * Tap: PendingIntent to MainActivity with EXTRAs EXTRA_OPEN_TAB="updates" (+ EXTRA_TITLE_KEY / EXTRA_CHAPTER_KEY),
 * flags FLAG_ACTIVITY_SINGLE_TOP | FLAG_ACTIVITY_CLEAR_TOP, unique request code per notification slot.
 *
 * Pure wording/grouping helpers are top-level so NotificationHelpersTest can cover them on the JVM.
 */

// -------------------------------------------------------------------------------------------------
// Pure helpers (no Android runtime dependencies; covered by NotificationHelpersTest)
// -------------------------------------------------------------------------------------------------

/** New chapters that belong to one library title, in inbox order. */
data class TitleNotificationGroup(val titleKey: String, val items: List<NewChapter>)

/** Groups [newChapters] by title key, keeping the order in which the titles first appear. */
fun groupNewChaptersByTitle(newChapters: List<NewChapter>): List<TitleNotificationGroup> {
    val byTitle = LinkedHashMap<String, MutableList<NewChapter>>()
    for (chapter in newChapters) {
        byTitle.getOrPut(chapter.titleKey) { ArrayList() }.add(chapter)
    }
    return byTitle.map { (titleKey, items) -> TitleNotificationGroup(titleKey, items) }
}

/**
 * Notification title for one title group. Adult titles always get the neutral wording without the title name,
 * even when 18+ mode is on; regular titles show their name.
 */
fun notificationTitleFor(item: NewChapter, countForTitle: Int = 1): String =
    if (item.isAdult) ChapterNotifier.ADULT_NEUTRAL_TITLE
    else item.titleName.ifBlank { ChapterNotifier.GENERIC_LIBRARY_TITLE }

/** Notification body for one title group: one chapter -> its name, several -> the count; adult is always neutral. */
fun notificationTextFor(item: NewChapter, countForTitle: Int = 1): String = when {
    item.isAdult -> ChapterNotifier.ADULT_NEUTRAL_TEXT
    countForTitle > 1 -> "Новых глав: $countForTitle"
    else -> "Новая глава: ${item.chapterName.ifBlank { "без названия" }}"
}

/** Body of the group summary notification; mentions the total un-acked inbox when it is larger than the new batch. */
fun summaryTextFor(newCount: Int, inboxCount: Int): String {
    val total = maxOf(newCount, inboxCount)
    return when {
        total <= 0 -> "Новых глав: 0"
        total == 1 -> "Новая глава в вашей библиотеке"
        total == newCount -> "Новых глав: $total"
        else -> "Новых глав: $newCount · всего новых: $total"
    }
}

// -------------------------------------------------------------------------------------------------
// Android notifications
// -------------------------------------------------------------------------------------------------

object ChapterNotifier {
    const val CHANNEL_ID = "new_chapters"
    const val CHANNEL_NAME = "Новые главы"
    const val CHANNEL_DESCRIPTION = "Новые главы в тайтлах вашей библиотеки"
    const val GROUP_KEY = "com.mangalume.reader.NEW_CHAPTERS"

    /** Summary shown when several library titles have new chapters. */
    const val SUMMARY_TITLE = "Вышли новые главы"

    /** Neutral wording for adult titles: never contains the title or the chapter name. */
    const val ADULT_NEUTRAL_TITLE = "Новая глава в тайтле из вашей библиотеки"
    const val ADULT_NEUTRAL_TEXT = "Нажмите, чтобы открыть обновления"
    const val SUMMARY_PUBLIC_TEXT = "Новые главы в вашей библиотеке"

    /** Fallback title for a regular title whose name is blank (never used for adult titles). */
    const val GENERIC_LIBRARY_TITLE = "Ваша библиотека"

    /** At most this many per-title notifications are posted next to the summary. */
    const val MAX_PER_TITLE_NOTIFICATIONS = 5

    /** Fixed notification-id slots, so a new check overwrites/clears the previous batch. */
    const val NOTIFICATION_ID_SUMMARY = 0x4D4C1000
    const val NOTIFICATION_ID_CHILD_BASE = 0x4D4C1001

    /** Request codes of the generic public-version PendingIntents (kept apart from the private ones). */
    private const val REQUEST_CODE_PUBLIC_BASE = 0x4D4C4000

    /** Extras read by MainActivity when a notification is tapped. */
    const val EXTRA_OPEN_TAB = "open_tab"
    const val EXTRA_OPEN_VALUE_UPDATES = "updates"
    const val EXTRA_TITLE_KEY = "title_key"
    const val EXTRA_CHAPTER_KEY = "chapter_key"

    /** True when POST_NOTIFICATIONS is granted (runtime permission on Android 13+; minSdk is 34). */
    fun hasPostNotificationsPermission(context: Context): Boolean =
        runCatching {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)

    /** True when the app may post notifications (permission granted and notifications not disabled in system settings). */
    fun areNotificationsEnabled(context: Context): Boolean =
        runCatching { NotificationManagerCompat.from(context).areNotificationsEnabled() }.getOrDefault(false)

    /** Creates the «Новые главы» channel (idempotent; safe to call from the UI or the Worker). */
    fun createChannel(context: Context) {
        runCatching {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            if (manager.getNotificationChannel(CHANNEL_ID) != null) return
            val channel = NotificationChannel(
                CHANNEL_ID,
                CHANNEL_NAME,
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = CHANNEL_DESCRIPTION
                enableVibration(true)
                setShowBadge(true)
            }
            manager.createNotificationChannel(channel)
        }
    }

    /**
     * Posts the new-chapter notifications for [newChapters] (see the file header for the layout and privacy rules).
     * Returns true when at least one notification was posted; silently does nothing (returns false) when
     * [newChapters] is empty, notifications are disabled or POST_NOTIFICATIONS is missing — callers still mark the
     * chapters as notified so the same batch is never replayed later.
     */
    fun notifyNewChapters(
        context: Context,
        newChapters: List<NewChapter>,
        inboxCount: Int = newChapters.size,
    ): Boolean {
        if (newChapters.isEmpty()) return false
        val appContext = context.applicationContext
        return try {
            createChannel(appContext)
            if (!hasPostNotificationsPermission(appContext) || !areNotificationsEnabled(appContext)) return false
            val manager = NotificationManagerCompat.from(appContext)
            // Drop the previous batch first: fixed slots would otherwise leave stale summary/child notifications.
            clearPosted(appContext)
            val groups = groupNewChaptersByTitle(newChapters)
            val shown = groups.take(MAX_PER_TITLE_NOTIFICATIONS)
            val hasAdult = newChapters.any { it.isAdult }
            var posted = 0
            if (groups.size == 1) {
                val id = NOTIFICATION_ID_CHILD_BASE
                if (notifySafely(manager, id, buildTitleNotification(appContext, groups.first(), id))) posted++
            } else {
                shown.forEachIndexed { slot, group ->
                    val id = NOTIFICATION_ID_CHILD_BASE + slot
                    if (notifySafely(manager, id, buildTitleNotification(appContext, group, id))) posted++
                }
                val summary = buildSummaryNotification(appContext, newChapters.size, inboxCount, hasAdult)
                if (notifySafely(manager, NOTIFICATION_ID_SUMMARY, summary)) posted++
            }
            posted > 0
        } catch (_: Throwable) {
            false
        }
    }

    /** Removes every notification posted by this module (summary + per-title slots); other modules are untouched. */
    fun cancelAll(context: Context) {
        runCatching { clearPosted(context.applicationContext) }
    }

    // ------------------------------------------------------------------------------- builders

    private fun buildTitleNotification(context: Context, group: TitleNotificationGroup, notificationId: Int): Notification {
        val representative = group.items.first()
        val count = group.items.size
        val title = notificationTitleFor(representative, count)
        val text = notificationTextFor(representative, count)
        val tap = openUpdatesPendingIntent(
            context = context,
            requestCode = notificationId,
            titleKey = representative.titleKey,
            chapterKey = representative.chapterKey,
        )
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_new_chapters)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
            .setGroup(GROUP_KEY)
            .setContentIntent(tap)
        if (representative.isAdult) {
            // Adult titles stay neutral even with 18+ mode on: private visibility + a generic public version with
            // no title/chapter extras, so neither the lock screen nor an expanded notification reveals the title.
            val slot = notificationId - NOTIFICATION_ID_CHILD_BASE
            val publicTap = openUpdatesPendingIntent(
                context = context,
                requestCode = REQUEST_CODE_PUBLIC_BASE + slot,
                titleKey = null,
                chapterKey = null,
            )
            val publicVersion = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_new_chapters)
                .setContentTitle(ADULT_NEUTRAL_TITLE)
                .setContentText(ADULT_NEUTRAL_TEXT)
                .setStyle(NotificationCompat.BigTextStyle().bigText(ADULT_NEUTRAL_TEXT))
                .setAutoCancel(true)
                .setContentIntent(publicTap)
                .build()
            builder.setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            builder.setPublicVersion(publicVersion)
        } else {
            builder.setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
        }
        return builder.build()
    }

    private fun buildSummaryNotification(context: Context, totalNew: Int, inboxCount: Int, hasAdult: Boolean): Notification {
        val text = summaryTextFor(totalNew, inboxCount)
        val tap = openUpdatesPendingIntent(context, NOTIFICATION_ID_SUMMARY, titleKey = null, chapterKey = null)
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_new_chapters)
            .setContentTitle(SUMMARY_TITLE)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
            .setGroup(GROUP_KEY)
            .setGroupSummary(true)
            .setContentIntent(tap)
        if (hasAdult) {
            // Same privacy rule as adult children: nothing beyond the generic summary on the lock screen.
            val publicVersion = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_new_chapters)
                .setContentTitle(SUMMARY_TITLE)
                .setContentText(SUMMARY_PUBLIC_TEXT)
                .setAutoCancel(true)
                .build()
            builder.setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            builder.setPublicVersion(publicVersion)
        } else {
            builder.setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
        }
        return builder.build()
    }

    private fun openUpdatesPendingIntent(
        context: Context,
        requestCode: Int,
        titleKey: String?,
        chapterKey: String?,
    ): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra(EXTRA_OPEN_TAB, EXTRA_OPEN_VALUE_UPDATES)
            if (!titleKey.isNullOrBlank()) putExtra(EXTRA_TITLE_KEY, titleKey)
            if (!chapterKey.isNullOrBlank()) putExtra(EXTRA_CHAPTER_KEY, chapterKey)
        }
        return PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    @SuppressLint("MissingPermission")
    private fun notifySafely(manager: NotificationManagerCompat, id: Int, notification: Notification): Boolean = try {
        manager.notify(id, notification)
        true
    } catch (_: SecurityException) {
        false
    } catch (_: Throwable) {
        false
    }

    private fun clearPosted(context: Context) {
        runCatching {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            manager.cancel(NOTIFICATION_ID_SUMMARY)
            for (slot in 0 until MAX_PER_TITLE_NOTIFICATIONS) {
                manager.cancel(NOTIFICATION_ID_CHILD_BASE + slot)
            }
        }
    }
}
