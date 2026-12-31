package com.mangalume.reader.ui

import com.mangalume.reader.data.CategoryDto
import com.mangalume.reader.ui.screens.HistorySort
import com.mangalume.reader.ui.screens.LibraryFilter
import com.mangalume.reader.ui.screens.LibrarySort
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure-JVM tests for the compact Library top-area helpers (no Compose or Android runtime). */
class LibraryLayoutTest {

    private fun shelf(id: String, name: String) = CategoryDto(id = id, name = name)

    private fun strip(
        categories: List<CategoryDto> = emptyList(),
        shelfCounts: Map<String, Int> = emptyMap(),
        activeCategoryId: String? = null,
        hasDownloaded: Boolean = false,
        hasNewChapters: Boolean = false,
        activeFilter: LibraryFilter = LibraryFilter.ALL,
        availableLanguages: List<String> = emptyList(),
        activeLanguageCode: String? = null,
        languageLabel: (String) -> String = { it },
        showShelfManager: Boolean = false,
        showSort: Boolean = false,
    ): LibraryControlStrip = libraryControlStrip(
        categories = categories,
        shelfCounts = shelfCounts,
        activeCategoryId = activeCategoryId,
        hasDownloaded = hasDownloaded,
        hasNewChapters = hasNewChapters,
        activeFilter = activeFilter,
        availableLanguages = availableLanguages,
        activeLanguageCode = activeLanguageCode,
        languageLabel = languageLabel,
        showShelfManager = showShelfManager,
        showSort = showSort,
    )

    // ------------------------------------------------------------ continue hero

    @Test
    fun continueHeroShownForPlainLibraryWithHistory() {
        assertTrue(
            shouldShowContinueHero(
                hasHistory = true,
                libraryCount = 12,
                query = "",
                shelfSelected = false,
                quickFilter = LibraryFilter.ALL,
                sort = LibrarySort.DEFAULT,
            )
        )
        // Whitespace-only query is not a narrowing (same rule as the search helper).
        assertTrue(
            shouldShowContinueHero(true, 12, "   ", shelfSelected = false, quickFilter = LibraryFilter.ALL, sort = LibrarySort.DEFAULT)
        )
    }

    @Test
    fun continueHeroHiddenWithoutHistoryOrTitles() {
        assertFalse(shouldShowContinueHero(false, 12, "", shelfSelected = false, quickFilter = LibraryFilter.ALL, sort = LibrarySort.DEFAULT))
        assertFalse(shouldShowContinueHero(true, 0, "", shelfSelected = false, quickFilter = LibraryFilter.ALL, sort = LibrarySort.DEFAULT))
    }

    @Test
    fun continueHeroHiddenWhileAnyNarrowingIsActive() {
        assertFalse(shouldShowContinueHero(true, 12, "бер", shelfSelected = false, quickFilter = LibraryFilter.ALL, sort = LibrarySort.DEFAULT))
        assertFalse(shouldShowContinueHero(true, 12, "", shelfSelected = true, quickFilter = LibraryFilter.ALL, sort = LibrarySort.DEFAULT))
        assertFalse(shouldShowContinueHero(true, 12, "", shelfSelected = false, quickFilter = LibraryFilter.DOWNLOADED, sort = LibrarySort.DEFAULT))
        assertFalse(shouldShowContinueHero(true, 12, "", shelfSelected = false, quickFilter = LibraryFilter.NEW_CHAPTERS, sort = LibrarySort.DEFAULT))
        assertFalse(shouldShowContinueHero(true, 12, "", shelfSelected = false, quickFilter = LibraryFilter.ALL, sort = LibrarySort.DEFAULT, languageFiltered = true))
        LibrarySort.entries.filter { it != LibrarySort.DEFAULT }.forEach { sort ->
            assertFalse(shouldShowContinueHero(true, 12, "", shelfSelected = false, quickFilter = LibraryFilter.ALL, sort = sort))
        }
    }

    // ------------------------------------------------------------ control strip

    @Test
    fun stripWithoutShelvesHasNoShelfChipButKeepsManagerEntry() {
        val result = strip(availableLanguages = listOf("ru"), showShelfManager = true, showSort = true)
        assertTrue(result.shelfChips.isEmpty())
        assertTrue(result.showShelfManager)
        assertTrue(result.quickFilterChips.isEmpty())
        assertTrue(result.languageChips.isEmpty()) // a single language never shows language chips
        assertTrue(result.showSort)
        assertFalse(result.isEmpty)
    }

