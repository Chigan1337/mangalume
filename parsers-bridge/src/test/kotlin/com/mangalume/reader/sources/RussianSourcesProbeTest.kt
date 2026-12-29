@file:OptIn(DirectParsersAccess::class, ExperimentalCoroutinesApi::class)

package com.mangalume.reader.sources

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Response
import okio.Buffer
import okio.ByteString
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.parsers.DirectParsersAccess
import org.koitharu.kotatsu.parsers.MangaLoaderContext
import org.koitharu.kotatsu.parsers.MangaParser
import org.koitharu.kotatsu.parsers.ParsersBundle
import org.koitharu.kotatsu.parsers.bitmap.Bitmap
import org.koitharu.kotatsu.parsers.config.MangaSourceConfig
import org.koitharu.kotatsu.parsers.core.ParsersBundleImpl
import org.koitharu.kotatsu.parsers.model.ContentType
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaListFilter
import org.koitharu.kotatsu.parsers.model.MangaPage
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.parsers.model.ParserMangaSource
import org.koitharu.kotatsu.parsers.model.SortOrder
import java.io.File
import java.util.Locale
import java.util.concurrent.TimeUnit
import okio.ByteString.Companion.toByteString

/**
 * Bounded live probe of the Russian parsers in the bundled Kotatsu library (v0.3.1 follow-up to
 * docs/SOURCE_AUDIT.md / docs/CATALOG_DEEP_AUDIT.md). Diagnostic harness only: it hits real websites and is not
 * part of the fast unit suite. Run:
 *   gradlew :parsers-bridge:testDebugUnitTest --tests "com.mangalume.reader.sources.RussianSourcesProbeTest"
 *
 * Optional environment variables:
 *   RU_PROBE_IDS=ACOMICS,MANGALIB   restrict the live probe to these ids
 *   RU_PROBE_ALL=1                   also re-probe the 16 already verified RU ids
 *   RU_PROBE_CONCURRENCY=4           parallel sources (default 4)
 *
 * The probe prints one `RU_PROBE ...` line per source and writes `<java.io.tmpdir>/mangalume-ru-sources-probe.json`.
 */
class RussianSourcesProbeTest {

    // ---------------------------------------------------------------------------------------------
    // Inventory (no network)
    // ---------------------------------------------------------------------------------------------

    @Test
    fun inventory() {
        val all = ParsersBundleImpl.sources.distinctBy { it.name }
        val ru = all.filter { isRussianLocale(it.locale) }.sortedBy { it.name }
        println("RU_INVENTORY total=${all.size} ru=${ru.size} ru_broken=${ru.count { it.isBroken }}")
        for (s in ru) {
            println("RU_INVENTORY_ITEM ${s.name}\t${s.title}\t${s.locale}\tadult=${isAdultType(s.contentType)}\tbroken=${s.isBroken}")
        }
        assertTrue("bundle has no Russian parser", ru.isNotEmpty())
    }

    // ---------------------------------------------------------------------------------------------
    // Live probe
    // ---------------------------------------------------------------------------------------------

    @Test
    fun probeCandidates() {
        val overrideState = installPublicSuffixOverride()
        val all = ParsersBundleImpl.sources.distinctBy { it.name }
        val ru = all.filter { isRussianLocale(it.locale) }
        val byId = ru.associateBy { it.name }
        val envIds = System.getenv("RU_PROBE_IDS")
            ?.split(',')?.map { it.trim().uppercase(Locale.ROOT) }?.filter { it.isNotEmpty() }.orEmpty()
        val includeVerified = System.getenv("RU_PROBE_ALL") == "1"
        val targets: List<ParserMangaSource> = when {
            envIds.isNotEmpty() -> envIds.mapNotNull { byId[it] }
            includeVerified -> ru.sortedBy { it.name }
            else -> ru.filter { it.name !in VERIFIED_RU_IDS }.sortedBy { it.name }
        }
        val concurrency = System.getenv("RU_PROBE_CONCURRENCY")?.toIntOrNull()?.coerceIn(1, 18) ?: DEFAULT_CONCURRENCY
        println("RU_PROBE start publicSuffix=$overrideState targets=${targets.size} concurrency=$concurrency: " + targets.joinToString(", ") { it.name })
        val started = System.currentTimeMillis()
        val results = arrayOfNulls<SourceProbe>(targets.size)
        runBlocking {
            val semaphore = Semaphore(concurrency)
            targets.mapIndexed { index, source ->
                launch(Dispatchers.IO) {
                    semaphore.withPermit {
                        val t0 = System.currentTimeMillis()
                        val probe = try {
                            probeSource(source, createLoaderContext(source.name))
                        } catch (c: CancellationException) {
                            throw c
                        } catch (t: Throwable) {
                            SourceProbe(source, parserClass = null, parserError = errorSummary(t))
                        }
                        results[index] = probe
                        println("RU_PROBE done ${source.name} in ${System.currentTimeMillis() - t0}ms verdict=${probe.verdict}")
                    }
                }
            }.joinAll()
        }
        val items = results.filterNotNull()
        for (item in items) println(item.summaryLine())
        val elapsedMs = System.currentTimeMillis() - started
        println("RU_PROBE finished in ${elapsedMs / 1000}s")
        println("RU_PROBE verdicts: " + items.groupingBy { it.verdict }.eachCount().toSortedMap().entries.joinToString(", ") { "${it.key}=${it.value}" })
        writeReport(items, elapsedMs, overrideState)
        assertTrue("probe produced no results", items.isNotEmpty())
    }

