package com.mangalume.reader.data

import kotlinx.serialization.Serializable

// ---------------------------------------------------------------------------
// v0.3.0 DTOs for cross-source rating aggregation (`ratings.aggregate`,
// docs/CONTRACTS.md §7). Every field has a default, so payloads with missing
// or null values decode without breaking callers.
// ---------------------------------------------------------------------------

/** One source's rating inside an aggregate; [rating] is already on the 0..10 scale. */
@Serializable
data class RatingSourceDto(
    val key: String = "",
    val sourceId: String = "",
    val sourceName: String = "",
    val rating: Double = 0.0,
)

/** Average rating of one title across all sources that have a valid rating. */
@Serializable
data class RatingAggregateDto(
    /** The input title key, echoed back by the core. */
    val key: String = "",
    /** Average on the 0..10 scale (2 decimals in JSON); null when [count] is 0. */
    val average: Double? = null,
    /** Number of sources that contributed a valid rating. */
    val count: Int = 0,
    val min: Double? = null,
    val max: Double? = null,
    /** Per-source breakdown, sorted by rating desc (ties: sourceId asc). */
    val sources: List<RatingSourceDto> = emptyList(),
)

@Serializable
data class RatingsAggregateResponse(
    val items: List<RatingAggregateDto> = emptyList(),
)

/**
 * One title of a `ratings.aggregate` request. [key] and [title] drive the catalog
 * lookup; [altTitles] widen it; [rating]/[sourceId]/[sourceName] add the live
 * title's own rating when its source is not in the catalog yet.
 */
@Serializable
data class RatingQueryDto(
    val key: String = "",
    val title: String = "",
    val altTitles: List<String> = emptyList(),
    val authors: List<String> = emptyList(),
    val sourceId: String = "",
    val sourceName: String = "",
    val rating: Double? = null,
)

@Serializable
internal data class RatingsAggregateParams(
    val titles: List<RatingQueryDto> = emptyList(),
)