    @Test
    fun stripIsEmptyWhenNothingApplies() {
        val result = strip(availableLanguages = listOf("ru"))
        assertTrue(result.isEmpty)
    }

    @Test
    fun shelfChipsIncludeAllWithSelectionAndCountsOnlyWhenNonZero() {
        val result = strip(
            categories = listOf(shelf("s1", "Любимое"), shelf("s2", "Читаю"), shelf("s3", "Пустая")),
            shelfCounts = mapOf("s1" to 3, "s2" to 0),
            activeCategoryId = "s2",
            showShelfManager = true,
            showSort = true,
        )
        assertEquals(listOf("Все", "Любимое · 3", "Читаю", "Пустая"), result.shelfChips.map { it.label })
        assertEquals(listOf(null, "s1", "s2", "s3"), result.shelfChips.map { it.id })
        assertEquals(listOf(false, false, true, false), result.shelfChips.map { it.selected })
    }

    @Test
    fun shelfAllChipIsSelectedWhenNoShelfIsActive() {
        val result = strip(categories = listOf(shelf("s1", "Любимое")), showShelfManager = true)
        assertEquals(listOf(true, false), result.shelfChips.map { it.selected })
    }

    @Test
    fun quickFilterChipsAppearOnlyForAvailableOptionsAndReflectSelection() {
        val both = strip(
            hasDownloaded = true,
            hasNewChapters = true,
            activeFilter = LibraryFilter.NEW_CHAPTERS,
            showSort = true,
        )
        assertEquals(listOf(LibraryFilter.DOWNLOADED, LibraryFilter.NEW_CHAPTERS), both.quickFilterChips.map { it.filter })
        assertEquals(listOf("Скачано", "Есть новые главы"), both.quickFilterChips.map { it.label })
        assertEquals(listOf(false, true), both.quickFilterChips.map { it.selected })

        val onlyDownloaded = strip(
            hasDownloaded = true,
            hasNewChapters = false,
            activeFilter = LibraryFilter.NEW_CHAPTERS, // stale choice: helper is pure, chip is simply not selected
            showSort = true,
        )
        assertEquals(listOf(LibraryFilter.DOWNLOADED), onlyDownloaded.quickFilterChips.map { it.filter })
        assertFalse(onlyDownloaded.quickFilterChips.single().selected)
    }

    @Test
    fun quickFilterToggleResetsOnlyWhenTappingSelectedChip() {
        assertEquals(LibraryFilter.ALL, toggleLibraryFilter(LibraryFilter.DOWNLOADED, LibraryFilter.DOWNLOADED))
        assertEquals(LibraryFilter.NEW_CHAPTERS, toggleLibraryFilter(LibraryFilter.DOWNLOADED, LibraryFilter.NEW_CHAPTERS))
        assertEquals(LibraryFilter.DOWNLOADED, toggleLibraryFilter(LibraryFilter.ALL, LibraryFilter.DOWNLOADED))
        assertEquals(LibraryFilter.ALL, toggleLibraryFilter(LibraryFilter.ALL, LibraryFilter.ALL))
    }

    @Test
    fun languageChipsAppearOnlyWithTwoOrMoreLanguagesAndUseDistinctAllLabel() {
        val labels = mapOf("ru" to "Русский", "en" to "English", "ja" to "日本語")
        val result = strip(
            availableLanguages = listOf("ru", "en", "ja"),
            activeLanguageCode = "en",
            languageLabel = { labels.getValue(it) },
            showSort = true,
        )
        assertEquals(listOf(null, "ru", "en", "ja"), result.languageChips.map { it.code })
        assertEquals(listOf("Все языки", "Русский", "English", "日本語"), result.languageChips.map { it.label })
        assertEquals(listOf(false, false, true, false), result.languageChips.map { it.selected })
        // «Все языки» differs from the shelf «Все» chip so the single strip stays unambiguous.
        assertTrue(LIBRARY_LANGUAGE_ALL_LABEL != LIBRARY_SHELF_ALL_LABEL)
    }

