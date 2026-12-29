@file:OptIn(DirectParsersAccess::class, ExperimentalCoroutinesApi::class)

package com.mangalume.reader.sources

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
import org.koitharu.kotatsu.parsers.model.ContentRating
import org.koitharu.kotatsu.parsers.model.ContentType
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaListFilter
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.parsers.model.ParserMangaSource
import org.koitharu.kotatsu.parsers.model.SortOrder
import java.io.File
import java.net.SocketTimeoutException
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import okio.ByteString.Companion.toByteString

/**
 * Host-JVM audit of the bundled Kotatsu parsers.
 *
 * This is a diagnostic harness, not a product test: it hits real websites. It is intentionally NOT part of the
 * normal fast unit-test suite (`testDebugUnitTest` only runs it when selected explicitly with `--tests`).
 *
 * Run the full probe (writes `<project>/source-audit-results.json`, ~4-7 minutes):
 *   gradlew :parsers-bridge:testDebugUnitTest --tests "com.mangalume.reader.sources.SourceAuditTest.auditAllSources"
 * Run the Russian deep check (merges `russianDeepCheck` into the same JSON, ~1-2 minutes):
 *   gradlew :parsers-bridge:testDebugUnitTest --tests "com.mangalume.reader.sources.SourceAuditTest.auditRussianDeepCheck"
 * Print the raw parser inventory (no network, instant):
 *   gradlew :parsers-bridge:testDebugUnitTest --tests "com.mangalume.reader.sources.SourceAuditTest.auditInventory"
 *
 * Host limitations vs a real device:
 *  - JavaScript evaluation requires Android WebView; the host loader throws HOST_INCONCLUSIVE instead.
 *  - Bitmap redraw requires android.graphics.Bitmap; not needed for list/search/details/chapters.
 *  - Browser / Cloudflare verification is unavailable on host and is also unimplemented in the Android bridge;
 *    those failures are reported as HOST_INCONCLUSIVE with the reason in the error field.
 *  - okhttp-android loads the public suffix list from Android assets, which is missing on a plain JVM. The test
 *    installs a test-only PublicSuffixDatabase backed by `src/test/resources/okhttp-publicsuffix/PublicSuffixDatabase.list`
 *    (copied from the okhttp-android AAR asset) so sources calling `topPrivateDomain()` can be probed on host too.
 */
class SourceAuditTest {

    /**
     * Re-probes a handful of sources listed in `scripts/source-audit-spot.txt` (one id per line, `#` comments allowed)
     * across several entry points. Writes `<java.io.tmpdir>/mangalume-source-audit-spot.json`; never touches the main
     * results file. Useful for retesting flaky sources (rate limits, temporary 5xx) without a 3-minute full run.
     */
    @Test
    fun auditSpotCheck() {
        val overrideState = installPublicSuffixOverride()
        println("SPOT host public-suffix override: $overrideState")
        val targetsFile = File(projectRoot(), "scripts/source-audit-spot.txt")
        assertTrue("missing $targetsFile", targetsFile.isFile)
        val ids = targetsFile.readLines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
        val ctx = createLoaderContext()
        val out = buildJsonArray {
            for (id in ids) {
                val source = ParsersBundleImpl.sources.firstOrNull { it.name == id }
                if (source == null) {
                    println("SPOT $id NOT_FOUND")
                    add(buildJsonObject { put("id", id); put("status", "NOT_FOUND") })
                    continue
                }
                val parser = try {
                    ParsersBundleImpl.newParser(source, ctx)
                } catch (t: Throwable) {
                    println("SPOT $id NEW_PARSER_FAIL ${errorSummary(t)}")
                    add(buildJsonObject { put("id", id); put("status", "NEW_PARSER_FAIL"); put("error", errorSummary(t)) })
                    continue
                }
                val available = runCatching { parser.availableSortOrders }.getOrDefault(emptySet())
                val popSort = pickPopularSort(available)
                val results = LinkedHashMap<String, ProbeResult>()
                val plans = listOf(
                    "popular" to (popSort to null),
                    "latest" to (pickLatestSort(available, popSort) to null),
                    "firstSort" to ((available.firstOrNull() ?: popSort) to null),
                    "searchOne" to ((if (SortOrder.RELEVANCE in available) SortOrder.RELEVANCE else popSort) to "one"),
                    "searchMagic" to ((if (SortOrder.RELEVANCE in available) SortOrder.RELEVANCE else popSort) to "магия"),
                )
                val searchSupported = runCatching { parser.filterCapabilities.isSearchSupported }.getOrDefault(false)
                for ((name, plan) in plans) {
                    val probe = runBlocking {
                        if (plan.second != null && !searchSupported) skipped("search not supported") else probeList(parser, plan.first, plan.second)
                    }
                    results[name] = probe
                    println("SPOT $id $name ${probe.status} n=${probe.count} ${probe.latencyMs}ms${probe.error?.let { " err=${it.take(120)}" } ?: ""}${if (probe.samples.isNotEmpty()) " sample=" + probe.samples.joinToString(" | ") else ""}")
                }
                add(buildJsonObject {
                    put("id", id)
                    put("title", source.title)
                    put("locale", source.locale)
                    put("adult", source.contentType in ADULT_TYPES)
                    put("availableSorts", stringArray(available.map { it.name }))
                    put("searchSupported", searchSupported)
                    for ((name, probe) in results) put(name, opToJson(probe))
                })
            }
        }
        val spotJson = buildJsonObject {
            put("generatedAt", nowIso())
            put("hostPublicSuffixOverride", overrideState)
            put("targetsFile", "scripts/source-audit-spot.txt")
            put("items", out)
        }
        // Merge into the main results file (preserving summary/results/russianDeepCheck) and also keep a temp copy.
        val mainFile = File(projectRoot(), OUTPUT_FILE)
        val existing = if (mainFile.isFile) runCatching { Json.parseToJsonElement(mainFile.readText()).jsonObject }.getOrNull() else null
        val root: JsonObject = if (existing != null) {
            JsonObject(existing.toMutableMap().also { it["spotCheck"] = spotJson })
        } else {
            spotJson
        }
        val json = Json { prettyPrint = true }
        mainFile.writeText(json.encodeToString(JsonElement.serializer(), root))
        val outFile = File(tempDir(), "mangalume-source-audit-spot.json")
        outFile.writeText(json.encodeToString(JsonElement.serializer(), out))
        println("SPOT_WRITTEN ${outFile.absolutePath} (merged into ${mainFile.absolutePath})")
    }

