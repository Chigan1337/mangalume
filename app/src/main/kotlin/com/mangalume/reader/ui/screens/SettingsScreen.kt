package com.mangalume.reader.ui.screens

import com.mangalume.reader.enabledVisible
import com.mangalume.reader.pinnedVisible
import com.mangalume.reader.visibleSources

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ColorLens
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mangalume.reader.AppViewModel
import com.mangalume.reader.DownloadStatus
import com.mangalume.reader.R
import com.mangalume.reader.data.formatBytes
import com.mangalume.reader.data.pluralChapters
import com.mangalume.reader.data.pluralRecords
import com.mangalume.reader.data.pluralSources
import com.mangalume.reader.enabledVisible
import com.mangalume.reader.pinnedVisible
import com.mangalume.reader.ui.components.MlTopHeader
import com.mangalume.reader.ui.theme.Ml

@Composable
fun SettingsScreen(vm: AppViewModel) {
    val srcState by vm.sourcesState.collectAsStateWithLifecycle()
    val adult by vm.adultEnabled.collectAsStateWithLifecycle()
    val amoled by vm.amoled.collectAsStateWithLifecycle()
    val defaultAll by vm.defaultScopeAll.collectAsStateWithLifecycle()
    val history by vm.history.collectAsStateWithLifecycle()
    val downloads by vm.downloadsState.collectAsStateWithLifecycle()

    var confirmAdult by remember { mutableStateOf(false) }
    var confirmClearHistory by remember { mutableStateOf(false) }
    var cacheBytes by remember { mutableStateOf<Long?>(null) }
    var cacheEpoch by remember { mutableStateOf(0) }

    LaunchedEffect(cacheEpoch) {
        cacheBytes = null
        cacheBytes = vm.imageCacheBytes()
    }

    val adultSourceCount = remember(srcState) { srcState.sources.count { it.isAdult } }
    val visibleSourceCount = remember(srcState, adult) { srcState.visibleSources(adult).size }
    val enabledCount = remember(srcState, adult) { srcState.enabledVisible(adult).size }
    val pinnedCount = remember(srcState, adult) { srcState.pinnedVisible(adult).size }
    val downloadsBytes = remember(downloads) { downloads.sumOf { it.bytes } }
    val doneDownloads = remember(downloads) { downloads.count { it.status == DownloadStatus.DONE } }

    LazyColumn(
        modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background),
        contentPadding = PaddingValues(bottom = 32.dp),
    ) {
        item(key = "settings_header") {
            MlTopHeader(
                title = "Настройки",
                onBack = vm::back,
                titleStyle = MaterialTheme.typography.headlineLarge,
            )
        }

        // ------------------------------------------------------ Appearance
        item(key = "settings_appearance") {
            SettingsSection(title = "Внешний вид", modifier = Modifier.padding(horizontal = 20.dp)) {
                SettingSwitchRow(
                    icon = Icons.Rounded.ColorLens,
                    tint = Ml.Lavender,
                    title = "AMOLED-чёрный",
                    subtitle = "Чистый чёрный фон для OLED-экранов. Интерфейс всегда тёмный.",
                    checked = amoled,
                    onCheckedChange = vm::setAmoled,
                )
            }
        }

        // --------------------------------------------------------- Content
        item(key = "settings_content") {
            SettingsSection(title = "Контент", modifier = Modifier.padding(horizontal = 20.dp).padding(top = 14.dp)) {
                SettingSwitchRow(
                    icon = Icons.Rounded.Visibility,
                    tint = Ml.Rose,
                    title = "Взрослые источники 18+",
                    subtitle = if (adult) {
                        "Включено: источники и рейтинг 18+ показываются"
                    } else {
                        "Скрыто: $adultSourceCount ${pluralSources(adultSourceCount)} 18+ не показываются"
                    },
                    checked = adult,
                    onCheckedChange = { checked ->
                        if (checked) confirmAdult = true else vm.setAdultEnabled(false)
                    },
                )
            }
        }

        // ---------------------------------------------------------- Search
        item(key = "settings_search") {
            SettingsSection(title = "Поиск", modifier = Modifier.padding(horizontal = 20.dp).padding(top = 14.dp)) {
                SettingSwitchRow(
                    icon = Icons.Rounded.Tune,
                    tint = Ml.Lavender,
                    title = "Искать по всем источникам",
                    subtitle = "Область по умолчанию: все включённые источники вместо только закреплённых.",
                    checked = defaultAll,
                    onCheckedChange = vm::setDefaultScopeAll,
                )
                SettingsDivider()
                SettingInfoRow(
                    icon = Icons.Rounded.Star,
                    tint = Ml.Amber,
                    title = "Закреплено источников",
                    value = pinnedCount.toString(),
                )
                SettingsDivider()
                SettingInfoRow(
                    icon = Icons.Rounded.CheckCircle,
                    tint = Ml.Mint,
                    title = "Включено источников",
                    value = "$enabledCount из $visibleSourceCount",
                )
            }
        }

        // ------------------------------------------------------------ Data
        item(key = "settings_data") {
            SettingsSection(title = "Данные", modifier = Modifier.padding(horizontal = 20.dp).padding(top = 14.dp)) {
                SettingActionRow(
                    icon = Icons.Rounded.History,
                    tint = Ml.Lavender,
                    title = "История чтения",
                    subtitle = "${history.size} ${pluralRecords(history.size)}",
                    actionLabel = "Очистить",
                    actionEnabled = history.isNotEmpty(),
                    onAction = { confirmClearHistory = true },
                )
                SettingsDivider()
                SettingActionRow(
                    icon = Icons.Rounded.DownloadDone,
                    tint = Ml.Mint,
                    title = "Загрузки",
                    subtitle = "$doneDownloads ${pluralChapters(doneDownloads)} · ${formatBytes(downloadsBytes)}",
                    actionLabel = null,
                    actionEnabled = false,
                    onAction = null,
                )
                SettingsDivider()
                SettingActionRow(
                    icon = Icons.Rounded.Storage,
                    tint = Ml.Amber,
                    title = "Кэш обложек",
                    subtitle = cacheBytes?.let { formatBytes(it) } ?: "Считаю размер…",
                    actionLabel = "Очистить",
                    actionEnabled = cacheBytes != 0L,
                    onAction = {
                        vm.clearImageCache()
                        cacheBytes = 0L
                        cacheEpoch += 1
                    },
                )
            }
        }

        // ----------------------------------------------------------- About
        item(key = "settings_about") {
            SettingsSection(title = "О приложении", modifier = Modifier.padding(horizontal = 20.dp).padding(top = 14.dp)) {
                Column(Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(54.dp)
                                .clip(RoundedCornerShape(17.dp))
                                .background(Brush.linearGradient(listOf(Color(0xFF2B2056), Color(0xFF15131E)))),
                            contentAlignment = Alignment.Center,
                        ) {
                            Image(
                                painter = painterResource(R.drawable.ic_launcher),
                                contentDescription = "MangaLume",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.size(42.dp).clip(RoundedCornerShape(12.dp)),
                            )
                        }
                        Column(Modifier.padding(start = 12.dp)) {
                            Text("MangaLume", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
                            Text("Версия 0.1.0", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    AboutLine("Источники: Kotatsu parsers (GPL-3.0)")
                    AboutLine("Локальное приложение без телеметрии и рекламы")
                    AboutLine("Ядро: Rust + SQLite, данные не покидают устройство")
                    AboutLine("Доступно источников: ${srcState.sources.size} · включено: $enabledCount · закреплено: $pinnedCount")
                }
            }
        }
    }

    if (confirmAdult) {
        AlertDialog(
            onDismissRequest = { confirmAdult = false },
            title = { Text("Включить контент 18+?") },
            text = {
                Text(
                    "Только для совершеннолетних. Приложение начнёт показывать источники и тайтлы с рейтингом 18+. " +
                        "Подтверждая, вы подтверждаете, что вам исполнилось 18 лет."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmAdult = false
                        vm.setAdultEnabled(true)
                    }
                ) {
                    Text("Мне 18+", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmAdult = false }) { Text("Отмена") }
            },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = RoundedCornerShape(28.dp),
        )
    }

    if (confirmClearHistory) {
        AlertDialog(
            onDismissRequest = { confirmClearHistory = false },
            title = { Text("Очистить историю?") },
            text = { Text("Все записи о прочитанных главах и прогресс чтения будут удалены. Тайтлы в библиотеке останутся.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmClearHistory = false
                        vm.clearHistory()
                    }
                ) {
                    Text("Очистить", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearHistory = false }) { Text("Отмена") }
            },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = RoundedCornerShape(28.dp),
        )
    }
}

