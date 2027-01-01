package com.mangalume.reader.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bookmarks
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Sort
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mangalume.reader.AppViewModel
import com.mangalume.reader.DownloadStatus
import com.mangalume.reader.MainTab
import com.mangalume.reader.ai.AiCurator
import com.mangalume.reader.ai.CuratorPick
import com.mangalume.reader.data.CategoryDto
import com.mangalume.reader.data.HistoryEntryDto
import com.mangalume.reader.data.TagInfo
import com.mangalume.reader.data.buildAliasIndex
import com.mangalume.reader.data.chapterDisplayTitle
import com.mangalume.reader.data.friendlyMessage
import com.mangalume.reader.data.historyProgress
import com.mangalume.reader.data.isAdultContent
import com.mangalume.reader.data.pluralRecords
import com.mangalume.reader.data.relativeDate
import com.mangalume.reader.data.thumbCoverUrl
import com.mangalume.reader.lang.LANGUAGE_ALL
import com.mangalume.reader.lang.LanguagePreferences
import com.mangalume.reader.lang.displayLanguage
import com.mangalume.reader.lang.titleLanguageBucket
import com.mangalume.reader.sources.TitleDto
import com.mangalume.reader.ui.LIBRARY_SHELF_MANAGER_LABEL
import com.mangalume.reader.ui.LibraryControlStrip
import com.mangalume.reader.ui.LibraryLanguageChip
import com.mangalume.reader.ui.LibraryQuickFilterChip
import com.mangalume.reader.ui.LibraryShelfChip
import com.mangalume.reader.ui.components.CircleIconButton
import com.mangalume.reader.ui.components.CoverImage
import com.mangalume.reader.ui.components.EmptyState
import com.mangalume.reader.ui.components.ErrorCard
import com.mangalume.reader.ui.components.LoadingShimmer
import com.mangalume.reader.ui.components.MlSegmented
import com.mangalume.reader.ui.components.MlTopHeader
import com.mangalume.reader.ui.components.Pill
import com.mangalume.reader.ui.components.TitleCard
import com.mangalume.reader.ui.components.TitleCardShimmer
import com.mangalume.reader.ui.historySortPillText
import com.mangalume.reader.ui.libraryControlStrip
import com.mangalume.reader.ui.libraryHeaderSubtitle
import com.mangalume.reader.ui.librarySortPillText
import com.mangalume.reader.ui.shouldShowContinueHero
import com.mangalume.reader.ui.shouldShowCuratorCard
import com.mangalume.reader.ui.theme.Ml
import com.mangalume.reader.ui.toggleLibraryFilter

/** Display order of the library/history language chips (only codes present in the visible data are shown). */
private val LANGUAGE_FILTER_ORDER = listOf(
    "ru", "en", "ja", "ko", "zh", "es", "pt", "fr", "de", "it", "id", "tr", "ar", "other",
)

/** Sort options offered for the «История» list (recent-first is the repository order). */
private val HISTORY_SORT_OPTIONS = listOf(HistorySort.DEFAULT, HistorySort.ALPHABETICAL)

