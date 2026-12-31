package com.mangalume.reader.ui.screens

import android.content.SharedPreferences
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.Bookmarks
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RemoveCircleOutline
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mangalume.reader.AppViewModel
import com.mangalume.reader.MainTab
import com.mangalume.reader.SearchScope
import com.mangalume.reader.SearchState
import com.mangalume.reader.SourceSearchState
import com.mangalume.reader.SourceSearchStatus
import com.mangalume.reader.catalog.CatalogIndexProgress
import com.mangalume.reader.data.FilterDto
import com.mangalume.reader.data.QUICK_FILTERS
import com.mangalume.reader.data.QUICK_TAG_IDS
import com.mangalume.reader.data.QuickFilter
import com.mangalume.reader.data.RelaxKind
import com.mangalume.reader.data.SavedSearchDto
import com.mangalume.reader.data.buildAliasIndex
import com.mangalume.reader.data.buildTagLabelMap
import com.mangalume.reader.data.expression
import com.mangalume.reader.data.isQuickActive
import com.mangalume.reader.data.pluralRecords
import com.mangalume.reader.data.pluralSources
import com.mangalume.reader.data.pluralTitles
import com.mangalume.reader.data.relativeDate
import com.mangalume.reader.data.relaxations
import com.mangalume.reader.data.summary
import com.mangalume.reader.enabledVisible
import com.mangalume.reader.languageLabel
import com.mangalume.reader.pinnedVisible
import com.mangalume.reader.privacy.PrivacyPolicy
import com.mangalume.reader.ui.components.ChipFlow
import com.mangalume.reader.ui.components.CircleIconButton
import com.mangalume.reader.ui.components.MlTopHeader
import com.mangalume.reader.ui.components.NoOverscroll
import com.mangalume.reader.ui.components.Pill
import com.mangalume.reader.ui.components.SectionHeader
import com.mangalume.reader.ui.components.TitleCard
import com.mangalume.reader.ui.components.TitleCardShimmer
import com.mangalume.reader.ui.theme.Ml
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

