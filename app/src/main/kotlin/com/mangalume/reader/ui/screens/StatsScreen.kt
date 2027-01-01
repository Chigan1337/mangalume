package com.mangalume.reader.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.QueryStats
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mangalume.reader.AppViewModel
import com.mangalume.reader.data.StatsOverview
import com.mangalume.reader.data.StatsTopSource
import com.mangalume.reader.data.StatsTopTag
import com.mangalume.reader.data.buildTagLabelMap
import com.mangalume.reader.sources.SourceDto
import com.mangalume.reader.ui.components.EmptyState
import com.mangalume.reader.ui.components.ErrorCard
import com.mangalume.reader.ui.components.LoadingShimmer
import com.mangalume.reader.ui.components.MlTopHeader
import com.mangalume.reader.ui.theme.Ml

// ---------------------------------------------------------------------------
// Pure display helpers (JVM-testable, no Android framework calls)
// ---------------------------------------------------------------------------

/** True when `stats.overview` has nothing to show yet (fresh install / no reading activity). */
internal fun isStatsOverviewEmpty(overview: StatsOverview): Boolean =
    overview.libraryCount == 0 &&
        overview.historyCount == 0 &&
        overview.chaptersRead == 0 &&
        overview.finishedChapters == 0 &&
        overview.savedSearches == 0 &&
        overview.topTags.isEmpty() &&
        overview.topSources.isEmpty()

/** Human label of a stats tag id via the core tag dictionary (id -> label); falls back to the raw id. */
internal fun statsTagLabel(id: String, labels: Map<String, String>): String =
    labels[id]?.takeIf { it.isNotBlank() } ?: id.trim().ifBlank { "Без жанра" }

/** Human name of a stats source id via the loaded sources list; falls back to the raw source id. */
internal fun statsSourceLabel(sourceId: String, names: Map<String, String>): String =
    names[sourceId]?.takeIf { it.isNotBlank() } ?: sourceId.trim().ifBlank { "Источник" }

/**
 * Source id -> human-readable source name for the stats screen. Prefers the parser's display title
 * («XComic (Russian)») over the internal parser id/class name («XCOMIC_RU»), falling back to the
 * name and finally the id when the title is blank.
 */
internal fun statsSourceNameMap(sources: List<SourceDto>): Map<String, String> =
    sources.associate { source ->
        source.id to source.title.trim().ifBlank { source.name.trim() }.ifBlank { source.id }
    }

/** Top-tag bar rows: positive counts only, human labels, capped to [limit] (non-positive limit -> none). */
internal fun statsTopTagRows(
    topTags: List<StatsTopTag>,
    labels: Map<String, String>,
    limit: Int = 10,
): List<Pair<String, Int>> {
    if (limit <= 0) return emptyList()
    return topTags.asSequence()
        .filter { it.count > 0 }
        .map { statsTagLabel(it.id, labels) to it.count }
        .filter { (label, _) -> label.isNotBlank() }
        .take(limit)
        .toList()
}

/** Top-source bar rows: positive counts only, human names, capped to [limit] (non-positive limit -> none). */
internal fun statsTopSourceRows(
    topSources: List<StatsTopSource>,
    names: Map<String, String>,
    limit: Int = 10,
): List<Pair<String, Int>> {
    if (limit <= 0) return emptyList()
    return topSources.asSequence()
        .filter { it.count > 0 }
        .map { statsSourceLabel(it.sourceId, names) to it.count }
        .take(limit)
        .toList()
}

// ---------------------------------------------------------------------------
// «Статистика чтения» screen (v0.9.0 MVP, driven by core `stats.overview`)
// ---------------------------------------------------------------------------

