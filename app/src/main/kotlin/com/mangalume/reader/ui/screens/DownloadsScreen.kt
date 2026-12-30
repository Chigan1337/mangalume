package com.mangalume.reader.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mangalume.reader.AppViewModel
import com.mangalume.reader.DownloadStatus
import com.mangalume.reader.DownloadTask
import com.mangalume.reader.MainTab
import com.mangalume.reader.data.formatBytes
import com.mangalume.reader.data.pluralChapters
import com.mangalume.reader.data.pluralPages
import com.mangalume.reader.isAdultSource
import com.mangalume.reader.ui.components.ChipFlow
import com.mangalume.reader.ui.components.CircleIconButton
import com.mangalume.reader.ui.components.CoverImage
import com.mangalume.reader.ui.components.EmptyState
import com.mangalume.reader.ui.components.MlTopHeader
import com.mangalume.reader.ui.components.Pill
import com.mangalume.reader.ui.components.SectionHeader
import com.mangalume.reader.ui.theme.Ml

@Composable
fun DownloadsScreen(vm: AppViewModel) {
    val tasks by vm.downloadsState.collectAsStateWithLifecycle()
    val srcState by vm.sourcesState.collectAsStateWithLifecycle()
    val adult by vm.adultEnabled.collectAsStateWithLifecycle()
    var confirmDelete by remember { mutableStateOf<DownloadTask?>(null) }
    val listState = rememberLazyListState()

    val visible = remember(tasks, srcState, adult) {
        tasks.filter { adult || !srcState.isAdultSource(it.sourceId) }
    }
    val active = visible.filter { it.status != DownloadStatus.DONE }
    val done = visible.filter { it.status == DownloadStatus.DONE }
    val totalBytes = visible.sumOf { it.bytes }

    Column(Modifier.fillMaxSize()) {
        MlTopHeader(
            title = "Загрузки",
            subtitle = when {
                visible.isEmpty() -> "Офлайн-чтение глав"
                else -> "${visible.size} ${pluralChapters(visible.size)} · ${formatBytes(totalBytes)}" +
                    if (active.isNotEmpty()) " · активно: ${active.size}" else ""
            },
            actions = {
                CircleIconButton(Icons.Rounded.Hub, "Источники", onClick = vm::openSources)
                CircleIconButton(Icons.Rounded.Settings, "Настройки", onClick = vm::openSettings)
            },
        )

        if (visible.isEmpty()) {
            EmptyState(
                icon = Icons.Rounded.DownloadDone,
                title = "Пока ничего не скачано",
                message = "Откройте тайтл и нажмите на значок загрузки рядом с главой — она сохранится на устройстве и будет доступна без интернета.",
                actionLabel = "Перейти к библиотеке",
                onAction = { vm.selectTab(MainTab.LIBRARY) },
                modifier = Modifier.padding(top = 36.dp),
            )
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (active.isNotEmpty()) {
                    item(key = "downloads_active_header") {
                        SectionHeader(
                            title = "В процессе",
                            subtitle = "${active.size} ${pluralChapters(active.size)} · ${formatBytes(active.sumOf { it.bytes })}",
                        )
                    }
                    items(count = active.size, key = { "active_${active[it].id}" }) { idx ->
                        val task = active[idx]
                        DownloadActiveCard(
                            task = task,
                            onCancel = { vm.cancelDownload(task.id) },
                            onRetry = { vm.retryDownload(task.id) },
                        )
                    }
                }
                if (done.isNotEmpty()) {
                    item(key = "downloads_done_header") {
                        SectionHeader(
                            title = "Готово к чтению офлайн",
                            subtitle = "${done.size} ${pluralChapters(done.size)} · ${formatBytes(done.sumOf { it.bytes })}",
                            modifier = Modifier.padding(top = if (active.isNotEmpty()) 10.dp else 0.dp),
                        )
                    }
                    items(count = done.size, key = { "done_${done[it].id}" }) { idx ->
                        val task = done[idx]
                        DownloadDoneCard(
                            task = task,
                            onRead = { vm.openDownload(task) },
                            onDelete = { confirmDelete = task },
                        )
                    }
                }
                item(key = "downloads_footer") {
                    Text(
                        text = "Скачанные главы хранятся в приватной памяти приложения. Их можно читать без интернета из этого раздела или с экрана тайтла.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp, start = 6.dp, end = 6.dp),
                    )
                }
            }
        }
    }

    val pending = confirmDelete
    if (pending != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Удалить загрузку?") },
            text = { Text("Глава «${pending.chapterTitle}» тайтла «${pending.titleName}» будет удалена с устройства.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDelete = null
                        vm.deleteDownload(pending.id)
                    }
                ) {
                    Text("Удалить", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = null }) { Text("Отмена") }
            },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = RoundedCornerShape(28.dp),
        )
    }
}

