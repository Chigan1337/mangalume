package com.mangalume.reader.ui.screens

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mangalume.reader.AppViewModel
import com.mangalume.reader.SELECTABLE_LANGUAGES
import com.mangalume.reader.SourceHealthInfo
import com.mangalume.reader.SourceHealthStore
import com.mangalume.reader.data.contentTypeLabel
import com.mangalume.reader.data.pluralSources
import com.mangalume.reader.languageCode
import com.mangalume.reader.languageLabel
import com.mangalume.reader.sources.SourceDto
import com.mangalume.reader.ui.components.ChipFlow
import com.mangalume.reader.ui.components.CircleIconButton
import com.mangalume.reader.ui.components.EmptyState
import com.mangalume.reader.ui.components.ErrorCard
import com.mangalume.reader.ui.components.LoadingShimmer
import com.mangalume.reader.ui.components.MlTopHeader
import com.mangalume.reader.ui.components.MonogramAvatar
import com.mangalume.reader.ui.components.Pill
import com.mangalume.reader.ui.theme.Ml
import com.mangalume.reader.visibleSources
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay

private const val SOURCE_TAB_ALL = 0
private const val SOURCE_TAB_ENABLED = 1
private const val SOURCE_TAB_PINNED = 2
private const val SOURCE_TAB_PROBLEM = 3

/** Human-readable source title; never repeats the parser id as the main label when a title exists. */
private fun sourceDisplayTitle(source: SourceDto): String =
    source.title.trim().ifBlank { source.name.trim().ifBlank { source.id } }

/** Display state derived from the backend health record; `null` (no record yet) counts as unverified. */
private enum class SourceStatus { VERIFIED_OK, HEALTHY_LEARNED, FAILING_COOLDOWN, UNVERIFIED }

/** Active cooldown: either a hard-failure cooldown or a shorter soft-timeout cooldown. */
private fun SourceHealthInfo?.inCooldown(now: Long): Boolean =
    this != null && cooldownUntil > now

/**
 * Soft timeout cooldown armed by [SourceHealthStore.TIMEOUT_THRESHOLD] consecutive per-source
 * timeouts: the source is cooling down while no hard failure was recorded (`failures == 0`).
 */
private fun SourceHealthInfo?.isTimeoutCooldown(now: Long): Boolean =
    this != null && cooldownUntil > now && failures == 0

private fun SourceHealthInfo?.status(now: Long): SourceStatus {
    if (this == null) return SourceStatus.UNVERIFIED
    val failureThreshold = SourceHealthStore.FAILURE_THRESHOLD
    // Mirrors SourceHealthStore.isHealthy: an expired hard cooldown makes the source eligible again, while
    // failures >= threshold with no cooldown timestamp at all stays blocked.
    val blocked = cooldownUntil > now || (failures >= failureThreshold && cooldownUntil <= 0L)
    return when {
        verified && !blocked -> SourceStatus.VERIFIED_OK
        !verified && successes > 0 && !blocked -> SourceStatus.HEALTHY_LEARNED
        blocked -> SourceStatus.FAILING_COOLDOWN
        else -> SourceStatus.UNVERIFIED
    }
}

/**
 * "Проблемные" tab predicate: health data exists and marks the source unverified, unhealthy, in an active
 * cooldown (hard-failure or timeout cooldown) or with a pending soft-timeout streak.
 */
private fun SourceHealthInfo?.isProblem(now: Long): Boolean =
    this?.let { info ->
        !info.verified || !info.isHealthy(now) || info.cooldownUntil > now || info.timeouts > 0
    } == true

private fun SourceHealthInfo?.isHealthy(now: Long): Boolean {
    val st = status(now)
    return st == SourceStatus.VERIFIED_OK || st == SourceStatus.HEALTHY_LEARNED
}

private fun cooldownClock(until: Long): String =
    SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(until))