    private suspend fun probeSource(source: ParserMangaSource, ctx: HostLoaderContext): SourceProbe {
        val probe = SourceProbe(source = source, parserClass = null)
        val parser = try {
            ParsersBundleImpl.newParser(source, ctx)
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            probe.parserError = errorSummary(t)
            return probe
        }
        probe.parserClass = parser.javaClass.name
        probe.domain = runCatching { parser.domain }.getOrNull()
        val sorts = try {
            parser.availableSortOrders
        } catch (c: CancellationException) {
            throw c
        } catch (_: Throwable) {
            emptySet()
        }
        probe.sorts = sorts.map { it.name }
        probe.searchSupported = try {
            parser.filterCapabilities.isSearchSupported
        } catch (_: Throwable) {
            false
        }
        val popSort = pickSortOrder("popularity", false, sorts)
        val latestSort = pickSortOrder("newest", false, sorts)
        val searchSort = pickSortOrder("relevance", true, sorts)

        // 1) popular (up to 3 attempts; timeout errors only get 2 to keep the probe bounded)
        probe.popular = listCall(POPULAR_TIMEOUT_MS, maxAttempts = 3) {
            parser.getList(offset = 0, order = popSort, filter = MangaListFilter.EMPTY)
        }
        // 2) latest (single attempt: supporting signal only)
        probe.latest = listCall(POPULAR_TIMEOUT_MS, maxAttempts = 1) {
            parser.getList(offset = 0, order = latestSort, filter = MangaListFilter.EMPTY)
        }
        // 3) search "магия" (native relevance sort if available), only when the parser advertises search
        probe.search = if (probe.searchSupported) {
            listCall(SEARCH_TIMEOUT_MS, maxAttempts = 2) {
                parser.getList(offset = 0, order = searchSort, filter = MangaListFilter.EMPTY.copy(query = SEARCH_QUERY))
            }
        } else {
            CallOutcome.skipped("search not supported")
        }
        // 4) details title candidates: newest items may have no chapters yet, so try up to 4 titles until one has chapters
        val detailCandidates = buildList {
            addAll(probe.popular.value.orEmpty().take(2))
            addAll(probe.latest.value.orEmpty().take(2))
            addAll(probe.search.value.orEmpty().take(3))
        }.distinctBy { it.id }.take(4)
        if (detailCandidates.isEmpty()) return probe
        // 5) filter options (tag count) only when at least one list call worked
        val options = timedCall(OPTIONS_TIMEOUT_MS) { parser.getFilterOptions() }
        probe.filterTags = options.value?.availableTags?.size
        probe.filterError = options.error
        // 6) details + chapters
        for (candidate in detailCandidates) {
            val details = timedCallRetry(DETAILS_TIMEOUT_MS, maxAttempts = 2) { parser.getDetails(candidate) }
            probe.detailsLatencyMs += details.totalMs
            val detailed = details.value
            if (detailed == null) {
                probe.detailsError = details.error
                continue
            }
            probe.detailsOk = true
            probe.detailsTitle = detailed.title
            probe.chapterCount = detailed.chapters?.size ?: 0
            probe.detailsError = null
            if (probe.chapterCount == 0) continue
            // 7) page list for up to two chapters (some chapters are broken/empty on real sites)
            for (chapter in detailed.chapters.orEmpty().take(2)) {
                val pages = timedCallRetry(DETAILS_TIMEOUT_MS, maxAttempts = 2) { parser.getPages(chapter) }
                probe.pagesLatencyMs += pages.totalMs
                val pageList = pages.value
                if (pageList != null && pageList.isNotEmpty()) {
                    probe.pagesOk = true
                    probe.pageCount = pageList.size
                    probe.firstPageHost = runCatching { pageList.firstOrNull()?.url?.toHttpUrlOrNull()?.host }.getOrNull()
                    probe.pagesError = null
                    break
                }
                probe.pagesError = pages.error ?: "getPages returned empty list"
            }
            break
        }
        return probe
    }

