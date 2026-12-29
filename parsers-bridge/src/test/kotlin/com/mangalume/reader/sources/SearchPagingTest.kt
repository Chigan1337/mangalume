package com.mangalume.reader.sources

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Fast offline unit tests for the v0.3.0 adaptive paging helper and tag alias matching. */
class SearchPagingTest {

    @Test
    fun adaptiveOffsetsFollowReturnedPageSizes() {
        val paging = SearchPaging()
        // 50-item source (Grouple): offsets 0, 50, 100... instead of fixed 0, 20, 40.
        assertEquals(0, paging.offsetFor("SEIMANGA", "sig", 0))
        assertFalse(paging.record("SEIMANGA", "sig", 0, 0, keys(0, 50)))
        assertEquals(50, paging.offsetFor("SEIMANGA", "sig", 1))
        assertFalse(paging.record("SEIMANGA", "sig", 1, 50, keys(50, 100)))
        assertEquals(100, paging.offsetFor("SEIMANGA", "sig", 2))
        assertFalse(paging.record("SEIMANGA", "sig", 2, 100, keys(100, 150)))
        assertEquals(150, paging.offsetFor("SEIMANGA", "sig", 3))
    }

    @Test
    fun variableLastPageSizeAndEmptyPage() {
        val paging = SearchPaging()
        assertEquals(0, paging.offsetFor("SELFMANGA", "ecchi", 0))
        assertFalse(paging.record("SELFMANGA", "ecchi", 0, 0, keys(0, 50)))
        assertEquals(50, paging.offsetFor("SELFMANGA", "ecchi", 1))
        assertFalse(paging.record("SELFMANGA", "ecchi", 1, 50, keys(50, 70))) // short page: 20 items
        assertEquals(70, paging.offsetFor("SELFMANGA", "ecchi", 2))
        // Empty page: offset does not move, recording is not a "repeat".
        assertFalse(paging.record("SELFMANGA", "ecchi", 2, 70, emptyList()))
        assertEquals(70, paging.offsetFor("SELFMANGA", "ecchi", 3))
        assertEquals(0, paging.lastPageSize("SELFMANGA", "ecchi"))
    }

    @Test
    fun pageZeroAlwaysRestartsAndResetsSession() {
        val paging = SearchPaging()
        paging.offsetFor("MANGACHAN", "sig", 0)
        paging.record("MANGACHAN", "sig", 0, 0, keys(0, 20))
        paging.record("MANGACHAN", "sig", 1, 20, keys(20, 40))
        assertEquals(40, paging.offsetFor("MANGACHAN", "sig", 2))
        // New search / retry from page 0: offset 0 again, old seen keys forgotten.
        assertEquals(0, paging.offsetFor("MANGACHAN", "sig", 0))
        assertFalse(paging.record("MANGACHAN", "sig", 0, 0, keys(0, 20)))
        assertEquals(20, paging.offsetFor("MANGACHAN", "sig", 1))
        // Re-requesting the last page returns the same offset.
        assertEquals(20, paging.offsetFor("MANGACHAN", "sig", 1))
    }

    @Test
    fun signaturesAreIndependent() {
        val paging = SearchPaging()
        paging.record("MANGACHAN", "popular", 0, 0, keys(0, 20))
        assertEquals(20, paging.offsetFor("MANGACHAN", "popular", 1))
        // Another filter/query starts its own session; page 0 of "tags" does not clobber "popular".
        assertEquals(0, paging.offsetFor("MANGACHAN", "tags", 0))
        paging.record("MANGACHAN", "tags", 0, 0, keys(0, 20))
        assertEquals(20, paging.offsetFor("MANGACHAN", "popular", 1))
        assertEquals(20, paging.offsetFor("MANGACHAN", "tags", 1))
        // Same signature on another source is independent too (unknown session -> fallback page * 20).
        assertEquals(20, paging.offsetFor("REMANGA", "popular", 1))
    }

    @Test
    fun unknownSessionFallsBackToLegacyStep() {
        val paging = SearchPaging()
        assertEquals(0, paging.offsetFor("COMX", "sig", 0))
        assertEquals(20, paging.offsetFor("COMX", "sig", 1))
        assertEquals(60, paging.offsetFor("COMX", "sig", 3))
        // Recording a non-sequential page starts tracking from there.
        assertFalse(paging.record("COMX", "sig", 3, 60, keys(30, 40)))
        assertEquals(70, paging.offsetFor("COMX", "sig", 4))
    }

