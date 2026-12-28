@file:OptIn(DirectParsersAccess::class)

package com.mangalume.reader.sources

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.CookieJar
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import org.koitharu.kotatsu.parsers.DirectParsersAccess
import org.koitharu.kotatsu.parsers.MangaParser
import org.koitharu.kotatsu.parsers.core.ParsersBundleImpl
import org.koitharu.kotatsu.parsers.model.ContentRating
import org.koitharu.kotatsu.parsers.model.ContentType
import org.koitharu.kotatsu.parsers.model.MangaListFilter
import org.koitharu.kotatsu.parsers.model.MangaState
import org.koitharu.kotatsu.parsers.model.MangaTag
import org.koitharu.kotatsu.parsers.model.ParserMangaSource
import org.koitharu.kotatsu.parsers.model.SortOrder
import org.koitharu.kotatsu.parsers.model.YEAR_UNKNOWN
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * [SourcesFacade] backed by the bundled Kotatsu parser library (`ParsersBundleImpl`).
 * One shared OkHttp client (cookies + browser UA) is used by parsers and by the app's image loader.
 */
class KotatsuSourcesFacade(context: Context) : SourcesFacade {

    private val appContext: Context = context.applicationContext
    private val cookieJar = PersistentCookieJar(appContext)
    private val jsExecutor = WebViewJsExecutor(appContext)

    /**
     * Image hosts (covers, page CDNs) mapped to the Referer their source expects.
     * Many CDNs reject hotlinked requests without it, so every URL we hand to the UI registers its host here.
     */
    private val imageReferers = ConcurrentHashMap<String, String>()
    private val httpClient: OkHttpClient = buildMangaLumeHttpClient(cookieJar, imageReferers)
    private val loaderContext = AndroidLoaderContext(
        httpClient = httpClient,
        cookieJar = cookieJar,
        parsers = ParsersBundleImpl,
        jsExecutor = jsExecutor,
    )
    private val filterOptionsCache = ConcurrentHashMap<String, FilterOptionsDto>()