    private suspend fun listCall(
        timeoutMs: Long,
        maxAttempts: Int,
        block: suspend () -> List<Manga>,
    ): CallOutcome<List<Manga>> {
        var attempt = 0
        var last = CallOutcome<List<Manga>>(status = ST_ERROR, error = "not started")
        var total = 0L
        while (attempt < maxAttempts) {
            attempt++
            val out = timedCall(timeoutMs) { block() }
            total += out.totalMs
            last = when {
                out.error != null && out.timedOut -> out.copy(status = ST_TIMEOUT, error = "timeout ${timeoutMs}ms")
                out.error != null -> out.copy(status = ST_ERROR)
                out.value.isNullOrEmpty() -> out.copy(status = ST_EMPTY, value = emptyList())
                else -> out.copy(status = ST_OK)
            }
            last.attempts = attempt
            last.totalMs = total
            if (last.status == ST_OK) break
            if (attempt >= maxAttempts) break
            // 404 / parse errors are deterministic; do not waste retries on them.
            val err = last.error.orEmpty()
            if (last.status == ST_ERROR && !isRetryable(err)) break
            // A timeout already consumed the full per-call budget: retry only once so slow sources stay bounded.
            if (last.status == ST_TIMEOUT && attempt >= 2) break
            delay(RETRY_PAUSE_MS * attempt)
        }
        return last
    }

    private fun isRetryable(error: String): Boolean {
        val lower = error.lowercase(Locale.ROOT)
        if ("status=404" in lower || "status 404" in lower || "not found" in lower) return false
        if ("parseexception" in lower || "cannot find root" in lower) return false
        if ("unsupportedoperationexception" in lower) return false
        return true
    }

    private class CallOutcome<T>(
        val value: T? = null,
        val status: String = ST_EMPTY,
        val latencyMs: Long = 0,
        var totalMs: Long = 0,
        val error: String? = null,
        val timedOut: Boolean = false,
        var attempts: Int = 0,
    ) {
        fun copy(
            value: T? = this.value,
            status: String = this.status,
            error: String? = this.error,
        ): CallOutcome<T> = CallOutcome(
            value = value, status = status, latencyMs = latencyMs, totalMs = totalMs,
            error = error, timedOut = timedOut, attempts = attempts,
        )

        companion object {
            fun <T> skipped(reason: String): CallOutcome<T> = CallOutcome(status = ST_SKIPPED, error = reason)
        }
    }

    private suspend fun <T> timedCall(timeoutMs: Long, block: suspend () -> T): CallOutcome<T> {
        val started = System.nanoTime()
        var value: T? = null
        var failure: Throwable? = null
        val completed = withTimeoutOrNull(timeoutMs) {
            try {
                value = block()
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                failure = t
            }
            true
        } != null
        val elapsed = (System.nanoTime() - started) / 1_000_000
        if (!completed) {
            return CallOutcome(latencyMs = elapsed, totalMs = elapsed, error = "timeout ${timeoutMs}ms", timedOut = true)
        }
        val err = failure
        if (err != null) {
            return CallOutcome(latencyMs = elapsed, totalMs = elapsed, error = errorSummary(err))
        }
        return CallOutcome(value = value, latencyMs = elapsed, totalMs = elapsed)
    }