    @Test
    fun auditInventory() {
        val all = ParsersBundleImpl.sources
        val sb = StringBuilder()
        sb.appendLine("TOTAL=${all.size} BROKEN=${all.count { it.isBroken }} NON_BROKEN=${all.count { !it.isBroken }}")
        sb.appendLine("id\ttitle\tlocale\tlang\tcontentType\tadult\tbroken")
        val sorted = all.sortedWith(compareBy({ langOf(it.locale) }, { it.name }))
        for (s in sorted) {
            sb.append(s.name).append('\t')
                .append(s.title).append('\t')
                .append(s.locale).append('\t')
                .append(langOf(s.locale)).append('\t')
                .append(s.contentType.name).append('\t')
                .append(s.contentType in ADULT_TYPES).append('\t')
                .append(s.isBroken).append('\n')
        }
        val out = File(tempDir(), "mangalume-source-inventory.tsv")
        out.writeText(sb.toString())
        println("INVENTORY total=${all.size} broken=${all.count { it.isBroken }} file=$out")
        val ru = all.filter { langOf(it.locale) == "ru" && !it.isBroken }
        println("RU NON-BROKEN (${ru.size}): " + ru.joinToString(", ") { "${it.name}«${it.title}»${if (it.contentType in ADULT_TYPES) "[18+]" else ""}" })
    }

    @Test
    fun auditAllSources() {
        val overrideState = installPublicSuffixOverride()
        println("AUDIT host public-suffix override: $overrideState")
        val all = ParsersBundleImpl.sources.distinctBy { it.name }
        val broken = all.filter { it.isBroken }
        val targets = all.filter { !it.isBroken }
        println("AUDIT TOTAL=${all.size} BROKEN=${broken.size} TESTED=${targets.size} concurrency=$CONCURRENCY perSourceTimeoutMs=$PER_SOURCE_TIMEOUT_MS")

        val ctx = createLoaderContext()
        val results = arrayOfNulls<AuditItem>(targets.size)
        val done = AtomicInteger(0)
        val startedAt = System.currentTimeMillis()
        runBlocking {
            val semaphore = Semaphore(CONCURRENCY)
            targets.mapIndexed { index, source ->
                launch(Dispatchers.IO) {
                    semaphore.withPermit {
                        val item = try {
                            probeSource(source, ctx)
                        } catch (t: Throwable) {
                            AuditItem(
                                id = source.name, title = source.title, locale = source.locale, lang = langOf(source.locale),
                                contentType = source.contentType.name, isAdult = source.contentType in ADULT_TYPES,
                                status = ST_PARSER_ERROR, latencyMs = 0, error = errorSummary(t),
                            )
                        }
                        results[index] = item
                        val n = done.incrementAndGet()
                        if (n % 50 == 0 || n == targets.size) {
                            val elapsedSec = (System.currentTimeMillis() - startedAt) / 1000
                            println("AUDIT progress $n/${targets.size} (${elapsedSec}s) last=${item.id} ${item.status} n=${item.resultCount} ${item.latencyMs}ms")
                        }
                    }
                }
            }.joinAll()
        }
        val items = results.filterNotNull()
        val elapsedMs = System.currentTimeMillis() - startedAt
        val outFile = File(projectRoot(), OUTPUT_FILE)
        // Keep previously computed `russianDeepCheck` / `spotCheck` sections when re-running the catalogue probe.
        val existingSections = if (outFile.isFile) {
            runCatching { Json.parseToJsonElement(outFile.readText()).jsonObject }.getOrNull()
        } else {
            null
        }
        val root = buildRootJson(items, all.size, broken.size, overrideState, elapsedMs, existingSections)
        val json = Json { prettyPrint = true }
        outFile.writeText(json.encodeToString(JsonElement.serializer(), root))
        println("AUDIT_WRITTEN ${outFile.absolutePath} (${outFile.length()} bytes, ${elapsedMs / 1000}s)")
        printSummary(items, all.size, broken.size)
        assertTrue("probe produced no results", items.isNotEmpty())
    }