    // Parsers are reused per source: some of them keep pagination cursors / caches in instance fields.
    private val parsersBySource = ConcurrentHashMap<String, MangaParser>()
    private val sourceOrderByName: Map<String, Int> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        ParsersBundleImpl.sources.withIndex().associate { (index, source) -> source.name to index }
    }

    override suspend fun listSources(): List<SourceDto> = withContext(Dispatchers.IO) {
        ParsersBundleImpl.sources.map { it.toSourceDto() }
    }

    override suspend fun popular(sourceId: String, page: Int): List<TitleDto> = search(
        sourceId = sourceId,
        query = "",
        nativeFilter = NativeFilterRequest(sort = SORT_POPULARITY),
        page = page,
    ).titles

    override suspend fun latest(sourceId: String, page: Int): List<TitleDto> = search(
        sourceId = sourceId,
        query = "",
        nativeFilter = NativeFilterRequest(sort = SORT_NEWEST),
        page = page,
    ).titles

    override suspend fun search(
        sourceId: String,
        query: String,
        nativeFilter: NativeFilterRequest?,
        page: Int,
    ): SourcePageResult = withContext(Dispatchers.IO) {
        var sourceLabel = sourceId
        try {
            val source = ParsersBundleImpl.findSource(sourceId)
                ?: return@withContext SourcePageResult(errors = listOf("Источник не найден: $sourceId"))
            sourceLabel = source.title
            val parser = parserFor(source)
            executeSearch(source, parser, query, nativeFilter, page)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            SourcePageResult(errors = listOf(readableError(e, sourceLabel)))
        }
    }

    override suspend fun details(sourceId: String, title: TitleDto): TitleDto = withContext(Dispatchers.IO) {
        val source = requireSource(sourceId)
        val parser = parserFor(source)
        val details = parser.getDetails(title.toManga(source))
        val mapped = details.toTitleDto(sourceOrderByName[source.name] ?: title.sourceOrder)
        rememberImageUrls(parser, mapped.coverUrl, mapped.largeCoverUrl)
        val chapterCount = details.chapters?.size ?: title.chapterCount
        val latestUpload = details.chapters?.maxOfOrNull { it.uploadDate }?.takeIf { it > 0L }
        mapped.copy(
            key = title.key,
            chapterCount = chapterCount,
            updatedAt = latestUpload ?: title.updatedAt,
        )
    }

    override suspend fun chapters(sourceId: String, title: TitleDto): List<ChapterDto> =
        withContext(Dispatchers.IO) {
            val source = requireSource(sourceId)
            val parser = parserFor(source)
            val details = parser.getDetails(title.toManga(source))
            details.chapters.orEmpty().map { chapter -> chapter.toChapterDto(source.name) }
        }

    override suspend fun pages(sourceId: String, chapter: ChapterDto): List<PageDto> =
        withContext(Dispatchers.IO) {
            val source = requireSource(sourceId)
            val parser = parserFor(source)
            parser.getPages(chapter.toChapter(source)).map { page ->
                val dto = page.toPageDto()
                rememberImageUrls(parser, dto.url, dto.preview)
                dto
            }
        }

    override suspend fun pageUrl(sourceId: String, chapter: ChapterDto, page: PageDto): String =
        withContext(Dispatchers.IO) {
            val source = requireSource(sourceId)
            val parser = parserFor(source)
            val resolved = parser.getPageUrl(page.toPage(source))
            rememberImageUrls(parser, resolved, page.url)
            resolved.ifBlank { page.url }
        }

    override suspend fun filterOptions(sourceId: String): FilterOptionsDto = withContext(Dispatchers.IO) {
        val source = requireSource(sourceId)
        loadFilterOptions(source, parserFor(source))
    }

    override fun imageHttpClient(): OkHttpClient = httpClient

    override fun close() {
        filterOptionsCache.clear()
        parsersBySource.clear()
        runCatching { httpClient.connectionPool.evictAll() }
    }

    /**
     * Remembers the Referer (source origin) for hosts serving covers/pages. The shared OkHttp client
     * adds it to image requests that do not already carry one, which keeps hotlink-protected CDNs working.
     */
    private fun rememberImageUrls(parser: MangaParser, vararg urls: String?) {
        val domain = runCatching { parser.domain }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val origin = when {
            domain.startsWith("http://", ignoreCase = true) || domain.startsWith("https://", ignoreCase = true) ->
                domain.trimEnd('/') + "/"
            else -> "https://" + domain.trim('/') + "/"
        }
        val refererHost = origin.toHttpUrlOrNull()?.host ?: return
        imageReferers[refererHost] = origin
        imageReferers["www.$refererHost"] = origin
        for (url in urls) {
            val host = url?.takeIf { it.startsWith("http", ignoreCase = true) }?.toHttpUrlOrNull()?.host ?: continue
            imageReferers[host] = origin
            imageReferers["www.$host"] = origin
        }
    }

    // ---------------------------------------------------------------------------------------------

    private fun requireSource(sourceId: String): ParserMangaSource =
        ParsersBundleImpl.findSource(sourceId)
            ?: throw IllegalArgumentException("Неизвестный источник: $sourceId")

    private fun parserFor(source: ParserMangaSource): MangaParser =
        parsersBySource.getOrPut(source.name) { ParsersBundleImpl.newParser(source, loaderContext) }

    /** Loads and caches filter options; a failing `getFilterOptions()` degrades to sort orders only. */
    private suspend fun loadFilterOptions(source: ParserMangaSource, parser: MangaParser): FilterOptionsDto {
        filterOptionsCache[source.name]?.let { return it }
        val options = try {
            val raw = parser.getFilterOptions()
            FilterOptionsDto(
                tags = raw.availableTags
                    .map { tag -> RawTagDto(key = tag.key, title = tag.title) }
                    .distinctBy { tag -> tag.key.ifEmpty { tag.title } },
                states = raw.availableStates.map { it.name },
                contentRatings = raw.availableContentRating.map { it.name },
                contentTypes = raw.availableContentTypes.map { it.name },
                demographics = raw.availableDemographics.map { it.name },
                sortOrders = parser.availableSortOrders.map { it.name },
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            val sortOrders = runCatching { parser.availableSortOrders.map { it.name } }.getOrDefault(emptyList())
            return FilterOptionsDto(sortOrders = sortOrders)
        }
        filterOptionsCache[source.name] = options
        return options
    }

    private suspend fun executeSearch(
        source: ParserMangaSource,
        parser: MangaParser,
        query: String,
        nativeFilter: NativeFilterRequest?,
        page: Int,
    ): SourcePageResult {
        val request = nativeFilter ?: NativeFilterRequest()
        val effectiveQuery = query.trim().ifEmpty { request.query.trim() }
        val capabilities = parser.filterCapabilities
        if (effectiveQuery.isNotEmpty() && !capabilities.isSearchSupported) {
            return SourcePageResult(errors = listOf("Источник не поддерживает поиск по названию"))
        }

        // --- tags: map canonical alias groups onto the source's native tags ---
        val includeGroups = request.includeTagAliases.filter { it.isNotEmpty() }
        val excludeGroups = request.excludeTagAliases.filter { it.isNotEmpty() }
        val availableTags: List<RawTagDto> = if (includeGroups.isNotEmpty() || excludeGroups.isNotEmpty()) {
            loadFilterOptions(source, parser).tags
        } else {
            emptyList()
        }

        val matchedInclude = LinkedHashSet<RawTagDto>()
        var allIncludeMapped = true
        for (group in includeGroups) {
            val match = findTagForAliases(group, availableTags)
            if (match != null) {
                matchedInclude += match
            } else {
                allIncludeMapped = false
            }
        }
        val matchedExclude = LinkedHashSet<RawTagDto>()
        var allExcludeMapped = true
        for (group in excludeGroups) {
            val match = findTagForAliases(group, availableTags)
            if (match != null) {
                matchedExclude += match
            } else {
                allExcludeMapped = false
            }
        }

        val includeTruncated = !capabilities.isMultipleTagsSupported && matchedInclude.size > 1
        val selectedInclude: Set<RawTagDto> = if (includeTruncated) {
            linkedSetOf(matchedInclude.first())
        } else {
            matchedInclude
        }
        val exclusionSupported = capabilities.isTagsExclusionSupported
        val selectedExclude: Set<RawTagDto> = if (exclusionSupported) matchedExclude else emptySet()
        val tagsApplied = allIncludeMapped && !includeTruncated &&
            (excludeGroups.isEmpty() || (exclusionSupported && allExcludeMapped))

        // --- enums (unknown names are ignored; the Rust core verifies the final items anyway) ---
        val states: Set<MangaState> = request.includeStates.mapNotNull { it.toEnumOrNull<MangaState>() }.toSet()
        val types: Set<ContentType> = request.includeTypes.mapNotNull { it.toEnumOrNull<ContentType>() }.toSet()
        val ratings: Set<ContentRating> =
            request.includeContentRatings.mapNotNull { it.toEnumOrNull<ContentRating>() }.toSet()

        // --- year ---
        val yearFromValue = request.yearFrom
        val yearToValue = request.yearTo
        val yearRequested = yearFromValue != null || yearToValue != null
        val singleYear = if (yearFromValue != null && yearFromValue == yearToValue) yearFromValue else null
        val filterYear: Int
        val filterYearFrom: Int
        val filterYearTo: Int
        val yearApplied: Boolean
        if (!yearRequested) {
            filterYear = YEAR_UNKNOWN
            filterYearFrom = YEAR_UNKNOWN
            filterYearTo = YEAR_UNKNOWN
            yearApplied = true
        } else if (singleYear != null) {
            when {
                capabilities.isYearSupported -> {
                    filterYear = singleYear
                    filterYearFrom = YEAR_UNKNOWN
                    filterYearTo = YEAR_UNKNOWN
                    yearApplied = true
                }
                capabilities.isYearRangeSupported -> {
                    // Range-only parser: express the exact year as a closed range.
                    filterYear = YEAR_UNKNOWN
                    filterYearFrom = singleYear
                    filterYearTo = singleYear
                    yearApplied = true
                }
                else -> {
                    filterYear = singleYear
                    filterYearFrom = YEAR_UNKNOWN
                    filterYearTo = YEAR_UNKNOWN
                    yearApplied = false
                }
            }
        } else {
            filterYear = YEAR_UNKNOWN
            filterYearFrom = yearFromValue ?: YEAR_UNKNOWN
            filterYearTo = yearToValue ?: YEAR_UNKNOWN
            yearApplied = capabilities.isYearRangeSupported
        }

        val filtersSent = selectedInclude.isNotEmpty() || selectedExclude.isNotEmpty() ||
            states.isNotEmpty() || types.isNotEmpty() || ratings.isNotEmpty() || yearRequested
        val queryApplied = effectiveQuery.isEmpty() || (capabilities.isSearchSupported &&
            (!filtersSent || capabilities.isSearchWithFiltersSupported))

        val sortOrder = pickSortOrder(request.sort, effectiveQuery.isNotEmpty(), parser.availableSortOrders)
        val filter = MangaListFilter(
            query = effectiveQuery.takeIf { it.isNotEmpty() },
            tags = selectedInclude.mapTo(LinkedHashSet<MangaTag>(selectedInclude.size)) { tag ->
                MangaTag(title = tag.title, key = tag.key, source = source)
            },
            tagsExclude = selectedExclude.mapTo(LinkedHashSet<MangaTag>(selectedExclude.size)) { tag ->
                MangaTag(title = tag.title, key = tag.key, source = source)
            },
            states = states,
            contentRating = ratings,
            types = types,
            year = filterYear,
            yearFrom = filterYearFrom,
            yearTo = filterYearTo,
        )

        val offset = page.coerceAtLeast(0) * PAGE_OFFSET_STEP
        val mangas = parser.getList(offset = offset, order = sortOrder, filter = filter)
        val sourceOrder = sourceOrderByName[source.name] ?: -1
        val titles = mangas.map { manga ->
            val dto = manga.toTitleDto(sourceOrder)
            rememberImageUrls(parser, dto.coverUrl, dto.largeCoverUrl)
            dto
        }
        return SourcePageResult(
            titles = titles,
            errors = emptyList(),
            hasMore = titles.size >= HAS_MORE_MIN_RESULTS,
            nativeFiltersApplied = tagsApplied && queryApplied && yearApplied,
        )
    }

    private companion object {
        const val SORT_POPULARITY = "popularity"
        const val SORT_NEWEST = "newest"

        // Upstream parsers page in units of 20 items (MangaDex: limit=20&offset=offset; PagedMangaParser has
        // pageSize=20, and its Paginator maps offset 24 to page 3, skipping page 2). Stepping by 20 fits them.
        const val PAGE_OFFSET_STEP = 20
        const val HAS_MORE_MIN_RESULTS = 20
    }
}

