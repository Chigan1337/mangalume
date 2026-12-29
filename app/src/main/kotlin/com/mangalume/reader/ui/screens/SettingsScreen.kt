package com.mangalume.reader.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ColorLens
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mangalume.reader.AppViewModel
import com.mangalume.reader.BuildConfig
import com.mangalume.reader.DownloadStatus
import com.mangalume.reader.R
import com.mangalume.reader.ReadingLayout
import com.mangalume.reader.data.formatBytes
import com.mangalume.reader.data.pluralChapters
import com.mangalume.reader.data.pluralRecords
import com.mangalume.reader.data.pluralSources
import com.mangalume.reader.enabledVisible
import com.mangalume.reader.lang.LANGUAGE_ALL
import com.mangalume.reader.lang.LANGUAGE_EN
import com.mangalume.reader.lang.LANGUAGE_RU
import com.mangalume.reader.lang.LanguagePreferences
import com.mangalume.reader.lang.normalizeSearchLanguage
import com.mangalume.reader.lang.searchLanguageLabel
import com.mangalume.reader.pinnedVisible
import com.mangalume.reader.ui.components.MlTopHeader
import com.mangalume.reader.ui.components.Pill
import com.mangalume.reader.ui.theme.Ml
import com.mangalume.reader.update.UpdateInfo
import com.mangalume.reader.update.UpdateManager
import com.mangalume.reader.update.UpdateState
import com.mangalume.reader.visibleSources
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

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

    // ------------------------------------------------- Content-language separation
    // Shared preferences "mangalume_prefs" (same instance as container.prefs, see LanguagePreferences.kt).
    val prefs = vm.container.prefs
    // ----------------------------------------------------- Default reading layout
    // Global preference ("Настройки → Чтение") for titles that have no per-title override in the reader.
    var readingLayout by remember { mutableStateOf(vm.reader.defaultLayout()) }
    val selectReadingLayout: (ReadingLayout) -> Unit = { layout ->
        vm.reader.setDefaultLayout(layout)
        readingLayout = layout
    }
    var searchLanguage by remember { mutableStateOf(LanguagePreferences.searchSettings(prefs).language) }
    var strictLanguage by remember { mutableStateOf(LanguagePreferences.searchSettings(prefs).strict) }
    val selectSearchLanguage: (String) -> Unit = { code ->
        val normalized = normalizeSearchLanguage(code)
        LanguagePreferences.setSearchLanguage(prefs, normalized)
        searchLanguage = normalized
        // Keep the Sources screen language filter and "enable all / enable language" scope in sync.
        vm.setLanguageFilter(if (normalized == LANGUAGE_ALL) null else normalized)
    }
    val changeStrictLanguage: (Boolean) -> Unit = { checked ->
        LanguagePreferences.setStrictLanguageSearch(prefs, checked)
        strictLanguage = checked
    }
    val languageStatus = when {
        searchLanguage == LANGUAGE_ALL -> "Сейчас: Все языки"
        strictLanguage -> "Сейчас: ${searchLanguageLabel(searchLanguage)} · строго"
        else -> "Сейчас: ${searchLanguageLabel(searchLanguage)} · мягкий режим"
    }

    // ------------------------------------------------------------- In-app updater
    val context = LocalContext.current
    val updateScope = rememberCoroutineScope()
    val updateManager = remember(vm) {
        UpdateManager(context.applicationContext, vm.container.facade.imageHttpClient(), vm.container.json)
    }
    var updateState by remember { mutableStateOf<UpdateState>(UpdateState.Idle) }
    var installPermissionHint by remember { mutableStateOf(false) }

    val runUpdateCheck: () -> Unit = {
        updateScope.launch {
            installPermissionHint = false
            updateState = UpdateState.Checking
            updateState = try {
                updateManager.check()
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                UpdateState.Error("Не удалось проверить обновления: ${t.message?.takeIf { it.isNotBlank() } ?: "неизвестная ошибка"}")
            }
        }
    }

    val installDownloaded: (UpdateInfo, File) -> Unit = { info, file ->
        if (!updateManager.canInstallPackages()) {
            updateManager.openInstallPermissionSettings()
            installPermissionHint = true
        } else {
            try {
                updateManager.install(file)
                installPermissionHint = false
            } catch (t: Throwable) {
                updateState = UpdateState.Error(
                    t.message?.takeIf { it.isNotBlank() } ?: "Не удалось запустить установщик обновления",
                    info,
                )
            }
        }
    }

    val downloadAndInstall: (UpdateInfo) -> Unit = { info ->
        updateScope.launch {
            installPermissionHint = false
            updateState = UpdateState.Downloading(info, null)
            try {
                // UpdateManager reports progress on the main thread, so updating Compose state is safe.
                val file = updateManager.download(info) { progress ->
                    val current = updateState
                    if (current is UpdateState.Downloading) {
                        updateState = current.copy(progress = progress)
                    }
                }
                if (file.isFile && file.length() > 0L) {
                    updateState = UpdateState.Ready(info, file)
                    installDownloaded(info, file)
                } else {
                    updateState = UpdateState.Error("Скачанный файл обновления повреждён. Попробуйте ещё раз.", info)
                }
            } catch (c: CancellationException) {
                if (updateState is UpdateState.Downloading) updateState = UpdateState.Available(info)
                throw c
            } catch (t: Throwable) {
                updateState = UpdateState.Error(
                    t.message?.takeIf { it.isNotBlank() } ?: "Не удалось скачать обновление. Попробуйте ещё раз.",
                    info,
                )
            }
        }
    }

    LaunchedEffect(cacheEpoch) {
        cacheBytes = null
        cacheBytes = vm.imageCacheBytes()
    }

    // Silent auto-check on first composition.
    LaunchedEffect(Unit) {
        if (updateState is UpdateState.Idle) {
            updateState = UpdateState.Checking
            updateState = try {
                updateManager.check()
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                UpdateState.Error("Не удалось проверить обновления: ${t.message?.takeIf { it.isNotBlank() } ?: "неизвестная ошибка"}")
            }
        }
    }

    val adultSourceCount = remember(srcState) { srcState.sources.count { it.isAdult } }
    val visibleSourceCount = remember(srcState, adult) { srcState.visibleSources(adult).size }
    val enabledCount = remember(srcState, adult) { srcState.enabledVisible(adult).size }
    val pinnedCount = remember(srcState, adult) { srcState.pinnedVisible(adult).size }
    val downloadsBytes = remember(downloads) { downloads.sumOf { it.bytes } }
    val doneDownloads = remember(downloads) { downloads.count { it.status == DownloadStatus.DONE } }

    LazyColumn(
        // The header below is the first list item, so the status-bar inset lives on the list itself:
        // scrolled sections are clipped at the status bar instead of sliding under the clock/icons.
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding(),
        contentPadding = PaddingValues(bottom = 32.dp),
    ) {
        item(key = "settings_header") {
            MlTopHeader(
                title = "Настройки",
                onBack = vm::back,
                titleStyle = MaterialTheme.typography.headlineLarge,
                statusBarPadding = false,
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

        // -------------------------------------------------------- Updates
        item(key = "settings_updates") {
            SettingsSection(title = "Обновления", modifier = Modifier.padding(horizontal = 20.dp).padding(top = 14.dp)) {
                UpdaterCard(
                    state = updateState,
                    permissionHint = installPermissionHint,
                    onCheck = runUpdateCheck,
                    onDownload = downloadAndInstall,
                    onInstall = { info, file -> installDownloaded(info, file) },
                    onOpenRelease = { url -> updateManager.openReleasePage(url) },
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

        // ---------------------------------------------------------- Language
        item(key = "settings_language") {
            SettingsSection(title = "Язык контента", modifier = Modifier.padding(horizontal = 20.dp).padding(top = 14.dp)) {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        SettingIcon(Icons.Rounded.Language, Ml.Lavender)
                        Column(Modifier.weight(1f).padding(start = 12.dp)) {
                            Text(
                                text = "Язык поиска",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "Язык поиска определяет, какие источники участвуют в поиске, каталоге, обновлениях и рекомендациях. Английские источники не попадут в русский поиск.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 2.dp),
                            )
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SettingOptionRow(
                            title = "Русский",
                            subtitle = "Только русскоязычные источники и тайтлы",
                            selected = searchLanguage == LANGUAGE_RU,
                            onClick = { selectSearchLanguage(LANGUAGE_RU) },
                        )
                        SettingOptionRow(
                            title = "English",
                            subtitle = "English-language sources",
                            selected = searchLanguage == LANGUAGE_EN,
                            onClick = { selectSearchLanguage(LANGUAGE_EN) },
                        )
                        SettingOptionRow(
                            title = "Все языки",
                            subtitle = "Смешанная выдача, русские источники первыми",
                            selected = searchLanguage == LANGUAGE_ALL,
                            onClick = { selectSearchLanguage(LANGUAGE_ALL) },
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    Pill(
                        text = languageStatus,
                        containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f),
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        leadingIcon = Icons.Rounded.CheckCircle,
                        textStyle = MaterialTheme.typography.labelMedium,
                    )
                }
                SettingsDivider()
                SettingSwitchRow(
                    icon = Icons.Rounded.Tune,
                    tint = Ml.Mint,
                    title = "Строго разделять языки",
                    subtitle = if (searchLanguage == LANGUAGE_ALL) {
                        "Для режима «Все языки» не применяется"
                    } else {
                        "Вкл.: источники и тайтлы других языков исключаются. Выкл.: русские источники первыми, но можно видеть и другие языки."
                    },
                    checked = strictLanguage,
                    onCheckedChange = changeStrictLanguage,
                    enabled = searchLanguage != LANGUAGE_ALL,
                )
                SettingsDivider()
                SettingActionRow(
                    icon = Icons.Rounded.Hub,
                    tint = Ml.Amber,
                    title = "Источники языка",
                    subtitle = "Откройте список, чтобы включить источники выбранного языка",
                    actionLabel = "Открыть",
                    actionEnabled = true,
                    onAction = vm::openSources,
                )
            }
        }

        // ---------------------------------------------------------- Reading
        item(key = "settings_reading") {
            SettingsSection(title = "Чтение", modifier = Modifier.padding(horizontal = 20.dp).padding(top = 14.dp)) {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        SettingIcon(Icons.Rounded.MenuBook, Ml.Lavender)
                        Column(Modifier.weight(1f).padding(start = 12.dp)) {
                            Text(
                                text = "Режим чтения по умолчанию",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "Применяется ко всем тайтлам, для которых не выбран свой режим в ридере. Тип тайтла (манга, манхва, вебтун) больше не меняет направление автоматически.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 2.dp),
                            )
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        ReadingLayout.entries.forEach { layout ->
                            SettingOptionRow(
                                title = layout.title,
                                subtitle = layout.subtitle,
                                selected = readingLayout == layout,
                                onClick = { selectReadingLayout(layout) },
                            )
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Pill(
                        text = "Сейчас: ${readingLayout.title}",
                        containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f),
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        leadingIcon = Icons.Rounded.CheckCircle,
                        textStyle = MaterialTheme.typography.labelMedium,
                    )
                }
                SettingsDivider()
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SettingIcon(Icons.Rounded.Tune, Ml.Mint)
                    Text(
                        text = "Для отдельного тайтла режим можно переопределить в ридере: «Настройки чтения» → «Для этого тайтла». Пункт «Как в настройках» вернёт общий выбор.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f).padding(start = 12.dp),
                    )
                }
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
                            Text("Версия ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
    enabled: Boolean = true,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.alpha(if (enabled) 1f else 0.4f)) { SettingIcon(icon, tint) }
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (enabled) 1f else 0.75f),
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
    }
}

/** Selectable card for one exclusive option (title + explanation + check mark and highlight when selected). */
@Composable
private fun SettingOptionRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.55f)
        },
        border = BorderStroke(
            width = 1.dp,
            color = if (selected) {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)
            } else {
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
            },
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        val isSelected = selected
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(role = Role.RadioButton, onClick = onClick)
                .semantics { this.selected = isSelected }
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            if (selected) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = "Выбрано",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(start = 10.dp).size(20.dp),
                )
            }
        }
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

