package com.mangalume.reader.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.RemoveCircleOutline
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mangalume.reader.data.ADULT_TYPE_VALUES
import com.mangalume.reader.data.FilterDto
import com.mangalume.reader.data.RATING_OPTIONS
import com.mangalume.reader.data.SORT_OPTIONS
import com.mangalume.reader.data.STATUS_OPTIONS
import com.mangalume.reader.data.TagInfo
import com.mangalume.reader.data.TYPE_OPTIONS
import com.mangalume.reader.data.buildTagLabelMap
import com.mangalume.reader.data.canonicalized
import com.mangalume.reader.data.expression
import com.mangalume.reader.data.matchesTagQuery
import com.mangalume.reader.data.onTagClick
import com.mangalume.reader.data.onTagLongClick
import com.mangalume.reader.data.pluralTitles
import com.mangalume.reader.data.sanitized
import com.mangalume.reader.data.visibleFilterTags
import com.mangalume.reader.ui.components.ChipFlow
import com.mangalume.reader.ui.components.ErrorCard
import com.mangalume.reader.ui.components.LoadingShimmer
import com.mangalume.reader.ui.components.MlSegmented
import com.mangalume.reader.ui.components.NoOverscroll
import com.mangalume.reader.ui.components.Pill
import com.mangalume.reader.ui.isJunkTagLabel
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FilterSheet(
    current: FilterDto,
    tags: List<TagInfo>,
    tagsError: String?,
    adultEnabled: Boolean,
    query: String,
    scopeLabel: String,
    previewCount: suspend (String, FilterDto) -> Int?,
    onDismiss: () -> Unit,
    onApply: (FilterDto) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    // Explicit close (used by the header X button): animate the sheet away, then report dismissal.
    val dismissSheet: () -> Unit = {
        scope.launch { sheetState.hide() }.invokeOnCompletion {
            if (!sheetState.isVisible) onDismiss()
        }
    }
    var draft by remember { mutableStateOf(current.canonicalized(tags).sanitized(adultEnabled)) }
    var tagSearch by remember { mutableStateOf("") }
    var preview by remember { mutableStateOf<Int?>(null) }
    var previewLoading by remember { mutableStateOf(true) }
    val tagLabels = remember(tags) { buildTagLabelMap(tags) }

    // The dictionary may still be loading when the sheet opens (or may change); canonicalize once it arrives
    // (before sanitizing, so legacy label values such as «Хентай» also get gated by ADULT_FILTER_TAG_IDS).
    LaunchedEffect(tags) {
        if (tags.isNotEmpty()) draft = draft.canonicalized(tags).sanitized(adultEnabled)
    }

    LaunchedEffect(draft, query) {
        previewLoading = true
        delay(200)
        preview = previewCount(query, draft)
        previewLoading = false
    }

    val visibleTypes = remember(adultEnabled) { TYPE_OPTIONS.filter { adultEnabled || it.value !in ADULT_TYPE_VALUES } }
    val visibleRatings = remember(adultEnabled) { RATING_OPTIONS.filter { adultEnabled || it.value != "ADULT" } }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        // The sheet hosts a long filter form. Drag-to-dismiss gestures are disabled on purpose so
        // scrolling to the end (overscroll) can never wobble or drag the sheet closed; the X button,
        // a tap on the scrim and system Back still dismiss it.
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
        // ModalBottomSheet already consumes safeDrawing (system bars + IME) via its default window insets.
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.93f)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Фильтры", style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.onSurface)
                    Text(
                        text = "Проверяются ядром по каждому источнику",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                TextButton(onClick = { draft = FilterDto(); tagSearch = "" }) { Text("Сбросить") }
                IconButton(onClick = dismissSheet) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Закрыть фильтры",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

            // No platform stretch/glow here: edge overscroll inside a ModalBottomSheet used to wobble it.
            NoOverscroll {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(22.dp),
                ) {
                    // ---------------------------------------------------- Genres
                    FilterSection(
                        title = "Жанры и темы",
                        subtitle = "Нажмите — включить ✓ · удерживайте — исключить ⊖ (красный) · нажмите на выбранный — снять",
                    ) {
                        SheetTextField(
                            value = tagSearch,
                            onValueChange = { tagSearch = it.take(40) },
                            placeholder = "Найти жанр…",
                            leadingIcon = Icons.Rounded.Search,
                            trailing = if (tagSearch.isNotEmpty()) {
                                {
                                    Box(
                                        Modifier
                                            .size(32.dp)
                                            .clip(CircleShape)
                                            .clickable { tagSearch = "" },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(Icons.Rounded.Close, contentDescription = "Очистить", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
                                    }
                                }
                            } else null,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        when {
                            tagsError != null && tags.isEmpty() -> {
                                ErrorCard(
                                    message = tagsError,
                                    title = "Список жанров недоступен",
                                )
                            }
                            tags.isEmpty() -> {
                                LoadingShimmer(Modifier.fillMaxWidth().height(72.dp), RoundedCornerShape(16.dp))
                            }
                            else -> {
                                // Hide dictionary placeholders ("Unknown", "n/a", "#", ...) from the picker.
                                val allowedTags = visibleFilterTags(tags, adultEnabled)
                                    .filterNot { isJunkTagLabel(it.label) || isJunkTagLabel(it.id) }
                                val selectedInclude = draft.includeTags.distinct().mapNotNull { id -> allowedTags.firstOrNull { it.id == id } }
                                val selectedExclude = draft.excludeTags.distinct()
                                    .filter { it !in draft.includeTags }
                                    .mapNotNull { id -> allowedTags.firstOrNull { it.id == id } }
                                val rest = allowedTags
                                    .filter { it.id !in draft.includeTags && it.id !in draft.excludeTags }
                                    .filter { matchesTagQuery(it, tagSearch) }
                                    .sortedBy { it.label.lowercase(Locale.ROOT) }
                                val ordered = selectedInclude + selectedExclude + rest
                                if (ordered.isEmpty()) {
                                    Text(
                                        text = "Жанр не найден. Проверьте написание или очистите поиск.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                } else {
                                    ChipFlow {
                                        ordered.forEach { tag ->
                                            val included = tag.id in draft.includeTags
                                            val excluded = tag.id in draft.excludeTags
                                            TagTriChip(
                                                tag = tag,
                                                included = included,
                                                excluded = excluded,
                                                onClick = { draft = draft.onTagClick(tag.id) },
                                                onLongClick = { draft = draft.onTagLongClick(tag.id) },
                                            )
                                        }
                                    }
                                }
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = "Если выбрано несколько жанров",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                MlSegmented(
                                    options = listOf("Все выбранные (И)", "Любой из (ИЛИ)"),
                                    selectedIndex = if (draft.tagMode == "any") 1 else 0,
                                    onSelect = { draft = draft.copy(tagMode = if (it == 1) "any" else "all") },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }

                    // ---------------------------------------------------- Status
                    FilterSection(title = "Статус", subtitle = "Несколько значений объединяются по «ИЛИ»") {
                        ChipFlow {
                            STATUS_OPTIONS.forEach { opt ->
                                ToggleChip(
                                    label = opt.label,
                                    selected = opt.value in draft.states,
                                    onClick = { draft = draft.copy(states = toggleValue(draft.states, opt.value)) },
                                )
                            }
                        }
                    }

                    // ------------------------------------------------------ Type
                    FilterSection(title = "Тип") {
                        ChipFlow {
                            visibleTypes.forEach { opt ->
                                ToggleChip(
                                    label = opt.label,
                                    selected = opt.value in draft.types,
                                    onClick = { draft = draft.copy(types = toggleValue(draft.types, opt.value)) },
                                )
                            }
                        }
                    }

                    // --------------------------------------------------- Content
                    FilterSection(title = "Контент") {
                        ChipFlow {
                            visibleRatings.forEach { opt ->
                                ToggleChip(
                                    label = opt.label,
                                    selected = opt.value in draft.contentRatings,
                                    onClick = { draft = draft.copy(contentRatings = toggleValue(draft.contentRatings, opt.value)) },
                                )
                            }
                        }
                        if (!adultEnabled) {
                            Text(
                                text = "Рейтинг 18+, взрослые типы и жанры 18+ (Хентай, 18+) скрыты — включите их в настройках.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    // Year filter is intentionally hidden for now: parsers do not expose a reliable
                    // release year, and an unverifiable filter would silently reject every title.

                    // ------------------------------------------------------ Sort
                    FilterSection(title = "Сортировка") {
                        ChipFlow {
                            SORT_OPTIONS.forEach { opt ->
                                ToggleChip(
                                    label = opt.label,
                                    selected = draft.sort == opt.value,
                                    onClick = { draft = draft.copy(sort = opt.value) },
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(4.dp))
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
                Text(
                    text = "УСЛОВИЕ ПОИСКА",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    letterSpacing = 0.7.sp,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = draft.expression(tagLabels, query),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.Medium,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = when {
                        previewLoading -> "Считаю совпадения в локальном кэше…"
                        preview == null -> "Локальный кэш недоступен — поиск пойдёт по источникам · $scopeLabel"
                        else -> "В локальном кэше: $preview ${pluralTitles(preview ?: 0)} · $scopeLabel"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(
                        onClick = {
                            draft = FilterDto()
                            tagSearch = ""
                        },
                        modifier = Modifier.weight(1f).height(52.dp),
                        shape = RoundedCornerShape(18.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        contentPadding = PaddingValues(horizontal = 12.dp),
                    ) {
                        Text("Сбросить", maxLines = 1)
                    }
                    Button(
                        onClick = {
                            var f = draft
                            val from = f.yearFrom
                            val to = f.yearTo
                            if (from != null && to != null && from > to) f = f.copy(yearFrom = to, yearTo = from)
                            onApply(f)
                        },
                        modifier = Modifier.weight(1.6f).height(52.dp),
                        shape = RoundedCornerShape(18.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp),
                    ) {
                        Text(
                            text = if (!previewLoading && preview != null) "Применить · $preview" else "Применить",
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FilterSection(
    title: String,
    subtitle: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
        if (subtitle != null) {
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        content()
    }
}

/**
 * Genre picker chip. Tap toggles include (green ✓), long-press toggles exclude (red ⊖).
 * Local copy of the [Pill] look because the shared Pill only supports plain clickable.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TagTriChip(
    tag: TagInfo,
    included: Boolean,
    excluded: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val container = when {
        excluded -> MaterialTheme.colorScheme.errorContainer
        included -> MaterialTheme.colorScheme.primaryContainer
        else -> MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val content = when {
        excluded -> MaterialTheme.colorScheme.onErrorContainer
        included -> MaterialTheme.colorScheme.onPrimaryContainer
        else -> MaterialTheme.colorScheme.onSurface
    }
    val haptics = LocalHapticFeedback.current
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(container)
            .combinedClickable(
                onClick = onClick,
                onLongClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    onLongClick()
                },
                onClickLabel = if (included) "Убрать жанр" else "Включить жанр",
                onLongClickLabel = if (excluded) "Убрать исключение" else "Исключить жанр",
            )
            .semantics {
                role = Role.Button
                selected = included
                stateDescription = when {
                    excluded -> "Исключён"
                    included -> "Включён"
                    else -> "Не выбран"
                }
            }
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        when {
            excluded -> Icon(
                imageVector = Icons.Rounded.RemoveCircleOutline,
                contentDescription = null,
                tint = content,
                modifier = Modifier.size(14.dp),
            )
            included -> Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = null,
                tint = content,
                modifier = Modifier.size(14.dp),
            )
        }
        Text(
            text = tag.label,
            color = content,
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ToggleChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Pill(
        text = label,
        containerColor = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
        leadingIcon = if (selected) Icons.Rounded.Check else null,
        onClick = onClick,
        textStyle = MaterialTheme.typography.labelMedium,
        isSelected = selected,
    )
}

@Composable
private fun SheetTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    keyboardType: KeyboardType = KeyboardType.Text,
    leadingIcon: ImageVector? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val shape = RoundedCornerShape(16.dp)
    val focusManager = LocalFocusManager.current
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
        decorationBox = { innerTextField ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    .padding(horizontal = 12.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (leadingIcon != null) {
                    Icon(
                        imageVector = leadingIcon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Box(Modifier.weight(1f)) {
                    if (value.isEmpty()) {
                        Text(
                            text = placeholder,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    innerTextField()
                }
                if (trailing != null) trailing()
            }
        },
    )
}

private fun toggleValue(list: List<String>, value: String): List<String> =
    if (value in list) list - value else list + value