    @Test
    fun allLanguagesChipIsSelectedWithoutLanguageFilter() {
        val result = strip(availableLanguages = listOf("ru", "en"), activeLanguageCode = null)
        assertEquals(listOf(true, false, false), result.languageChips.map { it.selected })
    }

    // ------------------------------------------------------------ header subtitle

    @Test
    fun headerSubtitleIsHiddenWhenTabsAlreadyShowTheCounts() {
        assertNull(libraryHeaderSubtitle(languageFilterLabel = null, libraryCount = 12, historyCount = 3))
        assertNull(libraryHeaderSubtitle(languageFilterLabel = null, libraryCount = 0, historyCount = 5))
        assertNull(libraryHeaderSubtitle(languageFilterLabel = null, libraryCount = 5, historyCount = 0))
    }

    @Test
    fun headerSubtitleKeepsEmptyCollectionAndLanguageHints() {
        assertEquals("Ваша коллекция и прогресс чтения", libraryHeaderSubtitle(null, 0, 0))
        assertEquals("Фильтр «Русский»: пока пусто", libraryHeaderSubtitle("Русский", 0, 0))
        assertEquals("Язык: Русский · 12 тайтлов", libraryHeaderSubtitle("Русский", 12, 3))
        assertEquals("Язык: Русский · 1 тайтл", libraryHeaderSubtitle("Русский", 1, 0))
        assertEquals("Язык: Русский · 0 тайтлов", libraryHeaderSubtitle("Русский", 0, 3))
    }

    // ------------------------------------------------------------ sort pill

    @Test
    fun sortPillIsIconOnlyForDefaultOrderAndLabelledOtherwise() {
        val alpha = "А–Я"
        assertNull(librarySortPillText(LibrarySort.DEFAULT))
        assertEquals(alpha, librarySortPillText(LibrarySort.ALPHABETICAL))
        assertEquals("По рейтингу", librarySortPillText(LibrarySort.RATING))
        assertEquals("Новые главы", librarySortPillText(LibrarySort.NEW_CHAPTERS))
        assertNull(historySortPillText(HistorySort.DEFAULT))
        assertEquals(alpha, historySortPillText(HistorySort.ALPHABETICAL))
    }

    // ------------------------------------------------------------ AI curator card

    @Test
    fun curatorCardShownForEnabledNonEmptyUnnarrowedLibrary() {
        assertTrue(
            shouldShowCuratorCard(
                enabled = true,
                libraryCount = 12,
                query = "",
                shelfSelected = false,
                quickFilter = LibraryFilter.ALL,
                languageFilterActive = false,
            )
        )
        // Whitespace-only query is not a narrowing (same spirit as the continue hero).
        assertTrue(
            shouldShowCuratorCard(
                enabled = true,
                libraryCount = 1,
                query = "   ",
                shelfSelected = false,
                quickFilter = LibraryFilter.ALL,
                languageFilterActive = false,
            )
        )
    }

    @Test
    fun curatorCardHiddenWhenDisabledOrLibraryEmpty() {
        assertFalse(shouldShowCuratorCard(false, 12, "", false, LibraryFilter.ALL, false))
        assertFalse(shouldShowCuratorCard(true, 0, "", false, LibraryFilter.ALL, false))
    }

    @Test
    fun curatorCardHiddenWhileAnyNarrowingIsActive() {
        assertFalse(shouldShowCuratorCard(true, 12, "бер", shelfSelected = false, quickFilter = LibraryFilter.ALL, languageFilterActive = false))
        assertFalse(shouldShowCuratorCard(true, 12, "", shelfSelected = true, quickFilter = LibraryFilter.ALL, languageFilterActive = false))
        assertFalse(shouldShowCuratorCard(true, 12, "", shelfSelected = false, quickFilter = LibraryFilter.DOWNLOADED, languageFilterActive = false))
        assertFalse(shouldShowCuratorCard(true, 12, "", shelfSelected = false, quickFilter = LibraryFilter.NEW_CHAPTERS, languageFilterActive = false))
        assertFalse(shouldShowCuratorCard(true, 12, "", shelfSelected = false, quickFilter = LibraryFilter.ALL, languageFilterActive = true))
    }
}
