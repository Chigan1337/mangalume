package com.mangalume.reader

import com.mangalume.reader.catalog.CatalogRefreshPlan
import com.mangalume.reader.catalog.planCatalogRefresh
import com.mangalume.reader.data.IndexSourceStateDto
import com.mangalume.reader.sources.SourceDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM tests for the manual catalog refresh planning used by `CatalogIndexer.startRefreshOrFull`:
 * sources with a full index get a fast incremental newest-only refresh; sources without one (fresh install /
 * newly added source) get a full deep build in the same run; forceFull rebuilds everything deeply.
 */
class CatalogRefreshPlanTest {

    private fun src(id: String) = SourceDto(
        id = id,
        name = id,
        title = id,
        locale = "ru",
        contentType = "MANGA",
    )

    @Test
    fun existingCatalogRefreshesIndexedSourcesAndDeepIndexesNewOnes() {
        val sources = listOf(src("SEIMANGA"), src("READMANGA_RU"), src("REMANGA"), src("MANGACHAN"), src("MANGALIB"))
        val status = listOf(
            IndexSourceStateDto(sourceId = "SEIMANGA", lastFullAt = 1000L, indexedCount = 5000),
            // Only an incremental refresh exists for this one -> no full index -> deep build of just this source.
            IndexSourceStateDto(sourceId = "READMANGA_RU", lastFullAt = 0L, lastRefreshAt = 2000L, indexedCount = 120),
            // RE MANGA/MANGACHAN have full indexes; MANGALIB is a newly added source without any row -> deep.
            IndexSourceStateDto(sourceId = "REMANGA", lastFullAt = 1000L, indexedCount = 1300),
            IndexSourceStateDto(sourceId = "MANGACHAN", lastFullAt = 1000L, indexedCount = 2000),
            // Not selected at all (e.g. English source from another language filter).
            IndexSourceStateDto(sourceId = "MANGAPILL", lastFullAt = 1500L, indexedCount = 900),
        )
        val plan = planCatalogRefresh(sources, status)
        assertEquals(listOf("READMANGA_RU", "MANGALIB"), plan.full.map { it.id })
        assertEquals(listOf("SEIMANGA", "REMANGA", "MANGACHAN"), plan.refresh.map { it.id })
        assertFalse(plan.isRefreshOnly)
        assertFalse(plan.isEmpty)
    }

    @Test
    fun noSelectedSourceHasFullIndexFallsBackToDeepBuild() {
        val sources = listOf(src("SEIMANGA"), src("MANGACHAN"))
        // Fresh install: no metadata at all.
        val fresh = planCatalogRefresh(sources, emptyList())
        assertEquals(listOf("SEIMANGA", "MANGACHAN"), fresh.full.map { it.id })
        assertTrue(fresh.refresh.isEmpty())
        assertFalse(fresh.isRefreshOnly)

        // Only lastRefreshAt (incremental) exists, or a full index exists only for a non-selected source:
        // the selection itself is effectively empty → deep build.
        val refreshOnly = planCatalogRefresh(
            sources,
            listOf(IndexSourceStateDto(sourceId = "SEIMANGA", lastRefreshAt = 100L, indexedCount = 40)),
        )
        assertEquals(2, refreshOnly.full.size)
        assertTrue(refreshOnly.refresh.isEmpty())

        val otherLanguageIndexed = planCatalogRefresh(
            sources,
            listOf(IndexSourceStateDto(sourceId = "MANGAPILL", lastFullAt = 100L, indexedCount = 900)),
        )
        assertEquals(listOf("SEIMANGA", "MANGACHAN"), otherLanguageIndexed.full.map { it.id })
        assertTrue(otherLanguageIndexed.refresh.isEmpty())
    }

    @Test
    fun forceFullRebuildsEverythingDeeply() {
        val sources = listOf(src("SEIMANGA"), src("MANGACHAN"))
        val status = sources.map { IndexSourceStateDto(sourceId = it.id, lastFullAt = 10L) }
        val incremental = planCatalogRefresh(sources, status)
        assertTrue(incremental.isRefreshOnly)

        val forced = planCatalogRefresh(sources, status, forceFull = true)
        assertEquals(listOf("SEIMANGA", "MANGACHAN"), forced.full.map { it.id })
        assertTrue(forced.refresh.isEmpty())
        assertFalse(forced.isRefreshOnly)
    }

    @Test
    fun blankIdsMatchByNameAndEmptyInputIsEmpty() {
        val sources = listOf(
            SourceDto(id = "", name = "ZENMANGA", title = "ZENMANGA", locale = "ru", contentType = "MANGA"),
            src("REMANGA"),
        )
        // Blank ids use source.name, exactly like the indexer's indexMark key: ZENMANGA is indexed (refresh),
        // REMANGA has no full index yet (deep build in the same run).
        val keyed = planCatalogRefresh(sources, listOf(IndexSourceStateDto(sourceId = "ZENMANGA", lastFullAt = 5L)))
        assertEquals(listOf("ZENMANGA"), keyed.refresh.map { it.name.ifBlank { it.id } })
        assertEquals(listOf("REMANGA"), keyed.full.map { it.name.ifBlank { it.id } })

        val empty = planCatalogRefresh(emptyList(), emptyList())
        assertEquals(CatalogRefreshPlan(), empty)
        assertTrue(empty.isEmpty)
        assertFalse(empty.isRefreshOnly)
    }
}
