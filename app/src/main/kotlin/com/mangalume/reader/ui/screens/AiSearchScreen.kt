package com.mangalume.reader.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RemoveCircleOutline
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.TipsAndUpdates
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.WebAssetOff
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mangalume.reader.AppViewModel
import com.mangalume.reader.MainTab
import com.mangalume.reader.ai.AiErrorKind
import com.mangalume.reader.ai.AiOrigin
import com.mangalume.reader.ai.AiPhase
import com.mangalume.reader.ai.AiResultItem
import com.mangalume.reader.ai.AiSearchPlan
import com.mangalume.reader.ai.AiSearchState
import com.mangalume.reader.ai.AiTagCatalog
import com.mangalume.reader.ai.AiTitleCandidate
import com.mangalume.reader.ai.AiWebTitle
import com.mangalume.reader.data.RatingAggregateDto
import com.mangalume.reader.data.TagInfo
import com.mangalume.reader.data.buildAliasIndex
import com.mangalume.reader.data.buildTagLabelMap
import com.mangalume.reader.data.pluralTitles
import com.mangalume.reader.ui.aiQueryChipDisplays
import com.mangalume.reader.ui.components.ChipFlow
import com.mangalume.reader.ui.components.CircleIconButton
import com.mangalume.reader.ui.components.MlTopHeader
import com.mangalume.reader.ui.components.Pill
import com.mangalume.reader.ui.components.SectionHeader
import com.mangalume.reader.ui.components.TitleCard
import com.mangalume.reader.ui.components.TitleCardShimmer
import com.mangalume.reader.ui.theme.Ml
import kotlinx.coroutines.delay

private const val AI_INPUT_MAX = 700

internal data class AiExamplePrompt(val label: String, val prompt: String)

/** Example chips: [label] is the short chip caption, [prompt] is the full description inserted into the field. */
internal val AI_EXAMPLE_PROMPTS = listOf(
    AiExamplePrompt("Мир без мужчин", "манга про то, как в мире почти не осталось мужчин"),
    AiExamplePrompt("Исекай с огнестрелом", "манга про исекай с огнестрельным оружием"),
    AiExamplePrompt("Ромком в школе", "лучшие романтические комедии в школе"),
    AiExamplePrompt("Психологическое выживание", "мрачная психологическая манга про выживание, не хоррор"),
    AiExamplePrompt("Злодейка-аристократка", "что-нибудь про злодейку, которая переродилась в аристократку"),
    AiExamplePrompt("Как Solo Leveling", "манга где гг попаданец и у него система, как Solo Leveling"),
)

internal val AI_FALLBACK_SUGGESTIONS = listOf(
    "манга про то, как в мире почти не осталось мужчин",
    "манга про исекай с огнестрельным оружием",
    "лучшие романтические комедии в школе",
    "мрачная психологическая манга про выживание",
)

private const val AI_CANDIDATE_MAX = 4
private const val AI_CANDIDATE_WHY_LINES = 2
private const val AI_KEYWORD_MAX = 3
private val AI_WS = Regex("\\s+")

/** Pure display model for one recalled title candidate chip in the AI plan card. */
internal data class AiTitleCandidateDisplay(
    val primary: String,
    val alt: String?,
    val label: String,
    val why: String?,
)

/**
 * Formats recalled concrete works for the «ИИ понял запрос» card: trims/collapses whitespace, drops
 * blank titles, dedupes by primary title (case-insensitive) and appends the first distinct alt title
 * in parentheses. Keeps at most [max] candidates, preserving the model's relevance order.
 */
internal fun aiTitleCandidateDisplays(
    candidates: List<AiTitleCandidate>,
    max: Int = AI_CANDIDATE_MAX,
): List<AiTitleCandidateDisplay> {
    if (max <= 0) return emptyList()
    val seen = HashSet<String>()
    val out = ArrayList<AiTitleCandidateDisplay>()
    for (raw in candidates) {
        val primary = raw.title.trim().replace(AI_WS, " ")
        if (primary.isEmpty()) continue
        val key = primary.lowercase()
        if (!seen.add(key)) continue
        val alt = raw.altTitles.asSequence()
            .map { it.trim().replace(AI_WS, " ") }
            .firstOrNull { it.isNotEmpty() && it.lowercase() != key }
        val why = raw.why.trim().replace(AI_WS, " ").takeIf { it.isNotEmpty() }
        out.add(
            AiTitleCandidateDisplay(
                primary = primary,
                alt = alt,
                label = if (alt != null) "$primary ($alt)" else primary,
                why = why,
            )
        )
        if (out.size >= max) break
    }
    return out
}

private fun cleanAiChipText(raw: String): String =
    raw.trim().replace(AI_WS, " ").trim('«', '»', '"', '\'', '“', '”').trim()

/** Plot/premise phrase chips: cleaned, deduped against each other and [queries], capped at [max]. */
internal fun plotKeywordChips(
    plotKeywords: List<String>,
    queries: List<String> = emptyList(),
    max: Int = AI_KEYWORD_MAX,
): List<String> {
    if (max <= 0) return emptyList()
    val seen = HashSet<String>()
    queries.forEach { q -> cleanAiChipText(q).lowercase().takeIf { it.isNotEmpty() }?.let { seen.add(it) } }
    val out = ArrayList<String>()
    for (raw in plotKeywords) {
        val text = cleanAiChipText(raw)
        if (text.isEmpty()) continue
        if (!seen.add(text.lowercase())) continue
        out.add(text)
        if (out.size >= max) break
    }
    return out
}

