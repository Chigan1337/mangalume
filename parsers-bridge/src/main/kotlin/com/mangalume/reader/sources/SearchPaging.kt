package com.mangalume.reader.sources

/**
 * Pure-Kotlin offset bookkeeping for deep paging over Kotatsu parsers.
 *
 * Why this exists: `MangaParser.getList(offset, order, filter)` takes an *item offset*, but parsers disagree on how
 * many items a page really contains (SEIMANGA / READMANGA_RU / SELFMANGA return 50 per `/list?offset=N` call,
 * MANGABUFF 60, MANGACHAN 20, some PagedMangaParser sources 24/30/40...) and PagedMangaParser maps offset to a page
 * number. Stepping by a hard-coded 20 repeats 30 of 50 items on a 50-item source and can skip items whenever the
 * parser's own page size differs. The reliable rule is *adaptive* stepping: after a call at offset X that returned N
 * items, the next page is requested at offset X + N. For PagedMangaParser the upstream Paginator even registers
 * `pages[X + N] = page + 1` in `onListReceived`, so the cached mapping is used automatically when the same parser
 * instance serves the same request signature (see [KotatsuSourcesFacade]'s per-signature parser pool).
 *
 * Sessions are keyed by `sourceName` + a caller-built request signature, so interleaved searches ("магия" vs
 * "любовь", popular vs newest) do not clobber each other's progress.
 *
 * Not thread-safe for concurrent pages of the same signature (two simultaneous page-1 calls read the same offset),
 * which is harmless: both fetch the same page. All state access is synchronized.
 */
internal class SearchPaging(
    private val maxSessions: Int = 512,
    private val fallbackStep: Int = DEFAULT_PAGE_OFFSET_STEP,
) {
    internal class Session {
        var nextOffset: Int = 0
        var lastOffset: Int = 0
        var lastPage: Int = -1
        val seenKeys: MutableSet<String> = HashSet()
    }

    private val lock = Any()
    private val sessions = object : LinkedHashMap<String, Session>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Session>?): Boolean =
            size > maxSessions
    }

    /**
     * Returns the item offset to pass to `parser.getList(offset = ...)` for [page] (0-based) of the request
     * identified by [sourceName] + [signature].
     *
     * - page 0 always starts at offset 0 and resets the session;
     * - the next sequential page gets `previousOffset + returnedItemCount`;
     * - re-requesting the last page returns the same offset;
     * - an unknown session for page > 0 (e.g. process restart) falls back to `page * 20` (old behaviour).
     */
    fun offsetFor(sourceName: String, signature: String, page: Int): Int = synchronized(lock) {
        if (page <= 0) return 0
        val session = sessions[sessionKey(sourceName, signature)]
            ?: return page.coerceAtMost(MAX_FALLBACK_PAGE) * fallbackStep
        when (page) {
            session.lastPage + 1 -> session.nextOffset
            session.lastPage -> session.lastOffset
            else -> page.coerceAtMost(MAX_FALLBACK_PAGE) * fallbackStep
        }
    }

    /**
     * Records a fetched page (call after `getList` returned [keys], one key per returned item in order).
     * [offset] is the offset that was passed to the parser, [keys].size is the real page size reported by the source.
     *
     * Returns true when the page is non-empty but *every* key was already seen earlier in this paging session:
     * the source ignored the offset and started repeating itself (or we walked past the end into a repeated tail),
     * so callers should treat the list as finished (the facade returns an empty page with `hasMore = false`).
     */
    fun record(
        sourceName: String,
        signature: String,
        page: Int,
        offset: Int,
        keys: List<String>,
    ): Boolean = synchronized(lock) {
        val key = sessionKey(sourceName, signature)
        val distinct = keys.asSequence().filter { it.isNotEmpty() }.toSet()
        if (page <= 0) {
            val fresh = Session().also { sessions[key] = it }
            fresh.lastPage = 0
            fresh.lastOffset = offset
            fresh.nextOffset = offset + keys.size
            if (fresh.seenKeys.size + distinct.size <= MAX_SEEN_KEYS) fresh.seenKeys.addAll(distinct)
            return false
        }
        val session = sessions.getOrPut(key) { Session() }
        val repeated = distinct.isNotEmpty() && session.seenKeys.containsAll(distinct)
        if (page > session.lastPage || session.lastPage < 0) {
            if (session.lastPage + 1 == page || session.lastPage < 0) {
                session.nextOffset = offset + keys.size
            }
            session.lastPage = page
            session.lastOffset = offset
            if (session.seenKeys.size < MAX_SEEN_KEYS) {
                for (item in distinct) {
                    if (session.seenKeys.size >= MAX_SEEN_KEYS) break
                    session.seenKeys.add(item)
                }
            }
        }
        repeated
    }

    /** Number of items the source reported on the last recorded page of this session (0 when unknown). */
    fun lastPageSize(sourceName: String, signature: String): Int = synchronized(lock) {
        val session = sessions[sessionKey(sourceName, signature)] ?: return 0
        if (session.lastPage < 0) 0 else (session.nextOffset - session.lastOffset).coerceAtLeast(0)
    }

    fun reset(sourceName: String, signature: String? = null) {
        synchronized(lock) {
            if (signature == null) {
                sessions.keys.removeAll { it.startsWith("$sourceName#") }
            } else {
                sessions.remove(sessionKey(sourceName, signature))
            }
        }
    }

    fun clear() {
        synchronized(lock) { sessions.clear() }
    }

    private fun sessionKey(sourceName: String, signature: String): String = "$sourceName#$signature"

    internal companion object {
        const val DEFAULT_PAGE_OFFSET_STEP = 20
        private const val MAX_SEEN_KEYS = 6000
        private const val MAX_FALLBACK_PAGE = 2000
    }
}