    private suspend fun <T> timedCallRetry(timeoutMs: Long, maxAttempts: Int, block: suspend () -> T): CallOutcome<T> {
        var attempt = 0
        var last = CallOutcome<T>(status = ST_ERROR, error = "not started")
        var total = 0L
        while (attempt < maxAttempts) {
            attempt++
            val out = timedCall(timeoutMs) { block() }
            total += out.totalMs
            last = when {
                out.error != null && out.timedOut -> out.copy(status = ST_TIMEOUT, error = "timeout ${timeoutMs}ms")
                out.error != null -> out.copy(status = ST_ERROR)
                else -> out.copy(status = ST_OK)
            }
            last.attempts = attempt
            last.totalMs = total
            if (last.status == ST_OK || attempt >= maxAttempts) break
            if (last.status == ST_ERROR && !isRetryable(last.error.orEmpty())) break
            if (last.status == ST_TIMEOUT && attempt >= 2) break
            delay(RETRY_PAUSE_MS * attempt)
        }
        return last
    }

    // ---------------------------------------------------------------------------------------------
    // Result model / report
    // ---------------------------------------------------------------------------------------------

    private inner class SourceProbe(
        val source: ParserMangaSource,
        var parserClass: String?,
        var domain: String? = null,
        var parserError: String? = null,
        var sorts: List<String> = emptyList(),
        var searchSupported: Boolean = false,
        var popular: CallOutcome<List<Manga>> = CallOutcome(status = ST_SKIPPED),
        var latest: CallOutcome<List<Manga>> = CallOutcome(status = ST_SKIPPED),
        var search: CallOutcome<List<Manga>> = CallOutcome(status = ST_SKIPPED),
        var filterTags: Int? = null,
        var filterError: String? = null,
        var detailsOk: Boolean = false,
        var detailsTitle: String? = null,
        var chapterCount: Int = 0,
        var detailsLatencyMs: Long = 0,
        var detailsError: String? = null,
        var pagesOk: Boolean = false,
        var pageCount: Int = 0,
        var firstPageHost: String? = null,
        var pagesLatencyMs: Long = 0,
        var pagesError: String? = null,
    ) {
        val idle: Boolean
            get() = popular.status != ST_OK && latest.status != ST_OK && search.status != ST_OK

        val verdict: String
            get() {
                if (parserError != null) return "PARSER_FAIL"
                if (idle) return "FAILED"
                if (popular.status != ST_OK) {
                    val what = buildList {
                        if (latest.status == ST_OK) add("latest")
                        if (search.status == ST_OK) add("search")
                    }.joinToString("+")
                    return "PARTIAL($what)"
                }
                if (!detailsOk) return if (search.status == ST_OK) "PARTIAL(popular+search,details_fail)" else "PARTIAL(popular,search_fail,details_fail)"
                if (chapterCount <= 0) return "PARTIAL(popular,details_no_chapters)"
                if (!pagesOk) return "PARTIAL(popular+details+chapters,pages_fail)"
                return when {
                    search.status == ST_OK -> "WORKS"
                    !searchSupported -> "WORKS(no_search)"
                    else -> "WORKS(popular+details+pages,search_fail)"
                }
            }

        fun summaryLine(): String {
            val s = source
            val sb = StringBuilder()
            sb.append("RU_PROBE_ITEM ").append(s.name)
            sb.append(" title=\"").append(s.title).append('"')
            sb.append(" loc=").append(s.locale).append(" type=").append(s.contentType)
            sb.append(" adult=").append(isAdultType(s.contentType)).append(" broken=").append(s.isBroken)
            sb.append(" class=").append(parserClass?.substringAfterLast('.'))
            sb.append(" domain=").append(domain)
            sb.append(" searchSupported=").append(searchSupported)
            sb.append(" | popular=").append(line(popular))
            sb.append(" | latest=").append(line(latest))
            sb.append(" | search(").append(SEARCH_QUERY).append(")=").append(line(search))
            if (filterTags != null || filterError != null) {
                sb.append(" | filterOptions=").append(filterTags?.let { "${it}tags" } ?: "FAIL")
                if (filterError != null) sb.append("(").append(filterError).append(")")
            }
            if (!idle) {
                sb.append(" | details=").append(if (detailsOk) "OK/${chapterCount}ch/${detailsLatencyMs}ms" else "FAIL/${detailsError}")
                sb.append(" | pages=").append(
                    if (pagesOk) "OK/${pageCount}p/${firstPageHost}/${pagesLatencyMs}ms" else "FAIL/${pagesError ?: "no chapters"}"
                )
            }
            sb.append(" | verdict=").append(verdict)
            return sb.toString()
        }

        private fun line(o: CallOutcome<*>): String {
            val base = when (o.status) {
                ST_OK -> "OK/${(o.value as? List<*>)?.size ?: 0}"
                ST_EMPTY -> "EMPTY"
                else -> o.status
            }
            val suffix = if (o.status == ST_OK || o.status == ST_EMPTY) "/${o.latencyMs}ms" else "/${o.latencyMs}ms/${o.error}"
            return base + suffix + if (o.attempts > 1) "(x${o.attempts})" else ""
        }

        fun toJson(): JsonObject = buildJsonObject {
            put("id", source.name)
            put("title", source.title)
            put("locale", source.locale)
            put("contentType", source.contentType.name)
            put("isAdult", isAdultType(source.contentType))
            put("isBroken", source.isBroken)
            put("parserClass", parserClass)
            put("domain", domain)
            put("sorts", buildJsonArray { sorts.forEach { add(JsonPrimitive(it)) } })
            put("searchSupported", searchSupported)
            put("verdict", verdict)
            put("popular", callJson(popular))
            put("latest", callJson(latest))
            put("search", callJson(search))
            if (filterTags != null || filterError != null) {
                put("filterOptions", buildJsonObject {
                    put("tags", filterTags?.let { JsonPrimitive(it) } ?: JsonNull)
                    put("error", filterError?.let { JsonPrimitive(it) } ?: JsonNull)
                })
            }
            put("details", buildJsonObject {
                put("ok", detailsOk)
                put("title", detailsTitle?.let { JsonPrimitive(it) } ?: JsonNull)
                put("chapters", chapterCount)
                put("latencyMs", detailsLatencyMs)
                put("error", detailsError?.let { JsonPrimitive(it) } ?: JsonNull)
            })
            put("pages", buildJsonObject {
                put("ok", pagesOk)
                put("count", pageCount)
                put("firstPageHost", firstPageHost?.let { JsonPrimitive(it) } ?: JsonNull)
                put("latencyMs", pagesLatencyMs)
                put("error", pagesError?.let { JsonPrimitive(it) } ?: JsonNull)
            })
            if (parserError != null) put("parserError", parserError)
        }

        private fun callJson(o: CallOutcome<List<Manga>>): JsonObject = buildJsonObject {
            put("status", o.status)
            put("count", (o.value as? List<*>)?.size ?: 0)
            put("latencyMs", o.latencyMs)
            put("totalMs", o.totalMs)
            put("attempts", o.attempts)
            put("error", o.error?.let { JsonPrimitive(it) } ?: JsonNull)
        }
    }