@Composable
fun SearchScreen(vm: AppViewModel) {
    val state by vm.searchState.collectAsStateWithLifecycle()
    val query by vm.searchQuery.collectAsStateWithLifecycle()
    val filter by vm.searchFilter.collectAsStateWithLifecycle()
    val scope by vm.searchScope.collectAsStateWithLifecycle()
    val tags by vm.tags.collectAsStateWithLifecycle()
    val tagsError by vm.tagsError.collectAsStateWithLifecycle()
    val saved by vm.savedSearches.collectAsStateWithLifecycle()
    val srcState by vm.sourcesState.collectAsStateWithLifecycle()
    val adult by vm.adultEnabled.collectAsStateWithLifecycle()
    val incognito by vm.incognito.collectAsStateWithLifecycle()
    val catalog by vm.catalogIndexState.collectAsStateWithLifecycle()
    val searchRatings by vm.searchRatings.collectAsStateWithLifecycle()

    var sheetOpen by rememberSaveable { mutableStateOf(false) }
    var saveDialogOpen by rememberSaveable { mutableStateOf(false) }
    var hubOpen by rememberSaveable { mutableStateOf(false) }
    var sourcesExpanded by rememberSaveable { mutableStateOf(false) }
    // Scope chips + active filter chips can be collapsed into a one-line summary to give results more room.
    var controlsCollapsed by rememberSaveable { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    val gridState = rememberLazyGridState()

    val prefs = vm.container.prefs
    var recentSearches by remember { mutableStateOf(loadRecentSearches(prefs)) }

    val aliasIndex = remember(tags) { buildAliasIndex(tags) }
    val tagLabels = remember(tags) { buildTagLabelMap(tags) }
    val pinnedCount = remember(srcState, adult) { srcState.pinnedVisible(adult).size }
    val enabledCount = remember(srcState, adult) { srcState.enabledVisible(adult).size }

    // Every search triggered from the UI records its (non-blank) query in "Мои поиски".
    val applyFilters: (FilterDto) -> Unit = { next ->
        recentSearches = recordRecentSearch(prefs, query, incognito)
        vm.applySearchFilter(next)
    }

    // "Только 18+" is an exclusive toggle: activating it clears SAFE/SUGGESTIVE, deactivating removes ADULT.
    val adultOnlyActive = "ADULT" in filter.contentRatings
    val toggleAdultOnly: () -> Unit = {
        val next = if (adultOnlyActive) {
            filter.copy(contentRatings = filter.contentRatings - "ADULT")
        } else {
            filter.copy(contentRatings = listOf("ADULT"))
        }
        applyFilters(next)
    }

    val quickFilters = remember(tagLabels, adult) {
        val fallback = mapOf(
            "isekai" to "Исекай",
            "fantasy" to "Фэнтези",
            "romance" to "Романтика",
            "action" to "Экшен",
            "comedy" to "Комедия",
            "drama" to "Драма",
        )
        val tagChips = QUICK_TAG_IDS.map { id -> QuickFilter(label = tagLabels[id] ?: fallback[id] ?: id, tagId = id) }
        // The generic adult chip is replaced by the dedicated "Только 18+" toggle below.
        val extra = QUICK_FILTERS.filter { it.tagId == null && !it.adultOnly }
        tagChips + extra
    }

    LaunchedEffect(Unit) { vm.onSearchTabEnter() }
    LaunchedEffect(state.requestId) {
        if (state.requestId != 0L) {
            // Every new search compacts the controls area automatically; the summary bar expands it back.
            controlsCollapsed = true
            runCatching { gridState.scrollToItem(0) }
        } else {
            controlsCollapsed = false
        }
    }
    // v0.3.0: one batched ratings.aggregate call per results update (failures are silent).
    LaunchedEffect(state.items) { vm.refreshSearchRatings(state.items) }

    Column(Modifier.fillMaxSize()) {
        MlTopHeader(
            title = "Поиск",
            subtitle = when {
                enabledCount == 0 -> "Включите источники, чтобы начать поиск"
                else -> "$enabledCount ${pluralSources(enabledCount)} · закреплено $pinnedCount"
            },
            actions = {
                CircleIconButton(
                    icon = Icons.Rounded.AutoAwesome,
                    contentDescription = "ИИ-поиск",
                    onClick = vm::openAiSearch,
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                )
                CircleIconButton(Icons.Rounded.Hub, "Источники", onClick = vm::openSources)
                CircleIconButton(Icons.Rounded.Settings, "Настройки", onClick = vm::openSettings)
            },
        )

        // ------------------------------------------------------------ Search row
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SearchField(
                query = query,
                onQueryChange = { vm.searchQuery.value = it },
                onSubmit = {
                    focusManager.clearFocus()
                    recentSearches = recordRecentSearch(prefs, query, incognito)
                    vm.submitSearch()
                },
                onClear = {
                    focusManager.clearFocus()
                    vm.clearSearchQuery()
                },
                onBookmarks = { hubOpen = true },
                modifier = Modifier.weight(1f),
            )
            Box {
                val count = filter.activeCount()
                CircleIconButton(
                    icon = Icons.Rounded.Tune,
                    contentDescription = "Фильтры",
                    onClick = { sheetOpen = true },
                    containerColor = if (count > 0) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                    tint = if (count > 0) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                    size = 56.dp,
                    iconSize = 24.dp,
                )
                if (count > 0) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .offset(x = 2.dp, y = (-2).dp)
                            .size(21.dp)
                            .clip(CircleShape)
                            .background(Ml.Amber),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = count.toString(),
                            style = MaterialTheme.typography.labelSmall,
                            color = Ml.OnAmber,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
        }

        // ------------------------------------------- Collapsible controls summary bar
        // The AI search entry lives in the header sparkle button only (no big card here anymore).
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                shape = RoundedCornerShape(50),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                contentColor = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 40.dp)
                    .clip(RoundedCornerShape(50))
                    .clickable { controlsCollapsed = !controlsCollapsed },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Tune,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = buildString {
                            append(if (scope == SearchScope.PINNED) "Закреплённые ($pinnedCount)" else "Все проверенные ($enabledCount)")
                            val activeFilters = filter.activeCount()
                            if (activeFilters > 0) append(" · фильтров: $activeFilters")
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(
                        imageVector = if (controlsCollapsed) Icons.Rounded.ExpandMore else Icons.Rounded.ExpandLess,
                        contentDescription = if (controlsCollapsed) "Показать область и фильтры" else "Свернуть область и фильтры",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = !controlsCollapsed,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            Column {
        // ------------------------------------------------------------- Scope row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Pill(
                text = "Закреплённые ($pinnedCount)",
                containerColor = if (scope == SearchScope.PINNED) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                contentColor = if (scope == SearchScope.PINNED) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                borderColor = if (scope == SearchScope.PINNED) null else MaterialTheme.colorScheme.outlineVariant,
                leadingIcon = if (scope == SearchScope.PINNED) Icons.Rounded.Check else null,
                onClick = {
                    recentSearches = recordRecentSearch(prefs, query, incognito)
                    vm.setSearchScope(SearchScope.PINNED)
                },
                textStyle = MaterialTheme.typography.labelMedium,
                isSelected = scope == SearchScope.PINNED,
            )
            Pill(
                text = "${SearchScope.ALL.label} ($enabledCount)",
                containerColor = if (scope == SearchScope.ALL) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                contentColor = if (scope == SearchScope.ALL) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                borderColor = if (scope == SearchScope.ALL) null else MaterialTheme.colorScheme.outlineVariant,
                leadingIcon = if (scope == SearchScope.ALL) Icons.Rounded.Check else null,
                onClick = {
                    recentSearches = recordRecentSearch(prefs, query, incognito)
                    vm.setSearchScope(SearchScope.ALL)
                },
                textStyle = MaterialTheme.typography.labelMedium,
                isSelected = scope == SearchScope.ALL,
            )
        }

        // ------------------------------------------------------ Active filters
        if (filter.activeCount() > 0) {
            LazyRow(
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                contentPadding = PaddingValues(horizontal = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(count = filter.includeTags.size, key = { "inc_${filter.includeTags[it]}" }) { i ->
                    val id = filter.includeTags[i]
                    ActiveFilterChip(
                        text = tagLabels[id] ?: id,
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        leadingIcon = Icons.Rounded.Check,
                        onRemove = { applyFilters(filter.copy(includeTags = filter.includeTags - id)) },
                    )
                }
                if (filter.includeTags.size >= 2 && filter.tagMode != "any") {
                    item(key = "tag_mode_any") {
                        ActiveFilterChip(
                            text = "Все жанры (И)",
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            onRemove = { applyFilters(filter.copy(tagMode = "any")) },
                        )
                    }
                } else if (filter.tagMode == "any" && filter.includeTags.size >= 2) {
                    item(key = "tag_mode_all") {
                        ActiveFilterChip(
                            text = "Любой из жанров (ИЛИ)",
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            onRemove = { applyFilters(filter.copy(tagMode = "all")) },
                        )
                    }
                }
                items(count = filter.excludeTags.size, key = { "exc_${filter.excludeTags[it]}" }) { i ->
                    val id = filter.excludeTags[i]
                    ActiveFilterChip(
                        text = tagLabels[id] ?: id,
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                        leadingIcon = Icons.Rounded.RemoveCircleOutline,
                        onRemove = { applyFilters(filter.copy(excludeTags = filter.excludeTags - id)) },
                    )
                }
                items(count = filter.states.size, key = { "state_${filter.states[it]}" }) { i ->
                    val st = filter.states[i]
                    val label = com.mangalume.reader.data.STATUS_OPTIONS.firstOrNull { it.value == st }?.label ?: st
                    ActiveFilterChip(
                        text = label,
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        onRemove = { applyFilters(filter.copy(states = filter.states - st)) },
                    )
                }
                items(count = filter.types.size, key = { "type_${filter.types[it]}" }) { i ->
                    val tp = filter.types[i]
                    val label = com.mangalume.reader.data.TYPE_OPTIONS.firstOrNull { it.value == tp }?.label ?: tp
                    ActiveFilterChip(
                        text = label,
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        onRemove = { applyFilters(filter.copy(types = filter.types - tp)) },
                    )
                }
                items(count = filter.contentRatings.size, key = { "rating_${filter.contentRatings[it]}" }) { i ->
                    val rt = filter.contentRatings[i]
                    val label = com.mangalume.reader.data.RATING_OPTIONS.firstOrNull { it.value == rt }?.label ?: rt
                    ActiveFilterChip(
                        text = if (rt == "ADULT") "18+" else label,
                        containerColor = if (rt == "ADULT") MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                        contentColor = if (rt == "ADULT") MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface,
                        onRemove = { applyFilters(filter.copy(contentRatings = filter.contentRatings - rt)) },
                    )
                }
                if (filter.yearFrom != null || filter.yearTo != null) {
                    item(key = "year_filter") {
                        val yt = when {
                            filter.yearFrom != null && filter.yearTo != null -> "Год $filter.yearFrom–${filter.yearTo}"
                            filter.yearFrom != null -> "Год от ${filter.yearFrom}"
                            else -> "Год до ${filter.yearTo}"
                        }
                        ActiveFilterChip(
                            text = yt,
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                            onRemove = { applyFilters(filter.copy(yearFrom = null, yearTo = null)) },
                        )
                    }
                }
                if (filter.sort != "relevance") {
                    item(key = "sort_filter") {
                        val label = com.mangalume.reader.data.SORT_OPTIONS.firstOrNull { it.value == filter.sort }?.label ?: filter.sort
                        ActiveFilterChip(
                            text = label,
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                            onRemove = { applyFilters(filter.copy(sort = "relevance")) },
                        )
                    }
                }
                item(key = "reset_filters") {
                    Pill(
                        text = "Сбросить",
                        containerColor = Color.Transparent,
                        contentColor = MaterialTheme.colorScheme.primary,
                        borderColor = MaterialTheme.colorScheme.outlineVariant,
                        leadingIcon = Icons.Rounded.Refresh,
                        onClick = { applyFilters(FilterDto()) },
                        textStyle = MaterialTheme.typography.labelMedium,
                    )
                }
            }
        }
            }
        }

        // ---------------------------------------------------------------- Results
        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 148.dp),
            state = gridState,
            modifier = Modifier.fillMaxSize().padding(top = 2.dp),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 28.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val idle = state.requestId == 0L && !state.active && !state.finished
            if (idle) {
                // ---------------------------------------------------- Landing
                item(key = "landing_quick", span = { GridItemSpan(maxLineSpan) }) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        SectionHeader(title = "С чего начать", subtitle = "Популярные жанры и статусы")
                        ChipFlow {
                            quickFilters.forEach { q ->
                                val active = filter.isQuickActive(q)
                                Pill(
                                    text = q.label,
                                    leadingIcon = if (active) Icons.Rounded.Check else null,
                                    containerColor = if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                                    contentColor = if (active) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                                    onClick = {
                                        recentSearches = recordRecentSearch(prefs, query, incognito)
                                        vm.toggleQuickFilter(q)
                                    },
                                    textStyle = MaterialTheme.typography.labelLarge,
                                    isSelected = active,
                                )
                            }
                            if (adult) {
                                AdultOnlyChip(active = adultOnlyActive, onClick = toggleAdultOnly)
                            }
                        }
                    }
                }
                item(key = "catalog_panel", span = { GridItemSpan(maxLineSpan) }) {
                    CatalogPanelCard(
                        catalog = catalog,
                        indexSize = state.indexSize,
                        onRebuildRu = { vm.refreshCatalogIndex("ru") },
                        onRebuildAll = { vm.refreshCatalogIndex(null, forceFull = true) },
                        onCancel = { vm.cancelCatalogIndex() },
                    )
                }
                item(key = "landing_saved_header", span = { GridItemSpan(maxLineSpan) }) {
                    SectionHeader(
                        title = "Сохранённые поиски",
                        subtitle = if (saved.isEmpty()) "Пока пусто" else "${saved.size} ${pluralRecords(saved.size)}",
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
                if (saved.isEmpty()) {
                    item(key = "landing_saved_empty", span = { GridItemSpan(maxLineSpan) }) {
                        Surface(
                            shape = RoundedCornerShape(22.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Rounded.BookmarkBorder, contentDescription = null, tint = Ml.Amber, modifier = Modifier.size(22.dp))
                                Spacer(Modifier.width(12.dp))
                                Text(
                                    text = "Сохраняйте удачные запросы и фильтры значком закладки в строке поиска — они появятся здесь.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                } else {
                    items(
                        count = saved.size,
                        key = { "landing_saved_$it" },
                        span = { GridItemSpan(maxLineSpan) },
                    ) { idx ->
                        val s = saved[idx]
                        SavedSearchRow(
                            saved = s,
                            tagLabels = tagLabels,
                            onApply = {
                                recentSearches = recordRecentSearch(prefs, s.query, incognito)
                                vm.applySavedSearch(s)
                            },
                            onDelete = { vm.deleteSavedSearch(s.id) },
                        )
                    }
                }
            } else {
                // ------------------------------------------- Discover suggestions
                val discover = state.query.isBlank() && state.filter.activeCount() == 0
                if (discover) {
                    item(key = "discover_suggestions", span = { GridItemSpan(maxLineSpan) }) {
                        DiscoverSuggestions(
                            quick = quickFilters,
                            saved = saved,
                            selectedQuick = { q -> filter.isQuickActive(q) },
                            onQuick = {
                                recentSearches = recordRecentSearch(prefs, query, incognito)
                                vm.toggleQuickFilter(it)
                            },
                            onSaved = {
                                recentSearches = recordRecentSearch(prefs, it.query, incognito)
                                vm.applySavedSearch(it)
                            },
                            showAdultOnly = adult,
                            adultOnlyActive = adultOnlyActive,
                            onAdultOnly = toggleAdultOnly,
                        )
                    }
                }
                // --------------------------------------------------- Catalog panel
                // The big catalog card is only shown in the discover (no query/filters) view or while an
                // indexing run is active; during a real search it would push results half a screen down.
                if (discover || catalog.active) {
                    item(key = "catalog_panel", span = { GridItemSpan(maxLineSpan) }) {
                        CatalogPanelCard(
                            catalog = catalog,
                            indexSize = state.indexSize,
                            onRebuildRu = { vm.refreshCatalogIndex("ru") },
                            onRebuildAll = { vm.refreshCatalogIndex(null, forceFull = true) },
                            onCancel = { vm.cancelCatalogIndex() },
                        )
                    }
                }
                // -------------------------------------------------- Coverage card
                item(key = "coverage", span = { GridItemSpan(maxLineSpan) }) {
                    CoverageCard(
                        state = state,
                        expanded = sourcesExpanded,
                        onToggleExpanded = { sourcesExpanded = !sourcesExpanded },
                        onRefresh = { vm.refreshSearch() },
                        onCancel = vm::cancelSearch,
                        compact = !discover,
                    )
                }
                if (state.fromCache && state.active && state.cachedCount > 0) {
                    item(key = "cache_banner", span = { GridItemSpan(maxLineSpan) }) {
                        BannerCard(
                            icon = Icons.Rounded.History,
                            text = "Показано из кэша, идёт поиск по источникам…",
                            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                }
                if (!state.active && state.finished && state.fromCache && state.liveCount == 0 && state.cachedCount > 0) {
                    item(key = "cache_only_banner", span = { GridItemSpan(maxLineSpan) }) {
                        BannerCard(
                            icon = Icons.Rounded.History,
                            text = "Источники не дали совпадений — показаны ${state.cachedCount} ${pluralTitles(state.cachedCount)} из локального кэша.",
                            containerColor = Ml.Amber.copy(alpha = 0.16f),
                            contentColor = Ml.AmberSoft,
                        )
                    }
                }
                val message = state.message
                if (message != null) {
                    item(key = "state_message", span = { GridItemSpan(maxLineSpan) }) {
                        val languageFallbackAction = state.languageFallback && state.totalSelected > 0
                        MessageCard(
                            text = message,
                            actionLabel = when {
                                languageFallbackAction -> "Искать на всех языках"
                                state.totalSelected == 0 -> "Открыть источники"
                                else -> null
                            },
                            onAction = when {
                                languageFallbackAction -> ({ vm.searchAllLanguages() })
                                state.totalSelected == 0 -> ({ vm.openSources() })
                                else -> null
                            },
                        )
                    }
                }
                val error = state.error
                if (error != null) {
                    item(key = "state_error", span = { GridItemSpan(maxLineSpan) }) {
                        com.mangalume.reader.ui.components.ErrorCard(
                            message = error,
                            title = "Поиск прерван",
                            onRetry = { vm.refreshSearch() },
                        )
                    }
                }
                if (state.isZeroResult && message == null && error == null) {
                    item(key = "zero_results", span = { GridItemSpan(maxLineSpan) }) {
                        ZeroResultsCard(
                            state = state,
                            tagLabels = tagLabels,
                            onRelax = { applyFilters(it) },
                            onOpenSources = { vm.openSources() },
                            onRetry = { vm.refreshSearch() },
                            onBuildCatalog = { vm.refreshCatalogIndex("ru") },
                            onSearchAllVerified = if (state.scope != SearchScope.ALL) {
                                {
                                    recentSearches = recordRecentSearch(prefs, query, incognito)
                                    if (scope != SearchScope.ALL) {
                                        vm.setSearchScope(SearchScope.ALL)
                                    } else {
                                        vm.refreshSearch()
                                    }
                                }
                            } else {
                                null
                            },
                        )
                    }
                }
                if (state.active && state.items.isEmpty() && message == null) {
                    items(count = 6, key = { "search_shimmer_$it" }) {
                        TitleCardShimmer()
                    }
                }
                items(
                    items = state.items,
                    key = { "result_${it.key}" },
                    contentType = { "title" },
                ) { title ->
                    TitleCard(
                        title = title,
                        onClick = { vm.openTitle(title, MainTab.SEARCH) },
                        aliasIndex = aliasIndex,
                        aggregate = searchRatings[title.key],
                    )
                }
            }
        }
    }

    if (sheetOpen) {
        FilterSheet(
            current = filter,
            tags = tags,
            tagsError = tagsError,
            adultEnabled = adult,
            query = query.trim(),
            scopeLabel = if (scope == SearchScope.PINNED) "Закреплённые источники" else "${SearchScope.ALL.label} источники",
            previewCount = { q, f -> vm.previewCacheCount(q, f) },
            onDismiss = { sheetOpen = false },
            onApply = { f ->
                sheetOpen = false
                applyFilters(f)
            },
        )
    }

    if (hubOpen) {
        SearchHubSheet(
            query = query,
            filter = filter,
            tagLabels = tagLabels,
            saved = saved,
            recent = recentSearches,
            onDismiss = { hubOpen = false },
            onSaveCurrent = {
                hubOpen = false
                saveDialogOpen = true
            },
            onApplySaved = { s ->
                hubOpen = false
                recentSearches = recordRecentSearch(prefs, s.query, incognito)
                vm.applySavedSearch(s)
            },
            onDeleteSaved = { s -> vm.deleteSavedSearch(s.id) },
            onApplyRecent = { text ->
                hubOpen = false
                focusManager.clearFocus()
                vm.searchQuery.value = text
                recentSearches = recordRecentSearch(prefs, text, incognito)
                vm.submitSearch()
            },
            onRemoveRecent = { text ->
                recentSearches = recentSearches.filter { it != text }
                saveRecentSearches(prefs, recentSearches, incognito)
            },
            onClearRecent = {
                recentSearches = emptyList()
                saveRecentSearches(prefs, emptyList(), incognito)
            },
        )
    }

    if (saveDialogOpen) {
        val defaultName = remember(query, filter, tagLabels) {
            when {
                query.isNotBlank() -> query.trim().take(40)
                filter.activeCount() > 0 -> filter.summary(tagLabels).take(40)
                else -> "Поиск"
            }
        }
        SaveSearchDialog(
            defaultName = defaultName,
            onDismiss = { saveDialogOpen = false },
            onSave = { name ->
                saveDialogOpen = false
                vm.saveCurrentSearch(name)
            },
        )
    }
}

// ---------------------------------------------------------------------------
// Search field
// ---------------------------------------------------------------------------

@Composable
private fun SearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onClear: () -> Unit,
    onBookmarks: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(28.dp)
    BasicTextField(
        value = query,
        onValueChange = onQueryChange,
        modifier = modifier,
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { onSubmit() }),
        decorationBox = { innerTextField ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp)
                    .clip(shape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f), shape)
                    .padding(start = 14.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(8.dp))
                Box(Modifier.weight(1f)) {
                    if (query.isEmpty()) {
                        Text(
                            text = "Название, автор, жанр…",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    innerTextField()
                }
                if (query.isNotEmpty()) {
                    Box(
                        modifier = Modifier.size(30.dp).clip(CircleShape).clickable(onClick = onClear),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Очистить",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(17.dp),
                        )
                    }
                }
                Box(
                    modifier = Modifier.size(40.dp).clip(CircleShape).clickable(onClick = onBookmarks),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Bookmarks,
                        contentDescription = "Мои поиски: сохранить, сохранённые и недавние",
                        tint = Ml.Amber,
                        modifier = Modifier.size(21.dp),
                    )
                }
            }
        },
    )
}

