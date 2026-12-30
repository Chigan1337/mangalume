package com.mangalume.reader.ui.screens

import com.mangalume.reader.data.HistoryEntryDto
import com.mangalume.reader.sources.TitleDto
import java.util.Locale

/**
 * Pure JVM helpers behind the Library screen search, quick filters and sorting.
 * No Compose/Android imports: exercised directly by LibraryFilteringTest.
 */

/** Sort order for the «Мои тайтлы» grid. */
enum class LibrarySort { DEFAULT, ALPHABETICAL, RATING, NEW_CHAPTERS }

/** Sort order for the «История» list. */
enum class HistorySort { DEFAULT, ALPHABETICAL }

/** Quick filter chips above the «Мои тайтлы» grid. */
enum class LibraryFilter { ALL, DOWNLOADED, NEW_CHAPTERS }

internal fun librarySortLabel(sort: LibrarySort): String = when (sort) {
    LibrarySort.DEFAULT -> "По умолчанию"
    LibrarySort.ALPHABETICAL -> "А–Я"
    LibrarySort.RATING -> "По рейтингу"
    LibrarySort.NEW_CHAPTERS -> "Новые главы"
}

internal fun historySortLabel(sort: HistorySort): String = when (sort) {
    HistorySort.DEFAULT -> "По умолчанию"
    HistorySort.ALPHABETICAL -> "А–Я"
}

/** Lowercases (root locale) and folds ё → е so «ёж» matches «еж». Does not trim. */
internal fun normalizeLibraryText(raw: String): String =
    raw.lowercase(Locale.ROOT).replace('ё', 'е')

/** Normalized search needle: folded, lowercased and trimmed. Blank/whitespace-only query → "". */
internal fun normalizeLibraryQuery(raw: String): String = normalizeLibraryText(raw).trim()

/**
 * True when [query] is blank or is contained in [title] or any of [altTitles]
 * (case-insensitive, ё → е, surrounding whitespace ignored).
 */
internal fun libraryTitleMatchesQuery(title: String, altTitles: List<String>, query: String): Boolean {
    val needle = normalizeLibraryQuery(query)
    if (needle.isEmpty()) return true
    if (normalizeLibraryText(title).contains(needle)) return true
    return altTitles.any { normalizeLibraryText(it).contains(needle) }
}

/**
 * Search + quick filter for «Мои тайтлы». Preserves the incoming order (sorting is a separate step).
 * [downloadedKeys] are title keys with at least one finished download; [newChapterCounts] maps a
 * title key to the number of new chapters from the updates inbox.
 */
internal fun filterLibraryTitles(
    titles: List<TitleDto>,
    query: String,
    filter: LibraryFilter = LibraryFilter.ALL,
    downloadedKeys: Set<String> = emptySet(),
    newChapterCounts: Map<String, Int> = emptyMap(),
): List<TitleDto> {
    val needle = normalizeLibraryQuery(query)
    return titles.filter { item ->
        val matchesQuery = needle.isEmpty() || libraryTitleMatchesQuery(item.title, item.altTitles, needle)
        val matchesFilter = when (filter) {
            LibraryFilter.ALL -> true
            LibraryFilter.DOWNLOADED -> item.key in downloadedKeys
            LibraryFilter.NEW_CHAPTERS -> (newChapterCounts[item.key] ?: 0) > 0
        }
        matchesQuery && matchesFilter
    }
}

/**
 * Shelf (полка) filter for «Мои тайтлы»: keeps only titles whose [assignments] entry
 * (`titleKey -> [categoryId]`) contains [selectedCategoryId]. A null/blank selection means «Все»
 * and returns [titles] unchanged; a shelf with no assignment matches nothing. Preserves the incoming
 * order (sorting is a separate step). Composed after the adult/language filters, before search/sort.
 */
internal fun filterTitlesByCategory(
    titles: List<TitleDto>,
    selectedCategoryId: String?,
    assignments: Map<String, List<String>>,
): List<TitleDto> {
    val categoryId = selectedCategoryId?.trim().orEmpty()
    if (categoryId.isEmpty()) return titles
    return titles.filter { item -> assignments[item.key]?.contains(categoryId) == true }
}

/** Search for the «История» list: matches each entry's title + altTitles; keeps recent-first order. */
internal fun filterHistoryEntries(
    entries: List<HistoryEntryDto>,
    query: String,
): List<HistoryEntryDto> {
    val needle = normalizeLibraryQuery(query)
    if (needle.isEmpty()) return entries
    return entries.filter { libraryTitleMatchesQuery(it.title.title, it.title.altTitles, needle) }
}

/**
 * Returns a sorted copy of [titles]. Every order is stable: items that compare equal keep their
 * incoming order.
 * - [LibrarySort.ALPHABETICAL]: by title, case-insensitive, ё → е (ties keep original order).
 * - [LibrarySort.RATING]: rated titles first (highest rating first); unknown/0/negative/NaN last.
 * - [LibrarySort.NEW_CHAPTERS]: most new chapters first; titles without new chapters keep order.
 */
internal fun sortLibraryTitles(
    titles: List<TitleDto>,
    sort: LibrarySort,
    newChapterCounts: Map<String, Int> = emptyMap(),
): List<TitleDto> = when (sort) {
    LibrarySort.DEFAULT -> titles
    LibrarySort.ALPHABETICAL -> titles.sortedWith(compareBy { normalizeLibraryText(it.title).trim() })
    LibrarySort.RATING -> {
        val (rated, unrated) = titles.partition { it.rating > 0f }
        rated.sortedByDescending { it.rating } + unrated
    }
    LibrarySort.NEW_CHAPTERS -> titles.sortedByDescending { newChapterCounts[it.key] ?: 0 }
}

/**
 * Returns a sorted copy of the history entries.
 * - [HistorySort.DEFAULT]: incoming order (the repository returns most recent first).
 * - [HistorySort.ALPHABETICAL]: by title, case-insensitive, ё → е; ties keep incoming order.
 */
internal fun sortHistoryEntries(
    entries: List<HistoryEntryDto>,
    sort: HistorySort,
): List<HistoryEntryDto> = when (sort) {
    HistorySort.DEFAULT -> entries
    HistorySort.ALPHABETICAL -> entries.sortedWith(compareBy { normalizeLibraryText(it.title.title).trim() })
}
