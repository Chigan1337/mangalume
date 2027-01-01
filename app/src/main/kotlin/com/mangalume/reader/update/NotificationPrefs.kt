package com.mangalume.reader.update

import android.content.SharedPreferences
import com.mangalume.reader.data.UpdatesInboxItem
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/*
 * Preferences + pure helpers for background new-chapter notifications (v0.9.0).
 *
 * Stored in the app-wide SharedPreferences file ("mangalume_prefs", AppContainer.prefs):
 *  - notify_enabled (Boolean, default false) — master switch;
 *  - notify_interval_hours (Int, 6/12/24, default 12) — periodic check interval;
 *  - notify_quiet_enabled / notify_quiet_start_hour / notify_quiet_end_hour — quiet hours window (default off, 23..8);
 *  - notify_baseline_done (Boolean, default false) — false until the first check has snapshotted the current inbox;
 *  - notified_chapters_v1 (JSON array of "titleKey|chapterKey", oldest first, capped at 2000 newest keys);
 *  - notify_last_check_at (Long, 0 = never) — epoch millis of the last completed check.
 *
 * Pure helpers are top-level functions with no Android runtime dependencies, so they run in plain JUnit tests.
 * [NotificationPrefs] only holds the SharedPreferences wrappers.
 */

// -------------------------------------------------------------------------------------------------
// Pure helpers (no Android dependencies)
// -------------------------------------------------------------------------------------------------

/** Selectable intervals (hours) for the periodic background chapter check. */
val NOTIFICATION_INTERVAL_OPTIONS: List<Int> = listOf(6, 12, 24)
const val DEFAULT_NOTIFICATION_INTERVAL_HOURS: Int = 12
const val DEFAULT_QUIET_START_HOUR: Int = 23
const val DEFAULT_QUIET_END_HOUR: Int = 8

/** Upper bound of remembered notified chapter keys (oldest keys are dropped first). */
const val NOTIFIED_CHAPTERS_CAP: Int = 2000

/** Allowed interval -> itself; anything else -> [DEFAULT_NOTIFICATION_INTERVAL_HOURS] (12). */
fun normalizeNotificationIntervalHours(raw: Int): Int =
    if (raw in NOTIFICATION_INTERVAL_OPTIONS) raw else DEFAULT_NOTIFICATION_INTERVAL_HOURS

/** Clamps a persisted/UI hour to 0..23; out-of-range values fall back to [default] (also clamped). */
fun normalizeQuietHour(raw: Int, default: Int = DEFAULT_QUIET_START_HOUR): Int =
    if (raw in 0..23) raw else default.coerceIn(0, 23)

/**
 * True when [hourOfDay] falls inside the quiet window `[startHour, endHour)`.
 * Handles wrap-around midnight (23 -> 8: quiet at 23 and 0..7, awake from 8). Equal start/end = no quiet window.
 * Hours outside 0..23 are normalized modulo 24 so corrupt values can never crash or invert the window.
 */
fun isInQuietHours(hourOfDay: Int, startHour: Int, endHour: Int): Boolean {
    val h = ((hourOfDay % 24) + 24) % 24
    val s = ((startHour % 24) + 24) % 24
    val e = ((endHour % 24) + 24) % 24
    if (s == e) return false
    return if (s < e) h in s until e else h >= s || h < e
}

/**
 * Minutes from [hourOfDay]:[minuteOfHour] until the quiet window `[startHour, endHour)` ends, or null
 * when the time is not inside a quiet window (equal bounds or outside the window). Used to schedule a
 * one-off wake-up at the end of quiet hours instead of silently skipping a whole day (e.g. 24 h interval).
 */
fun quietHoursRemainingMinutes(
    hourOfDay: Int,
    minuteOfHour: Int,
    startHour: Int,
    endHour: Int,
): Int? {
    val h = ((hourOfDay % 24) + 24) % 24
    val m = minuteOfHour.coerceIn(0, 59)
    val s = ((startHour % 24) + 24) % 24
    val e = ((endHour % 24) + 24) % 24
    if (s == e) return null
    if (!isInQuietHours(h, s, e)) return null
    val nowMin = h * 60 + m
    val endMin = e * 60
    return if (nowMin < endMin) endMin - nowMin else (24 * 60 - nowMin) + endMin
}

/** Stable composite key stored in `notified_chapters_v1`: `"<titleKey>|<chapterKey>"`. */
fun notifiedChapterKey(titleKey: String, chapterKey: String): String = "$titleKey|$chapterKey"