/** Header label above a result's ranking reason; keeps the web-resolved wording and tags AI-recalled works. */
internal fun aiReasonLabel(origin: AiOrigin): String = when (origin) {
    AiOrigin.AI_TITLE -> "Почему подходит · подбор ИИ"
    AiOrigin.WEB_RESOLVED -> "Почему подходит · найден в сети"
    else -> "Почему подходит"
}

/** One-line semantic hint shown under the progress stages while the AI is working. */
internal fun aiProgressHint(phase: AiPhase): String? = when (phase) {
    AiPhase.PLANNING -> "Вспоминаю конкретные произведения и ключевые фразы из описания…"
    AiPhase.SEARCHING -> "Проверяю найденные произведения в каталоге, онлайн-источниках и в сети…"
    AiPhase.RANKING -> "Оцениваю, насколько сюжет совпадает с описанием, а не только жанры…"
    else -> null
}

/**
 * Prominent entry card shown in the regular Search tab (under the search bar).
 * Tapping opens the dedicated full-screen [AiSearchScreen]; the classic search stays untouched.
 */
@Composable
fun AiSearchEntryCard(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(22.dp)
    Box(
        modifier = modifier
            .heightIn(min = 62.dp)
            .clip(shape)
            .background(
                Brush.linearGradient(
                    listOf(Ml.LavenderDeep.copy(alpha = 0.58f), Ml.SurfaceHigh, Ml.SurfaceHighest)
                )
            )
            .border(
                width = 1.dp,
                brush = Brush.linearGradient(
                    listOf(Ml.Lavender.copy(alpha = 0.55f), Ml.Amber.copy(alpha = 0.22f), Color.Transparent)
                ),
                shape = shape,
            )
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Brush.linearGradient(listOf(Ml.LavenderDeep, MaterialTheme.colorScheme.primaryContainer))),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp))
            }
            Spacer(Modifier.width(11.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "ИИ-поиск",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        fontWeight = FontWeight.Bold,
                    )
                    Spacer(Modifier.width(8.dp))
                    Pill(
                        text = "умный подбор",
                        containerColor = Ml.Mint.copy(alpha = 0.15f),
                        contentColor = Ml.Mint,
                        textStyle = MaterialTheme.typography.labelSmall,
                    )
                }
                Text(
                    text = "Опишите сюжет — ИИ найдёт конкретные произведения",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 1.dp),
                )
            }
            Spacer(Modifier.width(6.dp))
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .background(Ml.Lavender.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = Ml.Lavender, modifier = Modifier.size(20.dp))
            }
        }
    }
}

