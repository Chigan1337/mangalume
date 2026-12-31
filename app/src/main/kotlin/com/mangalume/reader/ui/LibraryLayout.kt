package com.mangalume.reader.ui

import com.mangalume.reader.data.CategoryDto
import com.mangalume.reader.data.pluralTitles
import com.mangalume.reader.ui.screens.HistorySort
import com.mangalume.reader.ui.screens.LibraryFilter
import com.mangalume.reader.ui.screens.LibrarySort
import com.mangalume.reader.ui.screens.historySortLabel
import com.mangalume.reader.ui.screens.librarySortLabel

/**
 * Pure JVM helpers behind the compact Library top area (visibility of the «Продолжить чтение» card,
 * the single control-chip strip, the header subtitle and the compact sort pill).
 * No Compose/Android imports: exercised directly by LibraryLayoutTest.
 */

internal const val LIBRARY_SHELF_ALL_LABEL = "Все"
internal const val LIBRARY_SHELF_MANAGER_LABEL = "Управление"
internal const val LIBRARY_FILTER_DOWNLOADED_LABEL = "Скачано"
internal const val LIBRARY_FILTER_NEW_CHAPTERS_LABEL = "Есть новые главы"
internal const val LIBRARY_LANGUAGE_ALL_LABEL = "Все языки"

/** One shelf chip in the Library control strip; `id == null` is the «Все» (no shelf) chip. */
internal data class LibraryShelfChip(val id: String?, val label: String, val selected: Boolean)

/** One quick-filter toggle chip in the Library control strip. */
internal data class LibraryQuickFilterChip(val filter: LibraryFilter, val label: String, val selected: Boolean)

/** One language chip in the Library control strip; `code == null` is the «Все языки» chip. */
internal data class LibraryLanguageChip(val code: String?, val label: String, val selected: Boolean)

/**
 * Everything rendered in the single horizontally scrollable chip row above the Library content.
 * Order in the row: [shelfChips] → manager chip (when [showShelfManager]) → [quickFilterChips] →
 * [languageChips] → pinned sort pill (when [showSort]).
 */
internal data class LibraryControlStrip(
    val shelfChips: List<LibraryShelfChip> = emptyList(),
    val showShelfManager: Boolean = false,
    val quickFilterChips: List<LibraryQuickFilterChip> = emptyList(),
    val languageChips: List<LibraryLanguageChip> = emptyList(),
    val showSort: Boolean = false,
) {
    val isEmpty: Boolean
        get() = shelfChips.isEmpty() && !showShelfManager && quickFilterChips.isEmpty() &&
            languageChips.isEmpty() && !showSort
}

/**
 * Builds the single control strip so the Library keeps at most one chip row above the title grid.
 * - Shelf chips (with «· count» when non-zero) appear only when at least one shelf exists; the
 *   «Управление» (shelf manager) entry sits right after them, or first when there are no shelves.
 * - Quick filters appear only when the visible library actually has matching titles; the selected
 *   chip is its own reset (see [toggleLibraryFilter]) so there is no separate «Все» filter chip.
 * - Language chips (with a distinct «Все языки» reset) appear only when at least two languages exist.
 */