/** All `titleKey|chapterKey` keys of [items], in inbox order, skipping blank keys and duplicates. */
fun inboxChapterKeys(items: List<UpdatesInboxItem>): List<String> {
    val out = LinkedHashSet<String>()
    for (item in items) {
        val titleKey = item.title.key
        if (titleKey.isBlank()) continue
        for (chapter in item.newChapters) {
            if (chapter.key.isBlank()) continue
            out.add(notifiedChapterKey(titleKey, chapter.key))
        }
    }
    return out.toList()
}

/**
 * Appends [incoming] keys that are not yet in [existing] (preserving oldest-first order) and keeps at most
 * [cap] entries by dropping the oldest ones from the front. Blank keys and duplicates are ignored.
 */
fun addNotifiedKeys(
    existing: List<String>,
    incoming: Collection<String>,
    cap: Int = NOTIFIED_CHAPTERS_CAP,
): List<String> {
    val limit = cap.coerceAtLeast(0)
    if (limit == 0) return emptyList()
    val merged = ArrayList<String>(minOf(limit, existing.size + incoming.size))
    val seen = HashSet<String>(existing.size + incoming.size)
    for (key in existing) if (key.isNotEmpty() && seen.add(key)) merged.add(key)
    for (key in incoming) if (key.isNotEmpty() && seen.add(key)) merged.add(key)
    if (merged.size <= limit) return merged
    return ArrayList(merged.subList(merged.size - limit, merged.size))
}

/** Drops notified keys that are no longer in the core inbox (acked/removed), freeing room in the capped set. */
fun pruneNotifiedKeys(existing: List<String>, keep: Set<String>): List<String> = existing.filter { it in keep }

// -------------------------------------------------------------------------------------------------
// SharedPreferences wrappers ("mangalume_prefs")
// -------------------------------------------------------------------------------------------------

object NotificationPrefs {
    const val KEY_ENABLED = "notify_enabled"
    const val KEY_INTERVAL_HOURS = "notify_interval_hours"
    const val KEY_QUIET_ENABLED = "notify_quiet_enabled"
    const val KEY_QUIET_START_HOUR = "notify_quiet_start_hour"
    const val KEY_QUIET_END_HOUR = "notify_quiet_end_hour"
    const val KEY_NOTIFIED_CHAPTERS = "notified_chapters_v1"
    const val KEY_BASELINE_DONE = "notify_baseline_done"
    const val KEY_LAST_CHECK_AT = "notify_last_check_at"
    const val KEY_CHECK_OFFSET = "notify_check_offset"

    private val json = Json { ignoreUnknownKeys = true }
    private val listSerializer = ListSerializer(String.serializer())

    fun isEnabled(prefs: SharedPreferences): Boolean = readBoolean(prefs, KEY_ENABLED, false)

    /**
     * Persists the master switch. Turning notifications ON from OFF resets `notify_baseline_done`, so the next
     * check silently records the current inbox as the baseline instead of announcing the old backlog.
     */
    fun setEnabled(prefs: SharedPreferences, enabled: Boolean) {
        val wasEnabled = isEnabled(prefs)
        val editor = prefs.edit().putBoolean(KEY_ENABLED, enabled)
        if (enabled && !wasEnabled) {
            editor.putBoolean(KEY_BASELINE_DONE, false)
            editor.putInt(KEY_CHECK_OFFSET, 0)
        }
        editor.apply()
    }

    /** Normalized interval in hours: only 6/12/24 are stored, anything else becomes 12. */
    fun intervalHours(prefs: SharedPreferences): Int =
        normalizeNotificationIntervalHours(readInt(prefs, KEY_INTERVAL_HOURS, DEFAULT_NOTIFICATION_INTERVAL_HOURS))

    fun setIntervalHours(prefs: SharedPreferences, hours: Int) {
        prefs.edit().putInt(KEY_INTERVAL_HOURS, normalizeNotificationIntervalHours(hours)).apply()
    }

    fun quietEnabled(prefs: SharedPreferences): Boolean = readBoolean(prefs, KEY_QUIET_ENABLED, false)

    fun setQuietEnabled(prefs: SharedPreferences, enabled: Boolean) {
        prefs.edit().putBoolean(KEY_QUIET_ENABLED, enabled).apply()
    }

    fun quietStartHour(prefs: SharedPreferences): Int =
        normalizeQuietHour(readInt(prefs, KEY_QUIET_START_HOUR, DEFAULT_QUIET_START_HOUR), DEFAULT_QUIET_START_HOUR)

    fun setQuietStartHour(prefs: SharedPreferences, hour: Int) {
        prefs.edit().putInt(KEY_QUIET_START_HOUR, normalizeQuietHour(hour, DEFAULT_QUIET_START_HOUR)).apply()
    }

    fun quietEndHour(prefs: SharedPreferences): Int =
        normalizeQuietHour(readInt(prefs, KEY_QUIET_END_HOUR, DEFAULT_QUIET_END_HOUR), DEFAULT_QUIET_END_HOUR)