// ---------------------------------------------------------------------------
// In-app GitHub updater card
// ---------------------------------------------------------------------------

@Composable
private fun UpdaterCard(
    state: UpdateState,
    permissionHint: Boolean,
    onCheck: () -> Unit,
    onDownload: (UpdateInfo) -> Unit,
    onInstall: (UpdateInfo, File) -> Unit,
    onOpenRelease: (String) -> Unit,
) {
    val busy = state is UpdateState.Checking || state is UpdateState.Downloading
    Column(Modifier.fillMaxWidth().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SettingIcon(Icons.Rounded.SystemUpdate, Ml.Mint)
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(
                    text = "Установлена версия ${BuildConfig.VERSION_NAME}",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "Обновления загружаются с GitHub и устанавливаются через системный установщик.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }

        Spacer(Modifier.height(14.dp))

        when (state) {
            is UpdateState.Idle -> Unit
            is UpdateState.Checking -> {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        color = MaterialTheme.colorScheme.primary,
                        strokeWidth = 2.dp,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = "Проверяю GitHub…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            is UpdateState.UpToDate -> {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = Ml.Mint, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "У вас последняя версия",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
            is UpdateState.Available -> {
                val info = state.info
                val sizeLine = if (info.sizeBytes > 0L) " · ${formatBytes(info.sizeBytes)}" else ""
                Text(
                    text = "Доступна версия ${info.version}$sizeLine",
                    style = MaterialTheme.typography.titleSmall,
                    color = Ml.Mint,
                    fontWeight = FontWeight.SemiBold,
                )
                if (info.notes.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = info.notes,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.height(12.dp))
                Button(
                    onClick = { onDownload(info) },
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    shape = RoundedCornerShape(18.dp),
                ) {
                    Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Скачать и установить", style = MaterialTheme.typography.labelLarge)
                }
                TextButton(onClick = { onOpenRelease(info.htmlUrl) }, modifier = Modifier.height(48.dp)) {
                    Icon(Icons.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Открыть релиз")
                }
            }
            is UpdateState.Downloading -> {
                val progress = state.progress
                if (progress != null) {
                    LinearProgressIndicator(
                        progress = { progress.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    )
                } else {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    text = if (progress != null) {
                        "Скачивание ${(progress.coerceIn(0f, 1f) * 100f).roundToInt()}%"
                    } else {
                        "Скачивание…"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            is UpdateState.Ready -> {
                val info = state.info
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.DownloadDone, contentDescription = null, tint = Ml.Mint, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "Версия ${info.version} загружена · ${formatBytes(state.file.length())}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                Spacer(Modifier.height(10.dp))
                Button(
                    onClick = { onInstall(info, state.file) },
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    shape = RoundedCornerShape(18.dp),
                ) {
                    Text("Установить", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                }
                TextButton(onClick = { onOpenRelease(info.htmlUrl) }, modifier = Modifier.height(48.dp)) {
                    Icon(Icons.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Открыть релиз")
                }
            }
            is UpdateState.Error -> {
                Row(verticalAlignment = Alignment.Top) {
                    Icon(
                        imageVector = Icons.Rounded.ErrorOutline,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 1.dp).size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = state.message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                val info = state.info
                if (info != null) {
                    if (info.apkUrl.isNotBlank()) {
                        Spacer(Modifier.height(10.dp))
                        Button(
                            onClick = { onDownload(info) },
                            modifier = Modifier.fillMaxWidth().height(48.dp),
                            shape = RoundedCornerShape(18.dp),
                        ) {
                            Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Скачать и установить", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                    if (info.notes.isNotBlank()) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = info.notes,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(
                        onClick = onCheck,
                        modifier = Modifier.height(48.dp),
                        shape = RoundedCornerShape(18.dp),
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Повторить")
                    }
                    if (info != null) {
                        Spacer(Modifier.width(4.dp))
                        TextButton(onClick = { onOpenRelease(info.htmlUrl) }, modifier = Modifier.height(48.dp)) {
                            Icon(Icons.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Открыть релиз")
                        }
                    }
                }
            }
        }

        if (permissionHint) {
            Spacer(Modifier.height(10.dp))
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = Ml.Amber.copy(alpha = 0.14f),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Info,
                        contentDescription = null,
                        tint = Ml.Amber,
                        modifier = Modifier.padding(top = 1.dp).size(17.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "Разрешите установку из этого приложения и нажмите «Установить».",
                        style = MaterialTheme.typography.bodySmall,
                        color = Ml.AmberSoft,
                    )
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        Button(
            onClick = onCheck,
            enabled = !busy,
            modifier = Modifier.fillMaxWidth().height(48.dp),
            shape = RoundedCornerShape(18.dp),
        ) {
            if (state is UpdateState.Checking) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.7f),
                    strokeWidth = 2.dp,
                )
            } else {
                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
            }
            Spacer(Modifier.width(8.dp))
            Text("Проверить обновления", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
        }
    }
}