@Composable
fun SourcesScreen(vm: AppViewModel) {
    val state by vm.sourcesState.collectAsStateWithLifecycle()
    val adult by vm.adultEnabled.collectAsStateWithLifecycle()
    val activeLanguage by vm.languageFilter.collectAsStateWithLifecycle()
    val health by vm.sourceHealth.collectAsStateWithLifecycle()
    var search by rememberSaveable { mutableStateOf("") }
    var tab by rememberSaveable { mutableStateOf(SOURCE_TAB_ALL) }
    var confirmDisableAll by remember { mutableStateOf(false) }
    var confirmEnableAllProblem by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val focusManager = LocalFocusManager.current
    // Ticking clock: cooldowns expire while the screen stays open (recomputed every 30 seconds).
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(health) {
        now = System.currentTimeMillis()
        while (true) {
            delay(30_000L)
            now = System.currentTimeMillis()
        }
    }

    val allVisible = remember(state, adult) { state.visibleSources(adult) }
    val languages = remember(allVisible) {
        SELECTABLE_LANGUAGES.filter { code -> allVisible.any { it.languageCode() == code } }
    }
    val visible = remember(allVisible, activeLanguage) {
        if (activeLanguage == null) allVisible else allVisible.filter { it.languageCode() == activeLanguage }
    }
    val enabledCount = remember(visible, state.enabledIds) { visible.count { it.id in state.enabledIds } }
    val pinnedCount = remember(visible, state.enabledIds, state.pinnedIds) {
        visible.count { it.id in state.pinnedIds && it.id in state.enabledIds }
    }
    val totalEnabledCount = remember(allVisible, state.enabledIds) { allVisible.count { it.id in state.enabledIds } }
    val healthyCount = remember(visible, health, now) { visible.count { health[it.id].isHealthy(now) } }
    // Includes soft timeout cooldowns (cooldownUntil > now), which are not hard failures.
    val problemCount = remember(visible, health, now) { visible.count { health[it.id].isProblem(now) } }
    // Sources that "Включить проверенные" leaves out: failing, cooling down, unverified or without a health record.
    val unverifiedCount = remember(visible, health, now) {
        visible.count { !health[it.id].isHealthy(now) }
    }
    val filtered = remember(visible, search, tab, state.enabledIds, state.pinnedIds, health, now) {
        val q = search.trim().lowercase(Locale.ROOT)
        val searched = if (q.isEmpty()) {
            visible
        } else {
            visible.filter { s ->
                s.name.lowercase(Locale.ROOT).contains(q) ||
                    s.title.lowercase(Locale.ROOT).contains(q) ||
                    s.id.lowercase(Locale.ROOT).contains(q) ||
                    s.locale.lowercase(Locale.ROOT).contains(q) ||
                    s.contentType.lowercase(Locale.ROOT).contains(q)
            }
        }
        val byTab = when (tab) {
            SOURCE_TAB_ENABLED -> searched.filter { it.id in state.enabledIds }
            SOURCE_TAB_PINNED -> searched.filter { it.id in state.pinnedIds && it.id in state.enabledIds }
            SOURCE_TAB_PROBLEM -> searched.filter { health[it.id].isProblem(now) }
            else -> searched
        }
        // Useful sources first: pinned, then enabled, then the rest — stable alphabetically by title.
        byTab.sortedWith(
            compareBy<SourceDto> { if (it.id in state.pinnedIds) 0 else 1 }
                .thenBy { if (it.id in state.enabledIds) 0 else 1 }
                .thenBy { sourceDisplayTitle(it).lowercase(Locale.ROOT) }
                .thenBy { it.id.lowercase(Locale.ROOT) }
        )
    }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        MlTopHeader(
            title = "Источники",
            subtitle = when {
                state.loaded && activeLanguage != null ->
                    "$totalEnabledCount включено · ${languageLabel(activeLanguage ?: "")}: $enabledCount из ${visible.size} · проверенных $healthyCount"
                state.loaded -> "$totalEnabledCount включено · проверенных $healthyCount из ${visible.size}"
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
                                    modifier = Modifier.size(40.dp).clip(CircleShape).clickable(role = Role.Button) { search = "" },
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

                // Language filter: scopes the list and the "enable all" action below
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp)
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SourceTabChip(
                        label = "Все языки",
                        selected = activeLanguage == null,
                        onClick = { vm.setLanguageFilter(null) },
                    )
                    languages.forEach { code ->
                        val count = remember(allVisible, code) { allVisible.count { it.languageCode() == code } }
                        SourceTabChip(
                            label = "${languageLabel(code)} ($count)",
                            selected = activeLanguage == code,
                            onClick = { vm.setLanguageFilter(code) },
                        )
                    }
                }

                // Filter tabs: counts follow the visible (18+-filtered and language-filtered) list
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp)
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SourceTabChip(
                        label = "Все (${visible.size})",
                        selected = tab == SOURCE_TAB_ALL,
                        onClick = { tab = SOURCE_TAB_ALL },
                    )
                    SourceTabChip(
                        label = "Включённые ($enabledCount)",
                        selected = tab == SOURCE_TAB_ENABLED,
                        onClick = { tab = SOURCE_TAB_ENABLED },
                    )
                    SourceTabChip(
                        label = "Закреплённые ($pinnedCount)",
                        selected = tab == SOURCE_TAB_PINNED,
                        onClick = { tab = SOURCE_TAB_PINNED },
                    )
                    SourceTabChip(
                        label = "Проблемные ($problemCount)",
                        selected = tab == SOURCE_TAB_PROBLEM,
                        onClick = { tab = SOURCE_TAB_PROBLEM },
                    )
                }

                // Bulk actions: the primary pill enables only verified/healthy sources for the active language filter.
                ChipFlow(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(top = 10.dp),
                ) {
                    Pill(
                        text = if (activeLanguage != null) "Включить проверенные: ${languageLabel(activeLanguage ?: "")}" else "Включить проверенные",
                        leadingIcon = Icons.Rounded.CheckCircle,
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        onClick = { vm.enableAllSources() },
                        textStyle = MaterialTheme.typography.labelLarge,
                    )
                    Pill(
                        text = "Выключить все",
                        leadingIcon = Icons.Rounded.Close,
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        onClick = { confirmDisableAll = true },
                        textStyle = MaterialTheme.typography.labelLarge,
                    )
                }
                if (unverifiedCount > 0) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(top = 2.dp),
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        TextButton(
                            onClick = { confirmEnableAllProblem = true },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Text(
                                text = "Включить все, включая проблемные…",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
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
                        val hasSearch = search.isNotBlank()
                        val canReset = hasSearch || tab != SOURCE_TAB_ALL || activeLanguage != null
                        item(key = "sources_no_match") {
                            EmptyState(
                                icon = if (tab == SOURCE_TAB_PROBLEM && !hasSearch) Icons.Rounded.CheckCircle else Icons.Rounded.SearchOff,
                                title = if (tab == SOURCE_TAB_PROBLEM && !hasSearch) "Проблемных источников нет" else "Ничего не найдено",
                                message = when {
                                    hasSearch && tab == SOURCE_TAB_ENABLED ->
                                        "По запросу «${search.trim()}» нет включённых источников. Измените запрос или сбросьте фильтры."
                                    hasSearch && tab == SOURCE_TAB_PINNED ->
                                        "По запросу «${search.trim()}» нет закреплённых источников. Измените запрос или сбросьте фильтры."
                                    hasSearch && tab == SOURCE_TAB_PROBLEM ->
                                        "По запросу «${search.trim()}» проблемных источников нет. Измените запрос или сбросьте фильтры."
                                    hasSearch ->
                                        "По запросу «${search.trim()}» источников нет. Измените запрос или сбросьте поиск."
                                    tab == SOURCE_TAB_ENABLED ->
                                        "Нет включённых источников. Включите нужные переключателем или нажмите «Включить проверенные»."
                                    tab == SOURCE_TAB_PINNED ->
                                        "Нет закреплённых источников. Закрепите нужные звёздочкой — они будут первыми в списке и в быстром поиске."
                                    tab == SOURCE_TAB_PROBLEM ->
                                        "В этой выборке все источники проверены и работают без сбоев."
                                    else -> "В этой категории пока пусто."
                                },
                                actionLabel = if (canReset) "Сбросить фильтры" else null,
                                onAction = if (canReset) {
                                    {
                                        search = ""
                                        tab = SOURCE_TAB_ALL
                                        vm.setLanguageFilter(null)
                                    }
                                } else {
                                    null
                                },
                            )
                        }
                    }
                    items(count = filtered.size, key = { idx -> "source_${filtered[idx].id}" }) { idx ->
                        val src = filtered[idx]
                        SourceRow(
                            source = src,
                            enabled = src.id in state.enabledIds,
                            pinned = src.id in state.pinnedIds,
                            health = health[src.id],
                            now = now,
                            onEnabledChange = { vm.setSourceEnabled(src.id, it) },
                            onPinToggle = { vm.toggleSourcePinned(src.id) },
                            onResetHealth = { vm.resetSourceHealth(src.id) },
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

    if (confirmDisableAll) {
        AlertDialog(
            onDismissRequest = { confirmDisableAll = false },
            title = { Text("Выключить все источники?") },
            text = {
                Text(
                    "Все источники будут выключены, а закрепления сброшены. " +
                        "Поиск и обновления не будут работать, пока вы снова не включите источники."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDisableAll = false
                        vm.disableAllSources()
                    }
                ) {
                    Text("Выключить", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDisableAll = false }) { Text("Отмена") }
            },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = RoundedCornerShape(28.dp),
        )
    }

    if (confirmEnableAllProblem) {
        val lang = activeLanguage
        AlertDialog(
            onDismissRequest = { confirmEnableAllProblem = false },
            title = {
                Text(if (lang != null) "Включить все источники (${languageLabel(lang)})?" else "Включить все источники?")
            },
            text = {
                Text(
                    "Будет включено ${visible.size} ${pluralSources(visible.size)}, из них $unverifiedCount проблемных/непроверенных. " +
                        "Поиск по всем может быть медленным; проблемные источники будут пропускаться планировщиком."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmEnableAllProblem = false
                        vm.enableAllIncludingUnverified()
                    }
                ) {
                    Text("Включить все", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmEnableAllProblem = false }) { Text("Отмена") }
            },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = RoundedCornerShape(28.dp),
        )
    }
}

