package com.mangalume.reader.sources

import kotlinx.serialization.Serializable
import okhttp3.OkHttpClient

/**
 * Shared contract between the Android app and the Kotatsu parser bridge.
 * The app only talks to [SourcesFacade]; parser classes never leak outside this module.
 */

@Serializable
data class SourceDto(
    val id: String,
    val name: String,
    val title: String,
    val locale: String,
    val contentType: String,
    val isBroken: Boolean = false,
    val isAdult: Boolean = false,
    val iconUrl: String? = null,
)

@Serializable
data class RawTagDto(
    val key: String = "",
    val title: String = "",
)

/** The one title shape used by the bridge, the UI and the Rust core. */
@Serializable
data class TitleDto(
    val key: String,
    val sourceId: String,
    val sourceName: String,
    val title: String,
    val altTitles: List<String> = emptyList(),
    val url: String = "",
    val publicUrl: String = "",
    val rating: Float = 0f,
    val contentRating: String? = null,
    val contentType: String? = null,
    val coverUrl: String? = null,
    val largeCoverUrl: String? = null,
    val tags: List<RawTagDto> = emptyList(),
    val state: String? = null,
    val authors: List<String> = emptyList(),
    val description: String? = null,
    val chapterCount: Int = 0,
    val updatedAt: Long = 0L,
    val sourceOrder: Int = 0,
)

@Serializable
data class ChapterDto(
    val key: String,
    val id: String,
    val sourceId: String,
    val title: String,
    val number: Float = -1f,
    val volume: Int = 0,
    val url: String = "",
    val scanlator: String? = null,
    val uploadDate: Long = 0L,
    val branch: String? = null,
)

@Serializable
data class PageDto(
    val id: String,
    val url: String,
    val preview: String? = null,
)

@Serializable
data class FilterOptionsDto(
    val tags: List<RawTagDto> = emptyList(),
    val states: List<String> = emptyList(),
    val contentRatings: List<String> = emptyList(),
    val contentTypes: List<String> = emptyList(),
    val demographics: List<String> = emptyList(),
    val sortOrders: List<String> = emptyList(),
)

/**
 * A filter compiled for one parser. Tag groups are alias lists for canonical concepts:
 * the bridge matches them against the source's native tags itself.
 */
@Serializable
data class NativeFilterRequest(
    val query: String = "",
    val includeTagAliases: List<List<String>> = emptyList(),
    val excludeTagAliases: List<List<String>> = emptyList(),
    val includeStates: List<String> = emptyList(),
    val includeTypes: List<String> = emptyList(),
    val includeContentRatings: List<String> = emptyList(),
    val yearFrom: Int? = null,
    val yearTo: Int? = null,
    val sort: String = "relevance",
)

data class SourcePageResult(
    val titles: List<TitleDto> = emptyList(),
    val errors: List<String> = emptyList(),
    val hasMore: Boolean = false,
    val nativeFiltersApplied: Boolean = false,
    /**
     * v0.3.0: item offset the next page should start at (`offsetUsed + returnedItemCount`), or null when the
     * implementation does not know. Additive field with default; existing callers are unaffected.
     */
    val nextOffset: Int? = null,
)

interface SourcesFacade {
    /** All sources in the bundled parser library, broken ones included. */
    suspend fun listSources(): List<SourceDto>

    suspend fun popular(sourceId: String, page: Int = 0): List<TitleDto>

    suspend fun latest(sourceId: String, page: Int = 0): List<TitleDto>

    /**
     * One page of candidates for the given source. Never throws for a single broken source:
     * failures are returned in [SourcePageResult.errors].
     */
    suspend fun search(
        sourceId: String,
        query: String,
        nativeFilter: NativeFilterRequest? = null,
        page: Int = 0,
    ): SourcePageResult

    /**
     * v0.3.0: one page at an explicit **item offset** (no paging session). Real page sizes differ per source
     * (20/24/30/50/60...), so deep callers can step `offset = result.nextOffset` (or `offset + titles.size`).
     * Default implementation falls back to page-number paging for simple facades: `search(page = offset / 20)`.
     */
    suspend fun searchAtOffset(
        sourceId: String,
        query: String,
        nativeFilter: NativeFilterRequest? = null,
        offset: Int = 0,
    ): SourcePageResult = if (offset <= 0) {
        search(sourceId, query, nativeFilter, 0)
    } else {
        search(sourceId, query, nativeFilter, offset / 20)
    }

    /** v0.3.0: native tags available for filtering on [sourceId] (defaults to [filterOptions]). */
    suspend fun nativeTags(sourceId: String): List<RawTagDto> = filterOptions(sourceId).tags

    /** Fetches full details for [title]. Throws on failure. */
    suspend fun details(sourceId: String, title: TitleDto): TitleDto

    /** Full chapter list for [title], in the order the parser returned it. */
    suspend fun chapters(sourceId: String, title: TitleDto): List<ChapterDto>

    suspend fun pages(sourceId: String, chapter: ChapterDto): List<PageDto>

    /** Resolves the final image URL for a page. */
    suspend fun pageUrl(sourceId: String, chapter: ChapterDto, page: PageDto): String

    suspend fun filterOptions(sourceId: String): FilterOptionsDto

    /**
     * OkHttp client used by both the parsers and the app's image loader, so cookies,
     * user agent, proxy and TLS settings are shared.
     */
    fun imageHttpClient(): OkHttpClient

    fun close()
}
