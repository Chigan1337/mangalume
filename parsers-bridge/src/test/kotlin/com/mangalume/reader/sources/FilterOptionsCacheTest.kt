package com.mangalume.reader.sources

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM tests for [FilterOptionsCache] (persisted filter-options cache used by the live search hot path) and
 * the parser HTTP / filter-options timeout policy constants.
 */
class FilterOptionsCacheTest {

    private class FakeStorage(var raw: String? = null) {
        var writes: Int = 0
        fun load(): String? = raw
        fun save(value: String) {
            writes++
            raw = value
        }
    }

    private val options = FilterOptionsDto(
        tags = listOf(RawTagDto(key = "g:42", title = "Р­СЂРѕС‚РёРєР°"), RawTagDto(key = "g:7", title = "Р¤СЌРЅС‚РµР·Рё")),
        states = listOf("ONGOING", "FINISHED"),
        contentRatings = listOf("SAFE", "ADULT"),
        contentTypes = listOf("MANGA"),
        demographics = listOf("SEINEN"),
        sortOrders = listOf("POPULARITY", "NEWEST"),
    )

    @Test
    fun positiveEntryPersistsAcrossInstances() {
        val storage = FakeStorage()
        val first = FilterOptionsCache(storage::load, storage::save, clock = { 1_000L })
        assertNull(first.get("SEIMANGA"))
        first.putSuccess("SEIMANGA", options)
        assertTrue(storage.writes >= 1)
        assertNotNull(storage.raw)

        // A new process / new facade instance loads the persisted tags without any network call.
        val second = FilterOptionsCache(storage::load, storage::save, clock = { 1_000L + 60_000L })
        val restored = requireNotNull(second.get("SEIMANGA"))
        assertTrue(restored.ok)
        assertEquals(options, restored.options)
        assertEquals("Р­СЂРѕС‚РёРєР°", restored.options.tags.first().title)
        assertEquals("g:42", restored.options.tags.first().key)
        assertEquals(1, second.size())
        // Unknown sources are a miss and must not be invented.
        assertNull(second.get("MANGADEX"))
    }

    @Test
    fun stalePositiveIsUsedForSearchButNullForExplicitRefresh() {
        val storage = FakeStorage()
        var now = 5_000L
        val cache = FilterOptionsCache(storage::load, storage::save, clock = { now })
        cache.putSuccess("READMANGA_RU", options)

        // Fresh: both search and explicit refresh paths use it.
        now += FilterOptionsCache.POSITIVE_TTL_MS
        assertNotNull(cache.get("READMANGA_RU", acceptStalePositive = false))
        assertNotNull(cache.get("READMANGA_RU", acceptStalePositive = true))

        // One millisecond past the positive TTL: search still uses stale tags (no network on the hot path),
        // explicit filterOptions() may refresh.
        now += 1
        assertNull(cache.get("READMANGA_RU", acceptStalePositive = false))
        val stale = requireNotNull(cache.get("READMANGA_RU", acceptStalePositive = true))
        assertEquals(options, stale.options)
    }

    @Test
    fun negativeEntryIsHonoredForItsTtlAndNeverDowngradesPositive() {
        val storage = FakeStorage()
        var now = 10_000L
        val cache = FilterOptionsCache(storage::load, storage::save, clock = { now })
        val degraded = FilterOptionsDto(sortOrders = listOf("POPULARITY"))

        cache.putFailure("COMX", degraded)
        val cached = requireNotNull(cache.get("COMX"))
        assertFalse(cached.ok)
        assertEquals(degraded, cached.options)

        // Persisted negative entry survives a restart within its TTL.
        val restored = FilterOptionsCache(storage::load, storage::save, clock = { now })
        val restoredEntry = requireNotNull(restored.get("COMX"))
        assertFalse(restoredEntry.ok)

        // After the negative TTL the entry expires and the caller may retry the fetch.
        now += FilterOptionsCache.NEGATIVE_TTL_MS + 1
        assertNull(cache.get("COMX"))

        // A later success upgrades the entry; a failure must never downgrade that good entry.
        cache.putSuccess("COMX", options)
        cache.putFailure("COMX", degraded)
        val good = requireNotNull(cache.get("COMX"))
        assertTrue(good.ok)
        assertEquals(options, good.options)
    }

