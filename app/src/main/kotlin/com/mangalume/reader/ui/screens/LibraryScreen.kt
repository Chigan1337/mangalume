package com.mangalume.reader.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mangalume.reader.AppViewModel
import com.mangalume.reader.MainTab
import com.mangalume.reader.data.HistoryEntryDto
import com.mangalume.reader.data.TagInfo
import com.mangalume.reader.data.bestCoverUrl
import com.mangalume.reader.data.buildAliasIndex
import com.mangalume.reader.data.chapterDisplayTitle
import com.mangalume.reader.data.displayTags
import com.mangalume.reader.data.historyProgress
import com.mangalume.reader.data.isAdultContent
import com.mangalume.reader.data.pluralRecords
import com.mangalume.reader.data.pluralTitles
import com.mangalume.reader.data.relativeDate
import com.mangalume.reader.data.thumbCoverUrl
import com.mangalume.reader.sources.TitleDto
import com.mangalume.reader.ui.components.CircleIconButton
import com.mangalume.reader.ui.components.CoverImage
import com.mangalume.reader.ui.components.EmptyState
import com.mangalume.reader.ui.components.ErrorCard
import com.mangalume.reader.ui.components.LoadingShimmer
import com.mangalume.reader.ui.components.MlSegmented
import com.mangalume.reader.ui.components.MlTopHeader
import com.mangalume.reader.ui.components.SectionHeader
import com.mangalume.reader.ui.components.TitleCard
import com.mangalume.reader.ui.components.TitleCardShimmer
import com.mangalume.reader.ui.theme.Ml