    fun setQuietEndHour(prefs: SharedPreferences, hour: Int) {
        prefs.edit().putInt(KEY_QUIET_END_HOUR, normalizeQuietHour(hour, DEFAULT_QUIET_END_HOUR)).apply()
    }

    /** True when quiet hours are enabled and [hourOfDay] (local 0..23) is inside the window. */
    fun isQuietNow(prefs: SharedPreferences, hourOfDay: Int): Boolean =
        quietEnabled(prefs) && isInQuietHours(hourOfDay, quietStartHour(prefs), quietEndHour(prefs))

    fun baselineDone(prefs: SharedPreferences): Boolean = readBoolean(prefs, KEY_BASELINE_DONE, false)

    fun setBaselineDone(prefs: SharedPreferences, done: Boolean = true) {
        prefs.edit().putBoolean(KEY_BASELINE_DONE, done).apply()
    }

    /** Stored notified chapter keys (oldest first, at most [NOTIFIED_CHAPTERS_CAP]); corrupt/absent JSON -> empty. */
    fun notifiedKeys(prefs: SharedPreferences): List<String> {
        val raw = readString(prefs, KEY_NOTIFIED_CHAPTERS) ?: return emptyList()
        if (raw.isBlank()) return emptyList()
        return runCatching { json.decodeFromString(listSerializer, raw) }.getOrDefault(emptyList())
    }

    /**
     * Adds [keys] to `notified_chapters_v1` (deduplicated, capped at [NOTIFIED_CHAPTERS_CAP], keeping newest).
     * When [pruneTo] is given, previously notified keys outside that set are dropped first.
     */
    fun addNotified(prefs: SharedPreferences, keys: Collection<String>, pruneTo: Set<String>? = null) {
        val incoming = keys.filter { it.isNotEmpty() }.distinct()
        if (incoming.isEmpty() && pruneTo == null) return
        val existing = notifiedKeys(prefs)
        val base = if (pruneTo != null) pruneNotifiedKeys(existing, pruneTo) else existing
        val merged = addNotifiedKeys(base, incoming)
        if (merged == existing) return
        writeNotified(prefs, merged)
    }

    /**
     * First-run baseline: remembers every chapter currently in the inbox [items] as already seen (replacing any
     * older set) and marks the baseline as done, so the existing backlog is never announced as new.
     */
    fun markInboxSeen(prefs: SharedPreferences, items: List<UpdatesInboxItem>) {
        writeNotified(prefs, addNotifiedKeys(emptyList(), inboxChapterKeys(items)))
        setBaselineDone(prefs, true)
    }

    /** Rotation cursor of the background library check (index into the eligible title list). */
    fun checkOffset(prefs: SharedPreferences): Int =
        readInt(prefs, KEY_CHECK_OFFSET, 0).coerceAtLeast(0)

    fun setCheckOffset(prefs: SharedPreferences, offset: Int) {
        prefs.edit().putInt(KEY_CHECK_OFFSET, offset.coerceAtLeast(0)).apply()
    }

    /** Forgets notified keys, the baseline marker, the rotation cursor and the last-check timestamp. */
    fun reset(prefs: SharedPreferences) {
        prefs.edit()
            .remove(KEY_NOTIFIED_CHAPTERS)
            .remove(KEY_BASELINE_DONE)
            .remove(KEY_LAST_CHECK_AT)
            .remove(KEY_CHECK_OFFSET)
            .apply()
    }

    /** Epoch millis of the last completed background check, or 0 when it never ran. */
    fun lastCheckAt(prefs: SharedPreferences): Long = readLong(prefs, KEY_LAST_CHECK_AT, 0L)

    fun setLastCheckAt(prefs: SharedPreferences, timestampMs: Long) {
        prefs.edit().putLong(KEY_LAST_CHECK_AT, timestampMs).apply()
    }

    private fun writeNotified(prefs: SharedPreferences, keys: List<String>) {
        runCatching {
            prefs.edit().putString(KEY_NOTIFIED_CHAPTERS, json.encodeToString(listSerializer, keys)).apply()
        }
    }

    private fun readString(prefs: SharedPreferences, key: String): String? =
        runCatching { prefs.getString(key, null) }.getOrNull()

    private fun readBoolean(prefs: SharedPreferences, key: String, default: Boolean): Boolean =
        runCatching { prefs.getBoolean(key, default) }.getOrDefault(default)

    private fun readInt(prefs: SharedPreferences, key: String, default: Int): Int =
        runCatching { prefs.getInt(key, default) }.getOrDefault(default)

    private fun readLong(prefs: SharedPreferences, key: String, default: Long): Long =
        runCatching { prefs.getLong(key, default) }.getOrDefault(default)
}
