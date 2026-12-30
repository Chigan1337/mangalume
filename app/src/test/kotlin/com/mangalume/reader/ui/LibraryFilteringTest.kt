package com.mangalume.reader.ui

import com.mangalume.reader.data.HistoryEntryDto
import com.mangalume.reader.sources.ChapterDto
import com.mangalume.reader.sources.TitleDto
import com.mangalume.reader.ui.screens.HistorySort
import com.mangalume.reader.ui.screens.LibraryFilter
import com.mangalume.reader.ui.screens.LibrarySort
import com.mangalume.reader.ui.screens.filterHistoryEntries
import com.mangalume.reader.ui.screens.filterLibraryTitles
import com.mangalume.reader.ui.screens.filterTitlesByCategory
import com.mangalume.reader.ui.screens.libraryTitleMatchesQuery
import com.mangalume.reader.ui.screens.normalizeLibraryQuery
import com.mangalume.reader.ui.screens.sortHistoryEntries
import com.mangalume.reader.ui.screens.sortLibraryTitles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure-JVM tests for the Library search/filter/sort helpers (no Compose or Android runtime). */
class LibraryFilteringTest {

    private fun title(
        key: String,
        name: String,
        alt: List<String> = emptyList(),
        rating: Float = 0f,
    ): TitleDto = TitleDto(
        key = key,
        sourceId = "src",
        sourceName = "Source",
        title = name,
        altTitles = alt,
        rating = rating,
    )

    private fun entry(
        key: String,
        name: String,
        alt: List<String> = emptyList(),
        readAt: Long = 0L,
    ): HistoryEntryDto = HistoryEntryDto(
        title = title(key, name, alt),
        chapter = ChapterDto(key = "ch_$key", id = "1", sourceId = "src", title = "Глава 1"),
        readAt = readAt,
    )

    private fun List<TitleDto>.keys(): List<String> = map { it.key }

    private fun List<HistoryEntryDto>.titleKeys(): List<String> = map { it.title.key }

    // ---------------------------------------------------------------- query matching

    @Test
    fun blankAndWhitespaceOnlyQueryMatchesEverything() {
        assertTrue(libraryTitleMatchesQuery("Любой тайтл", listOf("Any title"), ""))
        assertTrue(libraryTitleMatchesQuery("Любой тайтл", listOf("Any title"), "   "))
        assertTrue(libraryTitleMatchesQuery("Любой тайтл", emptyList(), "\t\n "))
        assertTrue(libraryTitleMatchesQuery("", emptyList(), "   "))
    }

    @Test
    fun cyrillicQueryIsCaseInsensitive() {
        assertTrue(libraryTitleMatchesQuery("Магическая битва", emptyList(), "МАГИЧЕСКАЯ"))
        assertTrue(libraryTitleMatchesQuery("Магическая битва", emptyList(), "битва"))
        assertTrue(libraryTitleMatchesQuery("Магическая битва", emptyList(), "ческая бит"))
        assertTrue(libraryTitleMatchesQuery("Магическая битва", emptyList(), "МаГиЧеСкАя БиТвА"))
        assertFalse(libraryTitleMatchesQuery("Магическая битва", emptyList(), "титанов"))
    }

    @Test
    fun yoLetterFoldsToEeInBothDirections() {
        assertTrue(libraryTitleMatchesQuery("Ёжик в тумане", emptyList(), "ежик"))
        assertTrue(libraryTitleMatchesQuery("Ежик в тумане", emptyList(), "ЁЖИК"))
        assertTrue(libraryTitleMatchesQuery("Сёдзё-ай", emptyList(), "седзе"))
        assertTrue(libraryTitleMatchesQuery("Седзе", listOf("Сёдзё"), "сёдзе"))
        assertTrue(libraryTitleMatchesQuery("Ёлка", listOf("Ёлочка"), "ЕЛОЧК"))
        assertFalse(libraryTitleMatchesQuery("Сёдзё", emptyList(), "седза"))
        assertEquals("ежик", normalizeLibraryQuery("  ЁЖИК  "))
        assertEquals("", normalizeLibraryQuery("   "))
    }