@Composable
fun LibraryScreen(vm: AppViewModel) {
    val rawLibrary by vm.library.collectAsStateWithLifecycle()
    val loading by vm.libraryLoading.collectAsStateWithLifecycle()
    val error by vm.libraryError.collectAsStateWithLifecycle()
    val rawHistory by vm.history.collectAsStateWithLifecycle()
    val historyLoading by vm.historyLoading.collectAsStateWithLifecycle()
    val adult by vm.adultEnabled.collectAsStateWithLifecycle()
    val tags by vm.tags.collectAsStateWithLifecycle()
    val sourcesState by vm.sourcesState.collectAsStateWithLifecycle()
    val downloads by vm.downloadsState.collectAsStateWithLifecycle()
    val updatesState by vm.updates.collectAsStateWithLifecycle()
    val categories by vm.categories.collectAsStateWithLifecycle()
    val categoryAssignments by vm.categoryAssignments.collectAsStateWithLifecycle()
    // v0.9.0 AI curator «Что почитать дальше» (opt-in; the card is hidden while disabled).
    val aiCuratorEnabled by vm.aiCuratorEnabled.collectAsStateWithLifecycle()
    val curatorPicks by vm.curatorPicks.collectAsStateWithLifecycle()
    val curatorLoading by vm.curatorLoading.collectAsStateWithLifecycle()
    val curatorError by vm.curatorError.collectAsStateWithLifecycle()
    // sourcesState.sources is a key: when the source list finishes loading, adult-source filtering must
    // re-evaluate instead of staying frozen with the initial empty source map.
    val adultLibrary = remember(rawLibrary, adult, sourcesState.sources) {
        if (adult) rawLibrary else rawLibrary.filter { !it.isAdultContent() && !vm.isAdultSource(it.sourceId) }
    }
    val adultHistory = remember(rawHistory, adult, sourcesState.sources) {
        if (adult) rawHistory else rawHistory.filter { !it.title.isAdultContent() && !vm.isAdultSource(it.title.sourceId) }
    }
    // Source locale lookup: TitleDto carries no language, so content language comes from SourceDto.locale
    // (with script detection as fallback for ambiguous/multi-language sources, see LanguagePreferences.kt).
    val sourceLocales = remember(sourcesState.sources) {
        sourcesState.sources.associate { it.id to it.locale }
    }
    val aliasIndex = remember(tags) { buildAliasIndex(tags) }
    var subTab by rememberSaveable { mutableIntStateOf(0) }
    var confirmClear by remember { mutableStateOf(false) }
    val gridState = rememberLazyGridState()
    val listState = rememberLazyListState()

    // Library/History language chip filter, persisted in "mangalume_prefs" (library_language_filter).
    val prefs = vm.container.prefs
    var storedLanguageFilter by rememberSaveable {
        mutableStateOf(LanguagePreferences.libraryLanguageFilter(prefs))
    }
    val availableLanguages = remember(adultLibrary, adultHistory, sourceLocales) {
        val present = HashSet<String>()
        adultLibrary.forEach { present += titleLanguageBucket(it, sourceLocales[it.sourceId]) }
        adultHistory.forEach { present += titleLanguageBucket(it.title, sourceLocales[it.title.sourceId]) }
        val ordered = LANGUAGE_FILTER_ORDER.filter { it in present }
        ordered + present.filterNot { it in ordered }.sorted()
    }
    val showLanguageChips = availableLanguages.size >= 2
    // Applied filter: only while chips are visible and the chosen language still exists in the visible data,
    // so a stale filter can never lock the user into an empty library without a chip to clear it.
    val activeLanguage = if (
        showLanguageChips && storedLanguageFilter != LANGUAGE_ALL && storedLanguageFilter in availableLanguages
    ) {
        storedLanguageFilter
    } else {
        LANGUAGE_ALL
    }
    val selectLanguageFilter: (String) -> Unit = { code ->
        storedLanguageFilter = code
        LanguagePreferences.setLibraryLanguageFilter(prefs, code)
    }
    val library = remember(adultLibrary, activeLanguage, sourceLocales) {
        if (activeLanguage == LANGUAGE_ALL) adultLibrary
        else adultLibrary.filter { titleLanguageBucket(it, sourceLocales[it.sourceId]) == activeLanguage }
    }
    val history = remember(adultHistory, activeLanguage, sourceLocales) {
        if (activeLanguage == LANGUAGE_ALL) adultHistory
        else adultHistory.filter { titleLanguageBucket(it.title, sourceLocales[it.title.sourceId]) == activeLanguage }
    }

    // -------------------------------------------------------- Library shelves (полки)
    // Applied AFTER the adult/language filters and BEFORE search/quick-filters/sort (see LibraryFiltering.kt).
    // A deleted shelf (no longer in [categories]) falls back to «Все» because the active id is derived.
    var selectedCategoryId by rememberSaveable { mutableStateOf<String?>(null) }
    var showShelfManager by remember { mutableStateOf(false) }
    val activeCategoryId = selectedCategoryId?.takeIf { id -> categories.any { it.id == id } }
    val activeShelfName = categories.firstOrNull { it.id == activeCategoryId }?.name
    val shelfCounts = remember(library, categoryAssignments) {
        val counts = HashMap<String, Int>()
        library.forEach { item ->
            categoryAssignments[item.key].orEmpty().forEach { id -> counts[id] = (counts[id] ?: 0) + 1 }
        }
        counts
    }
    val shelfLibrary = remember(library, activeCategoryId, categoryAssignments) {
        filterTitlesByCategory(library, activeCategoryId, categoryAssignments)
    }

    // --------------------------------------------------- Search, filters & sort
    // Applied AFTER the existing adult/language filtering via pure helpers in LibraryFiltering.kt.
    // All choices are session-level (rememberSaveable) so they survive rotation but not app restarts.
    var query by rememberSaveable { mutableStateOf("") }
    var libraryFilter by rememberSaveable { mutableStateOf(LibraryFilter.ALL) }
    var librarySort by rememberSaveable { mutableStateOf(LibrarySort.DEFAULT) }
    var historySort by rememberSaveable { mutableStateOf(HistorySort.DEFAULT) }
    // Collapsed by default to keep the compact Library layout; expands when the user taps «Подобрать»/«Повторить».
    var curatorExpanded by rememberSaveable { mutableStateOf(false) }

    // «Скачано»: title keys with at least one finished chapter download (DownloadManager state).
    val downloadedKeys = remember(downloads) {
        downloads.filter { it.status == DownloadStatus.DONE }.map { it.titleKey }.toSet()
    }
    // «Есть новые главы»: title key -> new chapter count from the updates inbox (already 18+-filtered
    // by the ViewModel; only populated after the inbox has been loaded, e.g. via «Обновления»).
    val newChapterCounts = remember(updatesState.inbox) {
        updatesState.inbox
            .filter { it.newChapters.isNotEmpty() && it.title.key.isNotBlank() }
            .associate { it.title.key to it.newChapters.size }
    }
    // Chips appear only when the visible (language + shelf filtered) library actually contains matches,
    // and a stale choice falls back to «Все»/default so a filter can never hide all chips and trap the user.
    val hasDownloaded = remember(shelfLibrary, downloadedKeys) { shelfLibrary.any { it.key in downloadedKeys } }
    val hasNewChapters = remember(shelfLibrary, newChapterCounts) { shelfLibrary.any { (newChapterCounts[it.key] ?: 0) > 0 } }
    val activeFilter = when (libraryFilter) {
        LibraryFilter.DOWNLOADED -> if (hasDownloaded) LibraryFilter.DOWNLOADED else LibraryFilter.ALL
        LibraryFilter.NEW_CHAPTERS -> if (hasNewChapters) LibraryFilter.NEW_CHAPTERS else LibraryFilter.ALL
        LibraryFilter.ALL -> LibraryFilter.ALL
    }
    val librarySortOptions = remember(hasNewChapters) {
        buildList {
            add(LibrarySort.DEFAULT)
            add(LibrarySort.ALPHABETICAL)
            add(LibrarySort.RATING)
            if (hasNewChapters) add(LibrarySort.NEW_CHAPTERS)
        }
    }
    val activeLibrarySort = if (librarySort in librarySortOptions) librarySort else LibrarySort.DEFAULT
    val visibleLibrary = remember(shelfLibrary, query, activeFilter, activeLibrarySort, downloadedKeys, newChapterCounts) {
        sortLibraryTitles(
            titles = filterLibraryTitles(shelfLibrary, query, activeFilter, downloadedKeys, newChapterCounts),
            sort = activeLibrarySort,
            newChapterCounts = newChapterCounts,
        )
    }
    val visibleHistory = remember(history, query, historySort) {
        sortHistoryEntries(filterHistoryEntries(history, query), historySort)
    }
    val resetSearchAndFilters: () -> Unit = {
        query = ""
        libraryFilter = LibraryFilter.ALL
        selectedCategoryId = null
    }

    // ------------------------------------------------- Compact top area (Library v0.8.x)
    // Header (subtitle only when it adds information) → tabs → search field → ONE chip strip.
    // The «Продолжить чтение» card lives in the grid and is hidden while any narrowing is active.
    val languageFilter = activeLanguage.takeIf { it != LANGUAGE_ALL }
    val headerSubtitle = libraryHeaderSubtitle(
        languageFilterLabel = languageFilter?.let { displayLanguage(it) },
        libraryCount = library.size,
        historyCount = history.size,
    )
    val showContinueHero = shouldShowContinueHero(
        hasHistory = history.isNotEmpty(),
        libraryCount = visibleLibrary.size,
        query = query,
        shelfSelected = activeCategoryId != null,
        quickFilter = activeFilter,
        sort = activeLibrarySort,
        languageFiltered = languageFilter != null,
    )
    // Slim AI-curator row: «Мои тайтлы» tab only, enabled + non-empty library + no narrowing active.
    val showCuratorCard = subTab == 0 && shouldShowCuratorCard(
        enabled = aiCuratorEnabled,
        libraryCount = visibleLibrary.size,
        query = query,
        shelfSelected = activeCategoryId != null,
        quickFilter = activeFilter,
        languageFilterActive = languageFilter != null,
    )
    // Explicit user action: expand the card and call the LLM (loadCurator(force = true)).
    val refreshCurator: () -> Unit = {
        curatorExpanded = true
        vm.loadCurator(force = true)
    }
    val controlStrip = libraryControlStrip(
        categories = if (subTab == 0) categories else emptyList(),
        shelfCounts = shelfCounts,
        activeCategoryId = activeCategoryId,
        hasDownloaded = subTab == 0 && hasDownloaded,
        hasNewChapters = subTab == 0 && hasNewChapters,
        activeFilter = if (subTab == 0) activeFilter else LibraryFilter.ALL,
        availableLanguages = if (showLanguageChips) availableLanguages else emptyList(),
        activeLanguageCode = languageFilter,
        languageLabel = { displayLanguage(it) },
        showShelfManager = subTab == 0 && (library.isNotEmpty() || categories.isNotEmpty()),
        showSort = if (subTab == 0) shelfLibrary.isNotEmpty() else history.isNotEmpty(),
    )

    LaunchedEffect(Unit) { vm.onLibraryTabEnter() }

    Column(Modifier.fillMaxSize()) {
        MlTopHeader(
            title = "Библиотека",
            subtitle = headerSubtitle,
            actions = {
                CircleIconButton(Icons.Rounded.Hub, "Источники", onClick = vm::openSources)
                CircleIconButton(Icons.Rounded.Settings, "Настройки", onClick = vm::openSettings)
            },
        )
        MlSegmented(
            options = listOf("Мои тайтлы (${visibleLibrary.size})", "История (${visibleHistory.size})"),
            selectedIndex = subTab,
            onSelect = { subTab = it },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(top = 2.dp, bottom = 6.dp),
        )
        LibrarySearchField(
            value = query,
            onValueChange = { query = it.take(80) },
            placeholder = if (subTab == 0) "Поиск по библиотеке…" else "Поиск по истории…",
            modifier = Modifier.padding(horizontal = 20.dp).padding(bottom = 4.dp),
        )
        // Single chip strip for both tabs: shelves (+ manager), quick filters and language chips
        // scroll horizontally; the sort pill stays pinned at the end. A selected quick-filter chip
        // toggles back to «Все» on a second tap.
        if (!controlStrip.isEmpty) {
            val sortLabel = if (subTab == 0) librarySortLabel(activeLibrarySort) else historySortLabel(historySort)
            val sortPillText = if (subTab == 0) librarySortPillText(activeLibrarySort) else historySortPillText(historySort)
            val sortOptions = if (subTab == 0) {
                librarySortOptions.map { librarySortLabel(it) }
            } else {
                HISTORY_SORT_OPTIONS.map { historySortLabel(it) }
            }
            val sortSelectedIndex = if (subTab == 0) {
                librarySortOptions.indexOf(activeLibrarySort).coerceAtLeast(0)
            } else {
                HISTORY_SORT_OPTIONS.indexOf(historySort).coerceAtLeast(0)
            }
            LibraryControlStripRow(
                strip = controlStrip,
                onShelfClick = { chip -> selectedCategoryId = chip.id },
                onQuickFilterClick = { chip -> libraryFilter = toggleLibraryFilter(activeFilter, chip.filter) },
                onLanguageClick = { chip -> selectLanguageFilter(chip.code ?: LANGUAGE_ALL) },
                onManageShelves = { showShelfManager = true },
                sortLabel = sortLabel,
                sortPillText = sortPillText,
                sortOptions = sortOptions,
                sortSelectedIndex = sortSelectedIndex,
                onSortSelect = { index ->
                    if (subTab == 0) {
                        librarySortOptions.getOrNull(index)?.let { librarySort = it }
                    } else {
                        HISTORY_SORT_OPTIONS.getOrNull(index)?.let { historySort = it }
                    }
                },
            )
        }
        Box(Modifier.fillMaxSize()) {
            if (subTab == 0) {
                LibraryGrid(
                    library = visibleLibrary,
                    latestHistory = history.firstOrNull(),
                    showContinueHero = showContinueHero,
                    showCurator = showCuratorCard,
                    curatorExpanded = curatorExpanded,
                    curatorPicks = curatorPicks,
                    curatorLoading = curatorLoading,
                    curatorError = curatorError,
                    onCuratorToggle = { curatorExpanded = !curatorExpanded },
                    onCuratorRefresh = refreshCurator,
                    onCuratorOpen = { pick -> vm.openTitle(pick.title, MainTab.LIBRARY) },
                    aliasIndex = aliasIndex,
                    loading = loading,
                    error = error,
                    activeLanguage = activeLanguage,
                    narrowed = shelfLibrary.isNotEmpty() && visibleLibrary.isEmpty(),
                    shelfName = activeShelfName,
                    shelfEmpty = activeCategoryId != null && shelfLibrary.isEmpty(),
                    onClearShelf = { selectedCategoryId = null },
                    query = query,
                    onResetNarrowing = resetSearchAndFilters,
                    gridState = gridState,
                    onOpenTitle = { vm.openTitle(it, MainTab.LIBRARY) },
                    onRemove = { vm.removeFromLibrary(it, offerUndo = true) },
                    onContinue = { vm.continueReading(it) },
                    onRetry = { vm.refreshLibrary() },
                    onGoSearch = { vm.selectTab(MainTab.SEARCH) },
                    onResetLanguageFilter = { selectLanguageFilter(LANGUAGE_ALL) },
                )
            } else {
                HistoryList(
                    history = visibleHistory,
                    loading = historyLoading,
                    activeLanguage = activeLanguage,
                    narrowed = history.isNotEmpty() && visibleHistory.isEmpty(),
                    query = query,
                    onResetNarrowing = resetSearchAndFilters,
                    listState = listState,
                    onResume = { vm.continueReading(it) },
                    onDelete = { vm.deleteHistoryEntry(it) },
                    onClear = { confirmClear = true },
                    onGoSearch = { vm.selectTab(MainTab.SEARCH) },
                    onResetLanguageFilter = { selectLanguageFilter(LANGUAGE_ALL) },
                )
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Очистить историю?") },
            text = { Text("Все записи о прочитанных главах и прогресс чтения будут удалены. Тайтлы в библиотеке останутся.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmClear = false
                        vm.clearHistory()
                    }
                ) {
                    Text("Очистить", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text("Отмена") }
            },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = RoundedCornerShape(28.dp),
        )
    }

    if (showShelfManager) {
        ShelfDialogs(vm = vm, onDismissAll = { showShelfManager = false })
    }
}

@Composable
private fun LibraryGrid(
    library: List<TitleDto>,
    latestHistory: HistoryEntryDto?,
    showContinueHero: Boolean,
    showCurator: Boolean,
    curatorExpanded: Boolean,
    curatorPicks: List<CuratorPick>,
    curatorLoading: Boolean,
    curatorError: String?,
    onCuratorToggle: () -> Unit,
    onCuratorRefresh: () -> Unit,
    onCuratorOpen: (CuratorPick) -> Unit,
    aliasIndex: Map<String, TagInfo>,
    loading: Boolean,
    error: String?,
    activeLanguage: String,
    narrowed: Boolean,
    shelfName: String?,
    shelfEmpty: Boolean,
    onClearShelf: () -> Unit,
    query: String,
    onResetNarrowing: () -> Unit,
    gridState: LazyGridState,
    onOpenTitle: (TitleDto) -> Unit,
    onRemove: (TitleDto) -> Unit,
    onContinue: (HistoryEntryDto) -> Unit,
    onRetry: () -> Unit,
    onGoSearch: () -> Unit,
    onResetLanguageFilter: () -> Unit,
) {
    // No section header above the cards: the grid follows the single control strip directly, so the
    // first row of covers starts right under the compact «Продолжить чтение» card.
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 148.dp),
        state = gridState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 28.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (showContinueHero && latestHistory != null) {
            item(key = "continue_hero", span = { GridItemSpan(maxLineSpan) }) {
                ContinueCard(entry = latestHistory, onClick = { onContinue(latestHistory) })
            }
        }
        // Slim AI-curator row: one compact line while collapsed; expands in place to up to 5 pick rows.
        if (showCurator) {
            item(key = "curator", span = { GridItemSpan(maxLineSpan) }, contentType = "curator") {
                CuratorCard(
                    expanded = curatorExpanded,
                    picks = curatorPicks,
                    loading = curatorLoading,
                    error = curatorError,
                    onToggle = onCuratorToggle,
                    onRefresh = onCuratorRefresh,
                    onOpen = onCuratorOpen,
                )
            }
        }
        // Errors are surfaced even when cached titles are still on screen (a failed refresh must not be silent).
        if (error != null) {
            item(key = "library_error", span = { GridItemSpan(maxLineSpan) }) {
                ErrorCard(
                    message = error,
                    title = if (library.isEmpty()) "Библиотека недоступна" else "Не удалось обновить библиотеку",
                    onRetry = onRetry,
                )
            }
        }
        if (library.isNotEmpty()) {
            items(
                items = library,
                key = { "lib_${it.key}" },
                contentType = { "title" },
            ) { title ->
                TitleCard(
                    title = title,
                    onClick = { onOpenTitle(title) },
                    onLongClick = { onRemove(title) },
                    aliasIndex = aliasIndex,
                )
            }
        }
        if (loading && library.isEmpty()) {
            items(count = 6, key = { "shimmer_$it" }) {
                TitleCardShimmer()
            }
        }
        if (!loading && library.isEmpty() && error == null) {
            item(key = "library_empty", span = { GridItemSpan(maxLineSpan) }) {
                when {
                    narrowed -> EmptyState(
                        icon = Icons.Rounded.SearchOff,
                        title = "Ничего не найдено",
                        message = if (query.isBlank()) {
                            "Среди ваших тайтлов нет подходящих под выбранный фильтр."
                        } else {
                            "По запросу «${query.trim()}» в библиотеке ничего нет."
                        },
                        actionLabel = "Сбросить",
                        onAction = onResetNarrowing,
                    )
                    activeLanguage != LANGUAGE_ALL -> EmptyState(
                        icon = Icons.Rounded.MenuBook,
                        title = "В библиотеке пусто",
                        message = "Среди ваших тайтлов нет подходящих под фильтр «${displayLanguage(activeLanguage)}». Сбросьте фильтр или добавьте новые тайтлы из поиска.",
                        actionLabel = "Показать все языки",
                        onAction = onResetLanguageFilter,
                    )
                    shelfEmpty && shelfName != null -> EmptyState(
                        icon = Icons.Rounded.Bookmarks,
                        title = "На полке пока пусто",
                        message = "На полке «$shelfName» пока нет тайтлов. Откройте тайтл и отметьте эту полку в блоке «Полки».",
                        actionLabel = "Показать все тайтлы",
                        onAction = onClearShelf,
                    )
                    else -> EmptyState(
                        icon = Icons.Rounded.MenuBook,
                        title = "Коллекция пока пуста",
                        message = "Находите тайтлы в поиске и добавляйте их в библиотеку — прогресс чтения всегда будет под рукой.",
                        actionLabel = "Найти тайтлы",
                        onAction = onGoSearch,
                    )
                }
            }
        }
    }
}

