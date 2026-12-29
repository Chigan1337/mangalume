package com.mangalume.reader.ratings

import com.mangalume.reader.data.RatingAggregateDto
import com.mangalume.reader.data.RatingQueryDto
import com.mangalume.reader.data.RatingSourceDto
import com.mangalume.reader.data.pluralSources
import com.mangalume.reader.sources.TitleDto
import java.util.Locale
import kotlin.math.abs

// ---------------------------------------------------------------------------
// Pure helpers for the cross-source average rating (v0.3.0, docs/CONTRACTS.md §7).
// The core does the matching and averaging; these helpers only build requests
// and format the result for the UI. No Android dependencies -> unit-testable.
// ---------------------------------------------------------------------------

/** Maximum titles per `ratings.aggregate` request (mirrors Rust `MAX_BATCH_TITLES`). */
const val RATINGS_AGGREGATE_MAX_BATCH = 500

/** An averaged rating is only shown when at least this many sources have a rating. */
const val MIN_SOURCES_FOR_AVERAGE = 2

/**
 * Builds one `ratings.aggregate` request item from a live title. [TitleDto.rating] is passed raw
 * (0..1 or 0..10); the core normalizes the scale. Non-positive/non-finite ratings become `null`.
 */
fun TitleDto.toRatingQuery(): RatingQueryDto = RatingQueryDto(
    key = key,
    title = title,
    altTitles = altTitles,
    authors = authors,
    sourceId = sourceId,
    sourceName = sourceName,
    rating = rating.takeIf { it.isFinite() && it > 0f }?.toDouble(),
)

/** True when [RatingAggregateDto] has a usable average backed by at least two sources. */
fun RatingAggregateDto.hasAverageAcrossSources(): Boolean =
    count >= MIN_SOURCES_FOR_AVERAGE && average != null && average.isFinite()

/** The breakdown entry of one source, or null when that source has no valid rating. */
fun RatingAggregateDto.sourceFor(sourceId: String): RatingSourceDto? =
    sources.firstOrNull { it.sourceId == sourceId }

/** Display name of a breakdown entry: `sourceName`, falling back to `sourceId`. */
fun sourceRatingLabel(source: RatingSourceDto): String =
    source.sourceName.ifBlank { source.sourceId.ifBlank { "?" } }

/**
 * Formats an averaged rating on the 0..10 scale with one decimal (`9.07` → `"9.1"`).
 * Returns `null` for missing/non-finite values; clamps the range to 0..10.
 */
fun formatAverageRating(average: Double?): String? {
    if (average == null || !average.isFinite()) return null
    return String.format(Locale.US, "%.1f", average.coerceIn(0.0, 10.0))
}

/**
 * Formats a per-source rating from the core. The value is ALREADY on the 0..10 scale
 * (the core normalized 0..1 ratings), so it is never rescaled here: `1.0` means 1.0/10.
 * Returns `null` for missing/non-positive/non-finite values.
 */
fun formatSourceRating(rating: Double?): String? {
    if (rating == null || !rating.isFinite() || rating <= 0.0) return null
    return String.format(Locale.US, "%.1f", rating.coerceIn(0.0, 10.0))
}

/** `1 источник`, `2 источника`, `5 источников` (nominative). */
fun sourcesCountLabel(count: Int): String = "$count ${pluralSources(count)}"

/** `среднее по 1 источнику`, `среднее по 4 источникам`, `среднее по 5 источникам` (dative). */
fun averageSourcesPhrase(count: Int): String = "среднее по $count ${dativeSources(count)}"

private fun dativeSources(count: Int): String {
    val abs = abs(count)
    val one = abs % 10 == 1 && abs % 100 != 11
    return if (one) "источнику" else "источникам"
}

/** `9.1 · 4 источника` — the headline of the detail-screen aggregate block; `null` without an average. */
fun RatingAggregateDto.averageHeadline(): String? {
    val value = formatAverageRating(average) ?: return null
    return "$value · ${sourcesCountLabel(count)}"
}

/**
 * Short badge text: `"9.1 ср."` on cards, or `"9.1 · среднее по 4"` when [showCount].
 * `null` when fewer than [MIN_SOURCES_FOR_AVERAGE] sources have a rating.
 */
fun RatingAggregateDto.compactAverageText(showCount: Boolean = false): String? {
    if (!hasAverageAcrossSources()) return null
    val value = formatAverageRating(average) ?: return null
    return if (showCount) "$value · среднее по $count" else "$value ср."
}

/** Accessibility text for badges: `Средний рейтинг по 4 источникам: 9.1`. */
fun RatingAggregateDto.averageContentDescription(): String? {
    if (!hasAverageAcrossSources()) return null
    val value = formatAverageRating(average) ?: return null
    return "Средний рейтинг по $count ${dativeSources(count)}: $value"
}

/** Splits a large list of titles into `ratings.aggregate` batches of at most [RATINGS_AGGREGATE_MAX_BATCH]. */
fun List<TitleDto>.toRatingBatches(maxBatch: Int = RATINGS_AGGREGATE_MAX_BATCH): List<List<TitleDto>> {
    if (isEmpty()) return emptyList()
    val size = maxBatch.coerceAtLeast(1)
    return chunked(size)
}