    @Test
    fun queryIsTrimmedAndAltTitlesAreSearched() {
        val alt = listOf("Demon Slayer", "Kimetsu no Yaiba")
        assertTrue(libraryTitleMatchesQuery("Клинок, рассекающий демонов", alt, "  demon  "))
        assertTrue(libraryTitleMatchesQuery("Клинок, рассекающий демонов", alt, "kimetsu"))
        assertTrue(libraryTitleMatchesQuery("Клинок, рассекающий демонов", alt, "  КЛИНОК "))
        assertFalse(libraryTitleMatchesQuery("Клинок, рассекающий демонов", alt, "bleach"))
        assertFalse(libraryTitleMatchesQuery("Клинок, рассекающий демонов", emptyList(), "demon"))
    }

    // ---------------------------------------------------------------- library filtering

    @Test
    fun filterLibraryTitlesByQueryKeepsOriginalOrder() {
        val titles = listOf(
            title("1", "Магическая битва"),
            title("2", "Атака титанов", alt = listOf("Shingeki no Kyojin")),
            title("3", "Берсерк"),
        )
        assertEquals(listOf("2"), filterLibraryTitles(titles, "shingeki").keys())
        assertEquals(listOf("1", "2", "3"), filterLibraryTitles(titles, "   ").keys())
        assertEquals(listOf("1", "2", "3"), filterLibraryTitles(titles, "").keys())
        assertTrue(filterLibraryTitles(titles, "такого нет").isEmpty())
    }

    @Test
    fun downloadedFilterCombinesWithQuery() {
        val titles = listOf(
            title("a", "Клинок, рассекающий демонов"),
            title("b", "Магическая битва"),
            title("c", "Атака титанов"),
        )
        val downloaded = setOf("a", "c")
        assertEquals(
            listOf("a", "c"),
            filterLibraryTitles(titles, "", LibraryFilter.DOWNLOADED, downloadedKeys = downloaded).keys(),
        )
        assertEquals(
            listOf("c"),
            filterLibraryTitles(titles, "АТАКА", LibraryFilter.DOWNLOADED, downloadedKeys = downloaded).keys(),
        )
        assertEquals(
            listOf("b"),
            filterLibraryTitles(titles, "магич", LibraryFilter.ALL, downloadedKeys = downloaded).keys(),
        )
        assertTrue(filterLibraryTitles(titles, "", LibraryFilter.DOWNLOADED).isEmpty())
    }

    @Test
    fun newChaptersFilterUsesInboxCountsAndCombinesWithQuery() {
        val titles = listOf(
            title("a", "Клинок, рассекающий демонов"),
            title("b", "Магическая битва"),
            title("c", "Атака титанов"),
            title("d", "Берсерк"),
        )
        val counts = mapOf("b" to 2, "c" to 1, "a" to 0)
        assertEquals(listOf("b", "c"), filterLibraryTitles(titles, "", LibraryFilter.NEW_CHAPTERS, newChapterCounts = counts).keys())
        assertEquals(listOf("a", "b", "c", "d"), filterLibraryTitles(titles, "", LibraryFilter.ALL, newChapterCounts = counts).keys())
        assertEquals(
            listOf("b"),
            filterLibraryTitles(titles, "битва", LibraryFilter.NEW_CHAPTERS, newChapterCounts = counts).keys(),
        )
        assertTrue(filterLibraryTitles(titles, "", LibraryFilter.NEW_CHAPTERS).isEmpty())
    }

    // ---------------------------------------------------------------- library shelves (полки)

    @Test
    fun nullOrBlankShelfKeepsAllTitlesUnchanged() {
        val titles = listOf(title("a", "Атака титанов"), title("b", "Берсерк"), title("c", "Ванпанчмен"))
        val assignments = mapOf("a" to listOf("shelf_1"), "c" to listOf("shelf_1", "shelf_2"))
        assertEquals(listOf("a", "b", "c"), filterTitlesByCategory(titles, null, assignments).keys())
        assertEquals(listOf("a", "b", "c"), filterTitlesByCategory(titles, "", assignments).keys())
        assertEquals(listOf("a", "b", "c"), filterTitlesByCategory(titles, "   ", assignments).keys())
        assertEquals(listOf("a", "b", "c"), filterTitlesByCategory(titles, null, emptyMap()).keys())
        assertEquals(emptyList<String>(), filterTitlesByCategory(emptyList(), null, assignments).keys())
    }

