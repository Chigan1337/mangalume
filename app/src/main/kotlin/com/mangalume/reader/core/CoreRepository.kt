package com.mangalume.reader.core

import com.mangalume.reader.data.AddedResponse
import com.mangalume.reader.data.AlternativesParams
import com.mangalume.reader.data.AlternativesResponse
import com.mangalume.reader.data.BackupExportResponse
import com.mangalume.reader.data.BackupImportParams
import com.mangalume.reader.data.BackupImportResult
import com.mangalume.reader.data.CatalogSearchPageParams
import com.mangalume.reader.data.CatalogSearchResponse
import com.mangalume.reader.data.CatalogStats
import com.mangalume.reader.data.CategoryAssignParams
import com.mangalume.reader.data.CategoryAssignResponse
import com.mangalume.reader.data.CategoryDeleteResponse
import com.mangalume.reader.data.CategoryDto
import com.mangalume.reader.data.CategoryListResponse
import com.mangalume.reader.data.CategoryUpsertParams
import com.mangalume.reader.data.ContainsResponse
import com.mangalume.reader.data.EvaluatedItem
import com.mangalume.reader.data.FilterDto
import com.mangalume.reader.data.FilterEvaluateParams
import com.mangalume.reader.data.FilterEvaluateResponse
import com.mangalume.reader.data.FilterRelaxation
import com.mangalume.reader.data.HistoryEntryDto
import com.mangalume.reader.data.HistoryListResponse
import com.mangalume.reader.data.HistoryUpdateParams
import com.mangalume.reader.data.IdParams
import com.mangalume.reader.data.IndexMarkParams
import com.mangalume.reader.data.IndexResponse
import com.mangalume.reader.data.IndexSourceStateDto
import com.mangalume.reader.data.IndexStatusResponse
import com.mangalume.reader.data.InitParams
import com.mangalume.reader.data.InitResponse
import com.mangalume.reader.data.KeyParams
import com.mangalume.reader.data.LibraryListParams
import com.mangalume.reader.data.LibraryListResponse
import com.mangalume.reader.data.LibraryMigrateParams
import com.mangalume.reader.data.LimitParams
import com.mangalume.reader.data.MigrateResult
import com.mangalume.reader.data.OkResponse
import com.mangalume.reader.data.RatingAggregateDto
import com.mangalume.reader.data.RatingQueryDto
import com.mangalume.reader.data.RatingsAggregateParams
import com.mangalume.reader.data.RatingsAggregateResponse
import com.mangalume.reader.data.ReadListParams
import com.mangalume.reader.data.ReadListResponse
import com.mangalume.reader.data.ReadMarkAllParams
import com.mangalume.reader.data.ReadMarkDto
import com.mangalume.reader.data.ReadSetParams
import com.mangalume.reader.data.RemovedResponse
import com.mangalume.reader.data.SavedItemResponse
import com.mangalume.reader.data.SavedListResponse
import com.mangalume.reader.data.SavedSaveParams
import com.mangalume.reader.data.SavedSearchDto
import com.mangalume.reader.data.SimilarParams
import com.mangalume.reader.data.SimilarResponse
import com.mangalume.reader.data.StatsOverview
import com.mangalume.reader.data.StatsOverviewParams
import com.mangalume.reader.data.TagInfo
import com.mangalume.reader.data.TagsResponse
import com.mangalume.reader.data.TitleParams
import com.mangalume.reader.data.TitlesParams
import com.mangalume.reader.data.UpdatesAckParams
import com.mangalume.reader.data.UpdatesInboxItem
import com.mangalume.reader.data.UpdatesListResponse
import com.mangalume.reader.data.UpdatesSyncParams
import com.mangalume.reader.data.UpdatesSyncResult
import com.mangalume.reader.data.friendlyMessage
import com.mangalume.reader.sources.ChapterDto
import com.mangalume.reader.sources.TitleDto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

class CoreException(message: String) : Exception(message)

/**
 * Typed wrapper around the Rust core JNI facade.
 * Every call runs on Dispatchers.IO, parses the JSON envelope and turns `ok=false` into [CoreException].
 */
