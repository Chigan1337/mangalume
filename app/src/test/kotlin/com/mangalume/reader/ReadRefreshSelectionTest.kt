package com.mangalume.reader

import com.mangalume.reader.sources.SourceDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM tests for [selectReadRefreshSources], the startup read-source refresh selection helper
 * (history-order, dedupe, enabled/healthy/adult filters, cap). No Android framework is involved.
 */
class ReadRefreshSelectionTest {

    private fun src(id: String, adult: Boolean = false, broken: Boolean = false) = SourceDto(
        id = id,
        name = id,
        title = id,
        locale = "ru",
        contentType = if (adult) "HENTAI" else "MANGA",
        isBroken = broken,
        isAdult = adult,
    )

    private fun ids(list: List<SourceDto>): List<String> = list.map { it.id }

    @Test
    fun keepsHistoryOrderDedupesAndAppliesAllFilters() {
        val sources = listOf(
            src("A"), src("B"), src("C"), src("D"), src("ADULT", adult = true),
            src("BROKEN", broken = true), src("OFF"), src("UNHEALTHY"),
        )
        val history = listOf("C", "A", "MISSING", "C", "ADULT", "BROKEN", "OFF", "UNHEALTHY", "B", "D")
        val enabled = setOf("A", "B", "C", "D", "ADULT", "BROKEN", "UNHEALTHY")
        val selected = selectReadRefreshSources(
            historySourceIds = history,
            sources = sources,
            enabledIds = enabled,
            isHealthy = { it != "UNHEALTHY" },
            adultAllowed = { !it.isAdult },
        )
        assertEquals(listOf("C", "A", "B", "D"), ids(selected))
        assertTrue(selected.none { it.isAdult || it.isBroken })
    }

    @Test
    fun adultSourcesAreIncludedOnlyWhenAllowed() {
        val sources = listOf(src("C"), src("ADULT", adult = true), src("B"))
        val history = listOf("C", "ADULT", "B")
        val enabled = setOf("C", "ADULT", "B")
        val allowed = selectReadRefreshSources(history, sources, enabled, { true }, { true })
        assertEquals(listOf("C", "ADULT", "B"), ids(allowed))
        val disallowed = selectReadRefreshSources(history, sources, enabled, { true }, { !it.isAdult })
        assertEquals(listOf("C", "B"), ids(disallowed))
    }

    @Test
    fun capsAtMaxMostRecentDistinctSources() {
        val sources = (0 until 12).map { src("S$it") }
        val enabled = sources.map { it.id }.toSet()
        val history = listOf("S0", "S0", "S1") + (2 until 12).map { "S$it" }
        val selected = selectReadRefreshSources(history, sources, enabled, { true }, { true })
        assertEquals((0 until 8).map { "S$it" }, ids(selected))
        val limited = selectReadRefreshSources(history, sources, enabled, { true }, { true }, max = 3)
        assertEquals(listOf("S0", "S1", "S2"), ids(limited))
    }

    @Test
    fun emptyHistoryOrNoMatchesReturnsEmpty() {
        val sources = listOf(src("A"), src("B"))
        assertTrue(selectReadRefreshSources(emptyList(), sources, setOf("A", "B"), { true }, { true }).isEmpty())
        assertTrue(selectReadRefreshSources(listOf("X", "Y"), sources, setOf("A", "B"), { true }, { true }).isEmpty())
        assertTrue(selectReadRefreshSources(listOf("A"), sources, emptySet(), { true }, { true }).isEmpty())
        assertTrue(selectReadRefreshSources(listOf("A"), emptyList(), setOf("A"), { true }, { true }).isEmpty())
        assertTrue(selectReadRefreshSources(listOf("A"), sources, setOf("A"), { false }, { true }).isEmpty())
        assertTrue(selectReadRefreshSources(listOf("A"), sources, setOf("A"), { true }, { false }).isEmpty())
        assertTrue(selectReadRefreshSources(listOf("A"), sources, setOf("A"), { true }, { true }, max = 0).isEmpty())
        // Ids are trimmed before matching; a disabled source with the same id cannot sneak in.
        assertEquals(listOf("A"), ids(selectReadRefreshSources(listOf("  A  "), sources, setOf("A"), { true }, { true })))
        assertTrue(selectReadRefreshSources(listOf("  ", ""), sources, setOf("A", "B"), { true }, { true }).isEmpty())
    }
}
