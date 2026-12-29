package com.mangalume.reader

import com.mangalume.reader.sources.SourceDto
import com.mangalume.reader.sources.TitleDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM tests for the search source-selection, round-robin and catalog/live merge helpers used by
 * [SearchCoordinator]. No Android framework code, no coroutines and no native core are involved.
 */
class SearchCoordinatorSelectionTest {

    private fun src(
        id: String,
        locale: String = "en",
        adult: Boolean = false,
        broken: Boolean = false,
    ) = SourceDto(
        id = id,
        name = id,
        title = id,
        locale = locale,
        contentType = if (adult) "HENTAI" else "MANGA",
        isBroken = broken,
        isAdult = adult,
    )

    private fun title(id: String, sourceId: String = "S") = TitleDto(
        key = "$sourceId:$id",
        sourceId = sourceId,
        sourceName = sourceId,
        title = id,
    )

    @Test
    fun allScopeSkipsUnhealthyAndBrokenSourcesAndCountsSkipped() {
        val candidates = listOf(
            src("SEIMANGA", "ru"),
            src("MANGABUFF", "ru"),
            src("MANGAPILL", "en"),
            src("MANGADOTNET", "en"),
            src("BROKEN_RU", "ru", broken = true),
        )
        val healthy = setOf("SEIMANGA", "MANGAPILL")
        val selection = selectSourcesForSearch(
            candidates = candidates,
            pinnedIds = setOf("MANGAPILL"),
            scope = SearchScope.ALL,
            isSearchable = { it in healthy },
        )
        // RU first, then pinned non-RU.
        assertEquals(listOf("SEIMANGA", "MANGAPILL"), selection.attempted.map { it.id })
        assertEquals(3, selection.skipped) // 2 unhealthy + 1 broken
        assertEquals("Все проверенные", SearchScope.ALL.label)
    }

    @Test
    fun allScopeOrdersRussianThenPinnedThenRest() {
        val candidates = listOf(
            src("E1", "en"),
            src("P1", "en"),
            src("R1", "ru"),
            src("P2", "en"),
            src("R2", "ru"),
        )
        val selection = selectSourcesForSearch(
            candidates = candidates,
            pinnedIds = setOf("P1", "P2", "R2"),
            scope = SearchScope.ALL,
            isSearchable = { true },
        )
        assertEquals(listOf("R1", "R2", "P1", "P2", "E1"), selection.attempted.map { it.id })
        assertEquals(0, selection.skipped)
    }

    @Test
    fun allScopeCapsAttemptedSourcesAndCountsOverflowAsSkipped() {
        val candidates = (0 until 5).map { src("RU_$it", "ru") } + (0 until 95).map { src("EN_$it", "en") }
        val pinned = setOf("EN_0", "EN_1")
        val selection = selectSourcesForSearch(
            candidates = candidates,
            pinnedIds = pinned,
            scope = SearchScope.ALL,
            isSearchable = { true },
            maxAll = 80,
        )
        assertEquals(80, selection.attempted.size)
        assertEquals(20, selection.skipped)
        assertEquals(
            listOf("RU_0", "RU_1", "RU_2", "RU_3", "RU_4", "EN_0", "EN_1", "EN_2"),
            selection.attempted.take(8).map { it.id },
        )

        val tiny = selectSourcesForSearch(
            candidates = candidates,
            pinnedIds = pinned,
            scope = SearchScope.ALL,
            isSearchable = { true },
            maxAll = 6,
        )
        assertEquals(listOf("RU_0", "RU_1", "RU_2", "RU_3", "RU_4", "EN_0"), tiny.attempted.map { it.id })
        assertEquals(94, tiny.skipped)

        val noneHealthy = selectSourcesForSearch(
            candidates = candidates.take(3) + src("BROKEN", "ru", broken = true),
            pinnedIds = emptySet(),
            scope = SearchScope.ALL,
            isSearchable = { false },
            maxAll = 80,
        )
        assertTrue(noneHealthy.attempted.isEmpty())
        assertEquals(4, noneHealthy.skipped)
    }

    @Test
    fun pinnedScopeAttemptsEveryPinnedSourceEvenWhenUnhealthy() {
        val candidates = listOf(
            src("MANGAPILL", "en"),
            src("MANGABUFF", "ru"),
            src("SEIMANGA", "ru"),
        )
        val selection = selectSourcesForSearch(
            candidates = candidates,
            pinnedIds = setOf("MANGAPILL", "MANGABUFF", "SEIMANGA"),
            scope = SearchScope.PINNED,
            isSearchable = { false },
            maxAll = 1, // pinned scope ignores the cap
        )
        assertEquals(listOf("MANGABUFF", "SEIMANGA", "MANGAPILL"), selection.attempted.map { it.id })
        assertEquals(0, selection.skipped)
    }

