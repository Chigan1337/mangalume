@file:OptIn(DirectParsersAccess::class)

package com.mangalume.reader.sources

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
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
 *
 * v0.3.0 deep-paging notes (see docs/CATALOG_DEEP_AUDIT.md and docs/CONTRACTS.md §4):
 * - Offsets are **item offsets** and real page sizes differ per source (SEIMANGA/READMANGA_RU/SELFMANGA 50,
 *   MANGABUFF 60, MANGACHAN 20, REMANGA 20, DESUME 24, ZENMANGA 30...). Fixed `page * 20` therefore repeated or
 *   skipped items on big pages. [SearchPaging] now steps by the previous page's returned item count per request
 *   signature; page 0 still starts at offset 0 and the public `search(page)` contract is unchanged.
 * - Parsers are pooled **per (source, request signature)** so `PagedMangaParser`'s internal offset→page cache is
 *   never polluted by a different query/filter/sort (different page sizes would otherwise skip pages later).
 * - When native include tags were actually sent to the source, the matched native tags are merged into the
 *   returned `TitleDto.tags` (many sources only put 2-3 genres on list cards, so strict local verification would
 *   otherwise reject genuinely filtered titles). A page that only repeats keys already seen in the session is
 *   treated as the end of the list.
 *
 * Search latency notes (live multi-source search timing out in "Все проверенные"):
 * - `getFilterOptions()` is a network request on many Kotatsu parsers (tag list cached only inside the parser
 *   instance). It is therefore loaded through [FilterOptionsCache] (persisted across launches), bounded by its own
 *   short timeout, and degrades to sort orders only; the search hot path never waits on it when cached tags exist.
 * - Parser/API requests use a tight OkHttp client (5 s connect / 10 s read / 12 s call) so a hung connection
 *   fails before the coordinator's per-source timeout. `imageHttpClient()` is a derived client that keeps the old
 *   generous read/call timeouts for covers and page images (same connection pool/cookies/interceptor).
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

    /**
     * Image client derived from [httpClient]: shares connection pool, dispatcher, cookies and the UA/Referer
     * interceptor, but keeps generous read/call timeouts for large cover/page downloads.
     */
    private val imageClient: OkHttpClient = httpClient.newBuilder()
        .connectTimeout(IMAGE_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .readTimeout(IMAGE_READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .callTimeout(IMAGE_CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .build()
    private val loaderContext = AndroidLoaderContext(
        httpClient = httpClient,
        cookieJar = cookieJar,
        parsers = ParsersBundleImpl,
        jsExecutor = jsExecutor,
    )

    // Parsed lazily so constructing the facade on the main thread never triggers a disk read.
    private val filterOptionsPrefs by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        appContext.getSharedPreferences(FilterOptionsCache.PREFS_NAME, Context.MODE_PRIVATE)
    }
    private val filterOptionsCache = FilterOptionsCache(
        loadRaw = { runCatching { filterOptionsPrefs.getString(FilterOptionsCache.PREFS_KEY, null) }.getOrNull() },
        saveRaw = { raw ->
            runCatching { filterOptionsPrefs.edit().putString(FilterOptionsCache.PREFS_KEY, raw).apply() }
        },
    )

    // Parsers used for details/chapters/pages/filterOptions (never for list paging).
    private val detailsParsers = ConcurrentHashMap<String, MangaParser>()

    // Per-source pool of list parsers keyed by request signature (most recently used first).
    private val parserPoolLock = Any()
    private val searchParsers = LinkedHashMap<String, ArrayDeque<PooledSearchParser>>()

    /** Adaptive per-signature offset bookkeeping (see [SearchPaging]). */
    private val paging = SearchPaging()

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
            val parser = detailsParserFor(source)
            val plan = buildSearchPlan(source, parser, query, nativeFilter, refreshStaleFilterOptions = false)
            if (plan.error != null) return@withContext plan.error
            val pageIndex = page.coerceAtLeast(0)
            val offset = paging.offsetFor(source.name, plan.signature, pageIndex)
            val listParser = searchParserFor(source, plan.signature)
            // A pooled parser can be hit by a live search and the background indexer at the same time; its
            // PagedMangaParser Paginator cache is not thread-safe, so serialize list calls per pooled parser.
            val mangas = listParser.mutex.withLock {
                listParser.parser.getList(offset = offset, order = plan.sortOrder, filter = plan.filter)
            }
            val keys = mangas.map { it.id.toString() }
            val repeated = paging.record(source.name, plan.signature, pageIndex, offset, keys)
            if (repeated) {
                // The source ignored the offset and returned only items we have already seen: end of list.
                return@withContext SourcePageResult(
                    titles = emptyList(),
                    errors = emptyList(),
                    hasMore = false,
                    nativeFiltersApplied = plan.nativeFiltersApplied,
                    nextOffset = offset + mangas.size,
                )
            }
            val titles = mapTitles(plan, listParser.parser, mangas)
            SourcePageResult(
                titles = titles,
                errors = emptyList(),
                hasMore = titles.size >= HAS_MORE_MIN_RESULTS,
                nativeFiltersApplied = plan.nativeFiltersApplied,
                nextOffset = offset + mangas.size,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            SourcePageResult(errors = listOf(readableError(e, sourceLabel)))
        }
    }

    /**
     * v0.3.0: fetch one page at an explicit **item offset** (no session bookkeeping). Used by deep indexers and
     * callers that want to drive offsets themselves; `nextOffset` in the result is `offset + returnedItemCount`.
     */
    override suspend fun searchAtOffset(
        sourceId: String,
        query: String,
        nativeFilter: NativeFilterRequest?,
        offset: Int,
    ): SourcePageResult = withContext(Dispatchers.IO) {
        var sourceLabel = sourceId
        try {
            val source = ParsersBundleImpl.findSource(sourceId)
                ?: return@withContext SourcePageResult(errors = listOf("Источник не найден: $sourceId"))
            sourceLabel = source.title
            val parser = detailsParserFor(source)
            val plan = buildSearchPlan(source, parser, query, nativeFilter, refreshStaleFilterOptions = false)
            if (plan.error != null) return@withContext plan.error
            val explicitOffset = offset.coerceAtLeast(0)
            val listParser = searchParserFor(source, plan.signature)
            val mangas = listParser.mutex.withLock {
                listParser.parser.getList(offset = explicitOffset, order = plan.sortOrder, filter = plan.filter)
            }
            val titles = mapTitles(plan, listParser.parser, mangas)
            SourcePageResult(
                titles = titles,
                errors = emptyList(),
                hasMore = titles.size >= HAS_MORE_MIN_RESULTS,
                nativeFiltersApplied = plan.nativeFiltersApplied,
                nextOffset = explicitOffset + mangas.size,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            SourcePageResult(errors = listOf(readableError(e, sourceLabel)))
        }
    }

    override suspend fun details(sourceId: String, title: TitleDto): TitleDto = withContext(Dispatchers.IO) {
        val source = requireSource(sourceId)
        val parser = detailsParserFor(source)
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
            val parser = detailsParserFor(source)
            val details = parser.getDetails(title.toManga(source))
            details.chapters.orEmpty().map { chapter -> chapter.toChapterDto(source.name) }
        }

    override suspend fun pages(sourceId: String, chapter: ChapterDto): List<PageDto> =
        withContext(Dispatchers.IO) {
            val source = requireSource(sourceId)
            val parser = detailsParserFor(source)
            parser.getPages(chapter.toChapter(source)).map { page ->
                val dto = page.toPageDto()
                rememberImageUrls(parser, dto.url, dto.preview)
                dto
            }
        }

    override suspend fun pageUrl(sourceId: String, chapter: ChapterDto, page: PageDto): String =
        withContext(Dispatchers.IO) {
            val source = requireSource(sourceId)
            val parser = detailsParserFor(source)
            val resolved = parser.getPageUrl(page.toPage(source))
            rememberImageUrls(parser, resolved, page.url)
            resolved.ifBlank { page.url }
        }

    override suspend fun filterOptions(sourceId: String): FilterOptionsDto = withContext(Dispatchers.IO) {
        val source = requireSource(sourceId)
        // Explicit callers (catalog indexer, tag UI) may refresh a positive entry older than the positive TTL
        // and get a longer bounded timeout; search itself never takes this path when cached tags exist.
        loadFilterOptions(source, detailsParserFor(source), refreshStale = true)
    }

    override suspend fun nativeTags(sourceId: String): List<RawTagDto> = filterOptions(sourceId).tags

    override fun imageHttpClient(): OkHttpClient = imageClient

    override fun close() {
        filterOptionsCache.clearMemory()
        detailsParsers.clear()
        synchronized(parserPoolLock) { searchParsers.clear() }
        paging.clear()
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

    /**
     * Creates a parser for [source]. LibSocial sources backed by `api.cdnlibs.org` (MangaLib / SlashLib /
     * HentaiLib) get a thin derived client that adds their `Site-Id` header: the parser's own `intercept()`
     * is not installed on our shared client, without the header details/pages answer 404.
     */
    private fun newParser(source: ParserMangaSource): MangaParser {
        val siteId = RuSourceOverrides.cdnlibsSiteId(source.name)
            ?: return ParsersBundleImpl.newParser(source, loaderContext)
        val client = httpClient.newBuilder()
            .addInterceptor(RuSourceOverrides.siteIdInterceptor(siteId))
            .build()
        val context = AndroidLoaderContext(
            httpClient = client,
            cookieJar = cookieJar,
            parsers = ParsersBundleImpl,
            jsExecutor = jsExecutor,
        )
        return ParsersBundleImpl.newParser(source, context)
    }

    /** Parser for details/chapters/pages/filterOptions (never used for list paging). */
    private fun detailsParserFor(source: ParserMangaSource): MangaParser =
        // computeIfAbsent is atomic: details() and chapters() requested in parallel for the same title must
        // share one parser instance instead of racing and creating two.
        detailsParsers.computeIfAbsent(source.name) { newParser(source) }

    /**
     * Parser for list paging, pooled per (source, request signature). A dedicated instance per signature keeps
     * `PagedMangaParser`'s internal `Paginator` page cache consistent for that signature's page size.
     */
    private fun searchParserFor(source: ParserMangaSource, signature: String): PooledSearchParser = synchronized(parserPoolLock) {
        val deque = searchParsers.getOrPut(source.name) { ArrayDeque() }
        val existing = deque.firstOrNull { it.signature == signature }
        if (existing != null) {
            deque.remove(existing)
            deque.addFirst(existing)
            return existing
        }
        val pooled = PooledSearchParser(signature, newParser(source))
        deque.addFirst(pooled)
        while (deque.size > MAX_PARSERS_PER_SOURCE) deque.removeLast()
        if (searchParsers.size > MAX_POOLED_SOURCES) {
            val iterator = searchParsers.keys.iterator()
            while (searchParsers.size > MAX_POOLED_SOURCES && iterator.hasNext()) {
                val key = iterator.next()
                if (key != source.name) iterator.remove()
            }
        }
        pooled
    }

    /**
     * Loads filter options through [FilterOptionsCache]; a failing or slow `getFilterOptions()` degrades to
     * previously cached options or sort orders only, and is remembered as a short-lived negative entry.
     *
     * [refreshStale] = false (live search hot path): any known-good entry (memory or persisted, any age) is
     * returned without touching the network, and a fresh negative entry is also honored. Only a cold/expired
     * source pays a bounded [FILTER_OPTIONS_SEARCH_TIMEOUT_MS] fetch.
     * [refreshStale] = true (explicit `filterOptions()` / `nativeTags()`): a positive entry older than
     * [FilterOptionsCache.POSITIVE_TTL_MS] is refreshed with the longer [FILTER_OPTIONS_EXPLICIT_TIMEOUT_MS]
     * timeout; on failure the old good options are kept.
     */
    private suspend fun loadFilterOptions(
        source: ParserMangaSource,
        parser: MangaParser,
        refreshStale: Boolean,
    ): FilterOptionsDto {
        val name = source.name
        val positive = filterOptionsCache.get(name, acceptStalePositive = true)?.takeIf { it.ok }
        if (positive != null) {
            if (!refreshStale) return positive.options
            val fresh = filterOptionsCache.get(name, acceptStalePositive = false)
            if (fresh != null && fresh.ok) return fresh.options
            // Positive entry is stale and an explicit refresh was requested: try below, keep it as fallback.
        } else if (!refreshStale) {
            // Fresh negative entry: the tag list recently failed/timed out; degrade without burning the
            // per-source timeout on it again. Local verification still applies the user's filters.
            filterOptionsCache.get(name, acceptStalePositive = true)?.let { return it.options }
        }
        val timeoutMs = if (refreshStale) FILTER_OPTIONS_EXPLICIT_TIMEOUT_MS else FILTER_OPTIONS_SEARCH_TIMEOUT_MS
        val raw = try {
            withTimeoutOrNull(timeoutMs) { parser.getFilterOptions() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }
        if (raw == null) {
            if (positive != null) return positive.options
            val sortOrders = runCatching { parser.availableSortOrders.map { it.name } }.getOrDefault(emptyList())
            val degraded = FilterOptionsDto(sortOrders = sortOrders)
            filterOptionsCache.putFailure(name, degraded)
            return degraded
        }
        val fallbackSortOrders = runCatching { parser.availableSortOrders.map { it.name } }.getOrDefault(emptyList())
        val options = FilterOptionsDto(
            tags = raw.availableTags
                .map { tag -> RawTagDto(key = tag.key, title = tag.title) }
                .distinctBy { tag -> tag.key.ifEmpty { tag.title } },
            states = raw.availableStates.map { it.name },
            contentRatings = raw.availableContentRating.map { it.name },
            contentTypes = raw.availableContentTypes.map { it.name },
            demographics = raw.availableDemographics.map { it.name },
            sortOrders = fallbackSortOrders,
        )
        filterOptionsCache.putSuccess(name, options)
        return options
    }

    private class SearchPlan(
        val source: ParserMangaSource,
        val query: String,
        val sortOrder: SortOrder,
        val filter: MangaListFilter,
        val signature: String,
        val selectedIncludeTags: List<RawTagDto>,
        val nativeFiltersApplied: Boolean,
        val error: SourcePageResult? = null,
    )

    private suspend fun buildSearchPlan(
        source: ParserMangaSource,
        parser: MangaParser,
        query: String,
        nativeFilter: NativeFilterRequest?,
        refreshStaleFilterOptions: Boolean,
    ): SearchPlan {
        val request = nativeFilter ?: NativeFilterRequest()
        val effectiveQuery = query.trim().ifEmpty { request.query.trim() }
        val capabilities = parser.filterCapabilities
        if (effectiveQuery.isNotEmpty() && !capabilities.isSearchSupported) {
            return errorPlan(source, SourcePageResult(errors = listOf("Источник не поддерживает поиск по названию")))
        }

        // --- tags: map canonical alias groups onto the source's native tags ---
        // Some sources advertise native tags but ignore them with the sort used for list requests (MANGABUFF
        // with sort=popular returns the unfiltered popular page). Sending a tag there and merging it into every
        // returned card would make strict local verification accept the whole unfiltered page as matches, so
        // such sources get no native tag filter and no tag enrichment: only cards that really carry the genre
        // pass the evaluator (and the catalog indexer skips tag passes for them as well).
        val tagFiltersUnsafe = sourceIgnoresNativeTagFilters(source.name)
        val includeGroups = if (tagFiltersUnsafe) emptyList() else request.includeTagAliases.filter { it.isNotEmpty() }
        val excludeGroups = if (tagFiltersUnsafe) emptyList() else request.excludeTagAliases.filter { it.isNotEmpty() }
        val availableTags: List<RawTagDto> = if (includeGroups.isNotEmpty() || excludeGroups.isNotEmpty()) {
            loadFilterOptions(source, parser, refreshStale = refreshStaleFilterOptions).tags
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

        val multiTagSupported = capabilities.isMultipleTagsSupported && source.name !in MULTI_TAG_UNSAFE_SOURCES
        val includeTruncated = !multiTagSupported && matchedInclude.size > 1
        val selectedInclude: Set<RawTagDto> = if (includeTruncated) {
            linkedSetOf(matchedInclude.first())
        } else {
            matchedInclude
        }
        val exclusionSupported = capabilities.isTagsExclusionSupported
        val selectedExclude: Set<RawTagDto> = if (exclusionSupported) matchedExclude else emptySet()
        val tagsApplied = !tagFiltersUnsafe && allIncludeMapped && !includeTruncated &&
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
        return SearchPlan(
            source = source,
            query = effectiveQuery,
            sortOrder = sortOrder,
            filter = filter,
            signature = buildSearchSignature(effectiveQuery, sortOrder, filter),
            selectedIncludeTags = selectedInclude.toList(),
            nativeFiltersApplied = tagsApplied && queryApplied && yearApplied,
        )
    }

    private fun errorPlan(source: ParserMangaSource, error: SourcePageResult) = SearchPlan(
        source = source,
        query = "",
        sortOrder = SortOrder.POPULARITY,
        filter = MangaListFilter.EMPTY,
        signature = "",
        selectedIncludeTags = emptyList(),
        nativeFiltersApplied = false,
        error = error,
    )

    private fun mapTitles(plan: SearchPlan, parser: MangaParser, mangas: List<org.koitharu.kotatsu.parsers.model.Manga>): List<TitleDto> {
        val sourceOrder = sourceOrderByName[plan.source.name] ?: -1
        return mangas.map { manga ->
            val dto = manga.toTitleDto(sourceOrder)
            val merged = if (plan.selectedIncludeTags.isEmpty()) {
                dto
            } else {
                // The source was asked for these native include tags, so every returned row satisfies them even
                // when the list card only prints 2-3 genres. Merge them in for strict local verification.
                dto.copy(tags = mergeNativeTags(dto.tags, plan.selectedIncludeTags))
            }
            rememberImageUrls(parser, merged.coverUrl, merged.largeCoverUrl)
            merged
        }
    }

    private fun buildSearchSignature(query: String, sort: SortOrder, filter: MangaListFilter): String {
        val sb = StringBuilder(128)
        sb.append(query).append(SIGNATURE_SEP).append(sort.name).append(SIGNATURE_SEP)
        filter.tags.map { it.key }.sorted().joinTo(sb, ",")
        sb.append(SIGNATURE_SEP)
        filter.tagsExclude.map { it.key }.sorted().joinTo(sb, ",")
        sb.append(SIGNATURE_SEP)
        filter.states.map { it.name }.sorted().joinTo(sb, ",")
        sb.append(SIGNATURE_SEP)
        filter.types.map { it.name }.sorted().joinTo(sb, ",")
        sb.append(SIGNATURE_SEP)
        filter.contentRating.map { it.name }.sorted().joinTo(sb, ",")
        sb.append(SIGNATURE_SEP)
        sb.append(filter.year).append(',').append(filter.yearFrom).append(',').append(filter.yearTo)
        return sb.toString()
    }

    private class PooledSearchParser(
        val signature: String,
        val parser: MangaParser,
        /** Serializes [MangaParser.getList] calls on the shared instance (Paginator state is not thread-safe). */
        val mutex: Mutex = Mutex(),
    )

    internal companion object {
        const val SORT_POPULARITY = "popularity"
        const val SORT_NEWEST = "newest"
        const val HAS_MORE_MIN_RESULTS = 20
        const val MAX_PARSERS_PER_SOURCE = 8
        const val MAX_POOLED_SOURCES = 256
        const val SIGNATURE_SEP = '\u001F'

        // Parser/API HTTP timeouts: a hung connection must fail before the coordinator's 15 s per-source timeout
        // (12 s call timeout < 15 s), so the source is reported as a timeout/error instead of holding a worker.
        const val PARSER_CONNECT_TIMEOUT_MS = 5_000L
        const val PARSER_READ_TIMEOUT_MS = 10_000L
        const val PARSER_WRITE_TIMEOUT_MS = 10_000L
        const val PARSER_CALL_TIMEOUT_MS = 12_000L

        // Image client keeps generous timeouts for large cover/page downloads (old values: 20/30/45 s).
        const val IMAGE_CONNECT_TIMEOUT_MS = 15_000L
        const val IMAGE_READ_TIMEOUT_MS = 30_000L
        const val IMAGE_CALL_TIMEOUT_MS = 45_000L

        // Filter-options fetch limits: cold search hot path vs explicit filterOptions()/nativeTags() calls.
        const val FILTER_OPTIONS_SEARCH_TIMEOUT_MS = 4_000L
        const val FILTER_OPTIONS_EXPLICIT_TIMEOUT_MS = 10_000L

        /**
         * Sources whose parser advertises `isMultipleTagsSupported = true` but whose backend keeps only the
         * last tag filter instead of AND-ing them. Verified live in docs/CATALOG_DEEP_AUDIT.md: ZENMANGA's
         * api.inkstory.net receives repeated `labelsInclude=a&labelsInclude=b` and returns the list for `b`
         * only. Treating them as single-tag makes the bridge send the first mapped tag (sound superset for
         * local verification) and avoids merging a tag the source never applied.
         */
        val MULTI_TAG_UNSAFE_SOURCES: Set<String> = setOf("ZENMANGA")
    }
}

/**
 * Sources whose parser advertises native tag filters but whose backend ignores them with the sort used for
 * list requests. Verified live in docs/CATALOG_DEEP_AUDIT.md: MANGABUFF ignores `genres[]` when sort=popular
 * (its only list sort orders in the parser are POPULARITY/UPDATED), returning the unfiltered popular page.
 */
internal val TAG_FILTER_UNSAFE_SOURCES: Set<String> = setOf("MANGABUFF")

/** True when native tag filters must not be sent (nor merged into returned cards) for [sourceName]. */
internal fun sourceIgnoresNativeTagFilters(sourceName: String): Boolean =
    sourceName in TAG_FILTER_UNSAFE_SOURCES

/** Merge native include tags into card tags, skipping duplicates by normalized key/title. */
internal fun mergeNativeTags(tags: List<RawTagDto>, extra: List<RawTagDto>): List<RawTagDto> {
    if (extra.isEmpty()) return tags
    val out = ArrayList<RawTagDto>(tags.size + extra.size)
    out.addAll(tags)
    for (tag in extra) {
        val normKey = normalizeTagText(tag.key)
        val normTitle = normalizeTagText(tag.title)
        val present = out.any { existing ->
            (normKey.isNotEmpty() && normalizeTagText(existing.key) == normKey) ||
                (normTitle.isNotEmpty() && normalizeTagText(existing.title) == normTitle)
        }
        if (!present) out.add(tag)
    }
    return out
}

private fun buildMangaLumeHttpClient(
    cookieJar: CookieJar,
    imageReferers: ConcurrentHashMap<String, String>,
): OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(KotatsuSourcesFacade.PARSER_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
    .readTimeout(KotatsuSourcesFacade.PARSER_READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
    .writeTimeout(KotatsuSourcesFacade.PARSER_WRITE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
    .callTimeout(KotatsuSourcesFacade.PARSER_CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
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
    // api.cdnlibs.org (MangaLib / SlashLib / HentaiLib) requires an allowlisted Referer, otherwise 403;
    // Grouple hosts (AllHentai / MintManga / Usagi) require same-origin Referer, otherwise 404 (v0.7.0).
    .addInterceptor(RuSourceOverrides.refererInterceptor())
    // Grouple new engine rejects the legacy ?mtr=1 reader parameter with 404 (v0.7.0).
    .addInterceptor(RuSourceOverrides.groupleReaderQueryInterceptor())
    // Current API returns data.summary as an object while the bundled parser expects a string.
    .addInterceptor(RuSourceOverrides.detailsResponseShim())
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
internal fun normalizeTagText(text: String): String = buildString(text.length) {
    for (ch in text.lowercase().replace('ё', 'е')) {
        if (ch.isLetterOrDigit()) append(ch)
    }
}

/** Exact normalized match of any alias against a native tag's title or key. Earlier aliases win. */
internal fun findTagForAliases(aliases: List<String>, available: List<RawTagDto>): RawTagDto? {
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
            SortOrder.UPDATED in available -> SortOrder.UPDATED
            else -> fallback
        }
        "alphabetical" -> if (SortOrder.ALPHABETICAL in available) SortOrder.ALPHABETICAL else fallback
        else -> fallback
    }
}