@Composable
fun LibraryScreen(vm: AppViewModel) {
    val rawLibrary by vm.library.collectAsStateWithLifecycle()
    val loading by vm.libraryLoading.collectAsStateWithLifecycle()
    val error by vm.libraryError.collectAsStateWithLifecycle()
    val rawHistory by vm.history.collectAsStateWithLifecycle()
    val historyLoading by vm.historyLoading.collectAsStateWithLifecycle()
    val adult by vm.adultEnabled.collectAsStateWithLifecycle()
    val tags by vm.tags.collectAsStateWithLifecycle()
    val library = remember(rawLibrary, adult) {
        if (adult) rawLibrary else rawLibrary.filter { !it.isAdultContent() && !vm.isAdultSource(it.sourceId) }
    }
    val history = remember(rawHistory, adult) {
        if (adult) rawHistory else rawHistory.filter { !it.title.isAdultContent() && !vm.isAdultSource(it.title.sourceId) }
    }
    val aliasIndex = remember(tags) { buildAliasIndex(tags) }
    var subTab by rememberSaveable { mutableIntStateOf(0) }
    var confirmClear by remember { mutableStateOf(false) }
    val gridState = rememberLazyGridState()
    val listState = rememberLazyListState()

    LaunchedEffect(Unit) { vm.onLibraryTabEnter() }

    Column(Modifier.fillMaxSize()) {
        MlTopHeader(
            title = "Библиотека",
            subtitle = when {
                library.isEmpty() && history.isEmpty() -> "Ваша коллекция и прогресс чтения"
                else -> "${library.size} ${pluralTitles(library.size)} · ${history.size} ${pluralRecords(history.size)} в истории"
            },
            actions = {
                CircleIconButton(Icons.Rounded.Hub, "Источники", onClick = vm::openSources)
                CircleIconButton(Icons.Rounded.Settings, "Настройки", onClick = vm::openSettings)
            },
        )
        MlSegmented(
            options = listOf("Мои тайтлы (${library.size})", "История (${history.size})"),
            selectedIndex = subTab,
            onSelect = { subTab = it },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp),
        )
        Box(Modifier.fillMaxSize()) {
            if (subTab == 0) {
                LibraryGrid(
                    library = library,
                    history = history,
                    aliasIndex = aliasIndex,
                    loading = loading,
                    error = error,
                    gridState = gridState,
                    onOpenTitle = { vm.openTitle(it, MainTab.LIBRARY) },
                    onRemove = { vm.removeFromLibrary(it, offerUndo = true) },
                    onContinue = { vm.continueReading(it) },
                    onRetry = { vm.refreshLibrary() },
                    onGoSearch = { vm.selectTab(MainTab.SEARCH) },
                )
            } else {
                HistoryList(
                    history = history,
                    loading = historyLoading,
                    listState = listState,
                    onResume = { vm.continueReading(it) },
                    onDelete = { vm.deleteHistoryEntry(it) },
                    onClear = { confirmClear = true },
                    onGoSearch = { vm.selectTab(MainTab.SEARCH) },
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
}

@Composable
private fun LibraryGrid(
    library: List<TitleDto>,
    history: List<HistoryEntryDto>,
    aliasIndex: Map<String, TagInfo>,
    loading: Boolean,
    error: String?,
    gridState: LazyGridState,
    onOpenTitle: (TitleDto) -> Unit,
    onRemove: (TitleDto) -> Unit,
    onContinue: (HistoryEntryDto) -> Unit,
    onRetry: () -> Unit,
    onGoSearch: () -> Unit,
) {
    val latest = history.firstOrNull()
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 148.dp),
        state = gridState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 28.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (latest != null) {
            item(key = "continue_hero", span = { GridItemSpan(maxLineSpan) }) {
                ContinueHero(entry = latest, onClick = { onContinue(latest) })
            }
        }
        if (error != null && library.isEmpty()) {
            item(key = "library_error", span = { GridItemSpan(maxLineSpan) }) {
                ErrorCard(
                    message = error,
                    title = "Библиотека недоступна",
                    onRetry = onRetry,
                )
            }
        }
        if (library.isNotEmpty()) {
            item(key = "library_header", span = { GridItemSpan(maxLineSpan) }) {
                SectionHeader(
                    title = if (latest != null) "Мои тайтлы" else "Коллекция",
                )
            }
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
                EmptyState(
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

@Composable
private fun ContinueHero(entry: HistoryEntryDto, onClick: () -> Unit) {
    val title = entry.title
    val shape = RoundedCornerShape(28.dp)
    val progress = historyProgress(entry)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 200.dp)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .clickable(onClick = onClick)
    ) {
        CoverImage(
            url = title.bestCoverUrl(),
            title = title.title,
            modifier = Modifier.matchParentSize(),
            shape = shape,
        )
        Box(
            Modifier
                .matchParentSize()
                .background(
                    Brush.horizontalGradient(
                        listOf(
                            Color(0xFF0B0A12).copy(alpha = 0.96f),
                            Color(0xFF0B0A12).copy(alpha = 0.84f),
                            Color(0xFF0B0A12).copy(alpha = 0.30f),
                        )
                    )
                )
        )
        Box(
            Modifier
                .matchParentSize()
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Transparent, Color(0xFF0B0A12).copy(alpha = 0.55f))
                    )
                )
        )
        Column(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .fillMaxWidth(0.80f)
                .padding(18.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(Modifier.size(7.dp).clip(CircleShape).background(Ml.Amber))
                Text(
                    text = "ПРОДОЛЖИТЬ ЧТЕНИЕ",
                    style = MaterialTheme.typography.labelSmall,
                    color = Ml.Amber,
                    letterSpacing = 1.1.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = title.title,
                style = MaterialTheme.typography.headlineSmall,
                color = Color.White,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = chapterDisplayTitle(entry.chapter),
                style = MaterialTheme.typography.bodySmall,
                color = Color.White.copy(alpha = 0.72f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(10.dp))
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth().height(5.dp).clip(CircleShape),
                color = Ml.Amber,
                trackColor = Color.White.copy(alpha = 0.18f),
                drawStopIndicator = {},
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = when {
                    entry.finished -> "Глава дочитана"
                    entry.totalPages > 0 -> "Страница ${entry.page + 1} из ${entry.totalPages} · ${(progress * 100).toInt()}%"
                    else -> "Прогресс сохранён"
                },
                style = MaterialTheme.typography.labelSmall,
                color = Color.White.copy(alpha = 0.66f),
            )
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(Ml.Lavender)
                    .clickable(onClick = onClick)
                    .padding(horizontal = 16.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = null,
                    tint = Ml.OnLavender,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = "Продолжить",
                    style = MaterialTheme.typography.labelLarge,
                    color = Ml.OnLavender,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}

@Composable
private fun HistoryList(
    history: List<HistoryEntryDto>,
    loading: Boolean,
    listState: LazyListState,
    onResume: (HistoryEntryDto) -> Unit,
    onDelete: (String) -> Unit,
    onClear: () -> Unit,
    onGoSearch: () -> Unit,
) {
    if (history.isEmpty()) {
        if (loading) {
            Column(
                modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                repeat(4) { LoadingShimmer(Modifier.fillMaxWidth().height(104.dp), RoundedCornerShape(22.dp)) }
            }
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