internal fun libraryControlStrip(
    categories: List<CategoryDto>,
    shelfCounts: Map<String, Int>,
    activeCategoryId: String?,
    hasDownloaded: Boolean,
    hasNewChapters: Boolean,
    activeFilter: LibraryFilter,
    availableLanguages: List<String>,
    activeLanguageCode: String?,
    languageLabel: (String) -> String,
    showShelfManager: Boolean,
    showSort: Boolean,
): LibraryControlStrip {
    val shelfChips = if (categories.isEmpty()) {
        emptyList()
    } else {
        buildList {
            add(
                LibraryShelfChip(
                    id = null,
                    label = LIBRARY_SHELF_ALL_LABEL,
                    selected = activeCategoryId == null,
                )
            )
            categories.forEach { category ->
                val count = shelfCounts[category.id] ?: 0
                add(
                    LibraryShelfChip(
                        id = category.id,
                        label = if (count > 0) "${category.name} · $count" else category.name,
                        selected = activeCategoryId == category.id,
                    )
                )
            }
        }
    }
    val quickFilterChips = buildList {
        if (hasDownloaded) {
            add(
                LibraryQuickFilterChip(
                    filter = LibraryFilter.DOWNLOADED,
                    label = LIBRARY_FILTER_DOWNLOADED_LABEL,
                    selected = activeFilter == LibraryFilter.DOWNLOADED,
                )
            )
        }
        if (hasNewChapters) {
            add(
                LibraryQuickFilterChip(
                    filter = LibraryFilter.NEW_CHAPTERS,
                    label = LIBRARY_FILTER_NEW_CHAPTERS_LABEL,
                    selected = activeFilter == LibraryFilter.NEW_CHAPTERS,
                )
            )
        }
    }
    val languageChips = if (availableLanguages.size < 2) {
        emptyList()
    } else {
        buildList {
            add(
                LibraryLanguageChip(
                    code = null,
                    label = LIBRARY_LANGUAGE_ALL_LABEL,
                    selected = activeLanguageCode == null,
                )
            )
            availableLanguages.forEach { code ->
                add(
                    LibraryLanguageChip(
                        code = code,
                        label = languageLabel(code),
                        selected = activeLanguageCode == code,
                    )
                )
            }
        }
    }
    return LibraryControlStrip(
        shelfChips = shelfChips,
        showShelfManager = showShelfManager,
        quickFilterChips = quickFilterChips,
        languageChips = languageChips,
        showSort = showSort,
    )
}

/** Tapping the already selected quick-filter chip resets it to [LibraryFilter.ALL]. */
internal fun toggleLibraryFilter(current: LibraryFilter, tapped: LibraryFilter): LibraryFilter =
    if (current == tapped) LibraryFilter.ALL else tapped

/**
 * Whether the compact «Продолжить чтение» card should sit above the «Мои тайтлы» grid.
 * Hidden while any narrowing is active (search query, selected shelf, quick filter, non-default
 * sort, language filter), when there is no reading history, or when the grid has no titles to show.
 */
internal fun shouldShowContinueHero(
    hasHistory: Boolean,
    libraryCount: Int,
    query: String,
    shelfSelected: Boolean,
    quickFilter: LibraryFilter,
    sort: LibrarySort,
    languageFiltered: Boolean = false,
): Boolean = hasHistory &&
    libraryCount > 0 &&
    query.isBlank() &&
    !shelfSelected &&
    quickFilter == LibraryFilter.ALL &&
    sort == LibrarySort.DEFAULT &&
    !languageFiltered

/**
 * Subtitle for the Library header. Returns null whenever the tabs already carry the counts, so the
 * header stays compact and never jumps while searching/filtering; keeps the empty-collection hint
 * and names the active language filter (whose chip may sit off-screen in the scrollable strip).
 */
internal fun libraryHeaderSubtitle(
    languageFilterLabel: String?,
    libraryCount: Int,
    historyCount: Int,
): String? = when {
    languageFilterLabel != null && libraryCount == 0 && historyCount == 0 ->
        "Фильтр «$languageFilterLabel»: пока пусто"
    libraryCount == 0 && historyCount == 0 -> "Ваша коллекция и прогресс чтения"
    languageFilterLabel != null -> "Язык: $languageFilterLabel · $libraryCount ${pluralTitles(libraryCount)}"
    else -> null
}

/** Text inside the compact sort pill; null keeps it icon-only while the default order is active. */
internal fun librarySortPillText(sort: LibrarySort): String? =
    if (sort == LibrarySort.DEFAULT) null else librarySortLabel(sort)

/** Text inside the compact sort pill on «История»; null keeps it icon-only for the default order. */
internal fun historySortPillText(sort: HistorySort): String? =
    if (sort == HistorySort.DEFAULT) null else historySortLabel(sort)

/**
 * Whether the slim «Что почитать дальше?» AI-curator row should sit in the «Мои тайтлы» grid.
 * Shown only when the curator is enabled (opt-in), the library has titles and no narrowing is active
 * (search query, selected shelf, quick filter, language filter) so the compact Library top area and the
 * first row of covers stay untouched while searching/filtering or on the «История» tab (handled by caller).
 */
internal fun shouldShowCuratorCard(
    enabled: Boolean,
    libraryCount: Int,
    query: String,
    shelfSelected: Boolean,
    quickFilter: LibraryFilter,
    languageFilterActive: Boolean,
): Boolean = enabled &&
    libraryCount > 0 &&
    query.isBlank() &&
    !shelfSelected &&
    quickFilter == LibraryFilter.ALL &&
    !languageFilterActive
