package com.mangalume.reader.data

import com.mangalume.reader.sources.ChapterDto
import com.mangalume.reader.sources.TitleDto
import kotlinx.serialization.Serializable

// ---------------------------------------------------------------------------
// v0.2.0 core feature DTOs (mirror docs/CONTRACTS.md, camelCase keys)
// ---------------------------------------------------------------------------

@Serializable
data class ReadMarkDto(
    val titleKey: String = "",
    val chapterKey: String = "",
    val readAt: Long = 0L,
)

@Serializable
data class UpdatesSyncResult(
    val isBaseline: Boolean = false,
    val newChapters: List<ChapterDto> = emptyList(),
    val total: Int = 0,
)

@Serializable
data class UpdatesInboxItem(
    val title: TitleDto = TitleDto(key = "", sourceId = "", sourceName = "", title = ""),
    val newChapters: List<ChapterDto> = emptyList(),
    val checkedAt: Long = 0L,
)

@Serializable
data class UpdatesListResponse(
    val items: List<UpdatesInboxItem> = emptyList(),
)

@Serializable
data class AlternativesResponse(
    val items: List<TitleDto> = emptyList(),
)

@Serializable
data class SimilarResponse(
    val items: List<TitleDto> = emptyList(),
    val reasonTags: List<String> = emptyList(),
)

@Serializable
data class MigrateResult(
    val ok: Boolean = true,
    val movedHistory: Boolean = false,
)

@Serializable
data class BackupExportResponse(
    val data: String = "",
    val exportedAt: Long = 0L,
)

@Serializable
data class BackupImportResult(
    val library: Int = 0,
    val history: Int = 0,
    val saved: Int = 0,
    val read: Int = 0,
)

/** Params of `stats.overview`: when [includeAdult] is false, adult titles/sources are excluded. */
@Serializable
internal data class StatsOverviewParams(
    val includeAdult: Boolean = true,
    val adultSourceIds: List<String> = emptyList(),
)

@Serializable
data class StatsTopTag(
    val id: String = "",
    val count: Int = 0,
)

@Serializable
data class StatsTopSource(
    val sourceId: String = "",
    val count: Int = 0,
)

@Serializable
data class StatsOverview(
    val libraryCount: Int = 0,
    val historyCount: Int = 0,
    val chaptersRead: Int = 0,
    val finishedChapters: Int = 0,
    val savedSearches: Int = 0,
    val topTags: List<StatsTopTag> = emptyList(),
    val topSources: List<StatsTopSource> = emptyList(),
)

@Serializable
data class ReadListResponse(
    val items: List<ReadMarkDto> = emptyList(),
)

// ---------------------------------------------------------------------------
// v0.3.0 core feature DTOs: catalog stats, pagination and per-source index state
// (mirror docs/CONTRACTS.md §5; camelCase keys)
// ---------------------------------------------------------------------------

@Serializable
data class CatalogSourceStat(
    val sourceId: String = "",
    val sourceName: String = "",
    val count: Int = 0,
)

@Serializable
data class CatalogStats(
    val total: Int = 0,
    val bySource: List<CatalogSourceStat> = emptyList(),
)

/** Persistent per-source catalog index metadata (`index.status` / `index.mark`). */
@Serializable
data class IndexSourceStateDto(
    val sourceId: String = "",
    val lastFullAt: Long = 0L,
    val lastRefreshAt: Long = 0L,
    val indexedCount: Int = 0,
    val lastError: String? = null,
)

@Serializable
data class IndexStatusResponse(
    val items: List<IndexSourceStateDto> = emptyList(),
)

// ---------------------------------------------------------------------------
// v0.8.0 core feature DTOs: library shelves / categories (mirror category.* JSON)
// ---------------------------------------------------------------------------