private fun buildMangaLumeHttpClient(
    cookieJar: CookieJar,
    imageReferers: ConcurrentHashMap<String, String>,
): OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(20, TimeUnit.SECONDS)
    .readTimeout(30, TimeUnit.SECONDS)
    .writeTimeout(20, TimeUnit.SECONDS)
    .callTimeout(45, TimeUnit.SECONDS)
    .cookieJar(cookieJar)
    .addInterceptor { chain ->
        val request = chain.request()
        val builder = request.newBuilder()
        if (request.header("User-Agent") == null) {
            builder.header("User-Agent", BROWSER_USER_AGENT)
        }
        if (request.header("Referer") == null) {
            val host = request.url.host
            val referer = imageReferers[host] ?: imageReferers[host.removePrefix("www.")]
            if (!referer.isNullOrBlank()) {
                builder.header("Referer", referer)
            }
        }
        chain.proceed(builder.build())
    }
    .build()

private fun readableError(error: Throwable, sourceLabel: String): String {
    val raw = error.message?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName
    val text = raw.replace(WHITESPACE_REGEX, " ").trim()
    val lower = text.lowercase()
    val reason = when {
        "jsonobject" in lower || "json" in lower && "convert" in lower ->
            "сайт вернул неожиданный ответ (возможно, защита от ботов)"
        "status=403" in lower || "status 403" in lower || "forbidden" in lower ->
            "сайт временно блокирует запросы (403)"
        "status=404" in lower || "status 404" in lower || "not found" in lower ->
            "страница не найдена — возможно, источник устарел (404)"
        "status=429" in lower || "too many" in lower ->
            "слишком много запросов, попробуйте позже"
        "status=5" in lower || "bad gateway" in lower || "service unavailable" in lower ->
            "сайт источника временно недоступен"
        "timeout" in lower || "timed out" in lower ->
            "источник не ответил вовремя"
        "unknownhost" in lower || "unable to resolve host" in lower || "no address associated" in lower ->
            "домен источника недоступен (проверьте сеть)"
        "ssl" in lower || "certificate" in lower || "pkix" in lower ->
            "ошибка защищённого соединения с сайтом"
        "failed to connect" in lower || "connection refused" in lower || "connectexception" in lower ->
            "не удалось подключиться к сайту"
        else -> text.take(140)
    }
    return "Источник «$sourceLabel»: $reason"
}

