package com.mangalume.reader.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.NewReleases
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RemoveCircleOutline
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mangalume.reader.AppViewModel
import com.mangalume.reader.MainTab
import com.mangalume.reader.UpdateSourceStatus
import com.mangalume.reader.UpdatesSourceState
import com.mangalume.reader.data.UpdatesInboxItem
import com.mangalume.reader.data.buildAliasIndex
import com.mangalume.reader.data.chapterDisplayTitle
import com.mangalume.reader.data.isAdultContent
import com.mangalume.reader.data.pluralSources
import com.mangalume.reader.data.pluralTitles
import com.mangalume.reader.data.sourceLabel
import com.mangalume.reader.data.thumbCoverUrl
import com.mangalume.reader.enabledVisible
import com.mangalume.reader.ui.components.ChipFlow
import com.mangalume.reader.ui.components.CircleIconButton
import com.mangalume.reader.ui.components.CoverImage
import com.mangalume.reader.ui.components.EmptyState
import com.mangalume.reader.ui.components.ErrorCard
import com.mangalume.reader.ui.components.MlTopHeader
import com.mangalume.reader.ui.components.Pill
import com.mangalume.reader.ui.components.SectionHeader
import com.mangalume.reader.ui.components.TitleCard
import com.mangalume.reader.ui.components.TitleCardShimmer
import com.mangalume.reader.ui.theme.Ml

