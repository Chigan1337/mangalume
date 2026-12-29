package com.mangalume.reader.sources

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * One persisted filter-options entry for a source.
 *
 * [ok] = true means the parser answered `getFilterOptions()` (possibly with an empty tag list — some sources
 * genuinely expose no tags); [ok] = false is a negative entry written after a failed or timed-out fetch so the
 * search hot path does not retry an unavailable endpoint on every search.
 */
@Serializable
internal data class FilterOptionsCacheEntry(
    val options: FilterOptionsDto = FilterOptionsDto(),
    val savedAt: Long = 0L,
    val ok: Boolean = false,
)

/**
 * Two-level (process memory + JSON string) cache of [FilterOptionsDto] keyed by `ParserMangaSource.name`.
 *
 * Why this exists: several Kotatsu parsers implement `getFilterOptions()` with a real network request for the
 * tag/genre list and only remember it inside that parser instance (`SuspendLazy`). On a cold start the live
 * multi-source search called it synchronously inside the per-source timeout window, so every source paid a
 * tag-list request *plus* the list request, 8 at a time on the emulator — which is why most sources timed out in
 * the "Все проверенные" scope. Successful answers are now persisted (SharedPreferences in [KotatsuSourcesFacade]),
 * so canonical -> native tag mapping needs no network on the search hot path after the first successful fetch.
 * A failed fetch leaves a short-lived negative entry (degraded to sort orders only) instead of being retried on
 * every single search.
 *
 * Pure Kotlin (no Android imports), thread-safe and unit-testable on the JVM.
 */
internal class FilterOptionsCache(
    private val loadRaw: () -> String?,
    private val saveRaw: (String) -> Unit,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val positiveTtlMs: Long = POSITIVE_TTL_MS,
    private val negativeTtlMs: Long = NEGATIVE_TTL_MS,
) {
    private val lock = Any()
    private val entries = LinkedHashMap<String, FilterOptionsCacheEntry>()
    private var loaded = false

    /**
     * Returns a usable entry for [sourceName]:
     * - a positive entry is returned when [acceptStalePositive] is true, or when it is younger than
     *   [positiveTtlMs] (explicit refresh path);
     * - a negative entry is returned only while it is younger than [negativeTtlMs];
     * - absent or expired entries return null, so the caller may fetch again.
     */
    fun get(
        sourceName: String,
        now: Long = clock(),
        acceptStalePositive: Boolean = true,
    ): FilterOptionsCacheEntry? = synchronized(lock) {
        ensureLoadedLocked()
        val entry = entries[sourceName] ?: return null
        if (entry.ok) {
            if (acceptStalePositive || !isExpired(entry, now, positiveTtlMs)) return entry
            return null
        }
        return if (!isExpired(entry, now, negativeTtlMs)) entry else null
    }

    /** Stores a successful `getFilterOptions()` answer and persists the cache. */
    fun putSuccess(sourceName: String, options: FilterOptionsDto, now: Long = clock()) {
        write(sourceName, FilterOptionsCacheEntry(options = options, savedAt = now, ok = true), now)
    }

    /**
     * Stores a negative entry after a failed/timed-out fetch so callers do not hit the same dead endpoint on every
     * search. Never downgrades an existing positive entry.
     */
    fun putFailure(sourceName: String, fallback: FilterOptionsDto = FilterOptionsDto(), now: Long = clock()) {
        synchronized(lock) {
            ensureLoadedLocked()
            if (entries[sourceName]?.ok == true) return
            entries[sourceName] = FilterOptionsCacheEntry(options = fallback, savedAt = now, ok = false)
            pruneLocked(now)
            persistLocked()
        }
    }

    /** Drops process memory only; the persisted blob is reloaded on the next access. */
    fun clearMemory() {
        synchronized(lock) {
            entries.clear()
            loaded = false
        }
    }

    /** Drops memory and persisted entries (reset/tests). */
    fun clearAll() {
        synchronized(lock) {
            entries.clear()
            loaded = true
            runCatching { saveRaw("{}") }
        }
    }

    /** Number of entries known after loading the persisted blob (tests/diagnostics). */
    fun size(): Int = synchronized(lock) {
        ensureLoadedLocked()
        entries.size
    }

    private fun write(sourceName: String, entry: FilterOptionsCacheEntry, now: Long) {
        synchronized(lock) {
            ensureLoadedLocked()
            entries[sourceName] = entry
            pruneLocked(now)
            persistLocked()
        }
    }

    private fun isExpired(entry: FilterOptionsCacheEntry, now: Long, ttlMs: Long): Boolean =
        ttlMs > 0L && now - entry.savedAt > ttlMs

    private fun ensureLoadedLocked() {
        if (loaded) return
        loaded = true
        val raw = runCatching { loadRaw() }.getOrNull()
        if (raw.isNullOrBlank()) return
        val parsed = runCatching { json.decodeFromString(serializer, raw) }.getOrNull() ?: return
        for ((name, entry) in parsed) {
            if (name.isNotBlank() && entry.savedAt > 0L) entries[name] = entry
        }
    }

    /** Bounds memory/JSON growth: drops expired negatives first, then the oldest entries. */
    private fun pruneLocked(now: Long) {
        if (entries.size <= MAX_ENTRIES) return
        val iterator = entries.entries.iterator()
        while (entries.size > MAX_ENTRIES && iterator.hasNext()) {
            val entry = iterator.next().value
            if (!entry.ok && isExpired(entry, now, negativeTtlMs)) iterator.remove()
        }
        if (entries.size <= MAX_ENTRIES) return
        val byAge = entries.entries.sortedBy { it.value.savedAt }
        for (oldest in byAge) {
            if (entries.size <= MAX_ENTRIES) break
            entries.remove(oldest.key)
        }
    }

    private fun persistLocked() {
        val encoded = runCatching { json.encodeToString(serializer, entries.toMap()) }.getOrNull() ?: return
        runCatching { saveRaw(encoded) }
    }

    internal companion object {
        const val POSITIVE_TTL_MS: Long = 7L * 24 * 60 * 60 * 1000

        /**
         * Short-lived negative entry after a failed/timed-out fetch. Kept short on purpose: a transient timeout on
         * a cold search must not disable native tag filtering for that source for hours (local verification still
         * works in the meantime; explicit `filterOptions()` bypasses negative entries immediately).
         */
        const val NEGATIVE_TTL_MS: Long = 30L * 60 * 1000
        const val MAX_ENTRIES: Int = 512
        const val PREFS_NAME: String = "mangalume_filter_options"
        const val PREFS_KEY: String = "filter_options_v1"

        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
        private val serializer = MapSerializer(String.serializer(), FilterOptionsCacheEntry.serializer())
    }
}
