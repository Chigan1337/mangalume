package com.mangalume.reader.ui.screens

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings as AndroidSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ColorLens
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material.icons.rounded.ModelTraining
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.QueryStats
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mangalume.reader.AppViewModel
import com.mangalume.reader.BuildConfig
import com.mangalume.reader.DownloadStatus
import com.mangalume.reader.R
import com.mangalume.reader.ReadingLayout
import com.mangalume.reader.ai.AiConfig
import com.mangalume.reader.ai.AiConnectionCheck
import com.mangalume.reader.ai.AiDefaults
import com.mangalume.reader.ai.AiReasoning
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
import com.mangalume.reader.privacy.PrivacyPolicy
import com.mangalume.reader.ui.components.ChipFlow
import com.mangalume.reader.ui.components.MlTopHeader
import com.mangalume.reader.ui.components.Pill
import com.mangalume.reader.ui.theme.Ml
import com.mangalume.reader.update.ChapterCheckScheduler
import com.mangalume.reader.update.ChapterNotifier
import com.mangalume.reader.update.NOTIFICATION_INTERVAL_OPTIONS
import com.mangalume.reader.update.NotificationPrefs
import com.mangalume.reader.update.UpdateInfo
import com.mangalume.reader.update.UpdateManager
import com.mangalume.reader.update.UpdateState
import com.mangalume.reader.visibleSources
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SettingsScreen(vm: AppViewModel) {
    val srcState by vm.sourcesState.collectAsStateWithLifecycle()
    val adult by vm.adultEnabled.collectAsStateWithLifecycle()
    val amoled by vm.amoled.collectAsStateWithLifecycle()
    val defaultAll by vm.defaultScopeAll.collectAsStateWithLifecycle()
    val history by vm.history.collectAsStateWithLifecycle()
    val downloads by vm.downloadsState.collectAsStateWithLifecycle()
    val aiConfig by vm.aiConfig.collectAsStateWithLifecycle()
    val incognito by vm.incognito.collectAsStateWithLifecycle()
    val blurCovers by vm.privacyBlurCovers.collectAsStateWithLifecycle()
    val requirePin by vm.privacyRequirePin.collectAsStateWithLifecycle()
    val hasPin by vm.privacyHasPin.collectAsStateWithLifecycle()

    var confirmAdult by remember { mutableStateOf(false) }
    var confirmClearHistory by remember { mutableStateOf(false) }
    var pinDialogOpen by remember { mutableStateOf(false) }
    var pinDialogNeedsRequire by remember { mutableStateOf(false) }
    var confirmRemovePin by remember { mutableStateOf(false) }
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
        // Switching the content language must also enable healthy sources of that language (otherwise a
        // Russian-only selection yields "Нет источников на языке English") and refresh an active search.
        if (normalized == LANGUAGE_ALL) {
            vm.setLanguageFilter(null)
        } else {
            vm.enableLanguage(normalized)
            vm.setLanguageFilter(normalized)
        }
        if (vm.searchState.value.requestId != 0L) vm.refreshSearch()
    }
    val changeStrictLanguage: (Boolean) -> Unit = { checked ->
        LanguagePreferences.setStrictLanguageSearch(prefs, checked)
        strictLanguage = checked
        if (vm.searchState.value.requestId != 0L) vm.refreshSearch()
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

    // ------------------------------------------------- New-chapter notifications (v0.9.0)
    // Prefs live in "mangalume_prefs" (container.prefs); background checks are owned by WorkManager
    // (ChapterCheckScheduler) and keep running independently of incognito mode (settings only here).
    var notificationsEnabled by remember { mutableStateOf(NotificationPrefs.isEnabled(prefs)) }
    var notifyInterval by remember { mutableStateOf(NotificationPrefs.intervalHours(prefs)) }
    var quietHoursEnabled by remember { mutableStateOf(NotificationPrefs.quietEnabled(prefs)) }
    var quietStartHour by remember { mutableStateOf(NotificationPrefs.quietStartHour(prefs)) }
    var quietEndHour by remember { mutableStateOf(NotificationPrefs.quietEndHour(prefs)) }
    var notifyLastCheck by remember { mutableStateOf(NotificationPrefs.lastCheckAt(prefs)) }
    var notifyPermissionDenied by remember { mutableStateOf(false) }
    var notificationsAllowed by remember { mutableStateOf(ChapterNotifier.areNotificationsEnabled(context)) }
    var notifyStatus by remember { mutableStateOf<NotifyStatus?>(null) }

    // Toggle ON when POST_NOTIFICATIONS is already granted: enable prefs + channel + periodic work + silent baseline.
    val enableNotifications: () -> Unit = {
        val result = runCatching { ChapterCheckScheduler.enable(context, prefs) }
        notificationsEnabled = NotificationPrefs.isEnabled(prefs)
        notificationsAllowed = ChapterNotifier.areNotificationsEnabled(context)
        notifyLastCheck = NotificationPrefs.lastCheckAt(prefs)
        if (result.isSuccess) {
            notifyPermissionDenied = !notificationsAllowed
            notifyStatus = if (notificationsAllowed) {
                NotifyStatus("Уведомления включены: первая проверка запомнит текущие главы без уведомлений")
            } else {
                NotifyStatus("Уведомления включены, но отключены в настройках Android", NotifyStatusTone.Warning)
            }
        } else {
            notificationsEnabled = false
            notifyPermissionDenied = true
            notifyStatus = NotifyStatus("Не удалось включить уведомления", NotifyStatusTone.Error)
        }
    }

    // API 33+: runtime permission request before enabling; denial keeps the switch OFF with a hint.
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            enableNotifications()
        } else {
            notificationsEnabled = false
            notifyPermissionDenied = true
            notificationsAllowed = ChapterNotifier.areNotificationsEnabled(context)
            notifyStatus = null
        }
    }

    val toggleNotifications: (Boolean) -> Unit = { checked ->
        if (checked) {
            notifyStatus = null
            notifyPermissionDenied = false
            val needsPermission = Build.VERSION.SDK_INT >= 33 && !ChapterNotifier.hasPostNotificationsPermission(context)
            if (needsPermission) {
                runCatching {
                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }.onFailure {
                    notificationsEnabled = false
                    notifyPermissionDenied = true
                }
            } else {
                enableNotifications()
            }
        } else {
            runCatching { ChapterCheckScheduler.disable(context, prefs) }
            notificationsEnabled = false
            notifyPermissionDenied = false
            notifyStatus = null
        }
    }

    val openSystemNotificationSettings: () -> Unit = {
        runCatching {
            val intent = Intent(AndroidSettings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(AndroidSettings.EXTRA_APP_PACKAGE, context.packageName)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }
        notificationsAllowed = ChapterNotifier.areNotificationsEnabled(context)
    }

    // Refresh permission / last-check state when the user returns from system settings or the background.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                notificationsAllowed = ChapterNotifier.areNotificationsEnabled(context)
                notifyLastCheck = NotificationPrefs.lastCheckAt(prefs)
                notificationsEnabled = NotificationPrefs.isEnabled(prefs)
                // Permission granted in system settings: drop the stale "denied" hint.
                if (notifyPermissionDenied && Build.VERSION.SDK_INT >= 33 &&
                    ChapterNotifier.hasPostNotificationsPermission(context)
                ) {
                    notifyPermissionDenied = false
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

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

    // ---------------------------------------------------- Backup & restore (SAF)
    // Export/import go through the Rust core (library, history, saved searches, read marks).
    // Files are written/read via the system document picker; no storage permissions are needed.
    val backupScope = rememberCoroutineScope()
    var backupBusy by remember { mutableStateOf(false) }
    var backupStatus by remember { mutableStateOf<BackupStatus>(BackupStatus.Idle) }
    var pendingImportJson by remember { mutableStateOf<String?>(null) }

    val exportBackupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            backupScope.launch {
                backupBusy = true
                backupStatus = BackupStatus.Working("Сохраняю бэкап…")
                try {
                    val exported = vm.exportBackup()
                    val json = exported.getOrNull()
                    if (exported.isFailure || json == null) {
                        backupStatus = BackupStatus.Error(
                            "Не удалось создать бэкап: ${backupErrorText(exported.exceptionOrNull())}"
                        )
                    } else if (json.isBlank()) {
                        backupStatus = BackupStatus.Error("Не удалось создать бэкап: ядро вернуло пустые данные")
                    } else {
                        val bytes = withContext(Dispatchers.IO) { writeBackupToUri(context, uri, json) }
                        backupStatus = BackupStatus.Success("Бэкап сохранён (${formatBytes(bytes.toLong())})")
                    }
                } catch (c: CancellationException) {
                    backupStatus = BackupStatus.Idle
                    throw c
                } catch (t: Throwable) {
                    backupStatus = BackupStatus.Error("Не удалось сохранить бэкап: ${backupErrorText(t)}")
                } finally {
                    backupBusy = false
                }
            }
        }
    }

    val importBackupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            backupScope.launch {
                backupBusy = true
                backupStatus = BackupStatus.Working("Читаю файл…")
                try {
                    val text = withContext(Dispatchers.IO) { readBackupFromUri(context, uri, MAX_BACKUP_BYTES) }
                    if (text.isBlank()) {
                        backupStatus = BackupStatus.Error("Файл пуст — импортировать нечего")
                    } else {
                        pendingImportJson = text
                        backupStatus = BackupStatus.Idle
                    }
                } catch (c: CancellationException) {
                    backupStatus = BackupStatus.Idle
                    throw c
                } catch (t: Throwable) {
                    backupStatus = BackupStatus.Error("Не удалось прочитать файл: ${backupErrorText(t)}")
                } finally {
                    backupBusy = false
                }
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
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding(),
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

        // ------------------------------------------- Notifications (new chapters)
        item(key = "settings_notifications") {
            SettingsSection(title = "Уведомления", modifier = Modifier.padding(horizontal = 20.dp).padding(top = 14.dp)) {
                SettingSwitchRow(
                    icon = Icons.Rounded.Notifications,
                    tint = Ml.Amber,
                    title = "Уведомлять о новых главах",
                    subtitle = if (notificationsEnabled) {
                        "Включено: проверяю новые главы вашей библиотеки в фоне"
                    } else {
                        "Выключено: уведомления о новых главах не приходят"
                    },
                    checked = notificationsEnabled,
                    onCheckedChange = toggleNotifications,
                )
                val permissionMissing = Build.VERSION.SDK_INT >= 33 && !ChapterNotifier.hasPostNotificationsPermission(context)
                if (notifyPermissionDenied || (notificationsEnabled && (permissionMissing || !notificationsAllowed))) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp).padding(bottom = 8.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Info,
                            contentDescription = null,
                            tint = Ml.Amber,
                            modifier = Modifier.padding(top = 1.dp).size(17.dp),
                        )
                        Column(Modifier.weight(1f).padding(start = 10.dp)) {
                            Text(
                                text = "Разрешите уведомления в настройках Android",
                                style = MaterialTheme.typography.bodySmall,
                                color = Ml.AmberSoft,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                text = "Системные настройки приложения → Уведомления → «Новые главы».",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 2.dp),
                            )
                            TextButton(
                                onClick = openSystemNotificationSettings,
                                contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp),
                                modifier = Modifier.heightIn(min = 36.dp),
                            ) {
                                Text("Открыть настройки уведомлений", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
                Text(
                    text = "Проверяет главы вашей библиотеки в фоне (интервал 6–24 ч). Для 18+ тайтлов уведомления всегда без названия и обложки.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 12.dp),
                )
                if (notificationsEnabled) {
                    SettingsDivider()
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "Интервал проверки",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        ChipFlow {
                            NOTIFICATION_INTERVAL_OPTIONS.forEach { hours ->
                                val selected = notifyInterval == hours
                                Pill(
                                    text = "$hours ч",
                                    modifier = Modifier.heightIn(min = 44.dp),
                                    containerColor = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                                    contentColor = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                                    borderColor = if (selected) null else MaterialTheme.colorScheme.outlineVariant,
                                    leadingIcon = if (selected) Icons.Rounded.CheckCircle else null,
                                    onClick = {
                                        NotificationPrefs.setIntervalHours(prefs, hours)
                                        notifyInterval = NotificationPrefs.intervalHours(prefs)
                                        runCatching { ChapterCheckScheduler.schedule(context, prefs) }
                                        notifyStatus = NotifyStatus("Интервал проверки: $notifyInterval ч")
                                    },
                                    textStyle = MaterialTheme.typography.labelLarge,
                                    isSelected = selected,
                                )
                            }
                        }
                    }
                    SettingsDivider()
                    SettingSwitchRow(
                        icon = Icons.Rounded.Schedule,
                        tint = Ml.Lavender,
                        title = "Тихие часы",
                        subtitle = "Ночью фоновая проверка не запускается",
                        checked = quietHoursEnabled,
                        onCheckedChange = { checked ->
                            NotificationPrefs.setQuietEnabled(prefs, checked)
                            quietHoursEnabled = NotificationPrefs.quietEnabled(prefs)
                        },
                    )
                    if (quietHoursEnabled) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                QuietHourDropdown(
                                    label = "Начало",
                                    hour = quietStartHour,
                                    onSelect = { hour ->
                                        NotificationPrefs.setQuietStartHour(prefs, hour)
                                        quietStartHour = NotificationPrefs.quietStartHour(prefs)
                                    },
                                    modifier = Modifier.weight(1f),
                                )
                                QuietHourDropdown(
                                    label = "Конец",
                                    hour = quietEndHour,
                                    onSelect = { hour ->
                                        NotificationPrefs.setQuietEndHour(prefs, hour)
                                        quietEndHour = NotificationPrefs.quietEndHour(prefs)
                                    },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            Text(
                                text = "В тихие часы фоновая проверка пропускается, «Проверить сейчас» работает.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    SettingsDivider()
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = "Последняя проверка: ${formatNotificationLastCheck(notifyLastCheck)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            OutlinedButton(
                                onClick = {
                                    val result = runCatching { ChapterCheckScheduler.runNow(context) }
                                    notifyLastCheck = NotificationPrefs.lastCheckAt(prefs)
                                    notifyStatus = if (result.isSuccess) {
                                        NotifyStatus("Проверка запущена — новые главы появятся в «Обновлениях»")
                                    } else {
                                        NotifyStatus("Не удалось запустить проверку", NotifyStatusTone.Error)
                                    }
                                },
                                shape = RoundedCornerShape(16.dp),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                            ) {
                                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Проверить сейчас", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                        val status = notifyStatus
                        if (status != null) {
                            Text(
                                text = status.text,
                                style = MaterialTheme.typography.bodySmall,
                                color = when (status.tone) {
                                    NotifyStatusTone.Success -> Ml.Mint
                                    NotifyStatusTone.Warning -> Ml.AmberSoft
                                    NotifyStatusTone.Error -> MaterialTheme.colorScheme.error
                                },
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    }
                }
            }
        }

        // ------------------------------------------------- Privacy (incognito)
        item(key = "settings_privacy") {
            SettingsSection(title = "Приватность", modifier = Modifier.padding(horizontal = 20.dp).padding(top = 14.dp)) {
                SettingSwitchRow(
                    icon = Icons.Rounded.VisibilityOff,
                    tint = Ml.Lavender,
                    title = "Режим инкогнито",
                    subtitle = if (incognito) {
                        "Включён: история, прогресс, библиотека, поиски и ИИ-история не сохраняются"
                    } else {
                        "Временный приватный режим без сохранения истории и прогресса"
                    },
                    checked = incognito,
                    onCheckedChange = { checked -> if (checked) vm.enterIncognito() else vm.exitIncognito() },
                )
                SettingsDivider()
                SettingSwitchRow(
                    icon = Icons.Rounded.Visibility,
                    tint = Ml.Lavender,
                    title = "Размывать обложки в инкогнито",
                    subtitle = "Обложки тайтлов размываются, пока включён инкогнито.",
                    checked = blurCovers,
                    onCheckedChange = vm::setIncognitoBlurCovers,
                )
                SettingsDivider()
                SettingSwitchRow(
                    icon = Icons.Rounded.Key,
                    tint = Ml.Amber,
                    title = "Запрашивать PIN при возврате",
                    subtitle = if (hasPin) {
                        "После сворачивания приложения потребуется PIN из 4 цифр."
                    } else {
                        "Сначала установите PIN из 4 цифр."
                    },
                    checked = requirePin && hasPin,
                    onCheckedChange = { checked ->
                        if (checked) {
                            if (hasPin) {
                                vm.setIncognitoRequirePin(true)
                            } else {
                                pinDialogNeedsRequire = true
                                pinDialogOpen = true
                            }
                        } else {
                            vm.setIncognitoRequirePin(false)
                        }
                    },
                )
                if (hasPin) {
                    SettingsDivider()
                    SettingActionRow(
                        icon = Icons.Rounded.Key,
                        tint = Ml.Lavender,
                        title = "Изменить PIN",
                        subtitle = "Новый PIN из 4 цифр",
                        actionLabel = "Изменить",
                        actionEnabled = true,
                        onAction = {
                            pinDialogNeedsRequire = false
                            pinDialogOpen = true
                        },
                    )
                    SettingsDivider()
                    SettingActionRow(
                        icon = Icons.Rounded.Key,
                        tint = Ml.Rose,
                        title = "Убрать PIN",
                        subtitle = "PIN и запрос PIN при возврате будут отключены",
                        actionLabel = "Убрать",
                        actionEnabled = true,
                        onAction = { confirmRemovePin = true },
                    )
                }
                SettingsDivider()
                Text(
                    text = "Инкогнито не сохраняет историю, прогресс, библиотеку, поиски и ИИ-историю; " +
                        "скриншоты блокируются (FLAG_SECURE). 18+ настройки не меняются.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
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

        // ----------------------------------------------------------- AI search
        item(key = "settings_ai") {
            SettingsSection(title = "ИИ-поиск", modifier = Modifier.padding(horizontal = 20.dp).padding(top = 14.dp)) {
                AiSettingsSection(vm = vm, saved = aiConfig)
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
                SettingNavRow(
                    icon = Icons.Rounded.QueryStats,
                    tint = Ml.Mint,
                    title = "Статистика чтения",
                    subtitle = "Прочитанные главы, топ жанров и источников",
                    onClick = vm::openStats,
                )
                SettingsDivider()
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
                    // Disabled until the cache size is known and non-zero (null means "still counting").
                    actionEnabled = (cacheBytes ?: 0L) > 0L,
                    onAction = {
                        vm.clearImageCache()
                        cacheBytes = 0L
                        cacheEpoch += 1
                    },
                )
            }
        }

        // ------------------------------------------------------ Backup / restore
        item(key = "settings_backup") {
            SettingsSection(title = "Резервная копия и восстановление", modifier = Modifier.padding(horizontal = 20.dp).padding(top = 14.dp)) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        SettingIcon(Icons.Rounded.Backup, Ml.Amber)
                        Column(Modifier.weight(1f).padding(start = 12.dp)) {
                            Text(
                                text = "Библиотека, история, поиски и отметки о прочтении",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "Файл JSON с библиотекой, историей чтения, сохранёнными поисками и отметками о прочитанных главах. Источники, загрузки и настройки ИИ в копию не входят.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 2.dp),
                            )
                        }
                    }
                    Button(
                        onClick = {
                            backupStatus = BackupStatus.Idle
                            exportBackupLauncher.launch("mangalume-backup-${LocalDate.now()}.json")
                        },
                        enabled = !backupBusy,
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        shape = RoundedCornerShape(16.dp),
                    ) {
                        Icon(Icons.Rounded.FileDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Экспортировать бэкап", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                    }
                    OutlinedButton(
                        onClick = {
                            backupStatus = BackupStatus.Idle
                            importBackupLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                        },
                        // Incognito is read-only: importing would overwrite persisted library/history/shelves.
                        enabled = !backupBusy && !incognito,
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        shape = RoundedCornerShape(16.dp),
                    ) {
                        Icon(Icons.Rounded.FileUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Импортировать бэкап", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                    }
                    when (val status = backupStatus) {
                        BackupStatus.Idle -> Unit
                        is BackupStatus.Working -> Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(15.dp),
                                color = MaterialTheme.colorScheme.primary,
                                strokeWidth = 2.dp,
                                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = status.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        is BackupStatus.Success -> Row(verticalAlignment = Alignment.Top) {
                            Icon(
                                imageVector = Icons.Rounded.CheckCircle,
                                contentDescription = null,
                                tint = Ml.Mint,
                                modifier = Modifier.padding(top = 1.dp).size(17.dp),
                            )
                            Spacer(Modifier.width(7.dp))
                            // weight(1f): long success lines wrap inside the card instead of overflowing.
                            Text(
                                text = status.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = Ml.Mint,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        is BackupStatus.Error -> Row(verticalAlignment = Alignment.Top) {
                            Icon(
                                imageVector = Icons.Rounded.ErrorOutline,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.padding(top = 1.dp).size(17.dp),
                            )
                            Spacer(Modifier.width(7.dp))
                            Text(
                                text = status.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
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

    val pendingBackup = pendingImportJson
    if (pendingBackup != null) {
        AlertDialog(
            onDismissRequest = { if (!backupBusy) pendingImportJson = null },
            title = { Text("Импортировать бэкап?") },
            text = {
                Text("Текущая библиотека, история и настройки чтения будут заменены данными из файла.")
            },
            confirmButton = {
                TextButton(
                    enabled = !backupBusy,
                    onClick = {
                        pendingImportJson = null
                        backupScope.launch {
                            backupBusy = true
                            backupStatus = BackupStatus.Working("Импортирую бэкап…")
                            try {
                                val imported = vm.importBackup(pendingBackup)
                                val result = imported.getOrNull()
                                if (imported.isFailure || result == null) {
                                    backupStatus = BackupStatus.Error(
                                        "Не удалось импортировать бэкап: ${backupErrorText(imported.exceptionOrNull())}"
                                    )
                                } else {
                                    backupStatus = BackupStatus.Success(
                                        "Импортировано: библиотека ${result.library}, история ${result.history}, " +
                                            "поиски ${result.saved}, прочитано ${result.read}"
                                    )
                                }
                            } catch (c: CancellationException) {
                                backupStatus = BackupStatus.Idle
                                throw c
                            } catch (t: Throwable) {
                                backupStatus = BackupStatus.Error("Не удалось импортировать бэкап: ${backupErrorText(t)}")
                            } finally {
                                backupBusy = false
                            }
                        }
                    },
                ) {
                    Text("Импортировать", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(enabled = !backupBusy, onClick = { pendingImportJson = null }) { Text("Отмена") }
            },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = RoundedCornerShape(28.dp),
        )
    }

    if (pinDialogOpen) {
        PinSetupDialog(
            title = if (pinDialogNeedsRequire) "Установить PIN" else "Изменить PIN",
            onDismiss = {
                pinDialogOpen = false
                pinDialogNeedsRequire = false
            },
            onConfirm = { pin ->
                pinDialogOpen = false
                val enableRequire = pinDialogNeedsRequire
                pinDialogNeedsRequire = false
                if (vm.setIncognitoPin(pin).isSuccess && enableRequire) {
                    vm.setIncognitoRequirePin(true)
                }
            },
        )
    }

    if (confirmRemovePin) {
        AlertDialog(
            onDismissRequest = { confirmRemovePin = false },
            title = { Text("Убрать PIN?") },
            text = { Text("PIN будет удалён, а запрос PIN при возврате — отключён.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmRemovePin = false
                        vm.clearIncognitoPin()
                    }
                ) {
                    Text("Убрать", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmRemovePin = false }) { Text("Отмена") }
            },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = RoundedCornerShape(28.dp),
        )
    }
}

@Composable
private fun PinSetupDialog(
    title: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var first by remember { mutableStateOf("") }
    var second by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val digitsOnly: (String) -> String = { raw -> raw.filter { it in '0'..'9' }.take(PrivacyPolicy.PIN_LENGTH) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "PIN из 4 цифр. Он будет запрашиваться при возврате в приложение после сворачивания.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = first,
                    onValueChange = { first = digitsOnly(it); error = null },
                    label = { Text("PIN") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Next),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = second,
                    onValueChange = { second = digitsOnly(it); error = null },
                    label = { Text("Повторите PIN") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
                    modifier = Modifier.fillMaxWidth(),
                )
                val message = error
                if (message != null) {
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val validation = when {
                    !PrivacyPolicy.isValidPin(first) || !PrivacyPolicy.isValidPin(second) -> "PIN должен состоять из 4 цифр"
                    first != second -> "PIN не совпадает"
                    else -> null
                }
                error = validation
                if (validation == null) onConfirm(first)
            }) {
                Text("Сохранить", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена") }
        },
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(28.dp),
    )
}

private sealed interface BackupStatus {
    data object Idle : BackupStatus
    data class Working(val message: String) : BackupStatus
    data class Success(val message: String) : BackupStatus
    data class Error(val message: String) : BackupStatus
}

/** Semantic tone of the notifications section status line (errors must not look like success). */
private enum class NotifyStatusTone { Success, Warning, Error }

private data class NotifyStatus(
    val text: String,
    val tone: NotifyStatusTone = NotifyStatusTone.Success,
)

/** Upper bound for an imported backup file: guards against OOM from a wrong or huge file. */
private const val MAX_BACKUP_BYTES = 16 * 1024 * 1024

private fun backupErrorText(t: Throwable?): String =
    t?.message?.takeIf { it.isNotBlank() } ?: "неизвестная ошибка"

/** Writes [text] as UTF-8 into a SAF document (truncating old content); returns the bytes written. */
private fun writeBackupToUri(context: Context, uri: Uri, text: String): Int {
    val bytes = text.toByteArray(Charsets.UTF_8)
    val resolver = context.contentResolver
    // Prefer the truncating "wt" mode; some document providers only accept plain "w".
    val stream = runCatching { resolver.openOutputStream(uri, "wt") }.getOrNull()
        ?: resolver.openOutputStream(uri)
        ?: throw IOException("не удалось открыть файл для записи")
    stream.use { it.write(bytes) }
    return bytes.size
}

/** Reads a SAF document as UTF-8 text, refusing files larger than [maxBytes] and stripping a BOM. */
private fun readBackupFromUri(context: Context, uri: Uri, maxBytes: Int): String {
    val stream = context.contentResolver.openInputStream(uri)
        ?: throw IOException("не удалось открыть файл")
    stream.use { input ->
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > maxBytes) throw IOException("файл больше ${maxBytes / (1024 * 1024)} МБ")
            out.write(buffer, 0, read)
        }
        return out.toByteArray().toString(Charsets.UTF_8).trimStart('\uFEFF')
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

/** Clickable settings row with a trailing chevron (opens another screen, e.g. «Статистика чтения»). */
@Composable
private fun SettingNavRow(
    icon: ImageVector,
    tint: Color,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(start = 14.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SettingIcon(icon, tint)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        Icon(
            imageVector = Icons.Rounded.ChevronRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
    }
}

/** «Последняя проверка: …» value: `dd.MM HH:mm` (24h) or «ещё не было» when the check never ran. */
internal fun formatNotificationLastCheck(timestampMs: Long): String =
    if (timestampMs <= 0L) {
        "ещё не было"
    } else {
        SimpleDateFormat("dd.MM HH:mm", Locale.US).format(Date(timestampMs))
    }

/** Quiet-hour selector value: 0 -> «00:00», 23 -> «23:00» (invalid values clamped to 0..23). */
internal fun formatQuietHour(hour: Int): String =
    String.format(Locale.US, "%02d:00", hour.coerceIn(0, 23))

/** Dropdown choosing a quiet-hours boundary hour (0..23) for the notifications section. */
@Composable
private fun QuietHourDropdown(
    label: String,
    hour: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier = modifier) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .clickable(role = Role.Button) { expanded = true }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = formatQuietHour(hour),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                Icon(
                    imageVector = Icons.Rounded.ExpandMore,
                    contentDescription = "Выбрать час: $label",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.heightIn(max = 280.dp),
        ) {
            for (h in 0..23) {
                DropdownMenuItem(
                    text = { Text(formatQuietHour(h)) },
                    onClick = {
                        expanded = false
                        onSelect(h)
                    },
                    leadingIcon = {
                        if (h == hour) {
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
// AI search settings (OpenAI-compatible gateway, web toggle, connection check)
// ---------------------------------------------------------------------------

private sealed interface AiCheckUi {
    data object Idle : AiCheckUi
    data object Checking : AiCheckUi
    data class Ok(val message: String) : AiCheckUi
    data class Error(val message: String) : AiCheckUi
}

@Composable
private fun AiSettingsSection(vm: AppViewModel, saved: AiConfig) {
    val scope = rememberCoroutineScope()
    val curatorEnabled by vm.aiCuratorEnabled.collectAsStateWithLifecycle()
    var baseUrl by remember { mutableStateOf(saved.baseUrl) }
    var apiKey by remember { mutableStateOf(saved.apiKey) }
    var model by remember { mutableStateOf(saved.model) }
    var reasoning by remember { mutableStateOf(AiReasoning.fromApi(saved.reasoningEffort)) }
    var webEnabled by remember { mutableStateOf(saved.webSearchEnabled) }
    var keyVisible by remember { mutableStateOf(false) }
    var checkUi by remember { mutableStateOf<AiCheckUi>(AiCheckUi.Idle) }
    var checkSeq by remember { mutableStateOf(0) }
    val resetCheck: () -> Unit = {
        checkSeq += 1
        checkUi = AiCheckUi.Idle
    }

    // Sync the draft when the persisted config changes (save / reset).
    LaunchedEffect(saved) {
        baseUrl = saved.baseUrl
        apiKey = saved.apiKey
        model = saved.model
        reasoning = AiReasoning.fromApi(saved.reasoningEffort)
        webEnabled = saved.webSearchEnabled
    }

    fun draft(): AiConfig = AiConfig(
        baseUrl = baseUrl,
        apiKey = apiKey,
        model = model,
        reasoningEffort = reasoning.apiValue,
        webSearchEnabled = webEnabled,
    )

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        focusedBorderColor = MaterialTheme.colorScheme.primary,
        unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
        cursorColor = MaterialTheme.colorScheme.primary,
    )

    Column(
        modifier = Modifier.fillMaxWidth().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SettingIcon(Icons.Rounded.AutoAwesome, Ml.Lavender)
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(
                    text = "Подключение к ИИ",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "OpenAI-совместимый API. Пустые поля возвращаются к значениям по умолчанию из сборки. Изменения применяются после «Сохранить».",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }

        OutlinedTextField(
            value = baseUrl,
            onValueChange = { baseUrl = it; resetCheck() },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Адрес API") },
            placeholder = { Text(AiDefaults.BUILTIN_BASE_URL) },
            leadingIcon = { Icon(Icons.Rounded.Link, contentDescription = null) },
            supportingText = { Text("Например: https://api.airaw.top/v1") },
            singleLine = true,
            shape = RoundedCornerShape(16.dp),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
            colors = fieldColors,
        )

        OutlinedTextField(
            value = apiKey,
            onValueChange = { apiKey = it; resetCheck() },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("API-ключ") },
            placeholder = { Text("sk-…") },
            leadingIcon = { Icon(Icons.Rounded.Key, contentDescription = null) },
            trailingIcon = {
                IconButton(onClick = { keyVisible = !keyVisible }) {
                    Icon(
                        imageVector = if (keyVisible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                        contentDescription = if (keyVisible) "Скрыть ключ" else "Показать ключ",
                    )
                }
            },
            supportingText = {
                Text(
                    if (apiKey.isBlank()) {
                        "Пусто — используется ключ по умолчанию из сборки (если он задан)."
                    } else {
                        "Ключ хранится только на этом устройстве и никуда не отправляется, кроме выбранного API."
                    }
                )
            },
            visualTransformation = if (keyVisible) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Next),
            singleLine = true,
            shape = RoundedCornerShape(16.dp),
            colors = fieldColors,
        )

        OutlinedTextField(
            value = model,
            onValueChange = { model = it; resetCheck() },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Модель") },
            placeholder = { Text(AiDefaults.BUILTIN_MODEL) },
            leadingIcon = { Icon(Icons.Rounded.ModelTraining, contentDescription = null) },
            supportingText = { Text("По умолчанию: ${AiDefaults.BUILTIN_MODEL}") },
            singleLine = true,
            shape = RoundedCornerShape(16.dp),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Done),
            colors = fieldColors,
        )

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SettingIcon(Icons.Rounded.Psychology, Ml.Amber)
                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                    Text(
                        text = "Глубина размышлений",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "Параметр reasoning_effort для планирования и подбора. Выше — точнее, но дольше.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
            AiReasoning.entries.forEach { option ->
                SettingOptionRow(
                    title = option.label + if (option == AiReasoning.HIGH) " · по умолчанию" else "",
                    subtitle = option.subtitle,
                    selected = reasoning == option,
                    onClick = {
                        reasoning = option
                        resetCheck()
                    },
                )
            }
        }

        Button(
            onClick = {
                vm.saveAiConfig(draft())
                resetCheck()
            },
            modifier = Modifier.fillMaxWidth().height(48.dp),
            shape = RoundedCornerShape(16.dp),
        ) {
            Icon(Icons.Rounded.CheckCircle, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Сохранить", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
        }
        OutlinedButton(
            onClick = {
                val seq = checkSeq + 1
                checkSeq = seq
                checkUi = AiCheckUi.Checking
                val snapshot = draft()
                scope.launch {
                    val result = try {
                        vm.testAiConnection(snapshot)
                    } catch (c: CancellationException) {
                        throw c
                    } catch (t: Throwable) {
                        AiConnectionCheck(false, t.message?.takeIf { it.isNotBlank() } ?: "Не удалось проверить подключение", 0L)
                    }
                    if (seq == checkSeq) {
                        checkUi = if (result.ok) {
                            AiCheckUi.Ok(
                                result.message + if (result.latencyMs > 0L) " · ${result.latencyMs} мс" else ""
                            )
                        } else {
                            AiCheckUi.Error(result.message)
                        }
                    }
                }
            },
            enabled = checkUi !is AiCheckUi.Checking,
            modifier = Modifier.fillMaxWidth().height(48.dp),
            shape = RoundedCornerShape(16.dp),
        ) {
            if (checkUi is AiCheckUi.Checking) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    color = MaterialTheme.colorScheme.primary,
                    strokeWidth = 2.dp,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                )
            } else {
                Icon(Icons.Rounded.Psychology, contentDescription = null, modifier = Modifier.size(18.dp))
            }
            Spacer(Modifier.width(8.dp))
            Text(
                text = if (checkUi is AiCheckUi.Checking) "Проверяю подключение…" else "Проверить подключение",
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
            )
        }

        when (val c = checkUi) {
            AiCheckUi.Idle -> Unit
            AiCheckUi.Checking -> Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(
                    modifier = Modifier.size(15.dp),
                    color = MaterialTheme.colorScheme.primary,
                    strokeWidth = 2.dp,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Проверяю подключение к ИИ…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            is AiCheckUi.Ok -> Row(verticalAlignment = Alignment.Top) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = null,
                    tint = Ml.Mint,
                    modifier = Modifier.padding(top = 1.dp).size(17.dp),
                )
                Spacer(Modifier.width(7.dp))
                Text(
                    text = c.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = Ml.Mint,
                    fontWeight = FontWeight.Medium,
                )
            }
            is AiCheckUi.Error -> Row(verticalAlignment = Alignment.Top) {
                Icon(
                    imageVector = Icons.Rounded.ErrorOutline,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 1.dp).size(17.dp),
                )
                Spacer(Modifier.width(7.dp))
                Text(
                    text = c.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        TextButton(
            onClick = {
                resetCheck()
                vm.resetAiConfig()
            },
            modifier = Modifier.align(Alignment.End),
        ) {
            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text("Сбросить к значениям по умолчанию", style = MaterialTheme.typography.labelMedium)
        }
    }

    SettingsDivider()
    SettingSwitchRow(
        icon = Icons.Rounded.TravelExplore,
        tint = Ml.Mint,
        title = "Искать в интернете",
        subtitle = "Веб-агент параллельно ищет в AniList, Shikimori, Википедии, Bing и DuckDuckGo. Если сеть недоступна, поиск продолжится по каталогу и источникам.",
        checked = webEnabled,
        onCheckedChange = { checked ->
            webEnabled = checked
            resetCheck()
            // Persist immediately instead of waiting for «Сохранить» (which is above this switch and
            // easy to scroll past): save the current draft with the new toggle value through the same
            // ViewModel path the «Сохранить» button uses, so other unsaved fields keep their edits.
            vm.saveAiConfig(draft().copy(webSearchEnabled = checked))
        },
    )
    SettingsDivider()
    // v0.9.0: AI curator opt-in switch. Saved immediately and independently of the AI-config draft above
    // (the draft «Сохранить» button never touches this flag and this flag never saves unsaved draft fields).
    SettingSwitchRow(
        icon = Icons.Rounded.AutoAwesome,
        tint = Ml.Lavender,
        title = "ИИ-куратор «Что почитать дальше»",
        subtitle = "По кнопке в библиотеке подбирает новые произведения по вашей библиотеке (названия уходят в ИИ; кэш 7 дней; в инкогнито недоступно)",
        checked = curatorEnabled,
        onCheckedChange = { checked -> vm.setAiCuratorEnabled(checked) },
    )
    if (curatorEnabled) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.End,
        ) {
            TextButton(onClick = { vm.clearCurator() }) {
                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Очистить кэш куратора", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
    SettingsDivider()
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        SettingIcon(Icons.Rounded.AutoAwesome, Ml.Lavender)
        Text(
            text = "Как работает ИИ-поиск: ИИ разбирает описание на жанры и запросы, затем одновременно ищет в локальном каталоге, онлайн-источниках и сети, а в конце выбирает лучшие совпадения и объясняет выбор. Найденные в сети тайтлы, которых нет в источниках, показываются отдельным блоком «Из сети» со ссылкой на сайт.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f).padding(start = 12.dp),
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
                // Retry is the single bottom «Проверить обновления» button: the old local «Повторить»
                // duplicated it right above, so only the release link stays next to the error.
                if (info != null) {
                    Spacer(Modifier.height(4.dp))
                    TextButton(onClick = { onOpenRelease(info.htmlUrl) }, modifier = Modifier.height(48.dp)) {
                        Icon(Icons.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Открыть релиз")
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