@Composable
private fun SourceTabChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Pill(
        text = label,
        containerColor = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
        borderColor = if (selected) null else MaterialTheme.colorScheme.outlineVariant,
        leadingIcon = if (selected) Icons.Rounded.Check else null,
        onClick = onClick,
        textStyle = MaterialTheme.typography.labelMedium,
        isSelected = selected,
    )
}

@Composable
private fun SourceRow(
    source: SourceDto,
    enabled: Boolean,
    pinned: Boolean,
    health: SourceHealthInfo?,
    now: Long,
    onEnabledChange: (Boolean) -> Unit,
    onPinToggle: () -> Unit,
    onResetHealth: (() -> Unit)? = null,
) {
    val title = sourceDisplayTitle(source)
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
                text = title,
                seed = source.id,
                modifier = Modifier.size(46.dp),
                shape = RoundedCornerShape(15.dp),
                fontSize = 19.sp,
            )
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = title,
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
                Spacer(Modifier.height(4.dp))
                SourceHealthLine(health = health, now = now, onResetHealth = onResetHealth)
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

/**
 * Compact health line under the source metadata: status badge (Mint = verified/working, amber/error = problematic,
 * muted = never checked), optional "Сбои: N" / "Таймауты подряд: N" / "Пауза до HH:mm" / "~N мс" details.
 * Repeated soft timeouts show the amber "Таймаут-кулдаун" status ("до HH:mm") without turning into a hard failure;
 * hard failures keep the red "Проблемный" status. Problematic rows get at most one extra line with the truncated
 * last error and a compact "Сбросить" action that clears runtime health stats.
 */