    @Test
    fun auditRussianDeepCheck() {
        val overrideState = installPublicSuffixOverride()
        println("RU_DEEP host public-suffix override: $overrideState")
        val all = ParsersBundleImpl.sources.distinctBy { it.name }
        val candidates = all.filter { !it.isBroken && isRussianCandidate(it) }
        println("RU_DEEP candidates=${candidates.size}: " + candidates.joinToString(", ") { it.name })

        val ctx = createLoaderContext()
        val startedAt = System.currentTimeMillis()
        val slots = arrayOfNulls<DeepSlot>(candidates.size)
        runBlocking {
            val semaphore = Semaphore(6)
            candidates.mapIndexed { index, source ->
                launch(Dispatchers.IO) {
                    semaphore.withPermit {
                        slots[index] = deepProbe(source, ctx)
                    }
                }
            }.joinAll()
        }
        val probed = slots.filterNotNull()
        // Details + pages check for the top ~12 working non-adult candidates (then adult ones only if needed).
        val topIds = probed
            .filter { it.popular.status == ST_OK }
            .sortedWith(
                compareBy<DeepSlot>(
                    { if (it.source.contentType in ADULT_TYPES) 1 else 0 },
                    { -it.popular.count },
                    { it.popular.latencyMs },
                )
            )
            .take(TOP_DETAILS_COUNT)
            .map { it.source.name }
            .toSet()
        // Details + chapters + pages for the top candidates, sequentially (small, slow calls; no rush).
        runBlocking {
            for (slot in probed) {
                if (slot.source.name in topIds) {
                    slot.detail = try {
                        probeDetailsAndPages(slot)
                    } catch (t: Throwable) {
                        DetailResult(false, 0, 0, errorSummary(t))
                    }
                    val d = slot.detail
                    println("RU_DEEP_DETAIL ${slot.source.name} details=${if (d?.ok == true) "OK/${d.chapters}ch" else "FAIL"} pages=${if (d?.pagesOk == true) "OK/${d.pagesCount}" else "FAIL"} err=${d?.error ?: d?.pagesError}")
                }
            }
        }
        val elapsedMs = System.currentTimeMillis() - startedAt
        val itemsJson = buildJsonArray {
            val ordered = probed.sortedWith(
                compareBy<DeepSlot>({ if (it.popular.status == ST_OK) 0 else 1 }, { -it.popular.count }, { it.source.name })
            )
            for (slot in ordered) {
                val detail = if (slot.source.name in topIds) slot.detail else null
                add(deepItemToJson(slot, detail))
            }
        }
        val verdicts = probed.groupingBy { it.verdict() }.eachCount()
        val works = probed.filter { it.verdict() == "WORKS" }.map { it.source.name }
        val partial = probed.filter { it.verdict() == "PARTIAL" }.map { it.source.name }
        val inconclusive = probed.filter { it.verdict() == "HOST_INCONCLUSIVE" }.map { it.source.name }
        val failed = probed.filter { it.verdict() == "FAILED" }.map { it.source.name }
        val ruDeep = buildJsonObject {
            put("generatedAt", nowIso())
            put("hostPublicSuffixOverride", overrideState)
            put("candidateCount", probed.size)
            put("elapsedMs", elapsedMs)
            put("verdicts", buildJsonObject { for ((k, v) in verdicts.toSortedMap()) put(k, v) })
            put("worksIds", stringArray(works.sorted()))
            put("partialIds", stringArray(partial.sorted()))
            put("hostInconclusiveIds", stringArray(inconclusive.sorted()))
            put("failedIds", stringArray(failed.sorted()))
            put("topDetailsChecked", stringArray(topIds.sorted()))
            put("items", itemsJson)
        }
        val outFile = File(projectRoot(), OUTPUT_FILE)
        val json = Json { prettyPrint = true }
        val existing = if (outFile.isFile) runCatching { Json.parseToJsonElement(outFile.readText()).jsonObject }.getOrNull() else null
        val root: JsonObject = if (existing != null) {
            JsonObject(existing.toMutableMap().also { it["russianDeepCheck"] = ruDeep })
        } else {
            buildJsonObject {
                put("generatedAt", nowIso())
                put("note", "Run auditAllSources first to populate results/summary")
                put("russianDeepCheck", ruDeep)
            }
        }
        outFile.writeText(json.encodeToString(JsonElement.serializer(), root))
        println("RU_DEEP_WRITTEN ${outFile.absolutePath} ($elapsedMs ms)")
        println("RU_DEEP verdicts=$verdicts")
        println("RU_DEEP WORKS(${works.size}): ${works.sorted().joinToString(", ")}")
        println("RU_DEEP PARTIAL(${partial.size}): ${partial.sorted().joinToString(", ")}")
        println("RU_DEEP HOST_INCONCLUSIVE(${inconclusive.size}): ${inconclusive.sorted().joinToString(", ")}")
        println("RU_DEEP FAILED(${failed.size}): ${failed.sorted().joinToString(", ")}")
        for (slot in probed) {
            val p = slot.popular
            val d = slot.detail
            println(
                "RU_DEEP_ITEM ${slot.source.name} verdict=${slot.verdict()} popular=${p.status}/${p.count}/${p.latencyMs}ms" +
                    " latest=${slot.latest.status}/${slot.latest.count}" +
                    " magic=${slot.searchMagic.status}/${slot.searchMagic.count}" +
                    " love=${slot.searchLove.status}/${slot.searchLove.count}" +
                    (if (d != null) " details=${if (d.ok) "OK/${d.chapters}ch" else "FAIL"} pages=${if (d.pagesOk) "OK/${d.pagesCount}" else "FAIL"}" else "")
            )
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Probing
    // ---------------------------------------------------------------------------------------------

    private suspend fun probeSource(source: ParserMangaSource, ctx: HostLoaderContext): AuditItem {
        val isAdult = source.contentType in ADULT_TYPES
        val base = { status: String, latency: Long, err: String?, http: Int? ->
            AuditItem(
                id = source.name, title = source.title, locale = source.locale, lang = langOf(source.locale),
                contentType = source.contentType.name, isAdult = isAdult, status = status, httpStatus = http,
                latencyMs = latency, error = err,
            )
        }
        val parser = try {
            ParsersBundleImpl.newParser(source, ctx)
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            val (status, http) = classifyError(t)
            return base(status, 0, errorSummary(t), http)
        }
        val available = try {
            parser.availableSortOrders
        } catch (c: CancellationException) {
            throw c
        } catch (_: Throwable) {
            emptySet()
        }
        val sort = pickPopularSort(available)
        val probe = probeList(parser, sort, query = null)
        return base(probe.status, probe.latencyMs, probe.error, probe.httpStatus).copy(
            resultCount = probe.count,
            adultCount = probe.adultCount,
            withCover = probe.withCover,
            withLargeCover = probe.withLargeCover,
            sortOrder = sort.name,
            samples = probe.samples,
        )
    }

    private suspend fun probeList(parser: MangaParser, sort: SortOrder, query: String?): ProbeResult {
        val filter = if (query == null) MangaListFilter.EMPTY else MangaListFilter.EMPTY.copy(query = query)
        val started = System.nanoTime()
        var list: List<Manga>? = null
        var failure: Throwable? = null
        val completed = withTimeoutOrNull(PER_SOURCE_TIMEOUT_MS) {
            try {
                list = parser.getList(offset = 0, order = sort, filter = filter)
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                failure = t
            }
            true
        } != null
        val elapsed = (System.nanoTime() - started) / 1_000_000
        if (!completed) {
            return ProbeResult(status = ST_TIMEOUT, latencyMs = elapsed, error = "per-source timeout ${PER_SOURCE_TIMEOUT_MS}ms", sortOrder = sort.name)
        }
        val error = failure
        if (error != null) {
            val (status, http) = classifyError(error)
            return ProbeResult(
                status = status, httpStatus = http, latencyMs = elapsed,
                error = errorSummary(error), sortOrder = sort.name,
            )
        }
        val mangas = list.orEmpty()
        return ProbeResult(
            status = if (mangas.isEmpty()) ST_EMPTY else ST_OK,
            latencyMs = elapsed,
            count = mangas.size,
            adultCount = mangas.count { it.contentRating == ContentRating.ADULT },
            withCover = mangas.count { !it.coverUrl.isNullOrBlank() },
            withLargeCover = mangas.count { !it.largeCoverUrl.isNullOrBlank() },
            samples = mangas.take(2).map { it.title.trim().take(100) },
            titles = mangas,
            sortOrder = sort.name,
        )
    }

    private class DeepSlot(
        val source: ParserMangaSource,
        val parser: MangaParser?,
        val parserError: String?,
        val searchSupported: Boolean,
        val popular: ProbeResult,
        val latest: ProbeResult,
        val searchMagic: ProbeResult,
        val searchLove: ProbeResult,
    ) {
        var detail: DetailResult? = null

        fun verdict(): String {
            if (popular.status == ST_OK) return "WORKS"
            if (latest.status == ST_OK || searchMagic.status == ST_OK || searchLove.status == ST_OK) return "PARTIAL"
            val all = listOf(popular, latest, searchMagic, searchLove)
            if (all.any { it.status == ST_HOST_INCONCLUSIVE } || parser == null) return "HOST_INCONCLUSIVE"
            return "FAILED"
        }
    }

    private class DetailResult(
        val ok: Boolean,
        val chapters: Int,
        val latencyMs: Long,
        val error: String?,
        val pagesOk: Boolean = false,
        val pagesCount: Int = 0,
        val firstPageNonEmpty: Boolean = false,
        val firstPageHost: String? = null,
        val pagesLatencyMs: Long = 0,
        val pagesError: String? = null,
    )

    private suspend fun deepProbe(source: ParserMangaSource, ctx: HostLoaderContext): DeepSlot {
        val parser = try {
            ParsersBundleImpl.newParser(source, ctx)
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            val failed = ProbeResult(status = classifyError(t).first, latencyMs = 0, error = errorSummary(t))
            return DeepSlot(source, null, errorSummary(t), false, failed, failed, failed, failed)
        }
        val available = try {
            parser.availableSortOrders
        } catch (c: CancellationException) {
            throw c
        } catch (_: Throwable) {
            emptySet()
        }
        val popSort = pickPopularSort(available)
        val popular = probeList(parser, popSort, null)
        val latestSort = pickLatestSort(available, popSort)
        val latest = probeList(parser, latestSort, null)
        val searchSupported = try {
            parser.filterCapabilities.isSearchSupported
        } catch (_: Throwable) {
            false
        }
        val searchSort = when {
            SortOrder.RELEVANCE in available -> SortOrder.RELEVANCE
            SortOrder.POPULARITY in available -> SortOrder.POPULARITY
            else -> popSort
        }
        val magic = if (searchSupported) probeList(parser, searchSort, "магия") else skipped("search not supported")
        val love = if (searchSupported) probeList(parser, searchSort, "любовь") else skipped("search not supported")
        return DeepSlot(source, parser, null, searchSupported, popular, latest, magic, love)
    }

    private fun skipped(reason: String) = ProbeResult(status = "SKIPPED", error = reason)

    private suspend fun probeDetailsAndPages(slot: DeepSlot): DetailResult {
        val parser = slot.parser ?: return DetailResult(false, 0, 0, slot.parserError)
        val first = slot.popular.titles.firstOrNull()
            ?: slot.latest.titles.firstOrNull()
            ?: return DetailResult(false, 0, 0, "no manga to fetch details for")
        val started = System.nanoTime()
        var details: Manga? = null
        var failure: Throwable? = null
        val completed = withTimeoutOrNull(DETAIL_TIMEOUT_MS) {
            try {
                details = parser.getDetails(first)
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                failure = t
            }
            true
        } != null
        val elapsed = (System.nanoTime() - started) / 1_000_000
        if (!completed) return DetailResult(false, 0, elapsed, "details timeout ${DETAIL_TIMEOUT_MS}ms")
        val err = failure
        if (err != null) return DetailResult(false, 0, elapsed, errorSummary(err))
        val manga = details ?: return DetailResult(false, 0, elapsed, "details returned null")
        val chapters = manga.chapters.orEmpty()
        if (chapters.isEmpty()) return DetailResult(true, 0, elapsed, "details ok but no chapters")

        val chapter = chapters.first()
        val pagesStarted = System.nanoTime()
        var pages: List<org.koitharu.kotatsu.parsers.model.MangaPage>? = null
        var pagesFailure: Throwable? = null
        val pagesCompleted = withTimeoutOrNull(DETAIL_TIMEOUT_MS) {
            try {
                pages = parser.getPages(chapter)
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                pagesFailure = t
            }
            true
        } != null
        val pagesElapsed = (System.nanoTime() - pagesStarted) / 1_000_000
        if (!pagesCompleted) {
            return DetailResult(true, chapters.size, elapsed, null, pagesOk = false, pagesLatencyMs = pagesElapsed, pagesError = "pages timeout ${DETAIL_TIMEOUT_MS}ms")
        }
        val pErr = pagesFailure
        if (pErr != null) {
            return DetailResult(true, chapters.size, elapsed, null, pagesOk = false, pagesLatencyMs = pagesElapsed, pagesError = errorSummary(pErr))
        }
        val list = pages.orEmpty()
        val firstUrl = list.firstOrNull()?.url.orEmpty()
        val host = runCatching { firstUrl.toHttpUrlOrNull()?.host }.getOrNull()
        return DetailResult(
            ok = true, chapters = chapters.size, latencyMs = elapsed, error = null,
            pagesOk = list.isNotEmpty() && firstUrl.isNotBlank(), pagesCount = list.size,
            firstPageNonEmpty = firstUrl.isNotBlank(), firstPageHost = host,
            pagesLatencyMs = pagesElapsed, pagesError = if (list.isEmpty()) "getPages returned empty list" else null,
        )
    }

    // ---------------------------------------------------------------------------------------------
    // JSON
    // ---------------------------------------------------------------------------------------------

    private fun buildRootJson(
        items: List<AuditItem>,
        total: Int,
        broken: Int,
        overrideState: String,
        elapsedMs: Long,
        existingSections: JsonObject?,
    ): JsonObject {
        val byStatus = items.groupingBy { it.status }.eachCount().toSortedMap()
        val langs = LinkedHashMap<String, MutableList<AuditItem>>()
        for (lang in KNOWN_LANGS + "other") langs[lang] = ArrayList()
        for (item in items) langs.getOrPut(item.lang) { ArrayList() }.add(item)
        val byLanguage = buildJsonObject {
            for ((lang, list) in langs) {
                val statuses = list.groupingBy { it.status }.eachCount()
                val okLatencies = list.filter { it.status == ST_OK }.map { it.latencyMs }.sorted()
                put(lang, buildJsonObject {
                    put("total", list.size)
                    put("ok", statuses[ST_OK] ?: 0)
                    put("empty", statuses[ST_EMPTY] ?: 0)
                    put("http4xx", statuses[ST_HTTP_4XX] ?: 0)
                    put("http5xx", statuses[ST_HTTP_5XX] ?: 0)
                    put("timeout", statuses[ST_TIMEOUT] ?: 0)
                    put("network", statuses[ST_NETWORK] ?: 0)
                    put("parserError", statuses[ST_PARSER_ERROR] ?: 0)
                    put("hostInconclusive", statuses[ST_HOST_INCONCLUSIVE] ?: 0)
                    put("adult", list.count { it.isAdult })
                    put("okMedianLatencyMs", if (okLatencies.isEmpty()) 0 else okLatencies[okLatencies.size / 2])
                })
            }
        }
        return buildJsonObject {
            put("generatedAt", nowIso())
            put("probe", buildJsonObject {
                put("kind", "host-jvm")
                put("parserRevision", ParsersBundleImpl.revision)
                put("parsersVersion", ParsersBundleImpl.version)
                put("concurrency", CONCURRENCY)
                put("perSourceTimeoutMs", PER_SOURCE_TIMEOUT_MS)
                put("connectTimeoutMs", 10_000)
                put("readTimeoutMs", 12_000)
                put("callTimeoutMs", 15_000)
                put("elapsedMs", elapsedMs)
                put("hostPublicSuffixOverride", overrideState)
                put("note", "Host JVM probe. HOST_INCONCLUSIVE = needs Android WebView/Bitmap/browser; verify on device. See docs/SOURCE_AUDIT.md.")
            })
            put("summary", buildJsonObject {
                put("total", total)
                put("broken", broken)
                put("tested", items.size)
                put("ok", items.count { it.status == ST_OK })
                put("empty", items.count { it.status == ST_EMPTY })
                put("http4xx", items.count { it.status == ST_HTTP_4XX })
                put("http5xx", items.count { it.status == ST_HTTP_5XX })
                put("timeout", items.count { it.status == ST_TIMEOUT })
                put("network", items.count { it.status == ST_NETWORK })
                put("parserError", items.count { it.status == ST_PARSER_ERROR })
                put("hostInconclusive", items.count { it.status == ST_HOST_INCONCLUSIVE })
                put("byStatus", buildJsonObject { for ((k, v) in byStatus) put(k, v) })
                put("byLanguage", byLanguage)
            })
            put("results", buildJsonArray { for (item in items) add(itemToJson(item)) })
            existingSections?.get("russianDeepCheck")?.let { put("russianDeepCheck", it) }
            existingSections?.get("spotCheck")?.let { put("spotCheck", it) }
        }
    }

    private fun itemToJson(item: AuditItem): JsonObject = buildJsonObject {
        put("id", item.id)
        put("title", item.title)
        put("locale", item.locale)
        put("lang", item.lang)
        put("contentType", item.contentType)
        put("isAdult", item.isAdult)
        put("status", item.status)
        put("httpStatus", item.httpStatus?.let { JsonPrimitive(it) } ?: JsonNull)
        put("latencyMs", item.latencyMs)
        put("resultCount", item.resultCount)
        put("adultCount", item.adultCount)
        put("withCover", item.withCover)
        put("withLargeCover", item.withLargeCover)
        put("coverUrlNonNull", item.withCover > 0)
        put("largeCoverUrlNonNull", item.withLargeCover > 0)
        put("sortOrder", item.sortOrder?.let { JsonPrimitive(it) } ?: JsonNull)
        put("samples", stringArray(item.samples))
        put("error", item.error?.let { JsonPrimitive(it) } ?: JsonNull)
    }

    private fun opToJson(p: ProbeResult): JsonObject = buildJsonObject {
        put("status", p.status)
        put("count", p.count)
        put("latencyMs", p.latencyMs)
        put("sortOrder", p.sortOrder?.let { JsonPrimitive(it) } ?: JsonNull)
        put("samples", stringArray(p.samples))
        put("error", p.error?.let { JsonPrimitive(it) } ?: JsonNull)
    }

    private fun deepItemToJson(slot: DeepSlot, detail: DetailResult?): JsonObject = buildJsonObject {
        put("id", slot.source.name)
        put("title", slot.source.title)
        put("locale", slot.source.locale)
        put("lang", langOf(slot.source.locale))
        put("contentType", slot.source.contentType.name)
        put("isAdult", slot.source.contentType in ADULT_TYPES)
        put("verdict", slot.verdict())
        put("searchSupported", slot.searchSupported)
        put("popular", opToJson(slot.popular))
        put("latest", opToJson(slot.latest))
        put("searchMagic", opToJson(slot.searchMagic))
        put("searchLove", opToJson(slot.searchLove))
        put("details", buildJsonObject {
            put("checked", detail != null)
            put("ok", detail?.ok ?: false)
            put("chapters", detail?.chapters ?: 0)
            put("latencyMs", detail?.latencyMs ?: 0)
            put("error", detail?.error?.let { JsonPrimitive(it) } ?: JsonNull)
        })
        put("pages", buildJsonObject {
            put("checked", detail != null)
            put("ok", detail?.pagesOk ?: false)
            put("pages", detail?.pagesCount ?: 0)
            put("firstPageNonEmpty", detail?.firstPageNonEmpty ?: false)
            put("firstPageHost", detail?.firstPageHost?.let { JsonPrimitive(it) } ?: JsonNull)
            put("latencyMs", detail?.pagesLatencyMs ?: 0)
            put("error", detail?.pagesError?.let { JsonPrimitive(it) } ?: JsonNull)
        })
    }

    private fun stringArray(values: List<String>): JsonArray = buildJsonArray {
        for (v in values) add(JsonPrimitive(v))
    }

    private fun printSummary(items: List<AuditItem>, total: Int, broken: Int) {
        val byStatus = items.groupingBy { it.status }.eachCount()
        println("AUDIT_SUMMARY total=$total broken=$broken tested=${items.size}")
        println("AUDIT_SUMMARY byStatus=" + byStatus.toSortedMap().entries.joinToString(", ") { "${it.key}=${it.value}" })
        for (lang in KNOWN_LANGS + "other") {
            val list = items.filter { it.lang == lang }
            if (list.isEmpty()) continue
            val st = list.groupingBy { it.status }.eachCount()
            println(
                "AUDIT_LOCALE $lang total=${list.size} ok=${st[ST_OK] ?: 0} empty=${st[ST_EMPTY] ?: 0}" +
                    " 4xx=${st[ST_HTTP_4XX] ?: 0} 5xx=${st[ST_HTTP_5XX] ?: 0} timeout=${st[ST_TIMEOUT] ?: 0}" +
                    " network=${st[ST_NETWORK] ?: 0} parser=${st[ST_PARSER_ERROR] ?: 0} inconclusive=${st[ST_HOST_INCONCLUSIVE] ?: 0}"
            )
        }
        val topOk = items.filter { it.status == ST_OK }.sortedWith(compareBy({ it.lang != "ru" }, { -it.resultCount }, { it.latencyMs })).take(30)
        for (i in topOk) {
            println("AUDIT_TOP ${i.id} lang=${i.lang} adult=${i.isAdult} n=${i.resultCount} adultTitles=${i.adultCount} ${i.latencyMs}ms samples=${i.samples.joinToString(" | ")}")
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Classification
    // ---------------------------------------------------------------------------------------------

    private fun pickPopularSort(available: Set<SortOrder>): SortOrder =
        PREFERRED_SORTS.firstOrNull { it in available } ?: available.firstOrNull() ?: SortOrder.POPULARITY

    private fun pickLatestSort(available: Set<SortOrder>, avoid: SortOrder?): SortOrder =
        LATEST_SORTS.firstOrNull { it in available && it != avoid }
            ?: LATEST_SORTS.firstOrNull { it in available }
            ?: available.firstOrNull()
            ?: SortOrder.UPDATED

    private fun classifyError(t: Throwable): Pair<String, Int?> {
        val msg = fullMessage(t)
        val lower = msg.lowercase(Locale.ROOT)
        val statuses = collectHttpStatuses(t)
        val hostOnly = listOf(
            "publicsuffixdatabase",
            "webview request interception is not available",
            "webview url capture is not available",
            "browser is not available",
            "host_inconclusive",
            "requires android webview",
        )
        if (hostOnly.any { it in lower }) return ST_HOST_INCONCLUSIVE to null
        if (isTimeout(t, lower)) return ST_TIMEOUT to null
        if (t is org.koitharu.kotatsu.parsers.exception.TooManyRequestExceptions) return ST_HTTP_4XX to 429
        val http4xx = statuses.firstOrNull { it in 400..499 }
        if (http4xx != null) return ST_HTTP_4XX to http4xx
        val http5xx = statuses.firstOrNull { it in 500..599 }
        if (http5xx != null) return ST_HTTP_5XX to http5xx
        if (hasCause<org.koitharu.kotatsu.parsers.exception.ParseException>(t) ||
            hasCause<org.json.JSONException>(t) ||
            hasCause<kotlinx.serialization.SerializationException>(t)
        ) {
            return ST_PARSER_ERROR to null
        }
        if (isNetwork(t, lower)) return ST_NETWORK to null
        return ST_PARSER_ERROR to null
    }

    private fun isTimeout(t: Throwable, lower: String): Boolean {
        var cur: Throwable? = t
        var depth = 0
        while (cur != null && depth < 8) {
            if (cur is SocketTimeoutException) return true
            val m = cur.message?.lowercase(Locale.ROOT).orEmpty()
            if ("timed out" in m || "timeout" in m) return true
            cur = cur.cause?.takeIf { it !== cur }
            depth++
        }
        return "timed out" in lower && "timeout" in lower && t !is java.io.IOException
    }

    private fun isNetwork(t: Throwable, lower: String): Boolean {
        var cur: Throwable? = t
        var depth = 0
        while (cur != null && depth < 8) {
            when (cur) {
                is java.net.UnknownHostException,
                is java.net.ConnectException,
                is java.net.NoRouteToHostException,
                is java.net.PortUnreachableException,
                is java.net.SocketException,
                is javax.net.ssl.SSLException,
                -> return true
            }
            if (cur is java.io.IOException && cur !is org.koitharu.kotatsu.parsers.exception.TooManyRequestExceptions) {
                val m = cur.message?.lowercase(Locale.ROOT).orEmpty()
                val parseMarkers = listOf("json", "parse", "malformed", "deserialize", "decode", "unexpected char")
                if (parseMarkers.none { it in m } || listOf("ended", "eof", "stream", "connection").any { it in m }) {
                    return true
                }
            }
            cur = cur.cause?.takeIf { it !== cur }
            depth++
        }
        val markers = listOf(
            "unable to resolve host", "failed to connect", "connection refused", "connection reset", "connectexception",
            "unknownhostexception", "sslhandshake", "certificate", "pkix", "no route to host", "network is unreachable",
            "software caused connection abort", "unexpected end of stream", "econnrefused", "econnreset", "enotfound",
            "unable to resolve", "failed to connect to",
        )
        return markers.any { it in lower }
    }

    private inline fun <reified T : Throwable> hasCause(t: Throwable): Boolean {
        var cur: Throwable? = t
        var depth = 0
        while (cur != null && depth < 8) {
            if (cur is T) return true
            cur = cur.cause?.takeIf { it !== cur }
            depth++
        }
        return false
    }

    private fun collectHttpStatuses(t: Throwable): List<Int> {
        val out = ArrayList<Int>()
        var cur: Throwable? = t
        var depth = 0
        while (cur != null && depth < 8) {
            try {
                val m = cur.javaClass.methods.firstOrNull { it.name == "getStatusCode" && it.parameterCount == 0 }
                if (m != null) {
                    val v = m.invoke(cur)
                    if (v is Int && v > 0) out += v
                }
            } catch (_: Throwable) {
            }
            val msg = cur.message.orEmpty()
            STATUS_REGEX.findAll(msg).forEach { match -> match.groupValues[1].toIntOrNull()?.let { out += it } }
            cur = cur.cause?.takeIf { it !== cur }
            depth++
        }
        return out
    }

    private fun fullMessage(t: Throwable): String = buildString {
        var cur: Throwable? = t
        var depth = 0
        val seen = HashSet<Throwable>()
        while (cur != null && depth < 5 && seen.add(cur)) {
            if (isNotEmpty()) append(" <- ")
            append(cur.javaClass.simpleName)
            val msg = cur.message
            if (!msg.isNullOrBlank()) append(": ").append(msg)
            cur = cur.cause
            depth++
        }
    }

    private fun errorSummary(t: Throwable): String =
        fullMessage(t).replace(WHITESPACE, " ").trim().take(ERROR_MAX_LEN).ifEmpty { t.javaClass.simpleName }

    // ---------------------------------------------------------------------------------------------
    // Loader context / OkHttp
    // ---------------------------------------------------------------------------------------------

    private fun createLoaderContext(): HostLoaderContext {
        val cookieJar = InMemoryCookieJar()
        val client = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .writeTimeout(12, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.SECONDS)
            .cookieJar(cookieJar)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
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

    // ---------------------------------------------------------------------------------------------
    // Host-only OkHttp public suffix workaround
    // ---------------------------------------------------------------------------------------------

    private fun installPublicSuffixOverride(): String {
        return try {
            val raw = SourceAuditTest::class.java.classLoader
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

    // ---------------------------------------------------------------------------------------------
    // Helpers / data
    // ---------------------------------------------------------------------------------------------

    private data class AuditItem(
        val id: String,
        val title: String,
        val locale: String,
        val lang: String,
        val contentType: String,
        val isAdult: Boolean,
        val status: String,
        val httpStatus: Int? = null,
        val latencyMs: Long = 0,
        val resultCount: Int = 0,
        val adultCount: Int = 0,
        val withCover: Int = 0,
        val withLargeCover: Int = 0,
        val sortOrder: String? = null,
        val samples: List<String> = emptyList(),
        val error: String? = null,
    )

    private data class ProbeResult(
        val status: String,
        val httpStatus: Int? = null,
        val latencyMs: Long = 0,
        val count: Int = 0,
        val adultCount: Int = 0,
        val withCover: Int = 0,
        val withLargeCover: Int = 0,
        val samples: List<String> = emptyList(),
        val error: String? = null,
        val titles: List<Manga> = emptyList(),
        val sortOrder: String? = null,
    )

    private fun isRussianCandidate(source: ParserMangaSource): Boolean {
        if (langOf(source.locale) == "ru") return true
        val hay = (source.name + " " + source.title).uppercase(Locale.ROOT)
        return RU_KEYWORDS.any { it in hay }
    }

    private fun langOf(locale: String): String {
        val base = locale.trim().lowercase(Locale.ROOT).replace('_', '-').substringBefore('-').trim()
        return if (base in KNOWN_LANGS) base else "other"
    }

    private fun tempDir(): File = File(System.getProperty("java.io.tmpdir") ?: ".").absoluteFile

    private fun projectRoot(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            if (File(dir, "settings.gradle.kts").isFile) return dir
            dir = dir.parentFile
        }
        return File(System.getProperty("user.dir") ?: ".").absoluteFile
    }

    private fun nowIso(): String = java.time.Instant.now().toString()

    private companion object {
        const val OUTPUT_FILE = "source-audit-results.json"
        const val PUBLIC_SUFFIX_RESOURCE = "okhttp-publicsuffix/PublicSuffixDatabase.list"
        const val BROWSER_UA =
            "Mozilla/5.0 (Linux; Android 16; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
        const val CONCURRENCY = 12
        const val PER_SOURCE_TIMEOUT_MS = 14_500L
        const val DETAIL_TIMEOUT_MS = 20_000L
        const val TOP_DETAILS_COUNT = 12
        const val ERROR_MAX_LEN = 140

        const val ST_OK = "OK"
        const val ST_EMPTY = "EMPTY"
        const val ST_HTTP_4XX = "HTTP_4xx"
        const val ST_HTTP_5XX = "HTTP_5xx"
        const val ST_TIMEOUT = "TIMEOUT"
        const val ST_NETWORK = "NETWORK"
        const val ST_PARSER_ERROR = "PARSER_ERROR"
        const val ST_HOST_INCONCLUSIVE = "HOST_INCONCLUSIVE"

        val KNOWN_LANGS = listOf("ru", "en", "ja", "ko", "zh", "es", "pt", "fr", "id", "tr", "ar")

        val ADULT_TYPES = setOf(ContentType.HENTAI, ContentType.DOUJINSHI, ContentType.GAME_CG, ContentType.ARTIST_CG)

        val PREFERRED_SORTS = listOf(
            SortOrder.POPULARITY,
            SortOrder.POPULARITY_WEEK,
            SortOrder.POPULARITY_MONTH,
            SortOrder.POPULARITY_TODAY,
            SortOrder.UPDATED,
        )

        val LATEST_SORTS = listOf(
            SortOrder.UPDATED,
            SortOrder.NEWEST,
            SortOrder.ADDED,
            SortOrder.POPULARITY_WEEK,
            SortOrder.POPULARITY_MONTH,
            SortOrder.POPULARITY,
        )

        val RU_KEYWORDS = listOf(
            "SEIMANG", "READMANG", "REMANG", "MANGALIB", "WAMANG", "MANGABUFF", "MANGACHAN", "SELFMANG",
            "USAGI", "ACOMICS", "MANGAPOISK", "MANGALOVER", "DESUME", "ZENMANG", "MINTMANG", "RULIB",
            "HENTAILIB", "ALLHENTAI", "HENTAI_CHAN", "HENTAICHAN", "RANOBE", "MANGATED", "YAOI_CHAN",
            "HEN_CHAN", "MANGAWTF", "TWOKINDS", "SENKURO", "NUDEMOON", "COMX", "СЕЙМАНГ", "СЕЙМАНГА",
            "РИДМАНГА", "РЕМАНГА", "МАНГАЛИБ", "МАНГАЧАН", "МАНГАБУФФ", "ЮЗАГИ", "АКОМИКС",
        )

        val STATUS_REGEX = Regex("(?i)status\\s*[=:]\\s*(\\d{3})")
        val WHITESPACE = Regex("\\s+")
    }
}