/** One library shelf («полка»): `{"id": "...", "name": "...", "sortOrder": 0, "createdAt": 0}`. */
@Serializable
data class CategoryDto(
    val id: String = "",
    val name: String = "",
    val sortOrder: Int = 0,
    val createdAt: Long = 0L,
)

/**
 * `category.list` response: shelves ordered by `sortOrder` then name (case-insensitive)
 * and a map `titleKey -> [categoryId]` of every stored assignment (ids sorted).
 */
@Serializable
data class CategoryListResponse(
    val categories: List<CategoryDto> = emptyList(),
    val assignments: Map<String, List<String>> = emptyMap(),
)

/** `category.delete` response: `false` when the id was unknown (idempotent no-op). */
@Serializable
data class CategoryDeleteResponse(
    val deleted: Boolean = false,
)

/** `category.assign` response: the trimmed title key and its resulting sorted shelf ids. */
@Serializable
data class CategoryAssignResponse(
    val titleKey: String = "",
    val categoryIds: List<String> = emptyList(),
)

// ---------------------------------------------------------------------------
// Internal request payloads
// ---------------------------------------------------------------------------

/** `category.upsert` payload; a null [id] creates a new shelf, a null [sortOrder] appends / keeps order. */
@Serializable
internal data class CategoryUpsertParams(
    val id: String? = null,
    val name: String,
    val sortOrder: Int? = null,
)

/** `category.assign` payload; an empty [categoryIds] clears every shelf of [titleKey]. */
@Serializable
internal data class CategoryAssignParams(
    val titleKey: String,
    val categoryIds: List<String> = emptyList(),
)

/** `library.list` payload; a null [categoryId] lists the whole library (legacy behaviour). */
@Serializable
internal data class LibraryListParams(
    val categoryId: String? = null,
)

@Serializable
internal data class ReadSetParams(
    val titleKey: String,
    val chapterKey: String,
    val read: Boolean,
    val readAt: Long? = null,
)

@Serializable
internal data class ReadListParams(
    val titleKey: String? = null,
)

@Serializable
internal data class ReadMarkAllParams(
    val titleKey: String,
    val chapterKeys: List<String> = emptyList(),
    val read: Boolean,
    val readAt: Long? = null,
)

@Serializable
internal data class UpdatesSyncParams(
    val title: TitleDto,
    val chapters: List<ChapterDto> = emptyList(),
    val baseline: Boolean = false,
)

@Serializable
internal data class UpdatesAckParams(
    val titleKey: String,
    val chapterKeys: List<String>? = null,
)

@Serializable
internal data class AlternativesParams(
    val titleKey: String,
    val limit: Int = 12,
)

@Serializable
internal data class LibraryMigrateParams(
    val fromKey: String,
    val toTitle: TitleDto,
    val chapter: ChapterDto? = null,
    val page: Int? = null,
    val totalPages: Int? = null,
    val finished: Boolean? = null,
)

@Serializable
internal data class SimilarParams(
    val titleKey: String,
    val limit: Int = 12,
)

@Serializable
internal data class BackupImportParams(
    val data: String,
)

/**
 * `catalog.search` payload with v0.3.0 `offset` (kept separate from the v0.1 `CatalogSearchParams`).
 * `includeAdult = false` hides adult-rated titles (ADULT rating or HENTAI/DOUJINSHI/GAME_CG/ARTIST_CG
 * content type) in SQL before LIMIT/total, so 18+ titles neither eat the page limit nor inflate counts.
 */
@Serializable
internal data class CatalogSearchPageParams(
    val query: String,
    val filter: FilterDto,
    val limit: Int,
    val offset: Int = 0,
    val includeAdult: Boolean = true,
)

/** `index.mark` payload; null optional fields are omitted by the core's Json config or ignored by Rust. */
@Serializable
internal data class IndexMarkParams(
    val sourceId: String,
    val mode: String,
    val success: Boolean = true,
    val indexedCount: Int? = null,
    val at: Long? = null,
    val error: String? = null,
)