/** Compact pill chip for the language/filter rows (44dp min touch target, same look as SourceTabChip). */
@Composable
private fun LibraryChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val shape = CircleShape
    val isSelected = selected
    Row(
        modifier = Modifier
            .heightIn(min = 44.dp)
            .clip(shape)
            .background(
                if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow
            )
            .then(
                if (selected) {
                    Modifier
                } else {
                    Modifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape)
                }
            )
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { this.selected = isSelected }
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (selected) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(15.dp),
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
        )
    }
}

/** Compact search field at the top of the Library (48dp pill, same look as the Sources search field). */
@Composable
private fun LibrarySearchField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
) {
    val focusManager = LocalFocusManager.current
    val fieldShape = RoundedCornerShape(22.dp)
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.fillMaxWidth(),
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
        decorationBox = { inner ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .clip(fieldShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    .padding(start = 14.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(19.dp),
                )
                Spacer(Modifier.width(8.dp))
                Box(Modifier.weight(1f)) {
                    if (value.isEmpty()) {
                        Text(
                            text = placeholder,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    inner()
                }
                if (value.isNotEmpty()) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .clickable(role = Role.Button) { onValueChange("") },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Очистить поиск",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(17.dp),
                        )
                    }
                }
            }
        },
    )
}

/**
 * Single horizontally scrollable chip row above the Library content: shelves (when any) + «Управление»,
 * quick filters and language chips scroll on the left; the sort pill stays pinned on the right.
 */