@Composable
fun StatsScreen(vm: AppViewModel) {
    val state by vm.statsState.collectAsStateWithLifecycle()
    val tags by vm.tags.collectAsStateWithLifecycle()
    val sourcesState by vm.sourcesState.collectAsStateWithLifecycle()
    val tagLabels = remember(tags) { buildTagLabelMap(tags) }
    // Display titles («XComic (Russian)»), never raw parser ids such as «XCOMIC_RU».
    val sourceNames = remember(sourcesState.sources) { statsSourceNameMap(sourcesState.sources) }
    val overview = state.overview
    val error = state.error
    val tagRows = remember(overview?.topTags, tagLabels) {
        overview?.let { statsTopTagRows(it.topTags, tagLabels, STATS_TOP_LIMIT) }.orEmpty()
    }
    val sourceRows = remember(overview?.topSources, sourceNames) {
        overview?.let { statsTopSourceRows(it.topSources, sourceNames, STATS_TOP_LIMIT) }.orEmpty()
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding(),
        contentPadding = PaddingValues(bottom = 32.dp),
    ) {
        item(key = "stats_header") {
            MlTopHeader(
                title = "Статистика чтения",
                onBack = vm::back,
                titleStyle = MaterialTheme.typography.headlineLarge,
                statusBarPadding = false,
            )
        }

        // Refreshing an already loaded overview: keep the data visible and show a slim progress line.
        if (overview != null && state.loading) {
            item(key = "stats_refreshing") {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp)
                        .padding(top = 6.dp)
                        .height(3.dp)
                        .clip(CircleShape),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                )
            }
        }

        if (overview == null) {
            if (error != null) {
                item(key = "stats_error") {
                    ErrorCard(
                        message = error,
                        title = "Не удалось загрузить статистику",
                        onRetry = vm::loadStats,
                        modifier = Modifier.padding(horizontal = 20.dp).padding(top = 12.dp),
                    )
                }
            } else {
                item(key = "stats_loading") {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(top = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            LoadingShimmer(Modifier.weight(1f).height(92.dp), RoundedCornerShape(22.dp))
                            LoadingShimmer(Modifier.weight(1f).height(92.dp), RoundedCornerShape(22.dp))
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            LoadingShimmer(Modifier.weight(1f).height(92.dp), RoundedCornerShape(22.dp))
                            LoadingShimmer(Modifier.weight(1f).height(92.dp), RoundedCornerShape(22.dp))
                        }
                        Box(Modifier.fillMaxWidth().padding(vertical = 20.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(24.dp),
                                color = MaterialTheme.colorScheme.primary,
                                strokeWidth = 2.dp,
                            )
                        }
                    }
                }
            }
        } else if (isStatsOverviewEmpty(overview)) {
            item(key = "stats_empty") {
                EmptyState(
                    icon = Icons.Rounded.QueryStats,
                    title = "Статистика пока пуста",
                    message = "Пока нет данных для статистики — начните читать!",
                    modifier = Modifier.padding(top = 24.dp),
                )
            }
        } else {
            if (error != null) {
                item(key = "stats_refresh_error") {
                    ErrorCard(
                        message = error,
                        title = "Не удалось обновить статистику",
                        onRetry = vm::loadStats,
                        modifier = Modifier.padding(horizontal = 20.dp).padding(bottom = 10.dp),
                    )
                }
            }
            item(key = "stats_hero") {
                StatsHeroGrid(overview = overview)
            }
            item(key = "stats_top_tags") {
                StatsBarSection(
                    title = "Топ жанров",
                    icon = Icons.Rounded.Star,
                    accent = Ml.Lavender,
                    rows = tagRows,
                    emptyText = "Жанры появятся, когда в библиотеке и истории будут тайтлы с тегами.",
                )
            }
            item(key = "stats_top_sources") {
                StatsBarSection(
                    title = "Топ источников",
                    icon = Icons.Rounded.Hub,
                    accent = Ml.Mint,
                    rows = sourceRows,
                    emptyText = "Источники появятся после первого прочитанного тайтла.",
                )
            }
        }
    }
}

private const val STATS_TOP_LIMIT = 10

@Composable
private fun StatsHeroGrid(overview: StatsOverview) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(top = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            StatsHeroCard(
                value = overview.libraryCount.toString(),
                label = "Тайтлов в библиотеке",
                accent = Ml.Lavender,
                modifier = Modifier.weight(1f),
            )
            StatsHeroCard(
                value = overview.historyCount.toString(),
                label = "В истории",
                accent = Ml.Amber,
                modifier = Modifier.weight(1f),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            StatsHeroCard(
                value = overview.chaptersRead.toString(),
                label = "Прочитано глав",
                accent = Ml.Mint,
                modifier = Modifier.weight(1f),
            )
            StatsHeroCard(
                value = overview.finishedChapters.toString(),
                label = "Завершено глав",
                accent = Ml.Rose,
                modifier = Modifier.weight(1f),
            )
        }
        StatsHeroWideCard(
            value = overview.savedSearches.toString(),
            label = "Сохранённых поисков",
            accent = Ml.LavenderSoft,
        )
    }
}

@Composable
private fun StatsHeroCard(
    value: String,
    label: String,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier,
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Text(
                text = value,
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.ExtraBold,
                color = accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun StatsHeroWideCard(
    value: String,
    label: String,
    accent: Color,
) {
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = value,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.ExtraBold,
                color = accent,
                modifier = Modifier.padding(start = 12.dp),
            )
        }
    }
}

@Composable
private fun StatsBarSection(
    title: String,
    icon: ImageVector,
    accent: Color,
    rows: List<Pair<String, Int>>,
    emptyText: String,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(top = 18.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
            )
        }
        Spacer(Modifier.height(8.dp))
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (rows.isEmpty()) {
                Text(
                    text = emptyText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            } else {
                val max = rows.maxOf { it.second }.coerceAtLeast(1)
                Column(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    rows.forEach { (label, count) ->
                        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    text = count.toString(),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = accent,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(start = 10.dp),
                                )
                            }
                            LinearProgressIndicator(
                                progress = { (count.toFloat() / max.toFloat()).coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth().height(5.dp).clip(CircleShape),
                                color = accent,
                                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                drawStopIndicator = {},
                            )
                        }
                    }
                }
            }
        }
    }
}