@Composable
fun AiSearchScreen(vm: AppViewModel) {
    val state by vm.aiState.collectAsStateWithLifecycle()
    val history by vm.aiHistory.collectAsStateWithLifecycle()
    val config by vm.aiConfig.collectAsStateWithLifecycle()
    val adult by vm.adultEnabled.collectAsStateWithLifecycle()
    val canonicalTags by vm.tags.collectAsStateWithLifecycle()
    val effectiveTags = remember(canonicalTags) { canonicalTags.ifEmpty { AiTagCatalog.tags } }
    val aliasIndex = remember(effectiveTags) { buildAliasIndex(effectiveTags) }
    val tagLabels = remember(effectiveTags) { buildTagLabelMap(effectiveTags) }

    val focusManager = LocalFocusManager.current
    val focusRequester = remember { FocusRequester() }
    val gridState = rememberLazyGridState()
    var input by rememberSaveable { mutableStateOf(state.query) }
    // Tracks the last controller query value seen by the UI. When the controller changes/clears the query
    // externally (e.g. onAdultDisabled() resets it to "" while 18+ is turned off), the local input follows it;
    // drafts typed by the user (state.query unchanged) are never overwritten, including across rotation.
    var lastSyncedQuery by rememberSaveable { mutableStateOf(state.query) }
    var wantFocus by remember { mutableStateOf(false) }
    var elapsedSeconds by remember { mutableStateOf(0) }

    LaunchedEffect(state.query) {
        if (state.query != lastSyncedQuery) {
            lastSyncedQuery = state.query
            input = state.query
        }
    }

    // Elapsed seconds for the thinking card (ticks only while a search is active).
    LaunchedEffect(state.phase, state.startedAt) {
        elapsedSeconds = 0
        if (state.isBusy && state.startedAt > 0L) {
            while (true) {
                elapsedSeconds = ((System.currentTimeMillis() - state.startedAt) / 1000L).toInt().coerceAtLeast(0)
                delay(250L)
            }
        }
    }
    LaunchedEffect(state.startedAt) {
        if (state.startedAt > 0L) runCatching { gridState.scrollToItem(0) }
    }
    LaunchedEffect(state.phase, wantFocus) {
        if (wantFocus && state.phase == AiPhase.IDLE) {
            delay(140L)
            runCatching { focusRequester.requestFocus() }
            wantFocus = false
        }
    }

    val startSearch: (String) -> Unit = { raw ->
        val q = raw.trim()
        if (q.isNotEmpty()) {
            focusManager.clearFocus()
            input = q
            vm.runAiSearch(q, forceRefresh = false)
        }
    }
    val searchMore: () -> Unit = {
        val q = state.query.ifBlank { input }.trim()
        if (q.isNotEmpty()) vm.runAiSearch(q, forceRefresh = true)
    }
    val editQuery: () -> Unit = {
        input = state.query
        vm.resetAiToIdle(keepQuery = true)
        wantFocus = true
    }

    Column(Modifier.fillMaxSize()) {
        MlTopHeader(
            title = "ИИ-поиск",
            subtitle = "Поиск по описанию сюжета · агент с веб-поиском",
            onBack = vm::back,
            actions = {
                CircleIconButton(
                    icon = Icons.Rounded.Settings,
                    contentDescription = "Настройки ИИ",
                    onClick = vm::openAiSearchSettings,
                )
            },
        )

        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 148.dp),
            state = gridState,
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .imePadding(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 28.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            when (state.phase) {
                AiPhase.IDLE -> {
                    item(key = "ai_hero", span = { GridItemSpan(maxLineSpan) }) {
                        AiHeroCard(
                            query = input,
                            onQueryChange = { input = it },
                            onSubmit = { startSearch(input) },
                            webEnabled = config.webSearchEnabled,
                            focusRequester = focusRequester,
                        )
                    }
                    if (!config.isConfigured) {
                        item(key = "ai_not_configured", span = { GridItemSpan(maxLineSpan) }) {
                            AiNotConfiguredCard(onOpenSettings = vm::openAiSearchSettings)
                        }
                    }
                    if (history.isNotEmpty() && input.isBlank()) {
                        item(key = "ai_history", span = { GridItemSpan(maxLineSpan) }) {
                            AiHistorySection(
                                history = history,
                                onPick = { q ->
                                    input = q
                                    startSearch(q)
                                },
                                onClear = vm::clearAiHistory,
                            )
                        }
                    }
                    item(key = "ai_how", span = { GridItemSpan(maxLineSpan) }) {
                        AiHowItWorksCard(webEnabled = config.webSearchEnabled, adultEnabled = adult)
                    }
                }

                AiPhase.PLANNING, AiPhase.SEARCHING, AiPhase.RANKING -> {
                    item(key = "ai_thinking", span = { GridItemSpan(maxLineSpan) }) {
                        AiThinkingCard(state = state, elapsedSeconds = elapsedSeconds, tagLabels = tagLabels)
                    }
                    if (state.items.isNotEmpty()) {
                        item(key = "ai_provisional_header", span = { GridItemSpan(maxLineSpan) }) {
                            SectionHeader(
                                title = if (state.phase == AiPhase.RANKING) "Лучшие совпадения" else "Уже найдено: ${state.items.size}",
                                subtitle = if (state.phase == AiPhase.RANKING) {
                                    "ИИ выбирает и объясняет лучшие тайтлы…"
                                } else {
                                    "Каталог уже отвечает · онлайн-источники и веб-поиск дополняют список"
                                },
                            )
                        }
                        items(
                            items = state.items,
                            key = { "ai_live_${it.title.key}" },
                            contentType = { "ai_title" },
                        ) { item ->
                            AiResultCard(
                                item = item,
                                aggregate = state.ratings[item.title.key],
                                aliasIndex = aliasIndex,
                                onClick = { vm.openTitle(item.title, MainTab.SEARCH) },
                            )
                        }
                    } else {
                        items(count = 6, key = { "ai_shimmer_$it" }) {
                            TitleCardShimmer()
                        }
                    }
                }

                AiPhase.DONE -> {
                    val hasLocal = state.items.isNotEmpty()
                    val hasWeb = state.webOnly.isNotEmpty()
                    item(key = "ai_summary", span = { GridItemSpan(maxLineSpan) }) {
                        AiSummaryCard(
                            state = state,
                            tagLabels = tagLabels,
                            showActions = hasLocal || hasWeb,
                            onSearchMore = searchMore,
                            onEditQuery = editQuery,
                            onSuggestion = startSearch,
                        )
                    }
                    if (!hasLocal && !hasWeb) {
                        item(key = "ai_empty", span = { GridItemSpan(maxLineSpan) }) {
                            AiEmptyState(
                                state = state,
                                onSearchMore = searchMore,
                                onEditQuery = editQuery,
                                onSuggestion = startSearch,
                            )
                        }
                    } else {
                        if (hasLocal) {
                            item(key = "ai_results_header", span = { GridItemSpan(maxLineSpan) }) {
                                SectionHeader(
                                    title = "Найдено ${state.items.size} ${pluralTitles(state.items.size)}",
                                    subtitle = aiResultSubtitle(state),
                                )
                            }
                            items(
                                items = state.items,
                                key = { "ai_result_${it.title.key}" },
                                contentType = { "ai_title" },
                            ) { item ->
                                AiResultCard(
                                    item = item,
                                    aggregate = state.ratings[item.title.key],
                                    aliasIndex = aliasIndex,
                                    onClick = { vm.openTitle(item.title, MainTab.SEARCH) },
                                )
                            }
                        }
                        if (hasWeb) {
                            item(key = "ai_web_header", span = { GridItemSpan(maxLineSpan) }) {
                                SectionHeader(
                                    title = "Из сети",
                                    subtitle = "Нет в ваших источниках · откройте описание на сайте",
                                    modifier = Modifier.padding(top = if (hasLocal) 6.dp else 0.dp),
                                )
                            }
                            items(
                                items = state.webOnly,
                                key = { "ai_web_${it.id}" },
                                span = { GridItemSpan(maxLineSpan) },
                            ) { web ->
                                AiWebOnlyCard(web)
                            }
                        }
                    }
                }

                AiPhase.ERROR -> {
                    item(key = "ai_error_query", span = { GridItemSpan(maxLineSpan) }) {
                        AiQueryCard(query = state.query, plan = state.plan, tagLabels = tagLabels)
                    }
                    item(key = "ai_error", span = { GridItemSpan(maxLineSpan) }) {
                        AiErrorCard(
                            state = state,
                            onRetry = { startSearch(state.query) },
                            onOpenSettings = vm::openAiSearchSettings,
                            onEditQuery = editQuery,
                        )
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Hero (input) state
// ---------------------------------------------------------------------------

@Composable
private fun AiHeroCard(
    query: String,
    onQueryChange: (String) -> Unit,
    onSubmit: () -> Unit,
    webEnabled: Boolean,
    focusRequester: FocusRequester,
) {
    val shape = RoundedCornerShape(28.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(
                Brush.linearGradient(
                    listOf(Ml.LavenderDeep.copy(alpha = 0.52f), Ml.Surface, Ml.SurfaceHighest)
                )
            )
            .border(
                width = 1.dp,
                brush = Brush.linearGradient(
                    listOf(Ml.Lavender.copy(alpha = 0.5f), Ml.Amber.copy(alpha = 0.22f), Color.Transparent)
                ),
                shape = shape,
            )
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // The top bar already says «ИИ-поиск», so the hero leads with the action instead of repeating it.
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Brush.linearGradient(listOf(Ml.LavenderDeep, MaterialTheme.colorScheme.primaryContainer))),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = Color.White, modifier = Modifier.size(24.dp))
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "Опишите сюжет",
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "ИИ вспомнит похожие произведения и найдёт их в каталоге, онлайн-источниках и в сети",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }

            // Multiline query field.
            Box(Modifier.fillMaxWidth()) {
                BasicTextField(
                    value = query,
                    onValueChange = { if (it.length <= AI_INPUT_MAX) onQueryChange(it) },
                    modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    minLines = 3,
                    maxLines = 6,
                    decorationBox = { inner ->
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(20.dp))
                                .background(Ml.SurfaceLowest.copy(alpha = 0.78f))
                                .border(1.dp, Ml.Lavender.copy(alpha = 0.28f), RoundedCornerShape(20.dp))
                                .padding(14.dp)
                        ) {
                            if (query.isEmpty()) {
                                Text(
                                    text = "Например: манга про то, как в мире почти не осталось мужчин",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                                )
                            }
                            // end = 40dp keeps the first line clear of the 40dp clear-field button.
                            Box(Modifier.fillMaxWidth().padding(end = 40.dp)) { inner() }
                        }
                    },
                )
                if (query.isNotEmpty()) {
                    // 40dp touch target (was 30dp) for the clear-field button.
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(4.dp)
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.08f))
                            .clickable(role = Role.Button) { onQueryChange("") },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Очистить поле",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }

            // Example prompt chips: one horizontally scrollable row (was a 5-row wrap) so the
            // «Найти с ИИ» button stays above the fold on small screens; tap fills the field.
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Примеры запросов",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AI_EXAMPLE_PROMPTS.forEachIndexed { index, example ->
                        val featured = index == 0
                        Pill(
                            text = example.label,
                            modifier = Modifier
                                .heightIn(min = 44.dp)
                                .semantics {
                                    contentDescription = "Пример запроса: ${example.label} — ${example.prompt}"
                                },
                            leadingIcon = if (featured) Icons.Rounded.AutoAwesome else Icons.Rounded.TipsAndUpdates,
                            containerColor = if (featured) Ml.Lavender.copy(alpha = 0.20f) else Color.White.copy(alpha = 0.08f),
                            contentColor = MaterialTheme.colorScheme.onSurface,
                            borderColor = if (featured) Ml.Lavender.copy(alpha = 0.55f) else Ml.Lavender.copy(alpha = 0.25f),
                            onClick = { onQueryChange(example.prompt) },
                            textStyle = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
            }

            // Big gradient «Найти с ИИ» button.
            val enabled = query.isNotBlank()
            val buttonShape = RoundedCornerShape(20.dp)
            val buttonBrush = if (enabled) {
                Brush.horizontalGradient(listOf(Ml.LavenderDeep, MaterialTheme.colorScheme.primaryContainer, Ml.Rose.copy(alpha = 0.62f)))
            } else {
                Brush.horizontalGradient(listOf(MaterialTheme.colorScheme.surfaceContainerHighest, MaterialTheme.colorScheme.surfaceContainerHighest))
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
                    .clip(buttonShape)
                    .background(buttonBrush)
                    .clickable(enabled = enabled, role = Role.Button) { if (enabled) onSubmit() }
                    .padding(horizontal = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.AutoAwesome,
                    contentDescription = null,
                    tint = if (enabled) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = "Найти с ИИ",
                    style = MaterialTheme.typography.titleMedium,
                    color = if (enabled) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.weight(1f))
                Icon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = null,
                    tint = if (enabled) Color.White.copy(alpha = 0.9f) else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(22.dp),
                )
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AiMiniFeature(Icons.Rounded.Search, "Каталог")
                AiMiniFeature(
                    icon = Icons.Rounded.TravelExplore,
                    text = if (webEnabled) "Онлайн-источники + веб-поиск" else "Онлайн-источники",
                )
            }
        }
    }
}