@Composable
private fun LibraryControlStripRow(
    strip: LibraryControlStrip,
    onShelfClick: (LibraryShelfChip) -> Unit,
    onQuickFilterClick: (LibraryQuickFilterChip) -> Unit,
    onLanguageClick: (LibraryLanguageChip) -> Unit,
    onManageShelves: () -> Unit,
    sortLabel: String,
    sortPillText: String?,
    sortOptions: List<String>,
    sortSelectedIndex: Int,
    onSortSelect: (Int) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .padding(top = 2.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            strip.shelfChips.forEach { chip ->
                LibraryChip(
                    label = chip.label,
                    selected = chip.selected,
                    onClick = { onShelfClick(chip) },
                )
            }
            if (strip.showShelfManager) {
                Pill(
                    text = LIBRARY_SHELF_MANAGER_LABEL,
                    leadingIcon = Icons.Rounded.Tune,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    borderColor = MaterialTheme.colorScheme.outlineVariant,
                    onClick = onManageShelves,
                    textStyle = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.heightIn(min = 44.dp),
                )
            }
            strip.quickFilterChips.forEach { chip ->
                LibraryChip(
                    label = chip.label,
                    selected = chip.selected,
                    onClick = { onQuickFilterClick(chip) },
                )
            }
            strip.languageChips.forEach { chip ->
                LibraryChip(
                    label = chip.label,
                    selected = chip.selected,
                    onClick = { onLanguageClick(chip) },
                )
            }
        }
        if (strip.showSort) {
            SortMenuPill(
                label = sortLabel,
                compactText = sortPillText,
                options = sortOptions,
                selectedIndex = sortSelectedIndex,
                onSelect = onSortSelect,
            )
        }
    }
}