    @Test
    fun selectedShelfKeepsOnlyAssignedTitleKeysInOriginalOrder() {
        val titles = listOf(title("a", "Атака титанов"), title("b", "Берсерк"), title("c", "Ванпанчмен"))
        val assignments = mapOf(
            "c" to listOf("shelf_read", "shelf_fav"),
            "a" to listOf("shelf_fav"),
            "ghost" to listOf("shelf_fav"), // link for a key that is not in the library anymore
        )
        assertEquals(listOf("a", "c"), filterTitlesByCategory(titles, "shelf_fav", assignments).keys())
        assertEquals(listOf("c"), filterTitlesByCategory(titles, "shelf_read", assignments).keys())
        assertEquals(listOf("c", "a"), filterTitlesByCategory(titles.reversed(), "shelf_fav", assignments).keys())
    }

    @Test
    fun titleInSeveralShelvesAppearsInEachShelf() {
        val titles = listOf(title("a", "Атака титанов"), title("b", "Берсерк"), title("c", "Ванпанчмен"))
        val assignments = mapOf(
            "a" to listOf("s1", "s2", "s3"),
            "b" to listOf("s2"),
            "c" to listOf("s3"),
        )
        assertEquals(listOf("a"), filterTitlesByCategory(titles, "s1", assignments).keys())
        assertEquals(listOf("a", "b"), filterTitlesByCategory(titles, "s2", assignments).keys())
        assertEquals(listOf("a", "c"), filterTitlesByCategory(titles, "s3", assignments).keys())
    }

    @Test
    fun unknownShelfMatchesNothing() {
        val titles = listOf(title("a", "Атака титанов"), title("b", "Берсерк"))
        val assignments = mapOf("a" to listOf("s1"))
        assertTrue(filterTitlesByCategory(titles, "s_deleted", assignments).isEmpty())
        assertTrue(filterTitlesByCategory(titles, "s1", emptyMap()).isEmpty())
        assertTrue(filterTitlesByCategory(titles, "s1", mapOf("a" to emptyList())).isEmpty())
    }

    @Test
    fun shelfFilterComposesWithQueryQuickFilterAndSort() {
        val titles = listOf(
            title("a", "Клинок, рассекающий демонов", rating = 8.0f),
            title("b", "Магическая битва", rating = 9.0f),
            title("c", "Атака титанов", rating = 8.5f),
            title("d", "Берсерк", rating = 9.5f),
        )
        val assignments = mapOf(
            "a" to listOf("fav"),
            "b" to listOf("fav"),
            "c" to listOf("other", "fav"),
            "d" to listOf("fav"),
        )
        val downloaded = setOf("a", "c")
        val fav = filterTitlesByCategory(titles, "fav", assignments)
        assertEquals(listOf("a", "b", "c", "d"), fav.keys())
        // Search inside the shelf.
        assertEquals(listOf("b"), filterLibraryTitles(fav, "БИТВА", LibraryFilter.ALL, downloadedKeys = downloaded).keys())
        // Quick filter inside the shelf («Скачано» keeps only downloaded titles on the shelf).
        assertEquals(
            listOf("a", "c"),
            filterLibraryTitles(fav, "", LibraryFilter.DOWNLOADED, downloadedKeys = downloaded).keys(),
        )
        // «Есть новые главы» inside the shelf.
        assertEquals(
            listOf("d"),
            filterLibraryTitles(fav, "", LibraryFilter.NEW_CHAPTERS, downloadedKeys = downloaded, newChapterCounts = mapOf("d" to 2, "b" to 0)).keys(),
        )
        // Shelf + sort stays stable and sorted.
        assertEquals(listOf("d", "b", "c", "a"), sortLibraryTitles(fav, LibrarySort.RATING).keys())
        // Another shelf contains only «c», so searching for «битва» inside it yields nothing.
        val other = filterTitlesByCategory(titles, "other", assignments)
        assertEquals(listOf("c"), other.keys())
        assertTrue(filterLibraryTitles(other, "битва", LibraryFilter.ALL, downloadedKeys = downloaded).isEmpty())
        // Switching to «Все» (null shelf) restores the full pipeline result (both downloaded titles).
        val all = filterTitlesByCategory(titles, null, assignments)
        assertEquals(
            listOf("c", "a"),
            sortLibraryTitles(
                filterLibraryTitles(all, "", LibraryFilter.DOWNLOADED, downloadedKeys = downloaded),
                LibrarySort.RATING,
            ).keys(),
        )
    }