    private fun writeReport(items: List<SourceProbe>, elapsedMs: Long, overrideState: String) {
        val root = buildJsonObject {
            put("generatedAt", java.time.Instant.now().toString())
            put("parserRevision", ParsersBundleImpl.revision)
            put("parsersVersion", ParsersBundleImpl.version)
            put("hostPublicSuffixOverride", overrideState)
            put("elapsedMs", elapsedMs)
            put("searchQuery", SEARCH_QUERY)
            put("note", "Bounded live host-JVM probe of Russian-locale Kotatsu parsers. Diagnostic only.")
            put("summary", buildJsonObject {
                put("probed", items.size)
                for ((verdict, count) in items.groupingBy { it.verdict }.eachCount().toSortedMap()) put(verdict, count)
            })
            put("items", buildJsonArray { items.forEach { add(it.toJson()) } })
        }
        val json = Json { prettyPrint = true }
        val out = File(System.getProperty("java.io.tmpdir") ?: ".", "mangalume-ru-sources-probe.json")
        out.writeText(json.encodeToString(JsonElement.serializer(), root))
        println("RU_PROBE_WRITTEN ${out.absolutePath} (${out.length()} bytes)")
    }

    // ---------------------------------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------------------------------

    private fun isAdultType(type: ContentType): Boolean =
        type == ContentType.HENTAI || type == ContentType.DOUJINSHI ||
            type == ContentType.GAME_CG || type == ContentType.ARTIST_CG

    private fun isRussianLocale(locale: String): Boolean {
        val base = locale.trim().lowercase(Locale.ROOT).replace('_', '-').substringBefore('-').trim()
        return base == "ru"
    }