    @Test
    fun repeatedPageIsDetectedWhenAllKeysWereSeenBefore() {
        val paging = SearchPaging()
        assertFalse(paging.record("MANGABUFF", "popular", 0, 0, keys(0, 58)))
        // MANGABUFF-style: page 2 returns the same 58 keys (in a different order, with duplicates).
        val repeatedKeys = keys(0, 29) + keys(0, 29) // 60 items, only previously seen keys
        assertTrue(paging.record("MANGABUFF", "popular", 1, 60, repeatedKeys))
        // A page with at least one new key is not treated as a repeat.
        assertFalse(paging.record("MANGABUFF", "popular", 2, 120, keys(0, 20) + listOf("MANGABUFF:999")))
        // Overlapping page (some old, some new) is fine.
        val paging2 = SearchPaging()
        assertFalse(paging2.record("X", "s", 0, 0, keys(0, 30)))
        assertFalse(paging2.record("X", "s", 1, 30, keys(15, 45)))
        // Next offset advances by the full returned item count (30), not by the number of new keys (15).
        assertEquals(60, paging2.offsetFor("X", "s", 2))
    }

    @Test
    fun resetAndClear() {
        val paging = SearchPaging(maxSessions = 4)
        paging.record("A", "s1", 0, 0, keys(0, 10))
        paging.record("A", "s2", 0, 0, keys(0, 10))
        paging.record("B", "s1", 0, 0, keys(0, 10))
        paging.reset("A", "s1")
        assertEquals(20, paging.offsetFor("A", "s1", 1)) // fallback again
        assertEquals(10, paging.offsetFor("A", "s2", 1))
        paging.reset("A")
        assertEquals(20, paging.offsetFor("A", "s2", 1))
        assertEquals(10, paging.offsetFor("B", "s1", 1))
        paging.clear()
        assertEquals(20, paging.offsetFor("B", "s1", 1))
    }

    @Test
    fun tagAliasMatchingNormalizesCyrillicAndYo() {
        val tags = listOf(
            RawTagDto(key = "этти", title = "Этти"),
            RawTagDto(key = "isekai", title = "Исэкай"),
            RawTagDto(key = "g:36", title = "Фэнтези"),
            RawTagDto(key = "", title = "Сёдзё"),
            RawTagDto(key = "40", title = "Этти"),
        )
        assertEquals("этти", findTagForAliases(listOf("Ecchi", "Этти", "Эчи"), tags)?.key)
        // SEIMANGA uses the "Исэкай" spelling in the title but keeps the latin "isekai" key.
        assertEquals("isekai", findTagForAliases(listOf("Isekai", "Исекай", "Исэкай"), tags)?.key)
        assertEquals("g:36", findTagForAliases(listOf("Fantasy", "Фентези", "Фэнтези"), tags)?.key)
        // normalizeTagText lowercases and folds ё -> е, so "Сёдзё" matches both spellings.
        assertEquals("", findTagForAliases(listOf("Седзе"), tags)?.key)
        // Earlier aliases win: "Этти" maps to the first native tag with that normalized title.
        assertEquals("этти", findTagForAliases(listOf("Этти", "Ecchi"), tags)?.key)
        assertNull(findTagForAliases(listOf("Несуществующий тег"), tags))
        assertNull(findTagForAliases(emptyList(), tags))
    }

    @Test
    fun mergeNativeTagsAddsOnlyMissingTags() {
        val existing = listOf(RawTagDto(key = "комедия", title = "Комедия"), RawTagDto(key = "этти", title = "Этти"))
        val merged = mergeNativeTags(
            existing,
            listOf(RawTagDto(key = "Этти", title = "Этти"), RawTagDto(key = "isekai", title = "Исэкай")),
        )
        assertEquals(listOf("Комедия", "Этти", "Исэкай"), merged.map { it.title })
        // Idempotent.
        assertEquals(merged, mergeNativeTags(merged, listOf(RawTagDto(key = "isekai", title = "Исекай"))))
        assertEquals(existing, mergeNativeTags(existing, emptyList()))
    }

    private fun keys(start: Int, endExclusive: Int): List<String> = (start until endExclusive).map { "S:$it" }
}