// ---------------------------------------------------------------------------
// Chips / banners / coverage
// ---------------------------------------------------------------------------

@Composable
private fun ActiveFilterChip(
    text: String,
    containerColor: Color,
    contentColor: Color,
    onRemove: () -> Unit,
    leadingIcon: androidx.compose.ui.graphics.vector.ImageVector? = null,
) {
    Pill(
        text = text,
        containerColor = containerColor,
        contentColor = contentColor,
        leadingIcon = leadingIcon,
        trailingIcon = Icons.Rounded.Close,
        onClick = onRemove,
        textStyle = MaterialTheme.typography.labelMedium,
    )
}

@Composable
private fun BannerCard(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    text: String,
    containerColor: Color,
    contentColor: Color,
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = containerColor,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, contentDescription = null, tint = contentColor, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(10.dp))
            Text(text, style = MaterialTheme.typography.bodySmall, color = contentColor, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
private fun MessageCard(text: String, actionLabel: String?, onAction: (() -> Unit)?) {
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Icon(Icons.Rounded.Info, contentDescription = null, tint = Ml.Amber, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
                Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (actionLabel != null && onAction != null) {
                Spacer(Modifier.height(8.dp))
                TextButton(onClick = onAction) { Text(actionLabel) }
            }
        }
    }
}