/**
 * Compact sort pill: icon-only while the default order is active (keeps the chip strip roomy),
 * icon + current order when a non-default sort is selected. Opens a single-choice dropdown menu.
 */
@Composable
private fun SortMenuPill(
    label: String,
    compactText: String?,
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val shape = CircleShape
    val active = compactText != null
    val container = if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow
    val contentColor = if (active) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
    val iconTint = if (active) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
    Box {
        Row(
            modifier = Modifier
                .height(44.dp)
                .widthIn(min = 44.dp)
                .clip(shape)
                .background(container)
                .then(
                    if (active) Modifier else Modifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape)
                )
                .clickable(role = Role.Button) { expanded = true }
                .padding(horizontal = if (active) 12.dp else 0.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Sort,
                contentDescription = "Сортировка: $label",
                tint = iconTint,
                modifier = Modifier.size(if (active) 16.dp else 19.dp),
            )
            if (compactText != null) {
                Spacer(Modifier.width(5.dp))
                Text(
                    text = compactText,
                    style = MaterialTheme.typography.labelLarge,
                    color = contentColor,
                    maxLines = 1,
                )
            }
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEachIndexed { index, option ->
                DropdownMenuItem(
                    text = { Text(option) },
                    onClick = {
                        expanded = false
                        onSelect(index)
                    },
                    leadingIcon = {
                        if (index == selectedIndex) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = "Выбрано",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    },
                )
            }
        }
    }
}