    @Test
    fun corruptOrThrowingStorageNeverCrashes() {
        val corrupt = FakeStorage("{not-json")
        val fromCorrupt = FilterOptionsCache(corrupt::load, corrupt::save, clock = { 1_000L })
        assertNull(fromCorrupt.get("SEIMANGA"))
        fromCorrupt.putSuccess("SEIMANGA", options)
        assertNotNull(fromCorrupt.get("SEIMANGA"))

        val throwingLoad = FilterOptionsCache(
            loadRaw = { throw IllegalStateException("disk") },
            saveRaw = { throw IllegalStateException("disk") },
            clock = { 1_000L },
        )
        assertNull(throwingLoad.get("SEIMANGA"))
        throwingLoad.putSuccess("SEIMANGA", options)
        assertNotNull(throwingLoad.get("SEIMANGA"))

        // clearMemory() drops process memory but reloads the persisted blob on the next access.
        val storage = FakeStorage()
        val cache = FilterOptionsCache(storage::load, storage::save, clock = { 1_000L })
        cache.putSuccess("SEIMANGA", options)
        cache.clearMemory()
        assertNotNull(cache.get("SEIMANGA"))
        cache.clearAll()
        assertNull(cache.get("SEIMANGA"))
        assertEquals(0, cache.size())
    }

    @Test
    fun entryCountIsBoundedAndOldestArePruned() {
        var now = 1_000L
        val storage = FakeStorage()
        val cache = FilterOptionsCache(storage::load, storage::save, clock = { now })
        val total = FilterOptionsCache.MAX_ENTRIES + 20
        for (i in 0 until total) {
            now += 1
            cache.putSuccess("S$i", FilterOptionsDto(sortOrders = listOf("POPULARITY")))
        }
        assertEquals(FilterOptionsCache.MAX_ENTRIES, cache.size())
        // Oldest entries were evicted, newest ones remain.
        assertNull(cache.get("S0"))
        assertNotNull(cache.get("S${total - 1}"))
    }

    @Test
    fun parserHttpTimeoutsFailBeforeSearchSourceTimeoutAndImagesStayGenerous() {
        // Parser/API calls must fail fast, inside the coordinator's 15 s per-source timeout.
        assertTrue(KotatsuSourcesFacade.PARSER_CONNECT_TIMEOUT_MS in 1_000L..8_000L)
        assertTrue(KotatsuSourcesFacade.PARSER_READ_TIMEOUT_MS in 5_000L..12_000L)
        assertTrue(KotatsuSourcesFacade.PARSER_CALL_TIMEOUT_MS < 15_000L)
        assertTrue(KotatsuSourcesFacade.PARSER_CALL_TIMEOUT_MS >= KotatsuSourcesFacade.PARSER_READ_TIMEOUT_MS)
        assertTrue(KotatsuSourcesFacade.PARSER_READ_TIMEOUT_MS >= KotatsuSourcesFacade.PARSER_CONNECT_TIMEOUT_MS)
        // Cold filter-options fetch on the search hot path must leave most of the per-source timeout for the list.
        assertTrue(
            KotatsuSourcesFacade.FILTER_OPTIONS_SEARCH_TIMEOUT_MS + KotatsuSourcesFacade.PARSER_READ_TIMEOUT_MS <= 15_000L,
        )
        assertTrue(
            KotatsuSourcesFacade.FILTER_OPTIONS_EXPLICIT_TIMEOUT_MS > KotatsuSourcesFacade.FILTER_OPTIONS_SEARCH_TIMEOUT_MS,
        )
        // Images keep generous timeouts.
        assertTrue(KotatsuSourcesFacade.IMAGE_CONNECT_TIMEOUT_MS >= 10_000L)
        assertTrue(KotatsuSourcesFacade.IMAGE_READ_TIMEOUT_MS >= 30_000L)
        assertTrue(KotatsuSourcesFacade.IMAGE_CALL_TIMEOUT_MS >= 45_000L)
    }
}