class CoreRepository(
    private val json: Json,
    private val dbPath: String,
) {
    private val initLock = Any()

    @Volatile
    private var initialized = false

    @Volatile
    var initError: String? = null
        private set

    @Volatile
    var coreVersion: String? = null
        private set

    /** Synchronous, idempotent init. Called from Application.onCreate and lazily before any call. */
    fun initSync(): String? = try {
        ensureInit()
        null
    } catch (t: Throwable) {
        t.friendlyMessage()
    }

    private fun ensureInit() {
        if (initialized) return
        synchronized(initLock) {
            if (initialized) return
            val params = json.encodeToString(InitParams.serializer(), InitParams(dbPath))
            val data = try {
                val raw = NativeCore.call("init", params)
                decode("init", parseEnvelope("init", raw), InitResponse.serializer())
            } catch (t: Throwable) {
                initError = t.friendlyMessage()
                throw CoreException("Ядро недоступно: ${t.friendlyMessage()}")
            }
            coreVersion = data.version
            initialized = true
            initError = null
        }
    }

    private fun parseEnvelope(method: String, raw: String): JsonElement {
        val root = try {
            json.parseToJsonElement(raw)
        } catch (t: Throwable) {
            throw CoreException("Некорректный ответ ядра ($method)")
        }
        val obj = root as? JsonObject ?: throw CoreException("Некорректный ответ ядра ($method)")
        val ok = (obj["ok"] as? JsonPrimitive)?.booleanOrNull ?: false
        if (!ok) {
            val error = (obj["error"] as? JsonPrimitive)?.contentOrNull
            throw CoreException(error?.takeIf { it.isNotBlank() } ?: "Ядро вернуло ошибку ($method)")
        }
        return obj["data"] ?: throw CoreException("Пустой ответ ядра ($method)")
    }

    private fun <T> decode(method: String, element: JsonElement, serializer: KSerializer<T>): T = try {
        json.decodeFromJsonElement(serializer, element)
    } catch (t: Throwable) {
        throw CoreException("Не удалось разобрать ответ ядра ($method): ${t.friendlyMessage()}")
    }

    private suspend fun <T> call(method: String, paramsJson: String, serializer: KSerializer<T>): T =
        withContext(Dispatchers.IO) {
            ensureInit()
            val raw = try {
                NativeCore.call(method, paramsJson)
            } catch (t: Throwable) {
                throw CoreException("Ошибка ядра: ${t.friendlyMessage()}")
            }
            decode(method, parseEnvelope(method, raw), serializer)
        }

    // ------------------------------------------------------------------ tags

    suspend fun tagsAliases(): List<TagInfo> =
        call("tags.aliases", "{}", TagsResponse.serializer()).tags

    // --------------------------------------------------------------- library

    suspend fun libraryList(): List<TitleDto> =
        call("library.list", "{}", LibraryListResponse.serializer()).items

    suspend fun libraryAdd(title: TitleDto): Boolean {
        val params = json.encodeToString(TitleParams.serializer(), TitleParams(title))
        return call("library.add", params, AddedResponse.serializer()).added
    }

    suspend fun libraryRemove(key: String): Boolean {
        val params = json.encodeToString(KeyParams.serializer(), KeyParams(key))
        return call("library.remove", params, RemovedResponse.serializer()).removed
    }

    suspend fun libraryContains(key: String): Boolean {
        val params = json.encodeToString(KeyParams.serializer(), KeyParams(key))
        return call("library.contains", params, ContainsResponse.serializer()).contains
    }

    /** v0.8.0: library titles assigned to [categoryId], in the regular library order (`library.list` + `categoryId`). */
    suspend fun libraryListByCategory(categoryId: String): List<TitleDto> {
        val params = json.encodeToString(LibraryListParams.serializer(), LibraryListParams(categoryId))
        return call("library.list", params, LibraryListResponse.serializer()).items
    }

    // -------------------------------------------------------------- categories

    /** v0.8.0: all library shelves (ordered by sortOrder, name) plus every `titleKey -> [categoryId]` link (`category.list`). */
    suspend fun categoryList(): CategoryListResponse =
        call("category.list", "{}", CategoryListResponse.serializer())

    /**
     * v0.8.0: create a shelf when [id] is null, otherwise update the existing shelf keeping its `createdAt`
     * (`category.upsert`). A null [sortOrder] appends a new shelf after the last one / keeps the current order.
     */
    suspend fun categoryUpsert(id: String? = null, name: String, sortOrder: Int? = null): CategoryDto {
        val params = json.encodeToString(
            CategoryUpsertParams.serializer(),
            CategoryUpsertParams(id = id, name = name, sortOrder = sortOrder),
        )
        return call("category.upsert", params, CategoryDto.serializer())
    }

    /** v0.8.0: delete a shelf and all of its title links; returns false for an unknown id (`category.delete`). */
    suspend fun categoryDelete(id: String): Boolean {
        val params = json.encodeToString(IdParams.serializer(), IdParams(id))
        return call("category.delete", params, CategoryDeleteResponse.serializer()).deleted
    }

    /** v0.8.0: replace the shelves of [titleKey] with [categoryIds]; empty clears, unknown ids are ignored (`category.assign`). */
    suspend fun categoryAssign(titleKey: String, categoryIds: List<String>): CategoryAssignResponse {
        val params = json.encodeToString(
            CategoryAssignParams.serializer(),
            CategoryAssignParams(titleKey = titleKey, categoryIds = categoryIds),
        )
        return call("category.assign", params, CategoryAssignResponse.serializer())
    }

    // --------------------------------------------------------------- history

    suspend fun historyUpdate(
        title: TitleDto,
        chapter: ChapterDto,
        page: Int,
        totalPages: Int,
        finished: Boolean,
        readAt: Long,
    ) {
        val params = json.encodeToString(
            HistoryUpdateParams.serializer(),
            HistoryUpdateParams(title, chapter, page, totalPages, finished, readAt),
        )
        call("history.update", params, OkResponse.serializer())
    }

    suspend fun historyList(limit: Int = 50): List<HistoryEntryDto> {
        val params = json.encodeToString(LimitParams.serializer(), LimitParams(limit))
        return call("history.list", params, HistoryListResponse.serializer()).items
    }

    suspend fun historyRemove(key: String) {
        val params = json.encodeToString(KeyParams.serializer(), KeyParams(key))
        call("history.remove", params, OkResponse.serializer())
    }

    suspend fun historyClear() {
        call("history.clear", "{}", OkResponse.serializer())
    }

    // --------------------------------------------------------------- catalog

    suspend fun catalogIndex(titles: List<TitleDto>, preserveEnriched: Boolean = false): Int {
        if (titles.isEmpty()) return 0
        val params = json.encodeToString(TitlesParams.serializer(), TitlesParams(titles, preserveEnriched))
        return call("catalog.index", params, IndexResponse.serializer()).indexed
    }

    suspend fun catalogSearch(
        query: String,
        filter: FilterDto,
        limit: Int = 100,
        offset: Int = 0,
        includeAdult: Boolean = true,
    ): CatalogSearchResponse {
        val params = json.encodeToString(
            CatalogSearchPageParams.serializer(),
            CatalogSearchPageParams(query, filter, limit, offset.coerceAtLeast(0), includeAdult),
        )
        return call("catalog.search", params, CatalogSearchResponse.serializer())
    }

    /** v0.3.0: per-source series counts in the local catalog index (`catalog.stats`). */
    suspend fun catalogStats(): CatalogStats =
        call("catalog.stats", "{}", CatalogStats.serializer())

    /** v0.3.0: persistent per-source index metadata, sorted by sourceId (`index.status`). */
    suspend fun indexStatus(): List<IndexSourceStateDto> =
        call("index.status", "{}", IndexStatusResponse.serializer()).items

    /**
     * v0.3.0: record the outcome of an indexing run for one source (`index.mark`).
     * [mode] is "full" (deep index) or "refresh" (incremental newest-only update).
     */
    suspend fun indexMark(
        sourceId: String,
        mode: String,
        success: Boolean = true,
        indexedCount: Int? = null,
        at: Long? = null,
        error: String? = null,
    ) {
        val params = json.encodeToString(
            IndexMarkParams.serializer(),
            IndexMarkParams(
                sourceId = sourceId,
                mode = mode,
                success = success,
                indexedCount = indexedCount,
                at = at,
                error = error,
            ),
        )
        call("index.mark", params, OkResponse.serializer())
    }

    suspend fun filterEvaluate(items: List<TitleDto>, filter: FilterDto): List<EvaluatedItem> {
        if (items.isEmpty()) return emptyList()
        val params = json.encodeToString(
            FilterEvaluateParams.serializer(),
            FilterEvaluateParams(items, filter),
        )
        return call("filter.evaluate", params, FilterEvaluateResponse.serializer()).items
    }

    // -------------------------------------------------------------- ratings

    /**
     * v0.3.0: average rating across all sources for each title in [titles] (`ratings.aggregate`).
     * One JNI call; the core caps a batch at 500 titles (see `RATINGS_AGGREGATE_MAX_BATCH`).
     * Results keep the input order and echo each input `key`.
     */
    suspend fun ratingsAggregate(titles: List<RatingQueryDto>): List<RatingAggregateDto> {
        if (titles.isEmpty()) return emptyList()
        val params = json.encodeToString(
            RatingsAggregateParams.serializer(),
            RatingsAggregateParams(titles),
        )
        return call("ratings.aggregate", params, RatingsAggregateResponse.serializer()).items
    }

    // ---------------------------------------------------------------- saved

    suspend fun savedList(): List<SavedSearchDto> =
        call("saved.list", "{}", SavedListResponse.serializer()).items

    suspend fun savedSave(id: String?, name: String, query: String, filter: FilterDto): SavedSearchDto {
        val params = json.encodeToString(
            SavedSaveParams.serializer(),
            SavedSaveParams(id, name, query, filter),
        )
        return call("saved.save", params, SavedItemResponse.serializer()).item
    }

    suspend fun savedDelete(id: String) {
        val params = json.encodeToString(IdParams.serializer(), IdParams(id))
        call("saved.delete", params, OkResponse.serializer())
    }

    // ----------------------------------------------------------- reading state

    suspend fun readSet(titleKey: String, chapterKey: String, read: Boolean, readAt: Long? = null): Boolean {
        val params = json.encodeToString(
            ReadSetParams.serializer(),
            ReadSetParams(titleKey, chapterKey, read, readAt),
        )
        return call("read.set", params, OkResponse.serializer()).ok
    }

    suspend fun readList(titleKey: String? = null): List<ReadMarkDto> {
        val params = json.encodeToString(ReadListParams.serializer(), ReadListParams(titleKey))
        return call("read.list", params, ReadListResponse.serializer()).items
    }

    suspend fun readMarkAll(titleKey: String, chapterKeys: List<String>, read: Boolean) {
        val params = json.encodeToString(
            ReadMarkAllParams.serializer(),
            ReadMarkAllParams(titleKey, chapterKeys, read),
        )
        call("read.markAll", params, OkResponse.serializer())
    }

    // ------------------------------------------------------- updates / snapshots

    suspend fun updatesSync(title: TitleDto, chapters: List<ChapterDto>): UpdatesSyncResult {
        val params = json.encodeToString(
            UpdatesSyncParams.serializer(),
            UpdatesSyncParams(title, chapters),
        )
        return call("updates.sync", params, UpdatesSyncResult.serializer())
    }

    suspend fun updatesList(): List<UpdatesInboxItem> =
        call("updates.list", "{}", UpdatesListResponse.serializer()).items

    suspend fun updatesAck(titleKey: String, chapterKeys: List<String>? = null) {
        val params = json.encodeToString(
            UpdatesAckParams.serializer(),
            UpdatesAckParams(titleKey, chapterKeys),
        )
        call("updates.ack", params, OkResponse.serializer())
    }

    // --------------------------------------------- alternatives / migration

    suspend fun catalogAlternatives(titleKey: String, limit: Int = 12): List<TitleDto> {
        val params = json.encodeToString(
            AlternativesParams.serializer(),
            AlternativesParams(titleKey, limit),
        )
        return call("catalog.alternatives", params, AlternativesResponse.serializer()).items
    }

    suspend fun libraryMigrate(
        fromKey: String,
        toTitle: TitleDto,
        chapter: ChapterDto? = null,
        page: Int = 0,
        totalPages: Int = 0,
        finished: Boolean = false,
    ): MigrateResult {
        val params = json.encodeToString(
            LibraryMigrateParams.serializer(),
            LibraryMigrateParams(
                fromKey = fromKey,
                toTitle = toTitle,
                chapter = chapter,
                // Zero/false mean "not provided" in the typed API so an existing
                // history row keeps its progress; Rust only overrides Some values.
                page = page.takeIf { it > 0 },
                totalPages = totalPages.takeIf { it > 0 },
                finished = finished.takeIf { it },
            ),
        )
        return call("library.migrate", params, MigrateResult.serializer())
    }

    // ------------------------------------------------------- similar / taste

    suspend fun catalogSimilar(titleKey: String, limit: Int = 12): SimilarResponse {
        val params = json.encodeToString(
            SimilarParams.serializer(),
            SimilarParams(titleKey, limit),
        )
        return call("catalog.similar", params, SimilarResponse.serializer())
    }

    // ---------------------------------------------------------- backup / stats

    suspend fun backupExport(): BackupExportResponse =
        call("backup.export", "{}", BackupExportResponse.serializer())

    suspend fun backupImport(data: String): BackupImportResult {
        val params = json.encodeToString(BackupImportParams.serializer(), BackupImportParams(data))
        return call("backup.import", params, BackupImportResult.serializer())
    }

    suspend fun statsOverview(
        includeAdult: Boolean = true,
        adultSourceIds: Collection<String> = emptyList(),
    ): StatsOverview {
        val params = json.encodeToString(
            StatsOverviewParams.serializer(),
            StatsOverviewParams(includeAdult = includeAdult, adultSourceIds = adultSourceIds.toList()),
        )
        return call("stats.overview", params, StatsOverview.serializer())
    }
}