/**
 * v0.9.0 compact AI-curator card «Что почитать дальше?». Collapsed it is one slim row (~48–56dp):
 * ✨ icon + title + a state-dependent trailing action:
 *  - no picks (and no error): «Подобрать» → explicit LLM refresh + expand;
 *  - loading: small spinner + «Подбираю…»;
 *  - error with no picks: short error line + «Повторить»;
 *  - picks available: «Обновить» text button + expand/collapse chevron (header row toggles expansion).
 * Expanded it lists up to [AiCurator.MAX_PICKS] slim pick rows (cover, title, «почему вам»); tapping a pick
 * opens the title. Covers use [CoverImage], so incognito blur applies automatically.
 */
@Composable
private fun CuratorCard(
    expanded: Boolean,
    picks: List<CuratorPick>,
    loading: Boolean,
    error: String?,
    onToggle: () -> Unit,
    onRefresh: () -> Unit,
    onOpen: (CuratorPick) -> Unit,
) {
    val shape = RoundedCornerShape(22.dp)
    val canExpand = picks.isNotEmpty() || error != null || loading
    Surface(
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, Ml.Lavender.copy(alpha = 0.24f), shape),
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .then(
                        if (canExpand) {
                            Modifier.clickable(
                                onClickLabel = if (expanded) "Свернуть подборку" else "Развернуть подборку",
                                role = Role.Button,
                                onClick = onToggle,
                            )
                        } else {
                            Modifier
                        }
                    )
                    .padding(start = 12.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(Ml.Lavender.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        tint = Ml.Lavender,
                        modifier = Modifier.size(17.dp),
                    )
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "Что почитать дальше?",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (error != null && picks.isEmpty() && !loading) {
                        Text(
                            text = error,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (error == AiCurator.EMPTY_HINT) {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            } else {
                                Ml.AmberSoft
                            },
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 1.dp),
                        )
                    }
                }
                when {
                    loading -> Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            color = Ml.Lavender,
                            strokeWidth = 2.dp,
                            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        )
                        Text(
                            text = "Подбираю…",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                    picks.isEmpty() -> FilledTonalButton(
                        onClick = onRefresh,
                        modifier = Modifier.height(36.dp),
                        shape = RoundedCornerShape(14.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                    ) {
                        Text(
                            text = if (error != null) "Повторить" else "Подобрать",
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                        )
                    }
                    else -> {
                        TextButton(
                            onClick = onRefresh,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Обновить", style = MaterialTheme.typography.labelMedium, maxLines = 1)
                        }
                        // Decorative: the header row already exposes the expand/collapse click action.
                        Icon(
                            imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
            }
            if (expanded) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                when {
                    loading && picks.isEmpty() -> Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            color = Ml.Lavender,
                            strokeWidth = 2.dp,
                            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        )
                        Text(
                            text = "Подбираю идеи по вашей библиотеке…",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    picks.isEmpty() -> Text(
                        text = error ?: AiCurator.EMPTY_HINT,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                    )
                    else -> Column(Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 8.dp)) {
                        picks.take(AiCurator.MAX_PICKS).forEach { pick ->
                            CuratorPickRow(pick = pick, onClick = { onOpen(pick) })
                        }
                        if (error != null) {
                            Text(
                                text = error,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (error == AiCurator.EMPTY_HINT) {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                } else {
                                    Ml.AmberSoft
                                },
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 4.dp, bottom = 4.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CuratorPickRow(pick: CuratorPick, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClickLabel = "Открыть", role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        CoverImage(
            url = pick.title.thumbCoverUrl(),
            title = pick.title.title,
            modifier = Modifier.width(34.dp).height(46.dp),
            shape = RoundedCornerShape(10.dp),
        )
        Column(Modifier.weight(1f)) {
            Text(
                text = pick.title.title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (pick.why.isNotBlank()) {
                Text(
                    text = pick.why,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        Icon(
            imageVector = Icons.Rounded.ChevronRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
        )
    }
}

/**
 * Compact single-row «Продолжить чтение» card (~64dp): cover thumb, title, chapter + progress line,
 * thin progress bar and a round play badge. The whole card is the single click target (no nested
 * clickable, so TalkBack exposes one action); tapping it opens the reader exactly as before.
 */
@Composable
private fun ContinueCard(entry: HistoryEntryDto, onClick: () -> Unit) {
    val title = entry.title
    val shape = RoundedCornerShape(22.dp)
    val progress = historyProgress(entry)
    val progressText = when {
        entry.finished -> "дочитана"
        entry.totalPages > 0 -> "${entry.page + 1} из ${entry.totalPages} · ${(progress * 100).toInt()}%"
        else -> "Прогресс сохранён"
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(
                Brush.horizontalGradient(
                    listOf(
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f),
                        MaterialTheme.colorScheme.surfaceContainerLow,
                    )
                )
            )
            .border(1.dp, Ml.Lavender.copy(alpha = 0.22f), shape)
            .clickable(onClickLabel = "Продолжить чтение", role = Role.Button, onClick = onClick)
            .padding(start = 8.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        CoverImage(
            url = title.thumbCoverUrl(),
            title = title.title,
            modifier = Modifier.width(38.dp).height(52.dp),
            shape = RoundedCornerShape(12.dp),
        )
        Column(Modifier.weight(1f)) {
            Text(
                text = title.title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(1.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = chapterDisplayTitle(entry.chapter),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = progressText,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (entry.finished) Ml.Mint else Ml.AmberSoft,
                    maxLines = 1,
                )
            }
            Spacer(Modifier.height(5.dp))
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape),
                color = Ml.Amber,
                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                drawStopIndicator = {},
            )
        }
        // Visual call-to-action only: the whole card above is the single click target.
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(Ml.Lavender),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.PlayArrow,
                contentDescription = null,
                tint = Ml.OnLavender,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

@Composable
private fun HistoryList(
    history: List<HistoryEntryDto>,
    loading: Boolean,
    activeLanguage: String,
    narrowed: Boolean,
    query: String,
    onResetNarrowing: () -> Unit,
    listState: LazyListState,
    onResume: (HistoryEntryDto) -> Unit,
    onDelete: (String) -> Unit,
    onClear: () -> Unit,
    onGoSearch: () -> Unit,
    onResetLanguageFilter: () -> Unit,
) {
    if (history.isEmpty()) {
        if (loading) {
            Column(
                modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                repeat(4) { LoadingShimmer(Modifier.fillMaxWidth().height(104.dp), RoundedCornerShape(22.dp)) }
            }
        } else if (narrowed) {
            EmptyState(
                icon = Icons.Rounded.SearchOff,
                title = "Ничего не найдено",
                message = "По запросу «${query.trim()}» в истории ничего нет.",
                actionLabel = "Сбросить",
                onAction = onResetNarrowing,
                modifier = Modifier.padding(top = 24.dp),
            )
        } else if (activeLanguage != LANGUAGE_ALL) {
            EmptyState(
                icon = Icons.Rounded.MenuBook,
                title = "В истории пусто",
                message = "Среди записей истории нет тайтлов для фильтра «${displayLanguage(activeLanguage)}».",
                actionLabel = "Показать все языки",
                onAction = onResetLanguageFilter,
                modifier = Modifier.padding(top = 24.dp),
            )
        } else {
            EmptyState(
                icon = Icons.Rounded.MenuBook,
                title = "История пуста",
                message = "Начните читать любой тайтл — здесь появится прогресс, и вы сможете продолжить с того же места.",
                actionLabel = "Найти тайтлы",
                onAction = onGoSearch,
                modifier = Modifier.padding(top = 24.dp),
            )
        }
        return
    }
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "history_header") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "${history.size} ${pluralRecords(history.size)}",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onClear) {
                    Text("Очистить историю", color = MaterialTheme.colorScheme.error)
                }
            }
        }
        items(count = history.size, key = { idx -> "history_${history[idx].title.key}" }) { idx ->
            val entry = history[idx]
            HistoryRow(
                entry = entry,
                onClick = { onResume(entry) },
                onDelete = { onDelete(entry.title.key) },
            )
        }
    }
}

@Composable
private fun HistoryRow(
    entry: HistoryEntryDto,
    onClick: () -> Unit,
    onDelete: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.clickable(onClick = onClick).padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CoverImage(
                url = entry.title.thumbCoverUrl(),
                title = entry.title.title,
                modifier = Modifier.width(60.dp).height(84.dp),
                shape = RoundedCornerShape(14.dp),
            )
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(
                    text = entry.title.title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = chapterDisplayTitle(entry.chapter),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { historyProgress(entry) },
                    modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    drawStopIndicator = {},
                )
                Spacer(Modifier.height(5.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = when {
                            entry.finished -> "Дочитано"
                            entry.totalPages > 0 -> "Стр. ${entry.page + 1} из ${entry.totalPages}"
                            else -> "Читается"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = relativeDate(entry.readAt).ifBlank { relativeDate(entry.updatedAt) },
                        style = MaterialTheme.typography.labelSmall,
                        color = Ml.Amber,
                    )
                }
            }
            Box {
                IconButton(onClick = { menu = true }) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = "Действия",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text("Продолжить") },
                        onClick = {
                            menu = false
                            onClick()
                        },
                        leadingIcon = { Icon(Icons.Rounded.PlayArrow, contentDescription = null) },
                    )
                    DropdownMenuItem(
                        text = { Text("Удалить из истории") },
                        onClick = {
                            menu = false
                            onDelete()
                        },
                        leadingIcon = { Icon(Icons.Rounded.DeleteOutline, contentDescription = null) },
                    )
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Library shelves (полки): management dialogs
// ---------------------------------------------------------------------------

/** Which shelf dialog is currently shown; only one AlertDialog is composed at a time. */
private sealed interface ShelfDialogState {
    data object Overview : ShelfDialogState
    data class Rename(val category: CategoryDto) : ShelfDialogState
    data class Delete(val category: CategoryDto) : ShelfDialogState
}

/** «Полки»: list + create, rename, or delete-confirmation — one dialog at a time. */
@Composable
private fun ShelfDialogs(
    vm: AppViewModel,
    onDismissAll: () -> Unit,
) {
    val categories by vm.categories.collectAsStateWithLifecycle()
    val assignments by vm.categoryAssignments.collectAsStateWithLifecycle()
    var state by remember { mutableStateOf<ShelfDialogState>(ShelfDialogState.Overview) }
    when (val current = state) {
        ShelfDialogState.Overview -> ShelfListDialog(
            categories = categories,
            assignments = assignments,
            onDismiss = onDismissAll,
            onRename = { state = ShelfDialogState.Rename(it) },
            onDelete = { state = ShelfDialogState.Delete(it) },
            onCreate = { name, onResult -> vm.createCategory(name, onResult) },
        )
        is ShelfDialogState.Rename -> ShelfRenameDialog(
            category = current.category,
            onDismiss = { state = ShelfDialogState.Overview },
            onRename = { name, onResult -> vm.renameCategory(current.category.id, name, onResult) },
        )
        is ShelfDialogState.Delete -> ShelfDeleteDialog(
            category = current.category,
            onDismiss = { state = ShelfDialogState.Overview },
            onDelete = { onResult -> vm.deleteCategory(current.category.id, onResult) },
        )
    }
}

/** Overview dialog: inline «Новая полка» field and one row per shelf with rename/delete actions. */
@Composable
private fun ShelfListDialog(
    categories: List<CategoryDto>,
    assignments: Map<String, List<String>>,
    onDismiss: () -> Unit,
    onRename: (CategoryDto) -> Unit,
    onDelete: (CategoryDto) -> Unit,
    onCreate: (String, (Result<CategoryDto>) -> Unit) -> Unit,
) {
    var newName by remember { mutableStateOf("") }
    var creating by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val submit: () -> Unit = submit@{
        if (creating) return@submit
        creating = true
        error = null
        onCreate(newName) { result ->
            creating = false
            result.onSuccess {
                newName = ""
                error = null
            }.onFailure { t ->
                error = t.friendlyMessage()
            }
        }
    }
    AlertDialog(
        onDismissRequest = { if (!creating) onDismiss() },
        title = { Text("Полки") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 440.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "Полки фильтруют «Мои тайтлы». Удаление полки не убирает тайтлы из библиотеки.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ShelfNameField(
                        value = newName,
                        onValueChange = {
                            newName = it.take(60)
                            if (error != null) error = null
                        },
                        placeholder = "Новая полка",
                        modifier = Modifier.weight(1f),
                    )
                    FilledTonalButton(
                        onClick = submit,
                        enabled = !creating,
                        shape = RoundedCornerShape(16.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    ) {
                        Text("Создать", style = MaterialTheme.typography.labelLarge, maxLines = 1)
                    }
                }
                error?.let { message ->
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (categories.isEmpty()) {
                    Text(
                        text = "Полок пока нет. Создайте первую — например, «Любимое» или «Читаю сейчас».",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    categories.forEach { category ->
                        val count = assignments.values.count { ids -> category.id in ids }
                        Surface(
                            shape = RoundedCornerShape(18.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.padding(start = 14.dp, end = 2.dp, top = 4.dp, bottom = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = category.name,
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = if (count == 0) "Пока пусто" else "Тайтлов: $count",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                IconButton(onClick = { onRename(category) }) {
                                    Icon(
                                        imageVector = Icons.Rounded.Edit,
                                        contentDescription = "Переименовать полку «${category.name}»",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                                IconButton(onClick = { onDelete(category) }) {
                                    Icon(
                                        imageVector = Icons.Rounded.DeleteOutline,
                                        contentDescription = "Удалить полку «${category.name}»",
                                        tint = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, enabled = !creating) { Text("Готово") }
        },
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(28.dp),
    )
}

/** Rename dialog: pre-filled field, saves via `category.upsert` and shows duplicate/blank errors inline. */
@Composable
private fun ShelfRenameDialog(
    category: CategoryDto,
    onDismiss: () -> Unit,
    onRename: (String, (Result<CategoryDto>) -> Unit) -> Unit,
) {
    var name by remember(category.id) { mutableStateOf(category.name) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val submit: () -> Unit = submit@{
        if (saving) return@submit
        if (name.trim() == category.name) {
            onDismiss()
            return@submit
        }
        saving = true
        error = null
        onRename(name) { result ->
            saving = false
            result.onSuccess { onDismiss() }.onFailure { t -> error = t.friendlyMessage() }
        }
    }
    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text("Переименовать полку") },
        text = {
            Column {
                ShelfNameField(
                    value = name,
                    onValueChange = {
                        name = it.take(60)
                        if (error != null) error = null
                    },
                    placeholder = "Название полки",
                )
                error?.let { message ->
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = submit, enabled = !saving) { Text("Сохранить") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !saving) { Text("Отмена") }
        },
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(28.dp),
    )
}

/** Delete confirmation: removing a shelf never removes titles from the library. */
@Composable
private fun ShelfDeleteDialog(
    category: CategoryDto,
    onDismiss: () -> Unit,
    onDelete: ((Result<Boolean>) -> Unit) -> Unit,
) {
    var deleting by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = { if (!deleting) onDismiss() },
        title = { Text("Удалить полку?") },
        text = {
            Column {
                Text(
                    text = "Полка «${category.name}» будет удалена. Тайтлы останутся в библиотеке — удалятся только привязки к этой полке.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                error?.let { message ->
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !deleting,
                onClick = {
                    if (deleting) return@TextButton
                    deleting = true
                    error = null
                    onDelete { result ->
                        deleting = false
                        result.onSuccess { onDismiss() }.onFailure { t -> error = t.friendlyMessage() }
                    }
                },
            ) {
                Text("Удалить", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !deleting) { Text("Отмена") }
        },
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(28.dp),
    )
}

/** Rounded name field shared by the shelf dialogs (same look as the saved-search dialog field). */
@Composable
private fun ShelfNameField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
) {
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        modifier = modifier,
        decorationBox = { inner ->
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (value.isEmpty()) {
                    Text(
                        text = placeholder,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                inner()
            }
        },
    )
}

/**
 * «Новая полка» dialog used from the title screen: calls `createCategory` and shows the core
 * validation error (blank/duplicate name, shelf limit) inline, keeping the dialog open for a retry.
 */
@Composable
internal fun NewShelfDialog(
    onDismiss: () -> Unit,
    onCreate: (String, (Result<CategoryDto>) -> Unit) -> Unit,
    onCreated: (CategoryDto) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val submit: () -> Unit = submit@{
        if (saving) return@submit
        saving = true
        error = null
        onCreate(name) { result ->
            saving = false
            result.onSuccess { created ->
                error = null
                onCreated(created)
            }.onFailure { t ->
                error = t.friendlyMessage()
            }
        }
    }
    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text("Новая полка") },
        text = {
            Column {
                Text(
                    text = "Полка появится в фильтрах «Мои тайтлы» и в блоке «Полки» на странице тайтла.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                ShelfNameField(
                    value = name,
                    onValueChange = {
                        name = it.take(60)
                        if (error != null) error = null
                    },
                    placeholder = "Например, «Любимое»",
                )
                error?.let { message ->
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = submit, enabled = !saving) { Text("Создать") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !saving) { Text("Отмена") }
        },
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(28.dp),
    )
}