@Composable
private fun DiscoverSuggestions(
    quick: List<QuickFilter>,
    saved: List<SavedSearchDto>,
    selectedQuick: (QuickFilter) -> Boolean,
    onQuick: (QuickFilter) -> Unit,
    onSaved: (SavedSearchDto) -> Unit,
    showAdultOnly: Boolean,
    adultOnlyActive: Boolean,
    onAdultOnly: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (saved.isNotEmpty()) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(count = saved.size, key = { "dsaved_$it" }) { idx ->
                    val s = saved[idx]
                    Pill(
                        text = s.name,
                        leadingIcon = Icons.Rounded.Bookmark,
                        containerColor = Ml.Amber.copy(alpha = 0.14f),
                        contentColor = Ml.AmberSoft,
                        onClick = { onSaved(s) },
                        textStyle = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(count = quick.size, key = { "dquick_${quick[it].label}" }) { idx ->
                val q = quick[idx]
                val active = selectedQuick(q)
                Pill(
                    text = q.label,
                    leadingIcon = if (active) Icons.Rounded.Check else null,
                    containerColor = if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = if (active) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                    onClick = { onQuick(q) },
                    textStyle = MaterialTheme.typography.labelLarge,
                    isSelected = active,
                )
            }
            if (showAdultOnly) {
                item(key = "dquick_adult_only") {
                    AdultOnlyChip(active = adultOnlyActive, onClick = onAdultOnly)
                }
            }
        }
    }
}