@Composable
private fun DownloadActiveCard(
    task: DownloadTask,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CoverImage(
                url = task.coverUrl,
                title = task.titleName,
                modifier = Modifier.width(52.dp).height(72.dp),
                shape = RoundedCornerShape(14.dp),
            )
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(
                    text = task.titleName,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    // Two lines like the finished card: long titles used to be cut after one line.
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = task.chapterTitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(8.dp))
                if (task.status == DownloadStatus.ERROR) {
                    LinearProgressIndicator(
                        progress = { task.progress },
                        modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape),
                        color = MaterialTheme.colorScheme.error,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    )
                } else if (task.status == DownloadStatus.DOWNLOADING && task.pagesTotal > 0) {
                    LinearProgressIndicator(
                        progress = { task.progress },
                        modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    )
                } else {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    )
                }
                Spacer(Modifier.height(5.dp))
                Text(
                    text = when {
                        task.status == DownloadStatus.ERROR -> task.error ?: "Ошибка загрузки"
                        task.pagesTotal > 0 -> "${task.pagesDone} из ${task.pagesTotal} ${pluralPages(task.pagesTotal)} · ${formatBytes(task.bytes)}"
                        task.status == DownloadStatus.QUEUED -> "В очереди…"
                        else -> "Подготовка…"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (task.status == DownloadStatus.ERROR) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (task.status == DownloadStatus.ERROR && task.title != null && task.chapter != null) {
                CircleIconButton(
                    icon = Icons.Rounded.Refresh,
                    contentDescription = "Повторить",
                    onClick = onRetry,
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    size = 38.dp,
                    iconSize = 18.dp,
                )
                Spacer(Modifier.width(4.dp))
            }
            CircleIconButton(
                icon = if (task.status == DownloadStatus.ERROR) Icons.Rounded.Close else Icons.Rounded.Cancel,
                contentDescription = if (task.status == DownloadStatus.ERROR) "Убрать" else "Отменить загрузку",
                onClick = onCancel,
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                size = 38.dp,
                iconSize = 18.dp,
            )
        }
    }
}

@Composable
private fun DownloadDoneCard(
    task: DownloadTask,
    onRead: () -> Unit,
    onDelete: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onRead)
                .padding(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CoverImage(
                    url = task.coverUrl,
                    title = task.titleName,
                    modifier = Modifier.width(58.dp).height(82.dp),
                    shape = RoundedCornerShape(14.dp),
                )
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(
                        text = task.titleName,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = task.chapterTitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(8.dp))
                    ChipFlow {
                        Pill(
                            text = "Офлайн",
                            containerColor = Ml.Mint.copy(alpha = 0.16f),
                            contentColor = Ml.Mint,
                            leadingIcon = Icons.Rounded.CheckCircle,
                            textStyle = MaterialTheme.typography.labelSmall,
                        )
                        Pill(
                            text = "${task.pagesTotal} ${pluralPages(task.pagesTotal)} · ${formatBytes(task.bytes)}",
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            textStyle = MaterialTheme.typography.labelSmall,
                        )
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilledTonalButton(
                    onClick = onRead,
                    modifier = Modifier.weight(1f).height(48.dp),
                    shape = RoundedCornerShape(14.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp),
                ) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Читать", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                }
                OutlinedButton(
                    onClick = onDelete,
                    modifier = Modifier.height(48.dp),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    contentPadding = PaddingValues(horizontal = 14.dp),
                ) {
                    Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Удалить", style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}
