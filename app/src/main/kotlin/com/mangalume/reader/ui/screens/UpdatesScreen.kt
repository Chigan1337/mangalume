package com.mangalume.reader.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mangalume.reader.AppViewModel
import com.mangalume.reader.MainTab
import com.mangalume.reader.UpdateSourceStatus
import com.mangalume.reader.UpdatesSourceState
import com.mangalume.reader.data.buildAliasIndex
import com.mangalume.reader.data.isAdultContent
import com.mangalume.reader.data.pluralSources
import com.mangalume.reader.data.pluralTitles
import com.mangalume.reader.enabledVisible
import com.mangalume.reader.ui.components.ChipFlow
import com.mangalume.reader.ui.components.CircleIconButton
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
    val state = remember(rawState, adult) {
        if (adult) rawState else rawState.copy(items = rawState.items.filter { !it.isAdultContent() })
    }
    val gridState = rememberLazyGridState()
    val enabledCount = remember(srcState, adult) { srcState.enabledVisible(adult).size }
    val selectedCount = state.perSource.size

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
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 28.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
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
                        title = "Свежие поступления",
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
                    text = "Лента показывает актуальные новинки выбранных источников. MangaLume не отслеживает выход новых глав в фоне и не присылает уведомления.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp, start = 8.dp, end = 8.dp),
                )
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