    @Test
    fun mergeCatalogAndLiveKeepsCatalogFirstAndDedupes() {
        val a = title("a")
        val bCatalog = title("b")
        val bLive = title("b").copy(title = "b-live")
        val c = title("c", "OTHER")
        val d = title("d", "OTHER")
        val merged = mergeCatalogAndLive(listOf(a, bCatalog), listOf(bLive, c, d), limit = 1000)
        assertEquals(listOf("S:a", "S:b", "OTHER:c", "OTHER:d"), merged.map { it.key })
        assertSame(bCatalog, merged[1])
        assertEquals("b", merged[1].title)
        assertEquals(listOf("S:a", "S:b"), mergeCatalogAndLive(listOf(a, bCatalog), listOf(c), limit = 2).map { it.key })
        assertEquals(listOf("S:a", "S:b", "OTHER:c"), mergeCatalogAndLive(listOf(a, bCatalog, c), listOf(d), limit = 3).map { it.key })
        assertTrue(mergeCatalogAndLive(emptyList(), emptyList()).isEmpty())
        assertEquals(listOf("OTHER:c"), mergeCatalogAndLive(emptyList(), listOf(c)).map { it.key })
    }

    @Test
    fun roundRobinLiveInterleavesSourcesAndDedupesByKey() {
        val a1 = title("a1", "S1")
        val a2 = title("a2", "S1")
        val a3 = title("a3", "S1")
        val b1 = title("b1", "S2")
        val b2 = title("b2", "S2")
        val results = mapOf("S1" to listOf(a1, a2, a3), "S2" to listOf(b1, b2), "S3" to emptyList())
        val live = roundRobinLiveItems(listOf("S1", "S2", "S3"), results, limit = 1000)
        assertEquals(listOf("S1:a1", "S2:b1", "S1:a2", "S2:b2", "S1:a3"), live.map { it.key })

        val limited = roundRobinLiveItems(listOf("S1", "S2"), results, limit = 3)
        assertEquals(listOf("S1:a1", "S2:b1", "S1:a2"), limited.map { it.key })

        // The same title key returned by two sources is kept once, from the first source in order.
        val dupA = title("same", "S1").copy(title = "from-s1")
        val dupB = dupA.copy(sourceId = "S2", sourceName = "S2", title = "from-s2")
        val other = title("other", "S2")
        val deduped = roundRobinLiveItems(
            listOf("S1", "S2"),
            mapOf("S1" to listOf(dupA), "S2" to listOf(dupB, other)),
            limit = 1000,
        )
        assertEquals(listOf("S1:same", "S2:other"), deduped.map { it.key })
        assertEquals("from-s1", deduped[0].title)

        assertTrue(roundRobinLiveItems(emptyList(), results).isEmpty())
        assertTrue(roundRobinLiveItems(listOf("S1"), emptyMap()).isEmpty())
    }

    @Test
    fun fanOutPolicyKeepsAllScopeWorstCaseWithinBudget() {
        val all = searchFanOutPolicy(SearchScope.ALL, discover = false)
        assertEquals(8, all.concurrency)
        assertEquals(15_000L, all.perSourceTimeoutMs)
        assertEquals(40_000L, all.budgetMs)
        assertEquals(1, all.maxPages)
        // 16 sources = two 15 s waves = 30 s worst case, inside the 40 s budget.
        assertEquals(2, all.waves(16))
        assertEquals(30_000L, all.worstCaseMs(16))
        assertTrue(all.worstCaseMs(16) <= all.budgetMs)
        assertEquals(0, all.waves(0))
        assertEquals(10, all.waves(80))

        // Discover (no query, no constrained filter) is single-page in every scope.
        assertEquals(1, searchFanOutPolicy(SearchScope.PINNED, discover = true).maxPages)
        assertEquals(1, searchFanOutPolicy(SearchScope.ALL, discover = true).maxPages)

        val pinned = searchFanOutPolicy(SearchScope.PINNED, discover = false)
        assertEquals(5, pinned.concurrency)
        assertEquals(15_000L, pinned.perSourceTimeoutMs)
        assertEquals(40_000L, pinned.budgetMs)
        assertEquals(4, pinned.maxPages)
        assertEquals(1, pinned.waves(4))
        assertTrue(pinned.worstCaseMs(4) <= pinned.budgetMs)
    }

    @Test
    fun timeoutClassificationSeparatesSoftTimeoutsFromHardErrors() {
        assertTrue(isTimeoutFailure(wasTimeout = true, message = null))
        assertTrue(isTimeoutFailure(wasTimeout = false, message = "Источник не ответил вовремя (таймаут)"))
        assertTrue(isTimeoutFailure(wasTimeout = false, message = "Источник «SEIMANGA»: источник не ответил вовремя"))
        assertTrue(isTimeoutFailure(wasTimeout = false, message = "java.net.SocketTimeoutException: timeout"))
        assertTrue(isTimeoutFailure(wasTimeout = false, message = "Request timed out"))
        assertTrue(isTimeoutFailure(wasTimeout = false, message = "TIMEOUT"))
        assertTrue(isTimeoutFailure(wasTimeout = false, message = "Превышен таймаут источника"))
        assertTrue(!isTimeoutFailure(wasTimeout = false, message = "Источник «X»: сайт источника временно недоступен"))
        assertTrue(!isTimeoutFailure(wasTimeout = false, message = "Источник «X»: домен источника недоступен (проверьте сеть)"))
        assertTrue(!isTimeoutFailure(wasTimeout = false, message = "Источник «X»: сайт временно блокирует запросы (403)"))
        assertTrue(!isTimeoutFailure(wasTimeout = false, message = null))
    }
}