private val WHITESPACE_REGEX = Regex("\\s+")

/** Lowercase, `ё` -> `е`, keep only Unicode letters and digits. Must stay in sync with the Rust core. */
private fun normalizeTagText(text: String): String = buildString(text.length) {
    for (ch in text.lowercase().replace('ё', 'е')) {
        if (ch.isLetterOrDigit()) append(ch)
    }
}

/** Exact normalized match of any alias against a native tag's title or key. Earlier aliases win. */
private fun findTagForAliases(aliases: List<String>, available: List<RawTagDto>): RawTagDto? {
    if (aliases.isEmpty() || available.isEmpty()) return null
    val index = HashMap<String, RawTagDto>(available.size * 2)
    for (tag in available) {
        val normTitle = normalizeTagText(tag.title)
        if (normTitle.isNotEmpty()) index.putIfAbsent(normTitle, tag)
        val normKey = normalizeTagText(tag.key)
        if (normKey.isNotEmpty()) index.putIfAbsent(normKey, tag)
    }
    for (alias in aliases) {
        val needle = normalizeTagText(alias)
        if (needle.isEmpty()) continue
        index[needle]?.let { return it }
    }
    return null
}

private fun pickSortOrder(requested: String?, hasQuery: Boolean, available: Set<SortOrder>): SortOrder {
    val fallback = when {
        SortOrder.POPULARITY in available -> SortOrder.POPULARITY
        SortOrder.RELEVANCE in available -> SortOrder.RELEVANCE
        else -> available.firstOrNull() ?: SortOrder.POPULARITY
    }
    return when (requested?.trim()?.lowercase()) {
        "relevance" -> when {
            hasQuery && SortOrder.RELEVANCE in available -> SortOrder.RELEVANCE
            SortOrder.POPULARITY in available -> SortOrder.POPULARITY
            SortOrder.RELEVANCE in available -> SortOrder.RELEVANCE
            else -> fallback
        }
        "popularity" -> if (SortOrder.POPULARITY in available) SortOrder.POPULARITY else fallback
        "updated" -> if (SortOrder.UPDATED in available) SortOrder.UPDATED else fallback
        "rating" -> if (SortOrder.RATING in available) SortOrder.RATING else fallback
        "newest" -> when {
            SortOrder.NEWEST in available -> SortOrder.NEWEST
            SortOrder.ADDED in available -> SortOrder.ADDED
            else -> fallback
        }
        "alphabetical" -> if (SortOrder.ALPHABETICAL in available) SortOrder.ALPHABETICAL else fallback
        else -> fallback
    }
}