    private fun pickSortOrder(requested: String?, hasQuery: Boolean, available: Set<SortOrder>): SortOrder {
        val fallback = when {
            SortOrder.POPULARITY in available -> SortOrder.POPULARITY
            SortOrder.RELEVANCE in available -> SortOrder.RELEVANCE
            else -> available.firstOrNull() ?: SortOrder.POPULARITY
        }
        return when (requested?.trim()?.lowercase(Locale.ROOT)) {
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

    private fun errorSummary(t: Throwable): String {
        val sb = StringBuilder()
        var cur: Throwable? = t
        var depth = 0
        val seen = HashSet<Throwable>()
        while (cur != null && depth < 5 && seen.add(cur)) {
            if (sb.isNotEmpty()) sb.append(" <- ")
            sb.append(cur.javaClass.simpleName)
            val msg = cur.message
            if (!msg.isNullOrBlank()) sb.append(": ").append(msg)
            cur = cur.cause
            depth++
        }
        return sb.toString().replace(WHITESPACE, " ").trim().take(220).ifEmpty { t.javaClass.simpleName }
    }

    // ---------------------------------------------------------------------------------------------
    // Loader context / OkHttp / PublicSuffix workaround (same approach as SourceAuditTest)
    // ---------------------------------------------------------------------------------------------

    private fun createLoaderContext(sourceName: String): HostLoaderContext {
        val cookieJar = InMemoryCookieJar()
        val builder = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(14, TimeUnit.SECONDS)
            .writeTimeout(12, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .cookieJar(cookieJar)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            // Same workarounds the app uses in KotatsuSourcesFacade.httpClient / newParser():
            // Referer + per-source Site-Id for api.cdnlibs.org (MangaLib / SlashLib / HentaiLib).
            .addInterceptor(RuSourceOverrides.refererInterceptor())
            .addInterceptor(RuSourceOverrides.groupleReaderQueryInterceptor())
            .addInterceptor(RuSourceOverrides.detailsResponseShim())
        RuSourceOverrides.cdnlibsSiteId(sourceName)?.let { builder.addInterceptor(RuSourceOverrides.siteIdInterceptor(it)) }
        val client = builder
            .addInterceptor { chain ->
                val request = chain.request()
                val builder = request.newBuilder()
                if (request.header("User-Agent") == null) builder.header("User-Agent", BROWSER_UA)
                chain.proceed(builder.build())
            }
            .build()
        return HostLoaderContext(
            httpClient = client,
            cookieJar = cookieJar,
            parsers = ParsersBundleImpl,
            preferredLocales = listOf(Locale.forLanguageTag("ru-RU"), Locale.ENGLISH),
        )
    }

    private class InMemoryCookieJar : CookieJar {
        private val cookies = LinkedHashMap<String, List<Cookie>>()

        @Synchronized
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            val key = url.host
            val current = this.cookies[key].orEmpty().filter { it.name !in cookies.map { c -> c.name } }
            this.cookies[key] = current + cookies
        }

        @Synchronized
        override fun loadForRequest(url: HttpUrl): List<Cookie> {
            val now = System.currentTimeMillis()
            return cookies[url.host].orEmpty().filter { it.expiresAt > now && it.matches(url) }
        }
    }

    private class HostLoaderContext(
        override val httpClient: OkHttpClient,
        override val cookieJar: CookieJar,
        override val parsers: ParsersBundle,
        private val preferredLocales: List<Locale>,
    ) : MangaLoaderContext() {

        override fun encodeBase64(data: ByteArray): String = java.util.Base64.getEncoder().encodeToString(data)

        override fun decodeBase64(data: String): ByteArray = java.util.Base64.getDecoder().decode(data)

        override fun getPreferredLocales(): List<Locale> = preferredLocales

        @Deprecated("Provide a base url")
        override suspend fun evaluateJs(script: String): String? =
            throw UnsupportedOperationException("HOST_INCONCLUSIVE: JavaScript evaluation requires Android WebView")

        override suspend fun evaluateJs(baseUrl: String, script: String, timeout: Long): String? =
            throw UnsupportedOperationException("HOST_INCONCLUSIVE: JavaScript evaluation requires Android WebView")

        override fun requestBrowserAction(parser: MangaParser, url: String): Nothing =
            throw UnsupportedOperationException("HOST_INCONCLUSIVE: browser/Cloudflare action required ($url)")

        override fun getConfig(source: MangaSource): MangaSourceConfig = HostConfig

        override fun getDefaultUserAgent(): String = BROWSER_UA

        override fun createBitmap(width: Int, height: Int): Bitmap =
            throw UnsupportedOperationException("HOST_INCONCLUSIVE: Android Bitmap is not available on host JVM")

        override fun redrawImageResponse(response: Response, redraw: (Bitmap) -> Bitmap): Response =
            throw UnsupportedOperationException("HOST_INCONCLUSIVE: Android Bitmap redraw is not available on host JVM")
    }

    private object HostConfig : MangaSourceConfig {
        override fun <T> get(key: org.koitharu.kotatsu.parsers.config.ConfigKey<T>): T = key.defaultValue
    }

    private fun installPublicSuffixOverride(): String {
        return try {
            val raw = RussianSourcesProbeTest::class.java.classLoader
                ?.getResourceAsStream(PUBLIC_SUFFIX_RESOURCE)
                ?.use { it.readBytes() }
                ?: File(projectRoot(), "parsers-bridge/src/test/resources/$PUBLIC_SUFFIX_RESOURCE").takeIf { it.isFile }?.readBytes()
                ?: return "asset-missing"
            val buffer = Buffer().write(raw)
            val rulesLength = buffer.readInt()
            val rules: ByteString = buffer.readByteString(rulesLength.toLong())
            val exceptionsLength = buffer.readInt()
            val exceptions: ByteString = buffer.readByteString(exceptionsLength.toLong())
            val listClass = Class.forName("okhttp3.internal.publicsuffix.PublicSuffixList")
            val proxy = java.lang.reflect.Proxy.newProxyInstance(listClass.classLoader, arrayOf(listClass)) { _, method, _ ->
                when (method.name) {
                    "ensureLoaded" -> Unit
                    "getBytes" -> rules
                    "getExceptionBytes" -> exceptions
                    "toString" -> "HostTestPublicSuffixList"
                    "hashCode" -> System.identityHashCode(rules)
                    "equals" -> false
                    else -> null
                }
            }
            val dbClass = Class.forName("okhttp3.internal.publicsuffix.PublicSuffixDatabase")
            val ctor = dbClass.getDeclaredConstructor(listClass)
            ctor.isAccessible = true
            val db = ctor.newInstance(proxy)
            val field = dbClass.getDeclaredField("instance")
            field.isAccessible = true
            field.set(null, db)
            "installed"
        } catch (t: Throwable) {
            "failed: ${t.javaClass.simpleName}: ${t.message}"
        }
    }

    private fun projectRoot(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            if (File(dir, "settings.gradle.kts").isFile) return dir
            dir = dir.parentFile
        }
        return File(System.getProperty("user.dir") ?: ".").absoluteFile
    }

    private companion object {
        const val PUBLIC_SUFFIX_RESOURCE = "okhttp-publicsuffix/PublicSuffixDatabase.list"
        const val BROWSER_UA =
            "Mozilla/5.0 (Linux; Android 16; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
        const val SEARCH_QUERY = "магия"
        const val DEFAULT_CONCURRENCY = 4
        const val POPULAR_TIMEOUT_MS = 20_000L
        const val SEARCH_TIMEOUT_MS = 20_000L
        const val OPTIONS_TIMEOUT_MS = 20_000L
        const val DETAILS_TIMEOUT_MS = 20_000L
        const val RETRY_PAUSE_MS = 1_200L
        val WHITESPACE = Regex("\\s+")

        const val ST_OK = "OK"
        const val ST_EMPTY = "EMPTY"
        const val ST_ERROR = "ERROR"
        const val ST_TIMEOUT = "TIMEOUT"
        const val ST_SKIPPED = "SKIPPED"

        /** Audit-verified Russian ids (VerifiedSources.OK_RU_SOURCE_IDS at v0.3.1). */
        val VERIFIED_RU_IDS = setOf(
            "COMX", "DESUME", "MANGABALL_RU", "MANGABUFF", "MANGACHAN", "MANGAPLUSPARSER_RU",
            "READMANGA_RU", "REMANGA", "SEIMANGA", "SELFMANGA", "SENKURO", "TOMILOLIB",
            "TWOKINDS_RU", "WAMANGA", "XCOMIC_RU", "ZENMANGA",
        )
    }
}