@Composable
private fun SettingsSection(
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 8.dp, bottom = 8.dp),
        )
        Surface(
            shape = RoundedCornerShape(26.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.fillMaxWidth(), content = content)
        }
    }
}

@Composable
private fun SettingsDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = 16.dp),
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
    )
}

@Composable
private fun SettingIcon(icon: ImageVector, tint: Color) {
    Box(
        modifier = Modifier
            .size(38.dp)
            .clip(RoundedCornerShape(13.dp))
            .background(tint.copy(alpha = 0.15f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun SettingSwitchRow(
    icon: ImageVector,
    tint: Color,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SettingIcon(icon, tint)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun SettingInfoRow(
    icon: ImageVector,
    tint: Color,
    title: String,
    value: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SettingIcon(icon, tint)
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f).padding(start = 12.dp),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleSmall,
            color = tint,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun SettingActionRow(
    icon: ImageVector,
    tint: Color,
    title: String,
    subtitle: String,
    actionLabel: String?,
    actionEnabled: Boolean,
    onAction: (() -> Unit)?,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SettingIcon(icon, tint)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
        }
        if (actionLabel != null && onAction != null) {
            TextButton(
                onClick = onAction,
                enabled = actionEnabled,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Text(actionLabel, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
private fun AboutLine(text: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            Modifier
                .padding(top = 7.dp)
                .size(5.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.8f))
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