@Composable
fun UpdatesScreen(vm: AppViewModel) {
    val rawState by vm.updates.collectAsStateWithLifecycle()
    val srcState by vm.sourcesState.collectAsStateWithLifecycle()
    val adult by vm.adultEnabled.collectAsStateWithLifecycle()
    val tags by vm.tags.collectAsStateWithLifecycle()
    val aliasIndex = remember(tags) { buildAliasIndex(tags) }
    val state = remember(rawState, adult, srcState.sources) {
        if (adult) {
            rawState
        } else {
            rawState.copy(
                items = rawState.items.filter { !it.isAdultContent() },
                inbox = rawState.inbox.filter { !it.title.isAdultContent() && !vm.isAdultSource(it.title.sourceId) && it.newChapters.isNotEmpty() },
            )
        }
    }
    val gridState = rememberLazyGridState()
    val enabledCount = remember(srcState, adult) { srcState.enabledVisible(adult).size }
    val selectedCount = state.perSource.size
    val inbox = state.inbox

    LaunchedEffect(Unit) { vm.onUpdatesTabEnter() }

    Column(Modifier.fillMaxSize()) {
        MlTopHeader(
            title = "Обновления",
            subtitle = when {
                state.loading && state.items.isEmpty() -> "Загружаю свежие поступления…"
                state.error != null && state.items.isEmpty() -> "Лента недоступна"
                selectedCount > 0 -> "$selectedCount ${pluralSources(selectedCount)} · ${state.items.size} ${pluralTitles(state.items.size)}"
                enabledCount == 0 -> "Нет включённых источников"
                else -> "Свежие поступления из выбранных источников"
            },
            titleStyle = MaterialTheme.typography.headlineLarge,
            actions = {
                CircleIconButton(
                    icon = Icons.Rounded.Refresh,
                    contentDescription = "Обновить",
                    onClick = { vm.loadUpdates() },
                    enabled = !state.loading,
                    size = 40.dp,
                    iconSize = 19.dp,
                )
                CircleIconButton(
                    icon = Icons.Rounded.Hub,
                    contentDescription = "Источники",
                    onClick = vm::openSources,
                    size = 40.dp,
                    iconSize = 19.dp,
                )
                CircleIconButton(
                    icon = Icons.Rounded.Settings,
                    contentDescription = "Настройки",
                    onClick = vm::openSettings,
                    size = 40.dp,
                    iconSize = 19.dp,
                )
            },
        )

        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 148.dp),
            state = gridState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 28.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // ------------------------------------------- Library inbox section
            item(key = "inbox_header", span = { GridItemSpan(maxLineSpan) }) {
                SectionHeader(
                    title = "Обновления библиотеки",
                    subtitle = when {
                        // The loading card below already shows «Проверяю главы библиотеки… X из Y».
                        state.inboxLoading -> "Ищу новые главы в ваших тайтлах"
                        inbox.isNotEmpty() -> "Новые главы в ваших тайтлах"
                        else -> "Слежу за новыми главами вашей библиотеки"
                    },
                )
            }
            if (state.inboxLoading) {
                item(key = "inbox_loading", span = { GridItemSpan(maxLineSpan) }) {
                    InboxLoadingCard(checked = state.inboxChecked, total = state.inboxTotal)
                }
            }
            if (state.inboxError != null && inbox.isEmpty() && !state.inboxLoading) {
                item(key = "inbox_error", span = { GridItemSpan(maxLineSpan) }) {
                    ErrorCard(
                        message = state.inboxError ?: "",
                        title = "Не удалось проверить библиотеку",
                        onRetry = { vm.refreshLibraryInbox() },
                    )
                }
            } else if (state.inboxError != null && inbox.isNotEmpty() && !state.inboxLoading) {
                item(key = "inbox_partial", span = { GridItemSpan(maxLineSpan) }) {
                    Text(
                        text = state.inboxError ?: "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (inbox.isNotEmpty()) {
                items(
                    items = inbox,
                    key = { "inbox_${it.title.key}" },
                    span = { GridItemSpan(maxLineSpan) },
                    contentType = { "inbox" },
                ) { item ->
                    InboxCard(
                        item = item,
                        onOpen = { vm.openTitle(item.title, MainTab.UPDATES) },
                        onAck = { vm.ackInboxItem(item.title.key) },
                    )
                }
            }
            if (!state.inboxLoading && inbox.isEmpty() && state.inboxError == null && state.loadedOnce) {
                item(key = "inbox_info", span = { GridItemSpan(maxLineSpan) }) {
                    InboxInfoCard(
                        "Новых глав в библиотеке нет. Первая проверка сохраняет список глав, следующие покажут новые выпуски."
                    )
                }
            }

            // ------------------------------------------------------ Latest feed
            if (state.error != null) {
                item(key = "updates_error", span = { GridItemSpan(maxLineSpan) }) {
                    ErrorCard(
                        message = state.error ?: "",
                        title = "Лента не загружена",
                        onRetry = { vm.loadUpdates() },
                    )
                }
            }
            if (state.perSource.isNotEmpty()) {
                item(key = "updates_sources", span = { GridItemSpan(maxLineSpan) }) {
                    ChipFlow {
                        state.perSource.forEach { src ->
                            UpdateSourceChip(src)
                        }
                    }
                }
            }
            if (state.items.isNotEmpty()) {
                item(key = "updates_header", span = { GridItemSpan(maxLineSpan) }) {
                    SectionHeader(
                        title = "Новинки источников",
                        subtitle = if (state.loading) "Лента пополняется по мере ответа источников…" else "Актуальные новинки на момент загрузки",
                    )
                }
                items(
                    items = state.items,
                    key = { "update_${it.key}" },
                    contentType = { "title" },
                ) { title ->
                    TitleCard(
                        title = title,
                        onClick = { vm.openTitle(title, MainTab.UPDATES) },
                        aliasIndex = aliasIndex,
                    )
                }
            }
            if (state.loading && state.items.isEmpty()) {
                items(count = 6, key = { "updates_shimmer_$it" }) {
                    TitleCardShimmer()
                }
            }
            if (state.loadedOnce && !state.loading && state.items.isEmpty() && state.error == null) {
                item(key = "updates_empty", span = { GridItemSpan(maxLineSpan) }) {
                    EmptyState(
                        icon = Icons.Rounded.NewReleases,
                        title = "Пока нет поступлений",
                        message = "Источники не вернули свежих тайтлов. Обновите ленту позже или проверьте, какие источники включены.",
                        actionLabel = "Обновить",
                        onAction = { vm.loadUpdates() },
                    )
                }
            }
            item(key = "updates_footer", span = { GridItemSpan(maxLineSpan) }) {
                Text(
                    text = "Новые главы библиотеки проверяются при открытии раздела «Обновления» и по кнопке обновления. MangaLume не отслеживает выход глав в фоне и не присылает уведомления.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp, start = 8.dp, end = 8.dp),
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Library inbox cards
// ---------------------------------------------------------------------------

@Composable
private fun InboxLoadingCard(checked: Int, total: Int) {
    val safeTotal = total.coerceAtLeast(0)
    val safeChecked = checked.coerceIn(0, safeTotal.coerceAtLeast(0))
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.fillMaxWidth().padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = if (safeTotal > 0) "Проверяю главы библиотеки… $safeChecked из $safeTotal" else "Проверяю главы библиотеки…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(10.dp))
            if (safeTotal > 0) {
                LinearProgressIndicator(
                    progress = { safeChecked.toFloat() / safeTotal.toFloat() },
                    modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    drawStopIndicator = {},
                )
            } else {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                )
            }
        }
    }
}

@Composable
private fun InboxInfoCard(message: String) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.Info,
                contentDescription = null,
                tint = Ml.Lavender,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun InboxCard(
    item: UpdatesInboxItem,
    onOpen: () -> Unit,
    onAck: () -> Unit,
) {
    val title = item.title
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.Top) {
            CoverImage(
                url = title.thumbCoverUrl(),
                title = title.title,
                modifier = Modifier.width(56.dp).height(80.dp),
                shape = RoundedCornerShape(14.dp),
            )
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(
                    text = title.title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "Новых глав: ${item.newChapters.size} · ${title.sourceLabel()}",
                    style = MaterialTheme.typography.labelMedium,
                    color = Ml.Mint,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(4.dp))
                item.newChapters.take(3).forEach { chapter ->
                    Text(
                        text = "• ${chapterDisplayTitle(chapter)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (item.newChapters.size > 3) {
                    Text(
                        text = "и ещё ${item.newChapters.size - 3}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Button(
                        onClick = onOpen,
                        modifier = Modifier.height(44.dp),
                        shape = RoundedCornerShape(14.dp),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                    ) {
                        Text("Открыть", style = MaterialTheme.typography.labelMedium)
                    }
                    TextButton(
                        onClick = onAck,
                        modifier = Modifier.height(44.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        Text("Прочитано", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
}

@Composable
private fun UpdateSourceChip(src: UpdatesSourceState) {
    val icon: androidx.compose.ui.graphics.vector.ImageVector
    val tint: Color
    val suffix: String
    when (src.status) {
        UpdateSourceStatus.QUEUED -> {
            icon = Icons.Rounded.Schedule
            tint = MaterialTheme.colorScheme.onSurfaceVariant
            suffix = "в очереди"
        }
        UpdateSourceStatus.LOADING -> {
            icon = Icons.Rounded.Refresh
            tint = MaterialTheme.colorScheme.primary
            suffix = "загружается…"
        }
        UpdateSourceStatus.DONE -> {
            icon = Icons.Rounded.CheckCircle
            tint = Ml.Mint
            suffix = "${src.count}"
        }
        UpdateSourceStatus.EMPTY -> {
            icon = Icons.Rounded.RemoveCircleOutline
            tint = MaterialTheme.colorScheme.onSurfaceVariant
            suffix = "пусто"
        }
        UpdateSourceStatus.ERROR -> {
            icon = Icons.Rounded.ErrorOutline
            tint = MaterialTheme.colorScheme.error
            suffix = "ошибка"
        }
    }
    Pill(
        text = "${src.sourceName} · $suffix",
        leadingIcon = icon,
        containerColor = if (src.status == UpdateSourceStatus.ERROR) MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.6f) else MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = if (src.status == UpdateSourceStatus.ERROR) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface,
        textStyle = MaterialTheme.typography.labelSmall,
    )
}