    // ---------------------------------------------------------------- library sorting

    @Test
    fun defaultSortPreservesIncomingOrder() {
        val titles = listOf(title("c", "Ванпанчмен"), title("a", "Атака титанов"), title("b", "Берсерк"))
        assertEquals(listOf("c", "a", "b"), sortLibraryTitles(titles, LibrarySort.DEFAULT).keys())
    }

    @Test
    fun alphabeticalSortIsCaseInsensitiveFoldsYoAndIsStableWithTies() {
        val titles = listOf(
            title("b1", "бета"),
            title("a1", "Альфа"),
            title("b2", "Бета"),
            title("a2", "альфа"),
            title("d1", "дом"),
            title("yo", "ёлка"),
            title("e1", "ель"),
        )
        assertEquals(
            listOf("a1", "a2", "b1", "b2", "d1", "yo", "e1"),
            sortLibraryTitles(titles, LibrarySort.ALPHABETICAL).keys(),
        )
    }

    @Test
    fun ratingSortPutsRatedDescendingAndUnknownLastKeepingTiesStable() {
        val titles = listOf(
            title("zero", "Ноль", rating = 0f),
            title("mid1", "Середина 1", rating = 4.5f),
            title("neg", "Минус", rating = -1f),
            title("top", "Топ", rating = 9.0f),
            title("mid2", "Середина 2", rating = 4.5f),
            title("nan", "Неизвестно", rating = Float.NaN),
        )
        assertEquals(
            listOf("top", "mid1", "mid2", "zero", "neg", "nan"),
            sortLibraryTitles(titles, LibrarySort.RATING).keys(),
        )
        val allUnrated = listOf(title("u1", "Первый"), title("u2", "Второй"))
        assertEquals(listOf("u1", "u2"), sortLibraryTitles(allUnrated, LibrarySort.RATING).keys())
    }

    @Test
    fun newChaptersSortOrdersByCountDescendingStably() {
        val titles = listOf(title("a", "А"), title("b", "Б"), title("c", "В"), title("d", "Г"))
        val counts = mapOf("a" to 1, "b" to 3, "c" to 1)
        assertEquals(
            listOf("b", "a", "c", "d"),
            sortLibraryTitles(titles, LibrarySort.NEW_CHAPTERS, newChapterCounts = counts).keys(),
        )
        assertEquals(
            listOf("a", "b", "c", "d"),
            sortLibraryTitles(titles, LibrarySort.NEW_CHAPTERS).keys(),
        )
    }

    // ---------------------------------------------------------------- history

    @Test
    fun historySearchMatchesTitleAndAltTitlesAndFoldsYo() {
        val entries = listOf(
            entry("e1", "Берсерк", readAt = 300L),
            entry("e2", "Атака титанов", alt = listOf("Shingeki no Kyojin"), readAt = 200L),
            entry("e3", "Ёжик в тумане", readAt = 100L),
        )
        assertEquals(listOf("e1", "e2", "e3"), filterHistoryEntries(entries, "  ").titleKeys())
        assertEquals(listOf("e2"), filterHistoryEntries(entries, "  shingeki ").titleKeys())
        assertEquals(listOf("e1"), filterHistoryEntries(entries, "БЕРСЕРК").titleKeys())
        assertEquals(listOf("e3"), filterHistoryEntries(entries, "ежик").titleKeys())
        assertTrue(filterHistoryEntries(entries, "ванпанчмен").isEmpty())
    }

    @Test
    fun historySortKeepsRecentOrderByDefaultAndSortsAlphabetically() {
        val entries = listOf(
            entry("e1", "Берсерк", readAt = 300L),
            entry("e2", "Атака титанов", readAt = 200L),
            entry("e3", "Ёжик в тумане", readAt = 100L),
            entry("e4", "атака титанов", readAt = 50L),
        )
        assertEquals(listOf("e1", "e2", "e3", "e4"), sortHistoryEntries(entries, HistorySort.DEFAULT).titleKeys())
        // "атака титанов" ties keep incoming order (e2 before e4); "ёжик" sorts next to "е".
        assertEquals(
            listOf("e2", "e4", "e1", "e3"),
            sortHistoryEntries(entries, HistorySort.ALPHABETICAL).titleKeys(),
        )
    }
}
