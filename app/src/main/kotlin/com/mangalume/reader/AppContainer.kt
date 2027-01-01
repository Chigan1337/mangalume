package com.mangalume.reader

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import coil3.ImageLoader
import coil3.disk.DiskCache
import coil3.disk.directory
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import com.mangalume.reader.ai.AiCurator
import com.mangalume.reader.ai.AiSearchController
import com.mangalume.reader.catalog.CatalogIndexer
import com.mangalume.reader.core.CoreRepository
import com.mangalume.reader.data.friendlyMessage
import com.mangalume.reader.privacy.PrivacyStore
import com.mangalume.reader.sources.ChapterDto
import com.mangalume.reader.sources.FilterOptionsDto
import com.mangalume.reader.sources.KotatsuSourcesFacade
import com.mangalume.reader.sources.NativeFilterRequest
import com.mangalume.reader.sources.PageDto
import com.mangalume.reader.sources.SourceDto
import com.mangalume.reader.sources.SourcePageResult
import com.mangalume.reader.sources.SourcesFacade
import com.mangalume.reader.sources.TitleDto
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient

/**
 * Manual dependency graph for the app (no DI framework).
 * Created once in [MangaLumeApplication.onCreate].
 */
class AppContainer(app: Application) {
    val application: Application = app
    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val prefs: SharedPreferences = app.getSharedPreferences("mangalume_prefs", Context.MODE_PRIVATE)
    /** Shared privacy session (in-memory incognito + persisted PIN settings); read by search/reader gates. */
    val privacyStore: PrivacyStore = PrivacyStore(prefs)

    @OptIn(ExperimentalSerializationApi::class)
    val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
        coerceInputValues = true
        isLenient = true
    }

    val facade: SourcesFacade
    val facadeError: String?
    val core: CoreRepository
    val sourceRepository: SourceRepository
    /** Shared runtime health store (owned by [sourceRepository]). */
    val healthStore: SourceHealthStore
    /** Deep catalog indexer driven from the Search tab and Sources screen. */
    val catalogIndexer: CatalogIndexer
    val imageLoader: ImageLoader
    val downloadManager: DownloadManager
    val searchCoordinator: SearchCoordinator
    /** Agent-style AI search (intent plan → catalog/live/web → LLM synthesis), owned by the app scope. */
    val aiSearch: AiSearchController

    /**
     * v0.9.0: AI curator «Что почитать дальше» — personalized picks from the library/history/shelves,
     * validated against the local catalog and cached for up to 7 days (`ai_curator_v1`).
     * Reads the live AI config through [aiSearch] so saved settings apply without rebuilding the curator.
     */
    val aiCurator: AiCurator by lazy {
        AiCurator(
            core = core,
            prefs = prefs,
            configProvider = { aiSearch.config.value },
        )
    }

    init {
        val pair: Pair<SourcesFacade, String?> = try {
            KotatsuSourcesFacade(app.applicationContext) to null
        } catch (t: Throwable) {
            val message = t.friendlyMessage()
            UnavailableFacade("Мост источников недоступен: $message") to message
        }
        facade = pair.first
        facadeError = pair.second

        val coreDir = app.filesDir.resolve("core").apply { mkdirs() }
        core = CoreRepository(json, coreDir.resolve("mangalume.db").absolutePath)
        core.initSync()

        sourceRepository = SourceRepository(facade, prefs)
        healthStore = sourceRepository.healthStore
        catalogIndexer = CatalogIndexer(appScope, facade, core)
        downloadManager = DownloadManager(app, facade, appScope, json)
        searchCoordinator = SearchCoordinator(
            scope = appScope,
            facade = facade,
            core = core,
            sources = sourceRepository,
            healthStore = healthStore,
            canPersistCatalog = { !privacyStore.isIncognito },
        )
        aiSearch = AiSearchController(
            scope = appScope,
            core = core,
            facade = facade,
            sources = sourceRepository,
            prefs = prefs,
        )

        imageLoader = ImageLoader.Builder(app.applicationContext)
            .components {
                add(OkHttpNetworkFetcherFactory(callFactory = { facade.imageHttpClient() }))
            }
            .memoryCache {
                MemoryCache.Builder()
                    .maxSizeBytes(MEMORY_CACHE_BYTES)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(app.cacheDir.resolve("image_cache"))
                    .maxSizeBytes(DISK_CACHE_BYTES)
                    .build()
            }
            .crossfade(true)
            .build()

        if (facadeError == null) {
            appScope.launch { sourceRepository.load() }
        }
    }

    fun clearImageCache() {
        runCatching { imageLoader.memoryCache?.clear() }
        runCatching { imageLoader.diskCache?.clear() }
    }

    companion object {
        private const val MEMORY_CACHE_BYTES = 40L * 1024L * 1024L
        private const val DISK_CACHE_BYTES = 200L * 1024L * 1024L
    }
}

/** Stand-in facade used only when the parser bridge failed to construct; every call fails readably. */
private class UnavailableFacade(private val reason: String) : SourcesFacade {
    private fun fail(): Nothing = throw IllegalStateException(reason)

    override suspend fun listSources(): List<SourceDto> = fail()
    override suspend fun popular(sourceId: String, page: Int): List<TitleDto> = fail()
    override suspend fun latest(sourceId: String, page: Int): List<TitleDto> = fail()
    override suspend fun search(sourceId: String, query: String, nativeFilter: NativeFilterRequest?, page: Int): SourcePageResult = fail()
    override suspend fun details(sourceId: String, title: TitleDto): TitleDto = fail()
    override suspend fun chapters(sourceId: String, title: TitleDto): List<ChapterDto> = fail()
    override suspend fun pages(sourceId: String, chapter: ChapterDto): List<PageDto> = fail()
    override suspend fun pageUrl(sourceId: String, chapter: ChapterDto, page: PageDto): String = fail()
    override suspend fun filterOptions(sourceId: String): FilterOptionsDto = fail()
    override fun imageHttpClient(): OkHttpClient = OkHttpClient.Builder().build()
    override fun close() = Unit
}