@Composable
private fun AiMiniFeature(icon: ImageVector, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Icon(icon, contentDescription = null, tint = Ml.Lavender, modifier = Modifier.size(14.dp))
        Text(text, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun AiNotConfiguredCard(onOpenSettings: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = Ml.Amber.copy(alpha = 0.11f),
        border = BorderStroke(1.dp, Ml.Amber.copy(alpha = 0.34f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.Key, contentDescription = null, tint = Ml.Amber, modifier = Modifier.size(21.dp))
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = "ИИ пока не настроен",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "Укажите API-ключ и модель в настройках ИИ — или используйте ключ по умолчанию из сборки.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = onOpenSettings) {
                Text("Настроить", style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
private fun AiHistorySection(
    history: List<String>,
    onPick: (String) -> Unit,
    onClear: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionHeader(
            title = "Недавние запросы",
            subtitle = "Нажмите, чтобы повторить поиск",
            trailing = {
                TextButton(onClick = onClear) {
                    Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Очистить", style = MaterialTheme.typography.labelMedium)
                }
            },
        )
        ChipFlow {
            history.forEach { item ->
                val label = if (item.length > 44) item.take(43).trimEnd() + "…" else item
                Pill(
                    text = label,
                    leadingIcon = Icons.Rounded.History,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    borderColor = MaterialTheme.colorScheme.outlineVariant,
                    onClick = { onPick(item) },
                    textStyle = MaterialTheme.typography.labelMedium,
                )
            }
        }
    }
}

@Composable
private fun AiHowItWorksCard(webEnabled: Boolean, adultEnabled: Boolean) {
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "Как это работает",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            AiHowRow(
                icon = Icons.Rounded.Psychology,
                tint = Ml.Lavender,
                title = "1. Понимает сюжет",
                text = "Вспоминает конкретные произведения и ключевые фразы из описания, учитывает жанры, настроение и пожелания вроде «без гарема».",
            )
            AiHowRow(
                icon = Icons.Rounded.TravelExplore,
                tint = Ml.Mint,
                title = "2. Проверяет везде",
                text = if (webEnabled) {
                    "Ищет эти произведения и фразы в каталоге, онлайн-источниках и в сети: AniList, Shikimori, Википедия, поисковики."
                } else {
                    "Ищет эти произведения и фразы в каталоге и онлайн-источниках. Веб-поиск можно включить в настройках ИИ."
                },
            )
            AiHowRow(
                icon = Icons.Rounded.AutoAwesome,
                tint = Ml.Amber,
                title = "3. Подбирает и объясняет",
                text = "Оценивает сюжет, а не только жанры, и коротко объясняет, почему каждый тайтл подходит. " +
                    if (adultEnabled) "Режим 18+ сейчас включён." else "Контент 18+ и лишние языки исключены.",
            )
        }
    }
}

@Composable
private fun AiHowRow(icon: ImageVector, tint: Color, title: String, text: String) {
    Row(verticalAlignment = Alignment.Top) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(tint.copy(alpha = 0.15f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(17.dp))
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 1.dp),
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Thinking / progress state
// ---------------------------------------------------------------------------

@Composable
private fun AiThinkingCard(
    state: AiSearchState,
    elapsedSeconds: Int,
    tagLabels: Map<String, String>,
) {
    val transition = rememberInfiniteTransition(label = "aiPulse")
    val pulse by transition.animateFloat(
        initialValue = 0.62f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "aiPulseAlpha",
    )
    Surface(
        shape = RoundedCornerShape(26.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, Ml.Lavender.copy(alpha = 0.22f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(11.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(52.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(Brush.linearGradient(listOf(Ml.LavenderDeep, MaterialTheme.colorScheme.primaryContainer))),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(26.dp).alpha(pulse),
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    AnimatedContent(
                        targetState = state.stageLabel,
                        transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(140)) },
                        label = "aiStageText",
                    ) { label ->
                        Text(
                            text = label,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    Text(
                        text = buildString {
                            append("Прошло $elapsedSeconds с")
                            if (state.cacheHit) append(" · план из кэша")
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Pill(
                    text = "${state.phase.stepNumber()}/3",
                    containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    textStyle = MaterialTheme.typography.labelSmall,
                )
            }

            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth().height(5.dp).clip(CircleShape),
                color = Ml.Lavender,
                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            )

            ChipFlow {
                AiStageChip(0, "Понимаю запрос", state.stageIndex)
                AiStageChip(
                    1,
                    if (state.web.enabled) "Ищу в каталоге, источниках и сети" else "Ищу по каталогу и источникам",
                    state.stageIndex,
                )
                AiStageChip(2, "Подбираю лучшее", state.stageIndex)
            }

            aiProgressHint(state.phase)?.let { hint ->
                Text(
                    text = hint,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            state.plan?.let { plan ->
                AiPlanChips(plan = plan, tagLabels = tagLabels, showQueries = true)
            }

            if (state.liveTotal > 0 || state.liveFound > 0) {
                Text(
                    text = "Онлайн-источники: найдено ${state.liveFound} совпадений · источников в опросе: ${state.liveTotal}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            when {
                state.web.used -> Text(
                    text = "Веб-поиск: ${state.web.providers.joinToString(", ")} · упоминаний: ${state.web.mentionCount}",
                    style = MaterialTheme.typography.bodySmall,
                    color = Ml.Mint,
                    fontWeight = FontWeight.Medium,
                )
                state.web.unavailable -> Text(
                    text = "Веб-поиск недоступен — ищу по каталогу и источникам",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (state.plan != null && state.phase == AiPhase.SEARCHING) {
                Text(
                    text = "Запрос: «${state.query}»",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun AiStageChip(index: Int, text: String, currentIndex: Int) {
    val done = currentIndex > index
    val current = currentIndex == index
    Pill(
        text = text,
        leadingIcon = when {
            done -> Icons.Rounded.CheckCircle
            current -> Icons.Rounded.AutoAwesome
            else -> null
        },
        containerColor = when {
            done -> Ml.Mint.copy(alpha = 0.15f)
            current -> MaterialTheme.colorScheme.primaryContainer
            else -> MaterialTheme.colorScheme.surfaceContainerHigh
        },
        contentColor = when {
            done -> Ml.Mint
            current -> MaterialTheme.colorScheme.onPrimaryContainer
            else -> MaterialTheme.colorScheme.onSurfaceVariant
        },
        textStyle = MaterialTheme.typography.labelSmall,
        isSelected = current,
    )
}

private fun AiPhase.stepNumber(): Int = when (this) {
    AiPhase.PLANNING -> 1
    AiPhase.SEARCHING -> 2
    AiPhase.RANKING -> 3
    else -> 3
}

@Composable
private fun AiPlanChips(
    plan: AiSearchPlan,
    tagLabels: Map<String, String>,
    showQueries: Boolean,
) {
    val candidates = remember(plan.titleCandidates) { aiTitleCandidateDisplays(plan.titleCandidates) }
    val keywords = remember(plan.plotKeywords, plan.queries) { plotKeywordChips(plan.plotKeywords, plan.queries) }
    // Model queries are cleaned, clipped and capped so a plan with 5+ long queries stays compact.
    val queryChips = remember(plan.queries) { aiQueryChipDisplays(plan.queries) }
    var showAllQueries by remember(plan.queries) { mutableStateOf(false) }
    val hasTags = plan.includeTags.isNotEmpty() || plan.excludeTags.isNotEmpty()
    val hasPhrases = showQueries && (queryChips.labels.isNotEmpty() || keywords.isNotEmpty())
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (candidates.isNotEmpty()) {
            AiTitleCandidatesBlock(candidates)
        }
        if (hasTags) {
            ChipFlow {
                plan.includeTags.forEach { id ->
                    Pill(
                        text = tagLabels[id] ?: id,
                        leadingIcon = Icons.Rounded.Check,
                        containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.88f),
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        textStyle = MaterialTheme.typography.labelSmall,
                    )
                }
                if (plan.includeTags.size >= 2 && plan.tagMode == "any") {
                    Pill(
                        text = "любой из жанров",
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        textStyle = MaterialTheme.typography.labelSmall,
                    )
                }
                plan.excludeTags.forEach { id ->
                    Pill(
                        text = "Без: ${tagLabels[id] ?: id}",
                        leadingIcon = Icons.Rounded.RemoveCircleOutline,
                        containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.72f),
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                        textStyle = MaterialTheme.typography.labelSmall,
                    )
                }
            }
        }
        if (hasPhrases) {
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(
                    text = "Поисковые фразы",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                ChipFlow {
                    val shownQueries = if (showAllQueries) queryChips.labels else queryChips.visible
                    shownQueries.forEach { q ->
                        Pill(
                            text = "«$q»",
                            leadingIcon = Icons.Rounded.Search,
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                            textStyle = MaterialTheme.typography.labelSmall,
                        )
                    }
                    if (queryChips.hiddenCount > 0) {
                        // Collapsed by default: «+ ещё N» reveals the remaining model queries inline.
                        Pill(
                            text = if (showAllQueries) "Свернуть" else "+ ещё ${queryChips.hiddenCount}",
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            contentColor = MaterialTheme.colorScheme.primary,
                            borderColor = MaterialTheme.colorScheme.outlineVariant,
                            onClick = { showAllQueries = !showAllQueries },
                            textStyle = MaterialTheme.typography.labelSmall,
                        )
                    }
                    keywords.forEach { keyword ->
                        Pill(
                            text = keyword,
                            leadingIcon = Icons.Rounded.TipsAndUpdates,
                            containerColor = Ml.Mint.copy(alpha = 0.10f),
                            contentColor = MaterialTheme.colorScheme.onSurface,
                            borderColor = Ml.Mint.copy(alpha = 0.28f),
                            textStyle = MaterialTheme.typography.labelSmall,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Compact «ИИ вспомнил похожие произведения» block: primary title + first alt title in parentheses.
 * [why] is rendered as a tiny secondary line for the top candidates and as a content description for the rest.
 */
@Composable
private fun AiTitleCandidatesBlock(candidates: List<AiTitleCandidateDisplay>) {
    val inlineWhy = remember(candidates) { candidates.filter { it.why != null }.take(AI_CANDIDATE_WHY_LINES) }
    val inlineKeys = remember(inlineWhy) { inlineWhy.map { it.primary }.toSet() }
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = Ml.Mint, modifier = Modifier.size(13.dp))
            Spacer(Modifier.width(5.dp))
            Text(
                text = "ИИ вспомнил похожие произведения",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = FontWeight.SemiBold,
            )
        }
        ChipFlow {
            candidates.forEachIndexed { index, candidate ->
                val chipModifier = if (candidate.why != null && candidate.primary !in inlineKeys) {
                    Modifier.semantics { contentDescription = "${candidate.label}. ${candidate.why}" }
                } else {
                    Modifier
                }
                Pill(
                    text = candidate.label,
                    modifier = chipModifier,
                    leadingIcon = if (index == 0) Icons.Rounded.AutoAwesome else null,
                    containerColor = Ml.Mint.copy(alpha = if (index == 0) 0.16f else 0.08f),
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    borderColor = Ml.Mint.copy(alpha = if (index == 0) 0.38f else 0.22f),
                    textStyle = MaterialTheme.typography.labelSmall,
                )
            }
        }
        inlineWhy.forEach { candidate ->
            val why = candidate.why ?: return@forEach
            Text(
                text = "${candidate.primary} — $why",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Done state: summary, results, web-only section, empty state
// ---------------------------------------------------------------------------

@Composable
private fun AiSummaryCard(
    state: AiSearchState,
    tagLabels: Map<String, String>,
    showActions: Boolean,
    onSearchMore: () -> Unit,
    onEditQuery: () -> Unit,
    onSuggestion: (String) -> Unit,
) {
    val plan = state.plan
    Surface(
        shape = RoundedCornerShape(26.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, Ml.Lavender.copy(alpha = 0.16f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.Top) {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Brush.linearGradient(listOf(Ml.LavenderDeep, MaterialTheme.colorScheme.primaryContainer))),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = Color.White, modifier = Modifier.size(21.dp))
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "ИИ понял запрос",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (state.cacheHit) {
                            Spacer(Modifier.width(8.dp))
                            Pill(
                                text = "план из кэша",
                                leadingIcon = Icons.Rounded.History,
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                textStyle = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }
                    Text(
                        text = plan?.explanation?.takeIf { it.isNotBlank() }
                            ?: "Подбираю произведения, подходящие по сюжету.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }

            if (plan != null) {
                AiPlanChips(plan = plan, tagLabels = tagLabels, showQueries = true)
            }

            AiWebSummaryBlock(state)

            if (state.extraQueries.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Попробуйте также",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    ChipFlow {
                        state.extraQueries.forEach { q ->
                            Pill(
                                text = q,
                                leadingIcon = Icons.Rounded.Search,
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                contentColor = MaterialTheme.colorScheme.onSurface,
                                borderColor = MaterialTheme.colorScheme.outlineVariant,
                                onClick = { onSuggestion(q) },
                                textStyle = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }
                }
            }

            if (showActions) {
                Text(
                    text = buildString {
                        if (state.items.isNotEmpty()) {
                            append("Найдено ${state.items.size} ${pluralTitles(state.items.size)}")
                            if (state.webOnly.isNotEmpty()) append(" · из сети: ${state.webOnly.size}")
                        } else {
                            append("В ваших источниках совпадений нет")
                            if (state.webOnly.isNotEmpty()) append(" · из сети: ${state.webOnly.size}")
                        }
                    },
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = onSearchMore,
                        modifier = Modifier.weight(1f).height(46.dp),
                        shape = RoundedCornerShape(16.dp),
                        contentPadding = PaddingValues(horizontal = 6.dp),
                    ) {
                        Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = "Искать ещё",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    OutlinedButton(
                        onClick = onEditQuery,
                        modifier = Modifier.weight(1f).height(46.dp),
                        shape = RoundedCornerShape(16.dp),
                        contentPadding = PaddingValues(horizontal = 6.dp),
                    ) {
                        Icon(Icons.Rounded.Tune, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = "Изменить запрос",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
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
private fun AiWebSummaryBlock(state: AiSearchState) {
    when {
        !state.web.enabled -> Row(verticalAlignment = Alignment.Top) {
            Icon(
                imageVector = Icons.Rounded.TravelExplore,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 1.dp).size(15.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = "Веб-поиск выключен в настройках ИИ",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        state.web.used -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Icon(
                    imageVector = Icons.Rounded.Public,
                    contentDescription = null,
                    tint = Ml.Mint,
                    modifier = Modifier.padding(top = 1.dp).size(15.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "Веб-поиск: ${state.web.providers.joinToString(", ")} · найдено ${state.web.mentionCount} ${pluralMentions(state.web.mentionCount)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = Ml.Mint,
                    fontWeight = FontWeight.Medium,
                )
            }
            state.webSummary?.takeIf { it.isNotBlank() }?.let { summary ->
                Text(
                    text = "Из сети: $summary",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        state.web.unavailable -> Row(verticalAlignment = Alignment.Top) {
            Icon(
                imageVector = Icons.Rounded.WebAssetOff,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 1.dp).size(15.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = "Веб-поиск недоступен — искал по каталогу и источникам.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun AiResultCard(
    item: AiResultItem,
    aggregate: RatingAggregateDto?,
    aliasIndex: Map<String, TagInfo>,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        TitleCard(
            title = item.title,
            onClick = onClick,
            modifier = Modifier.fillMaxWidth(),
            aliasIndex = aliasIndex,
            aggregate = aggregate,
        )
        Column(
            modifier = Modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp, top = 2.dp, bottom = 10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = Ml.Lavender, modifier = Modifier.size(13.dp))
                Spacer(Modifier.width(5.dp))
                Text(
                    text = aiReasonLabel(item.origin),
                    style = MaterialTheme.typography.labelSmall,
                    color = Ml.Lavender,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (item.origin == AiOrigin.AI_TITLE) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "Точное совпадение с описанием",
                    style = MaterialTheme.typography.labelSmall,
                    color = Ml.Mint,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(3.dp))
            Text(
                text = item.reason,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 4,
                minLines = 2,
                overflow = TextOverflow.Ellipsis,
                lineHeight = 17.sp,
            )
            if (item.matchedTags.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Жанры: ${item.matchedTags.take(2).joinToString(" · ")}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun AiWebOnlyCard(web: AiWebTitle) {
    val uriHandler = LocalUriHandler.current
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, Ml.Mint.copy(alpha = 0.24f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.fillMaxWidth().padding(14.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(13.dp))
                        .background(Ml.Mint.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.Public, contentDescription = null, tint = Ml.Mint, modifier = Modifier.size(19.dp))
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = web.title,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    web.altTitle?.takeIf { it.isNotBlank() }?.let { alt ->
                        Text(
                            text = alt,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(Modifier.height(5.dp))
                    Pill(
                        text = web.site,
                        containerColor = Ml.Mint.copy(alpha = 0.14f),
                        contentColor = Ml.Mint,
                        textStyle = MaterialTheme.typography.labelSmall,
                    )
                }
            }
            web.description?.takeIf { it.isNotBlank() }?.let { desc ->
                Spacer(Modifier.height(8.dp))
                Text(
                    text = desc,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (web.reason.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "Почему подходит: ${web.reason}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val url = web.url?.takeIf { it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true) }
            if (url != null) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { runCatching { uriHandler.openUri(url) } }) {
                        Icon(Icons.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Открыть на сайте", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
}

@Composable
private fun AiEmptyState(
    state: AiSearchState,
    onSearchMore: () -> Unit,
    onEditQuery: () -> Unit,
    onSuggestion: (String) -> Unit,
) {
    val suggestions = remember(state.extraQueries, state.plan) {
        val list = ArrayList<String>()
        list.addAll(state.extraQueries)
        state.plan?.queries?.forEach { q -> if (q.length >= 4) list.add(q) }
        list.addAll(AI_FALLBACK_SUGGESTIONS)
        list.map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }.take(4)
    }
    Surface(
        shape = RoundedCornerShape(26.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .clip(CircleShape)
                    .background(
                        Brush.radialGradient(
                            listOf(Ml.Lavender.copy(alpha = 0.36f), MaterialTheme.colorScheme.surfaceContainerHigh)
                        )
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = Ml.Lavender, modifier = Modifier.size(30.dp))
            }
            Text(
                text = "Пока ничего не нашлось",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
            Text(
                text = "ИИ не нашёл подходящих тайтлов. Опишите сюжет подробнее — героев, завязку, мир — или уберите ограничения вроде «без …».",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Text(
                text = "Например: «манга про мир, где почти не осталось мужчин».",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            if (suggestions.isNotEmpty()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "Попробуйте:",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth(),
                )
                ChipFlow(Modifier.fillMaxWidth()) {
                    suggestions.forEach { q ->
                        val label = if (q.length > 38) q.take(37).trimEnd() + "…" else q
                        Pill(
                            text = "«$label»",
                            leadingIcon = Icons.Rounded.Search,
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                            borderColor = MaterialTheme.colorScheme.outlineVariant,
                            onClick = { onSuggestion(q) },
                            textStyle = MaterialTheme.typography.labelSmall,
                        )
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(
                    onClick = onSearchMore,
                    modifier = Modifier.weight(1f).height(46.dp),
                    shape = RoundedCornerShape(16.dp),
                    contentPadding = PaddingValues(horizontal = 6.dp),
                ) {
                    Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = "Искать ещё",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                OutlinedButton(
                    onClick = onEditQuery,
                    modifier = Modifier.weight(1f).height(46.dp),
                    shape = RoundedCornerShape(16.dp),
                    contentPadding = PaddingValues(horizontal = 6.dp),
                ) {
                    Icon(Icons.Rounded.Tune, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = "Изменить запрос",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

private fun aiResultSubtitle(state: AiSearchState): String {
    val parts = ArrayList<String>()
    if (!state.plan?.titleCandidates.isNullOrEmpty()) parts.add("подбор по сюжету")
    if (state.liveFound > 0) parts.add("онлайн-источники: ${state.liveFound}")
    if (state.web.used) parts.add("сеть: ${state.web.providers.joinToString(", ")}")
    else if (state.web.unavailable) parts.add("сеть недоступна")
    if (state.cacheHit && parts.size < 2) parts.add("план из кэша")
    return if (parts.isEmpty()) "каталог и онлайн-источники" else parts.joinToString(" · ")
}

// ---------------------------------------------------------------------------
// Error state
// ---------------------------------------------------------------------------

@Composable
private fun AiQueryCard(query: String, plan: AiSearchPlan?, tagLabels: Map<String, String>) {
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("Ваш запрос", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("«$query»", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
            if (plan != null) {
                AiPlanChips(plan = plan, tagLabels = tagLabels, showQueries = false)
            }
        }
    }
}

@Composable
private fun AiErrorCard(
    state: AiSearchState,
    onRetry: () -> Unit,
    onOpenSettings: () -> Unit,
    onEditQuery: () -> Unit,
) {
    val needsSettings = state.errorKind == AiErrorKind.CONFIG ||
        state.errorKind == AiErrorKind.AUTH ||
        state.errorKind == AiErrorKind.MODEL_NOT_FOUND
    Surface(
        shape = RoundedCornerShape(26.dp),
        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.3f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.Top) {
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.error.copy(alpha = 0.18f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ErrorOutline,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(25.dp),
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "Не удалось выполнить ИИ-поиск",
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = state.error ?: "Неизвестная ошибка. Попробуйте ещё раз.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                    Text(
                        text = "Совет: опишите героев и завязку сюжета подробнее или уберите ограничения вроде «без …».",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(
                    onClick = onRetry,
                    modifier = Modifier.weight(1f).height(46.dp),
                    shape = RoundedCornerShape(16.dp),
                    contentPadding = PaddingValues(horizontal = 6.dp),
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = "Повторить",
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (needsSettings) {
                    OutlinedButton(
                        onClick = onOpenSettings,
                        modifier = Modifier.weight(1f).height(46.dp),
                        shape = RoundedCornerShape(16.dp),
                        contentPadding = PaddingValues(horizontal = 6.dp),
                    ) {
                        Icon(Icons.Rounded.Settings, contentDescription = null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = "Настроить ИИ",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onEditQuery) {
                    Icon(Icons.Rounded.Tune, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Изменить запрос", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

private fun pluralMentions(n: Int): String {
    val abs = kotlin.math.abs(n)
    val mod100 = abs % 100
    val mod10 = abs % 10
    return when {
        mod100 in 11..14 -> "упоминаний"
        mod10 == 1 -> "упоминание"
        mod10 in 2..4 -> "упоминания"
        else -> "упоминаний"
    }
}
