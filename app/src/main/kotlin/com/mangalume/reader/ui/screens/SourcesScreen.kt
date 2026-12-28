package com.mangalume.reader.ui.screens

import com.mangalume.reader.enabledVisible
import com.mangalume.reader.pinnedVisible
import com.mangalume.reader.visibleSources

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mangalume.reader.AppViewModel
import com.mangalume.reader.data.contentTypeLabel
import com.mangalume.reader.enabledVisible
import com.mangalume.reader.pinnedVisible
import com.mangalume.reader.sources.SourceDto
import com.mangalume.reader.ui.components.CircleIconButton
import com.mangalume.reader.ui.components.EmptyState
import com.mangalume.reader.ui.components.ErrorCard
import com.mangalume.reader.ui.components.LoadingShimmer
import com.mangalume.reader.ui.components.MlTopHeader
import com.mangalume.reader.ui.components.MonogramAvatar
import com.mangalume.reader.ui.components.Pill
import com.mangalume.reader.ui.theme.Ml
import java.util.Locale

@Composable
fun SourcesScreen(vm: AppViewModel) {
    val state by vm.sourcesState.collectAsStateWithLifecycle()
    val adult by vm.adultEnabled.collectAsStateWithLifecycle()
    var search by rememberSaveable { mutableStateOf("") }
    val listState = rememberLazyListState()
    val focusManager = LocalFocusManager.current

    val visible = remember(state, adult) { state.visibleSources(adult) }
    val enabledCount = remember(state, adult) { state.enabledVisible(adult).size }
    val pinnedCount = remember(state, adult) { state.pinnedVisible(adult).size }
    val filtered = remember(visible, search) {
        val q = search.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) visible
        else visible.filter { s ->
            s.name.lowercase(Locale.ROOT).contains(q) ||
                s.title.lowercase(Locale.ROOT).contains(q) ||
                s.id.lowercase(Locale.ROOT).contains(q) ||
                s.locale.lowercase(Locale.ROOT).contains(q) ||
                s.contentType.lowercase(Locale.ROOT).contains(q)
        }
    }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        MlTopHeader(
            title = "Источники",
            subtitle = when {
                state.loaded -> "$enabledCount включено · $pinnedCount закреплено"
                state.loading -> "Загружаю каталог парсеров…"
                else -> "Каталог источников недоступен"
            },
            onBack = vm::back,
            titleStyle = MaterialTheme.typography.headlineLarge,
        )

        when {
            !state.loaded && state.error != null -> {
                Column(Modifier.padding(20.dp)) {
                    ErrorCard(
                        message = state.error ?: "",
                        title = "Не удалось загрузить источники",
                        onRetry = { vm.reloadSources() },
                    )
                }
            }
            !state.loaded && state.sources.isEmpty() -> {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    repeat(8) {
                        LoadingShimmer(Modifier.fillMaxWidth().height(86.dp), RoundedCornerShape(22.dp))
                    }
                }
            }
            else -> {
                // Search field
                val fieldShape = RoundedCornerShape(22.dp)
                BasicTextField(
                    value = search,
                    onValueChange = { search = it.take(50) },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(top = 8.dp),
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
                                if (search.isEmpty()) {
                                    Text(
                                        text = "Поиск по названию, id или языку…",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                inner()
                            }
                            if (search.isNotEmpty()) {
                                Box(
                                    modifier = Modifier.size(32.dp).clip(CircleShape).clickable { search = "" },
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
                        }
                    },
                )

                // Bulk actions
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(top = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        Pill(
                            text = "Включить все",
                            leadingIcon = Icons.Rounded.CheckCircle,
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            onClick = vm::enableAllSources,
                            textStyle = MaterialTheme.typography.labelLarge,
                        )
                    }
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        Pill(
                            text = "Выключить все",
                            leadingIcon = Icons.Rounded.Close,
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                            onClick = vm::disableAllSources,
                            textStyle = MaterialTheme.typography.labelLarge,
                        )
                    }
                }

                if (!adult) {
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = Ml.Amber.copy(alpha = 0.10f),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(top = 10.dp),
                    ) {
                        Row(
                            modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Rounded.Info, contentDescription = null, tint = Ml.Amber, modifier = Modifier.size(18.dp))
                            Text(
                                text = "Источники для взрослых (18+) скрыты.",
                                style = MaterialTheme.typography.bodySmall,
                                color = Ml.AmberSoft,
                                modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                            )
                            TextButton(
                                onClick = vm::openSettings,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            ) {
                                Text("Настройки", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }

                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 28.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (state.sources.isEmpty()) {
                        item(key = "sources_empty") {
                            EmptyState(
                                icon = Icons.Rounded.Hub,
                                title = "Источники не найдены",
                                message = "Справочник парсеров пуст или недоступен. Попробуйте перезагрузить список.",
                                actionLabel = "Перезагрузить",
                                onAction = { vm.reloadSources() },
                            )
                        }
                    }
                    if (filtered.isEmpty() && state.sources.isNotEmpty()) {
                        item(key = "sources_no_match") {
                            EmptyState(
                                icon = Icons.Rounded.SearchOff,
                                title = "Ничего не найдено",
                                message = "По запросу «${search.trim()}» источников нет. Измените запрос или сбросьте поиск.",
                                actionLabel = "Сбросить поиск",
                                onAction = { search = "" },
                            )
                        }
                    }
                    items(count = filtered.size, key = { idx -> "source_${filtered[idx].id}" }) { idx ->
                        val src = filtered[idx]
                        SourceRow(
                            source = src,
                            enabled = src.id in state.enabledIds,
                            pinned = src.id in state.pinnedIds,
                            onEnabledChange = { vm.setSourceEnabled(src.id, it) },
                            onPinToggle = { vm.toggleSourcePinned(src.id) },
                        )
                    }
                    item(key = "sources_footer") {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = "Изменения сохраняются сразу и не требуют сети. Закреплённые источники используются в быстром поиске по умолчанию.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                            if (state.brokenCount > 0) {
                                Text(
                                    text = "Скрыто недоступных парсеров: ${state.brokenCount}. Они не участвуют в поиске.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.padding(top = 6.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SourceRow(
    source: SourceDto,
    enabled: Boolean,
    pinned: Boolean,
    onEnabledChange: (Boolean) -> Unit,
    onPinToggle: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 8.dp, top = 9.dp, bottom = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MonogramAvatar(
                text = source.name.ifBlank { source.title },
                seed = source.id,
                modifier = Modifier.size(46.dp),
                shape = RoundedCornerShape(15.dp),
                fontSize = 19.sp,
            )
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = source.name.ifBlank { source.title },
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (source.isAdult) {
                        Spacer(Modifier.width(6.dp))
                        Pill(
                            text = "18+",
                            containerColor = Ml.Rose.copy(alpha = 0.9f),
                            contentColor = Color.White,
                            textStyle = MaterialTheme.typography.labelSmall,
                        )
                    }
                }
                Spacer(Modifier.height(5.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = source.id,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Text(
                        text = "· ${source.locale.uppercase(Locale.ROOT).ifBlank { "?" }}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                    contentTypeLabel(source.contentType)?.let { type ->
                        Text(
                            text = "· $type",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                        )
                    }
                }
            }
            CircleIconButton(
                icon = if (pinned) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                contentDescription = if (pinned) "Открепить источник" else "Закрепить источник",
                onClick = onPinToggle,
                enabled = enabled,
                containerColor = if (pinned && enabled) Ml.Amber.copy(alpha = 0.16f) else Color.Transparent,
                tint = if (pinned) Ml.Amber else MaterialTheme.colorScheme.onSurfaceVariant,
                size = 38.dp,
                iconSize = 20.dp,
            )
            Spacer(Modifier.width(2.dp))
            Switch(checked = enabled, onCheckedChange = onEnabledChange)
        }
    }
}