@Composable
private fun SourceHealthLine(
    health: SourceHealthInfo?,
    now: Long,
    onResetHealth: (() -> Unit)? = null,
) {
    val status = health.status(now)
    val hardFailure = (health?.failures ?: 0) >= SourceHealthStore.FAILURE_THRESHOLD
    val timeoutCooldown = health.isTimeoutCooldown(now)
    val tint = when (status) {
        SourceStatus.VERIFIED_OK, SourceStatus.HEALTHY_LEARNED -> Ml.Mint
        SourceStatus.FAILING_COOLDOWN -> if (hardFailure) MaterialTheme.colorScheme.error else Ml.Amber
        SourceStatus.UNVERIFIED -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val icon = when (status) {
        SourceStatus.VERIFIED_OK, SourceStatus.HEALTHY_LEARNED -> Icons.Rounded.CheckCircle
        SourceStatus.FAILING_COOLDOWN -> if (hardFailure) Icons.Rounded.ErrorOutline else Icons.Rounded.Schedule
        SourceStatus.UNVERIFIED -> Icons.Rounded.Info
    }
    val label = when (status) {
        SourceStatus.VERIFIED_OK -> "Проверен"
        SourceStatus.HEALTHY_LEARNED -> "Работает"
        SourceStatus.FAILING_COOLDOWN -> if (timeoutCooldown) "Таймаут-кулдаун" else "Проблемный"
        SourceStatus.UNVERIFIED -> "Не проверялся"
    }
    val details = ArrayList<String>()
    if (health != null) {
        if (health.failures > 0) details.add("Сбои: ${health.failures}")
        // Soft timeouts are counted separately from hard failures (HTTP errors, DNS, parse errors).
        if (health.timeouts > 0) details.add("Таймауты подряд: ${health.timeouts}")
        if (health.cooldownUntil > now) {
            details.add(
                if (timeoutCooldown) "до ${cooldownClock(health.cooldownUntil)}"
                else "Пауза до ${cooldownClock(health.cooldownUntil)}"
            )
        }
        if (health.avgLatencyMs > 0) details.add("~${health.avgLatencyMs} мс")
    }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(13.dp))
        Spacer(Modifier.width(4.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = tint,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
        if (details.isNotEmpty()) {
            Text(
                text = " · " + details.joinToString(" · "),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
        }
    }
    val rawError = health?.lastError?.replace('\n', ' ')?.trim().orEmpty()
    // The store records bare "timeout" for soft timeouts; show a human-readable line instead.
    val lastError = if (rawError.equals(SourceHealthStore.DEFAULT_TIMEOUT_ERROR, ignoreCase = true)) {
        "Источник не ответил вовремя"
    } else {
        rawError
    }
    if (status == SourceStatus.FAILING_COOLDOWN && (lastError.isNotEmpty() || onResetHealth != null)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 1.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (lastError.isNotEmpty()) {
                Text(
                    text = lastError,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            } else {
                Spacer(Modifier.weight(1f))
            }
            if (onResetHealth != null) {
                Text(
                    text = "Сбросить",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    modifier = Modifier
                        .padding(start = 6.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onResetHealth)
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                )
            }
        }
    }
}