@Composable
private fun AdultOnlyChip(
    active: Boolean,
    onClick: () -> Unit,
) {
    Pill(
        text = "Только 18+",
        leadingIcon = if (active) Icons.Rounded.Check else null,
        containerColor = if (active) MaterialTheme.colorScheme.errorContainer else Ml.Rose.copy(alpha = 0.16f),
        contentColor = if (active) MaterialTheme.colorScheme.onErrorContainer else Ml.Rose,
        onClick = onClick,
        textStyle = MaterialTheme.typography.labelLarge,
        isSelected = active,
    )
}

@Composable
private fun CatalogPanelCard(
    catalog: CatalogIndexProgress,
    indexSize: Int,
    onRebuildRu: () -> Unit,
    onRebuildAll: () -> Unit,
    onCancel: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 10.dp)) {
            if (catalog.active) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.primaryContainer),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.History,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "Собираю каталог" + (catalog.language?.let { ": " + languageLabel(it) } ?: ""),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "${catalog.doneSources} из ${catalog.totalSources} источников · уже добавлено ${catalog.indexedTitles} ${pluralTitles(catalog.indexedTitles)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                if (catalog.totalSources > 0) {
                    val fraction = (catalog.doneSources.toFloat() / catalog.totalSources.toFloat()).coerceIn(0f, 1f)
                    LinearProgressIndicator(
                        progress = { fraction },
                        modifier = Modifier.fillMaxWidth().padding(end = 4.dp).height(5.dp).clip(CircleShape),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    )
                } else {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth().padding(end = 4.dp).height(5.dp).clip(CircleShape),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    )
                }
                val currentLine = listOfNotNull(
                    catalog.currentSource?.takeIf { it.isNotBlank() },
                    catalog.phase.takeIf { it.isNotBlank() },
                ).joinToString(" · ")
                if (currentLine.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = currentLine,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(end = 4.dp),
                    )
                }
                catalog.message?.takeIf { it.isNotBlank() }?.let { msg ->
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(end = 4.dp),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = onCancel,
                        modifier = Modifier.heightIn(min = 48.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Icon(Icons.Rounded.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Остановить", style = MaterialTheme.typography.labelLarge)
                    }
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Ml.Amber.copy(alpha = 0.15f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.History,
                            contentDescription = null,
                            tint = Ml.Amber,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f).padding(end = 4.dp)) {
                        Text(
                            text = if (indexSize > 0) "Каталог: $indexSize ${pluralTitles(indexSize)}" else "Каталог пуст",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = when {
                                indexSize == 0 -> "Соберите каталог русских источников — фильтры будут искать по тысячам тайтлов, а не по 1–2 страницам."
                                catalog.lastIndexedAt > 0L ->
                                    "Глубокий индекс: фильтры ищут мгновенно по всем сохранённым тайтлам. Последнее обновление: ${relativeDate(catalog.lastIndexedAt)}"
                                else -> "Глубокий индекс: фильтры ищут мгновенно по всем сохранённым тайтлам. Обновляется по кнопке."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                catalog.message?.takeIf { it.isNotBlank() }?.let { msg ->
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(end = 4.dp),
                    )
                }
                ChipFlow(Modifier.padding(top = 8.dp)) {
                    Pill(
                        text = "Обновить каталог RU",
                        leadingIcon = Icons.Rounded.Refresh,
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        onClick = onRebuildRu,
                        textStyle = MaterialTheme.typography.labelLarge,
                    )
                    TextButton(
                        onClick = onRebuildAll,
                        modifier = Modifier.heightIn(min = 40.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Text("Все языки", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}

@Composable
private fun CoverageCard(
    state: SearchState,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    onRefresh: () -> Unit,
    onCancel: () -> Unit = {},
    compact: Boolean = false,
) {
    Surface(
        shape = RoundedCornerShape(if (compact) 18.dp else 24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            Modifier.padding(
                start = 16.dp,
                end = 8.dp,
                top = if (compact) 6.dp else 12.dp,
                bottom = if (compact) 6.dp else 10.dp,
            )
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                when {
                    state.active -> CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        color = MaterialTheme.colorScheme.primary,
                        strokeWidth = 2.dp,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    )
                    state.errorCount == 0 -> Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = Ml.Mint, modifier = Modifier.size(20.dp))
                    else -> Icon(Icons.Rounded.ErrorOutline, contentDescription = null, tint = Ml.Amber, modifier = Modifier.size(20.dp))
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = if (compact) coverageCompactLine(state) else coverageLine(state),
                        style = if (compact) MaterialTheme.typography.labelLarge else MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = if (compact) 1 else 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!compact || expanded) {
                        Text(
                            text = coverageSubline(state),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (compact && state.active) {
                    TextButton(
                        onClick = onCancel,
                        modifier = Modifier.heightIn(min = 36.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Text("Стоп", style = MaterialTheme.typography.labelMedium)
                    }
                }
                CircleIconButton(
                    icon = Icons.Rounded.Refresh,
                    contentDescription = "Повторить поиск",
                    onClick = onRefresh,
                    containerColor = Color.Transparent,
                    tint = MaterialTheme.colorScheme.primary,
                    size = 36.dp,
                    iconSize = 18.dp,
                )
                if (compact && state.perSource.isNotEmpty()) {
                    CircleIconButton(
                        icon = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = if (expanded) "Скрыть подробности по источникам" else "Подробнее по источникам",
                        onClick = onToggleExpanded,
                        containerColor = Color.Transparent,
                        tint = MaterialTheme.colorScheme.primary,
                        size = 32.dp,
                        iconSize = 18.dp,
                    )
                }
            }
            Spacer(Modifier.height(if (compact) 6.dp else 10.dp))
            val fraction = if (state.totalSelected == 0) 0f else (state.sourcesDone.toFloat() / state.totalSelected.toFloat()).coerceIn(0f, 1f)
            LinearProgressIndicator(
                progress = { fraction },
                modifier = Modifier.fillMaxWidth().padding(end = 8.dp).height(if (compact) 4.dp else 5.dp).clip(CircleShape),
                color = when {
                    state.active -> MaterialTheme.colorScheme.primary
                    state.errorCount > 0 -> Ml.Amber
                    else -> Ml.Mint
                },
                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            )
            if (state.active && !compact) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 2.dp, end = 8.dp),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = onCancel,
                        modifier = Modifier.heightIn(min = 48.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Icon(Icons.Rounded.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Остановить", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
            if ((!compact || expanded) && state.skippedUnhealthy > 0) {
                Text(
                    text = "Пропущено проблемных источников: ${state.skippedUnhealthy} — они отключены до восстановления",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp, end = 8.dp),
                )
            }
            if ((!compact || expanded) && state.budgetExceeded) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp, end = 8.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Schedule,
                        contentDescription = null,
                        tint = Ml.Amber,
                        modifier = Modifier.padding(top = 1.dp).size(14.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "Достигнут лимит времени: часть источников не проверена. Сузьте область или используйте каталог.",
                        style = MaterialTheme.typography.labelSmall,
                        color = Ml.AmberSoft,
                    )
                }
            }
            if (state.perSource.isNotEmpty()) {
                if (!compact) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp, end = 8.dp)
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .clickable(onClick = onToggleExpanded)
                            .padding(horizontal = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = if (expanded) "Скрыть подробности" else "Подробнее по источникам (${state.perSource.size})",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f),
                        )
                        Icon(
                            imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                AnimatedVisibility(
                    visible = expanded,
                    enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically() + fadeOut(),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp, end = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        state.perSource.forEach { src ->
                            key(src.sourceId) {
                                SourceStatusRow(src)
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun coverageLine(state: SearchState): String {
    if (state.totalSelected == 0) {
        return when {
            state.active -> "Подготовка поиска…"
            state.finished -> "Источники не выбраны"
            else -> "Поиск не запущен"
        }
    }
    val found = "совпадений ${state.items.size}"
    val errors = if (state.errorCount > 0) " · ошибок ${state.errorCount}" else ""
    return "Опрошено ${state.sourcesDone} из ${state.totalSelected} · $found$errors"
}

/** Short one-line variant of [coverageLine] for the collapsed search results header. */
private fun coverageCompactLine(state: SearchState): String {
    if (state.totalSelected == 0) return coverageLine(state)
    val errors = if (state.errorCount > 0) " · ошибок ${state.errorCount}" else ""
    return if (state.active) {
        val found = if (state.items.isNotEmpty()) " · найдено ${state.items.size}" else ""
        "Ищу… ${state.sourcesDone}/${state.totalSelected}$found$errors"
    } else {
        "Найдено ${state.items.size}$errors"
    }
}

private fun coverageSubline(state: SearchState): String {
    val parts = ArrayList<String>()
    parts.add(state.scope.label)
    if (state.active) parts.add("ищу по источникам…")
    if (state.fromCache && state.cachedCount > 0) parts.add("из кэша: ${state.cachedCount}")
    if (state.catalogCount > 0) parts.add("в каталоге: ${state.catalogCount}")
    if (state.liveCount > 0) parts.add("из сети: ${state.liveCount}")
    if (state.indexSize > 0) parts.add("в индексе: ${state.indexSize}")
    return parts.joinToString(" · ")
}

@Composable
private fun SourceStatusRow(src: SourceSearchState) {
    val tint: Color
    val icon: androidx.compose.ui.graphics.vector.ImageVector
    val statusText: String
    when (src.status) {
        SourceSearchStatus.QUEUED -> {
            tint = MaterialTheme.colorScheme.onSurfaceVariant
            icon = Icons.Rounded.Schedule
            statusText = "в очереди"
        }
        SourceSearchStatus.SEARCHING -> {
            tint = MaterialTheme.colorScheme.primary
            icon = Icons.Rounded.Refresh
            statusText = "ищу…"
        }
        SourceSearchStatus.DONE -> {
            tint = Ml.Mint
            icon = Icons.Rounded.CheckCircle
            statusText = "найдено ${src.found}"
        }
        SourceSearchStatus.EMPTY -> {
            tint = MaterialTheme.colorScheme.onSurfaceVariant
            icon = Icons.Rounded.RemoveCircleOutline
            statusText = if (src.rejected > 0) "0 совпадений (отклонено ${src.rejected})" else "0 результатов"
        }
        SourceSearchStatus.ERROR -> {
            tint = MaterialTheme.colorScheme.error
            icon = Icons.Rounded.ErrorOutline
            statusText = "ошибка"
        }
        SourceSearchStatus.UNSUPPORTED -> {
            tint = Ml.Amber
            icon = Icons.Rounded.Info
            statusText = "не поддерживается"
        }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.padding(top = 1.dp).size(15.dp))
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = src.sourceName,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Text(
                    text = " · $statusText",
                    style = MaterialTheme.typography.labelMedium,
                    color = tint,
                    maxLines = 1,
                )
            }
            if (src.status == SourceSearchStatus.DONE && (src.rejected > 0 || src.unverified > 0)) {
                Text(
                    text = "кандидатов ${src.candidates}: совпало ${src.found}, отклонено ${src.rejected}, не подтверждено ${src.unverified}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (src.isError && !src.message.isNullOrBlank()) {
                Text(
                    text = src.message,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Zero results + relaxations
// ---------------------------------------------------------------------------

@Composable
private fun ZeroResultsCard(
    state: SearchState,
    tagLabels: Map<String, String>,
    onRelax: (FilterDto) -> Unit,
    onOpenSources: () -> Unit,
    onRetry: () -> Unit,
    onBuildCatalog: () -> Unit = {},
    onSearchAllVerified: (() -> Unit)? = null,
) {
    val expr = state.filter.expression(tagLabels, state.query)
    val relaxList = state.filter.relaxations(tagLabels)
    val errors = state.perSource.filter { it.isError && !it.message.isNullOrBlank() }
    val emptySources = state.perSource.filter { it.status == SourceSearchStatus.EMPTY }
    val showCatalogCta = state.indexSize < 100 || state.catalogCount == 0

    Surface(
        shape = RoundedCornerShape(26.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.SearchOff, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
                }
                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                    Text("Ничего не найдено", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
                    Text(
                        text = "Проверено источников: ${state.sourcesDone} из ${state.totalSelected}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
            Text("Применённое условие", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(4.dp))
            Text(
                text = expr,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.Medium,
            )
            Spacer(Modifier.height(8.dp))
            val stats = buildString {
                append("Совпадений: 0")
                if (state.rejectedTotal > 0) append(" · отклонено фильтром: ${state.rejectedTotal}")
                if (state.unverifiedTotal > 0) append(" · не подтверждено: ${state.unverifiedTotal}")
                if (state.errorCount > 0) append(" · ошибок источников: ${state.errorCount}")
            }
            Text(stats, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (state.skippedUnhealthy > 0) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Пропущено проблемных источников: ${state.skippedUnhealthy} — они отключены до восстановления.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (state.budgetExceeded) {
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.Top) {
                    Icon(
                        imageVector = Icons.Rounded.Schedule,
                        contentDescription = null,
                        tint = Ml.Amber,
                        modifier = Modifier.padding(top = 1.dp).size(15.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "Достигнут лимит времени: часть источников не проверена. Сузьте область поиска или ищите по каталогу — так быстрее.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Ml.AmberSoft,
                    )
                }
            }
            if (showCatalogCta || onSearchAllVerified != null) {
                Spacer(Modifier.height(14.dp))
                ChipFlow {
                    if (showCatalogCta) {
                        Pill(
                            text = "Собрать каталог RU",
                            leadingIcon = Icons.Rounded.History,
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            onClick = onBuildCatalog,
                            textStyle = MaterialTheme.typography.labelLarge,
                        )
                    }
                    onSearchAllVerified?.let { searchAll ->
                        Pill(
                            text = "Искать по всем проверенным",
                            leadingIcon = Icons.Rounded.Hub,
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                            onClick = searchAll,
                            textStyle = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            }
            if (emptySources.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "Не дали совпадений: ${emptySources.joinToString(", ") { it.sourceName }}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (errors.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                errors.take(3).forEach { e ->
                    Text(
                        text = "• ${e.sourceName}: ${e.message}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error.copy(alpha = 0.92f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (errors.size > 3) {
                    Text(
                        text = "и ещё ${errors.size - 3} ${pluralSources(errors.size - 3)} с ошибками",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (relaxList.isNotEmpty()) {
                Spacer(Modifier.height(16.dp))
                Text("Ослабить условие в один тап", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
                Spacer(Modifier.height(8.dp))
                ChipFlow {
                    relaxList.forEach { r ->
                        val icon = when (r.kind) {
                            RelaxKind.REMOVE_EXCLUDE -> Icons.Rounded.RemoveCircleOutline
                            RelaxKind.ANY_TAG -> Icons.Rounded.Tune
                            RelaxKind.CLEAR_ALL -> Icons.Rounded.Refresh
                            else -> Icons.Rounded.Close
                        }
                        val primaryChip = r.kind == RelaxKind.CLEAR_ALL
                        Pill(
                            text = r.label,
                            leadingIcon = icon,
                            containerColor = if (primaryChip) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                            contentColor = if (primaryChip) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                            onClick = { onRelax(r.transform(state.filter)) },
                            textStyle = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = onOpenSources) {
                    Icon(Icons.Rounded.Hub, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Источники")
                }
                TextButton(onClick = onRetry) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Повторить поиск")
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Saved searches
// ---------------------------------------------------------------------------

@Composable
private fun SavedSearchRow(
    saved: SavedSearchDto,
    tagLabels: Map<String, String>,
    onApply: () -> Unit,
    onDelete: () -> Unit,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerLow,
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = containerColor,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onApply)
                .padding(start = 12.dp, top = 10.dp, bottom = 10.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(RoundedCornerShape(13.dp))
                    .background(Ml.Amber.copy(alpha = 0.15f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.Bookmark, contentDescription = null, tint = Ml.Amber, modifier = Modifier.size(19.dp))
            }
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(
                    text = saved.name,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = saved.filter.expression(tagLabels, saved.query),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = onDelete) {
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = "Удалить поиск",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun SaveSearchDialog(
    defaultName: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    var name by remember { mutableStateOf(defaultName) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Сохранить поиск") },
        text = {
            Column {
                Text(
                    text = "Название сохранит запрос и все выбранные фильтры.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                BasicTextField(
                    value = name,
                    onValueChange = { name = it.take(60) },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    modifier = Modifier.fillMaxWidth(),
                    decorationBox = { inner ->
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                                .padding(horizontal = 14.dp, vertical = 12.dp)
                        ) {
                            if (name.isEmpty()) {
                                Text(
                                    text = "Например, «Исекай без гарема»",
                                    style = MaterialTheme.typography.bodyLarge,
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
        },
        confirmButton = {
            TextButton(onClick = { onSave(name) }) { Text("Сохранить") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена") }
        },
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(28.dp),
    )
}

// ---------------------------------------------------------------------------
// "Мои поиски" hub: current search, saved searches and recent queries
// ---------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SearchHubSheet(
    query: String,
    filter: FilterDto,
    tagLabels: Map<String, String>,
    saved: List<SavedSearchDto>,
    recent: List<String>,
    onDismiss: () -> Unit,
    onSaveCurrent: () -> Unit,
    onApplySaved: (SavedSearchDto) -> Unit,
    onDeleteSaved: (SavedSearchDto) -> Unit,
    onApplyRecent: (String) -> Unit,
    onRemoveRecent: (String) -> Unit,
    onClearRecent: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val dismissSheet: () -> Unit = {
        scope.launch { sheetState.hide() }.invokeOnCompletion {
            if (!sheetState.isVisible) onDismiss()
        }
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        // Long scrollable content: drag gestures are off so edge overscroll cannot wobble or
        // dismiss the sheet; the X button, scrim tap and system Back still close it.
        sheetGesturesEnabled = false,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
        dragHandle = {
            Box(Modifier.padding(top = 10.dp, bottom = 2.dp)) {
                Box(
                    Modifier
                        .width(42.dp)
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.outline.copy(alpha = 0.6f))
                )
            }
        },
    ) {
        NoOverscroll {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(start = 20.dp, end = 20.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end = 8.dp)) {
                        Text("Мои поиски", style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.onSurface)
                        Text(
                            text = "Текущий запрос, сохранённые поиски и недавние запросы.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(onClick = dismissSheet) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Закрыть",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }

                // ------------------------------------------------ Current search
                Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(14.dp)) {
                        Text(
                            text = "ТЕКУЩИЙ ПОИСК",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            letterSpacing = 0.7.sp,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = filter.expression(tagLabels, query.trim()),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            fontWeight = FontWeight.Medium,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(10.dp))
                        Button(
                            onClick = onSaveCurrent,
                            modifier = Modifier.fillMaxWidth().height(48.dp),
                            shape = RoundedCornerShape(16.dp),
                        ) {
                            Icon(Icons.Rounded.Bookmark, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Сохранить текущий поиск", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                        }
                    }
                }

                // ----------------------------------------------- Saved searches
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.Bookmark, contentDescription = null, tint = Ml.Amber, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "Сохранённые поиски",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = saved.size.toString(),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (saved.isEmpty()) {
                    Text(
                        text = "Пока ничего не сохранено. Настройте запрос и фильтры и нажмите «Сохранить текущий поиск».",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    saved.forEach { s ->
                        key(s.id) {
                            SavedSearchRow(
                                saved = s,
                                tagLabels = tagLabels,
                                onApply = { onApplySaved(s) },
                                onDelete = { onDeleteSaved(s) },
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            )
                        }
                    }
                }

                // ----------------------------------------------- Recent searches
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.History, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "Недавние запросы",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    if (recent.isNotEmpty()) {
                        TextButton(
                            onClick = onClearRecent,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Text("Очистить", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
                if (recent.isEmpty()) {
                    Text(
                        text = "Здесь появятся запросы, которые вы искали.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    recent.forEach { text ->
                        key("recent_$text") {
                            RecentSearchRow(
                                text = text,
                                onApply = { onApplyRecent(text) },
                                onRemove = { onRemoveRecent(text) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RecentSearchRow(
    text: String,
    onApply: () -> Unit,
    onRemove: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onApply)
                .padding(start = 12.dp, top = 4.dp, bottom = 4.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.History,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(17.dp),
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onRemove) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Убрать из недавних",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Recent searches persistence (SharedPreferences "mangalume_prefs" -> "recent_searches")
// ---------------------------------------------------------------------------

private const val KEY_RECENT_SEARCHES = "recent_searches"
private const val MAX_RECENT_SEARCHES = 12

private fun loadRecentSearches(prefs: SharedPreferences): List<String> {
    val raw = runCatching { prefs.getString(KEY_RECENT_SEARCHES, null) }.getOrNull() ?: return emptyList()
    if (raw.isBlank()) return emptyList()
    val decoded = runCatching {
        Json.decodeFromString(ListSerializer(String.serializer()), raw)
    }.getOrNull()
    // Tolerate a legacy newline-separated value if the JSON string is damaged.
    val items = decoded ?: raw.lines()
    return items.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(MAX_RECENT_SEARCHES)
}

private fun saveRecentSearches(prefs: SharedPreferences, items: List<String>, incognito: Boolean = false) {
    // Incognito: never write the "recent_searches" preference key.
    if (!PrivacyPolicy.shouldPersistSearch(incognito)) return
    runCatching {
        val raw = Json.encodeToString(ListSerializer(String.serializer()), items.take(MAX_RECENT_SEARCHES))
        prefs.edit().putString(KEY_RECENT_SEARCHES, raw).apply()
    }
}

private fun recordRecentSearch(prefs: SharedPreferences, rawQuery: String, incognito: Boolean = false): List<String> {
    val clean = rawQuery.trim()
    if (clean.isEmpty()) return loadRecentSearches(prefs)
    val current = loadRecentSearches(prefs)
    // Incognito: query is not remembered and the stored recent list stays untouched.
    if (!PrivacyPolicy.shouldPersistSearch(incognito)) return current
    val updated = (listOf(clean) + current.filter { !it.equals(clean, ignoreCase = true) })
        .take(MAX_RECENT_SEARCHES)
    saveRecentSearches(prefs, updated, incognito)
    return updated
}
