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
import org.koitharu.kotatsu.parsers.core.PagedMangaParser
import org.koitharu.kotatsu.parsers.core.ParsersBundleImpl
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaListFilter
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.parsers.model.MangaTag
import org.koitharu.kotatsu.parsers.model.ParserMangaSource
import org.koitharu.kotatsu.parsers.model.SortOrder
import java.io.File
import java.net.SocketTimeoutException
import java.util.Locale
import java.util.concurrent.TimeUnit
import okio.ByteString.Companion.toByteString

/**
 * Live deep-catalog audit for the Russian sources (v0.3.0): catalog depth, real page sizes, offset semantics,
 * tag availability and tag-filter depth. Writes/merges `catalog-deep-audit.json` in the project root.
 *
 * Diagnostic harness only (hits real websites; not part of the fast unit suite). Run:
 *   gradlew :parsers-bridge:testDebugUnitTest --tests "com.mangalume.reader.sources.CatalogDeepAuditTest.probeCapabilitiesAndTags"
 *   gradlew :parsers-bridge:testDebugUnitTest --tests "com.mangalume.reader.sources.CatalogDeepAuditTest.probeCatalogDepth"
 *   gradlew :parsers-bridge:testDebugUnitTest --tests "com.mangalume.reader.sources.CatalogDeepAuditTest.probeBridgePaging"
 *
 * Optional environment variables:
 *   CATALOG_AUDIT_SOURCES   comma-separated source ids to restrict the run (e.g. "SEIMANGA,MANGACHAN")
 *   CATALOG_AUDIT_MAX_PAGES deep catalog page cap per ordering (default 80)
 */
class CatalogDeepAuditTest {

    @Test
    fun probeCapabilitiesAndTags() {
        val overrideState = installPublicSuffixOverride()
        println("DEEP_AUDIT caps+tags publicSuffix=$overrideState")
        val ctx = createLoaderContext()
        val targets = targetSources()
        println("DEEP_AUDIT target sources (${targets.size}): " + targets.joinToString(", ") { it.name })
        val started = System.currentTimeMillis()
        val results = arrayOfNulls<JsonObject>(targets.size)
        runBlocking {
            val semaphore = Semaphore(CONCURRENCY)
            targets.mapIndexed { index, source ->
                launch(Dispatchers.IO) {
                    semaphore.withPermit {
                        val t0 = System.currentTimeMillis()
                        val json = try {
                            probeCapsAndTags(source, ctx)
                        } catch (c: CancellationException) {
                            throw c
                        } catch (t: Throwable) {
                            buildJsonObject {
                                put("id", source.name)
                                put("title", source.title)
                                put("locale", source.locale)
                                put("error", errorSummary(t))
                            }
                        }
                        results[index] = json
                        println("DEEP_AUDIT tags ${source.name} done in ${System.currentTimeMillis() - t0}ms")
                    }
                }
            }.joinAll()
        }
        val items = results.filterNotNull()
        mergeSections(SECTION_TAGS, items, overrideState)
        for (item in items) println("DEEP_TAGS_SUMMARY " + tagsSummaryLine(item))
        println("DEEP_AUDIT caps+tags finished in ${(System.currentTimeMillis() - started) / 1000}s")
        assertTrue("probe produced no results", items.isNotEmpty())
    }

    @Test
    fun probeCatalogDepth() {
        val overrideState = installPublicSuffixOverride()
        println("DEEP_AUDIT catalog-depth publicSuffix=$overrideState")
        val ctx = createLoaderContext()
        val targets = targetSources()
        println("DEEP_AUDIT target sources (${targets.size}): " + targets.joinToString(", ") { it.name })
        val started = System.currentTimeMillis()
        val results = arrayOfNulls<JsonObject>(targets.size)
        runBlocking {
            val semaphore = Semaphore(DEPTH_CONCURRENCY)
            targets.mapIndexed { index, source ->
                launch(Dispatchers.IO) {
                    semaphore.withPermit {
                        val t0 = System.currentTimeMillis()
                        val json = try {
                            probeCatalogDepthForSource(source, ctx)
                        } catch (c: CancellationException) {
                            throw c
                        } catch (t: Throwable) {
                            buildJsonObject {
                                put("id", source.name)
                                put("title", source.title)
                                put("error", errorSummary(t))
                            }
                        }
                        results[index] = json
                        println("DEEP_AUDIT depth ${source.name} done in ${System.currentTimeMillis() - t0}ms")
                    }
                }
            }.joinAll()
        }
        val items = results.filterNotNull()
        mergeSections(SECTION_DEPTH, items, overrideState)
        for (item in items) println("DEEP_DEPTH_SUMMARY " + depthSummaryLine(item))
        println("DEEP_AUDIT catalog-depth finished in ${(System.currentTimeMillis() - started) / 1000}s")
        assertTrue("probe produced no results", items.isNotEmpty())
    }

    @Test
    fun probeBridgePaging() {
        val overrideState = installPublicSuffixOverride()
        println("DEEP_AUDIT bridge-paging publicSuffix=$overrideState")
        val ctx = createLoaderContext()
        val targets = targetSources()
        val started = System.currentTimeMillis()
        val results = arrayOfNulls<JsonObject>(targets.size)
        runBlocking {
            val semaphore = Semaphore(DEPTH_CONCURRENCY)
            targets.mapIndexed { index, source ->
                launch(Dispatchers.IO) {
                    semaphore.withPermit {
                        val t0 = System.currentTimeMillis()
                        val json = try {
                            probePagingForSource(source, ctx)
                        } catch (c: CancellationException) {
                            throw c
                        } catch (t: Throwable) {
                            buildJsonObject {
                                put("id", source.name)
                                put("title", source.title)
                                put("error", errorSummary(t))
                            }
                        }
                        results[index] = json
                        println("DEEP_AUDIT paging ${source.name} done in ${System.currentTimeMillis() - t0}ms")
                    }
                }
            }.joinAll()
        }
        val items = results.filterNotNull()
        mergeSections(SECTION_PAGING, items, overrideState)
        for (item in items) println("DEEP_PAGING_SUMMARY " + pagingSummaryLine(item))
        println("DEEP_AUDIT bridge-paging finished in ${(System.currentTimeMillis() - started) / 1000}s")
        assertTrue("probe produced no results", items.isNotEmpty())
    }

    // ---------------------------------------------------------------------------------------------
    // Capabilities + tags
    // ---------------------------------------------------------------------------------------------

    private suspend fun probeCapsAndTags(source: ParserMangaSource, ctx: HostLoaderContext): JsonObject {
        val parser = ParsersBundleImpl.newParser(source, ctx)
        val caps = runCatching { parser.filterCapabilities }.getOrNull()
        val sorts = runCatching { parser.availableSortOrders }.getOrDefault(emptySet())
        val popSort = pickSortOrder("popularity", false, sorts)
        val latestSort = pickSortOrder("newest", false, sorts)
        val optionsOutcome = timedCall(OPTIONS_TIMEOUT_MS) { parser.getFilterOptions() }
        val options = optionsOutcome.value
        val availableTags = options?.availableTags?.toList().orEmpty()
        val rawTags = availableTags.map { RawTagDto(key = it.key, title = it.title) }

        fun tagJson(tag: RawTagDto?): JsonElement = if (tag == null) JsonNull else buildJsonObject {
            put("key", tag.key)
            put("title", tag.title)
        }

        val ecchiTag = findTagForAliases(ECCHI_ALIASES, rawTags)
        val isekaiTag = findTagForAliases(ISEKAI_ALIASES, rawTags)
        val fantasyTag = findTagForAliases(FANTASY_ALIASES, rawTags)
        val romanceTag = findTagForAliases(ROMANCE_ALIASES, rawTags)

        suspend fun nativeTagScan(tag: RawTagDto?): TagScan? {
            if (tag == null) return null
            val mangaTag = MangaTag(title = tag.title, key = tag.key, source = source)
            return tagScan(source, ctx, popSort, setOf(mangaTag), maxPages = TAG_MAX_PAGES)
        }

        val ecchiScan = nativeTagScan(ecchiTag)
        val isekaiScan = nativeTagScan(isekaiTag)
        val bothScan = if (ecchiTag != null && isekaiTag != null) {
            tagScan(
                source, ctx, popSort,
                setOf(
                    MangaTag(title = ecchiTag.title, key = ecchiTag.key, source = source),
                    MangaTag(title = isekaiTag.title, key = isekaiTag.key, source = source),
                ),
                maxPages = TAG_MAX_PAGES,
            )
        } else {
            null
        }
        val fantasyScan = nativeTagScan(fantasyTag)
        val romanceScan = nativeTagScan(romanceTag)

        // Local verification by manga.tags across all tag scans (union), canonical aliases matched exactly.
        val union = LinkedHashMap<String, Manga>()
        for (scan in listOfNotNull(ecchiScan, isekaiScan, bothScan, fantasyScan, romanceScan)) {
            for ((k, m) in scan.items) union.putIfAbsent(k, m)
        }
        val ecchiKeys = ecchiScan?.items?.keys.orEmpty()
        val isekaiKeys = isekaiScan?.items?.keys.orEmpty()
        val bothInUnion = union.values.filter { hasConcept(it, ECCHI_ALIASES) && hasConcept(it, ISEKAI_ALIASES) }
        val ecchiVerified = ecchiKeys.count { k -> union[k]?.let { hasConcept(it, ECCHI_ALIASES) } == true }
        val isekaiVerified = isekaiKeys.count { k -> union[k]?.let { hasConcept(it, ISEKAI_ALIASES) } == true }
        val ecchiWithIsekai = ecchiKeys.count { k -> union[k]?.let { hasConcept(it, ISEKAI_ALIASES) } == true }
        val isekaiWithEcchi = isekaiKeys.count { k -> union[k]?.let { hasConcept(it, ECCHI_ALIASES) } == true }

        fun scanJson(scan: TagScan?, mainAliases: List<String>, otherAliases: List<String>?): JsonElement {
            if (scan == null) return JsonNull
            val verified = scan.items.values.count { hasConcept(it, mainAliases) }
            val withOther = otherAliases?.let { other ->
                scan.items.values.filter { hasConcept(it, other) }
            }
            return buildJsonObject {
                put("requestedTagCount", scan.requestedTagCount)
                put("sort", scan.sort.name)
                put("pages", scan.pages)
                put("totalItems", scan.totalItems)
                put("unique", scan.unique)
                put("verifiedByTags", verified)
                if (withOther != null) {
                    put("containsOtherConcept", withOther.size)
                    put("containsOtherSamples", stringArray(withOther.take(8).map { it.title.take(80) }))
                }
                put("pageSizes", intArray(scan.pageSizes))
                put("latencyMs", scan.latencyMs)
                put("avgPageMs", if (scan.pages == 0) 0 else scan.latencyMs / scan.pages)
                put("stopped", scan.stopped)
                put("error", scan.error?.let { JsonPrimitive(it) } ?: JsonNull)
                put("sampleTitles", stringArray(scan.items.values.take(6).map { it.title.take(80) }))
                put("sampleRawTags", buildJsonArray {
                    scan.items.values.take(1).forEach { m ->
                        add(stringArray(m.tags.map { t -> t.title.ifBlank { t.key } }.take(20)))
                    }
                })
            }
        }

        val tagTitles = rawTags.map { it.title }
        return buildJsonObject {
            put("id", source.name)
            put("title", source.title)
            put("locale", source.locale)
            put("parserClass", parser.javaClass.name)
            put("declaredPageSize", (parser as? PagedMangaParser)?.pageSize?.let { JsonPrimitive(it) } ?: JsonNull)
            put("sorts", stringArray(sorts.map { it.name }))
            put("popularSort", popSort.name)
            put("latestSort", latestSort.name)
            put("capabilities", buildJsonObject {
                put("multipleTags", caps?.isMultipleTagsSupported ?: false)
                put("tagsExclusion", caps?.isTagsExclusionSupported ?: false)
                put("search", caps?.isSearchSupported ?: false)
                put("searchWithFilters", caps?.isSearchWithFiltersSupported ?: false)
                put("year", caps?.isYearSupported ?: false)
                put("yearRange", caps?.isYearRangeSupported ?: false)
            })
            put("filterOptions", buildJsonObject {
                put("ok", options != null)
                put("tagCount", rawTags.size)
                put("latencyMs", optionsOutcome.latencyMs)
                put("error", optionsOutcome.error?.let { JsonPrimitive(it) } ?: JsonNull)
                put("hasEcchi", ecchiTag != null)
                put("hasIsekai", isekaiTag != null)
                put("hasFantasy", fantasyTag != null)
                put("hasRomance", romanceTag != null)
                put("ecchiTag", tagJson(ecchiTag))
                put("isekaiTag", tagJson(isekaiTag))
                put("fantasyTag", tagJson(fantasyTag))
                put("romanceTag", tagJson(romanceTag))
                put("tagTitlesSample", stringArray(tagTitles.take(40)))
                put("allTagTitles", stringArray(tagTitles.take(400)))
            })
            put("tagsProbe", buildJsonObject {
                put("ecchi", scanJson(ecchiScan, ECCHI_ALIASES, ISEKAI_ALIASES))
                put("isekai", scanJson(isekaiScan, ISEKAI_ALIASES, ECCHI_ALIASES))
                put("both", bothScan?.let { scan ->
                    buildJsonObject {
                        put("requestedTagCount", 2)
                        put("sort", scan.sort.name)
                        put("pages", scan.pages)
                        put("totalItems", scan.totalItems)
                        put("unique", scan.unique)
                        put("verifiedBoth", scan.items.values.count { hasConcept(it, ECCHI_ALIASES) && hasConcept(it, ISEKAI_ALIASES) })
                        put("verifiedEcchi", scan.items.values.count { hasConcept(it, ECCHI_ALIASES) })
                        put("verifiedIsekai", scan.items.values.count { hasConcept(it, ISEKAI_ALIASES) })
                        put("pageSizes", intArray(scan.pageSizes))
                        put("latencyMs", scan.latencyMs)
                        put("stopped", scan.stopped)
                        put("error", scan.error?.let { JsonPrimitive(it) } ?: JsonNull)
                        put("sampleTitles", stringArray(scan.items.values.take(8).map { it.title.take(80) }))
                    }
                } ?: JsonNull)
                put("fantasy", scanJson(fantasyScan, FANTASY_ALIASES, null))
                put("romance", scanJson(romanceScan, ROMANCE_ALIASES, null))
                put("unionUniqueAcrossTagScans", union.size)
                put("ecchiVerifiedCount", ecchiVerified)
                put("isekaiVerifiedCount", isekaiVerified)
                put("ecchiResultsHavingIsekai", ecchiWithIsekai)
                put("isekaiResultsHavingEcchi", isekaiWithEcchi)
                put("intersectionVerifiedInUnion", bothInUnion.size)
                put("intersectionSamples", stringArray(bothInUnion.take(12).map { it.title.take(80) }))
            })
        }
    }

    private suspend fun tagScan(
        source: ParserMangaSource,
        ctx: HostLoaderContext,
        sort: SortOrder,
        tags: Set<MangaTag>,
        maxPages: Int,
    ): TagScan {
        val filter = MangaListFilter.EMPTY.copy(tags = tags)
        val outcome = scan(source, ctx, sort, filter, strategy = STRATEGY_ADAPTIVE, maxPages = maxPages, timeBudgetMs = TAG_TIME_BUDGET_MS)
        return TagScan(
            requestedTagCount = tags.size,
            sort = sort,
            pages = outcome.pages,
            totalItems = outcome.totalItems,
            unique = outcome.items.size,
            pageSizes = outcome.pageSizes,
            latencyMs = outcome.latencyMs,
            stopped = outcome.stopped,
            error = outcome.error,
            items = outcome.items,
        )
    }

    // ---------------------------------------------------------------------------------------------
    // Catalog depth
    // ---------------------------------------------------------------------------------------------

    private suspend fun probeCatalogDepthForSource(source: ParserMangaSource, ctx: HostLoaderContext): JsonObject {
        val parser = ParsersBundleImpl.newParser(source, ctx)
        val sorts = runCatching { parser.availableSortOrders }.getOrDefault(emptySet())
        val popSort = pickSortOrder("popularity", false, sorts)
        val latestSort = pickSortOrder("newest", false, sorts)

        suspend fun ordering(sort: SortOrder): Pair<JsonObject, LinkedHashMap<String, Manga>> {
            val legacy = scan(source, ctx, sort, MangaListFilter.EMPTY, STRATEGY_STEP20, CHARACTERIZE_PAGES, CHARACTERIZE_TIME_BUDGET_MS)
            val adaptive = scan(source, ctx, sort, MangaListFilter.EMPTY, STRATEGY_ADAPTIVE, CHARACTERIZE_PAGES, CHARACTERIZE_TIME_BUDGET_MS)
            // Deep scan: adaptive unless the characterization clearly shows fixed-20 stepping covers more unique titles.
            val deepStrategy = if (legacy.stopped != "error" && adaptive.stopped != "error" &&
                adaptive.unique < legacy.unique * 0.8
            ) STRATEGY_STEP20 else STRATEGY_ADAPTIVE
            val deep = scan(source, ctx, sort, MangaListFilter.EMPTY, deepStrategy, DEEP_MAX_PAGES, DEEP_TIME_BUDGET_MS)
            val json = buildJsonObject {
                put("sort", sort.name)
                put("characterizeStep20", characterizeJson(legacy))
                put("characterizeAdaptive", characterizeJson(adaptive))
                put("deep", buildJsonObject {
                    put("strategy", deepStrategy)
                    put("pages", deep.pages)
                    put("totalItems", deep.totalItems)
                    put("unique", deep.items.size)
                    put("pageSizesHead", intArray(deep.pageSizes.take(14)))
                    put("pageSizesTail", intArray(deep.pageSizes.takeLast(6)))
                    put("distinctPageSizes", stringArray(deep.pageSizes.groupingBy { it }.eachCount().toSortedMap().map { "${it.key}x${it.value}" }))
                    put("newKeysPerPageHead", intArray(deep.newKeysPerPage.take(14)))
                    put("newKeysPerPageTail", intArray(deep.newKeysPerPage.takeLast(6)))
                    put("latencyMs", deep.latencyMs)
                    put("avgPageMs", if (deep.pages == 0) 0 else deep.latencyMs / deep.pages)
                    put("stopped", deep.stopped)
                    put("error", deep.error?.let { JsonPrimitive(it) } ?: JsonNull)
                })
            }
            return json to deep.items
        }

        val (popJson, popItems) = ordering(popSort)
        val (latestJson, latestItems) = ordering(latestSort)

        val union = LinkedHashMap<String, Manga>()
        for ((k, m) in popItems) union.putIfAbsent(k, m)
        for ((k, m) in latestItems) union.putIfAbsent(k, m)

        fun conceptCount(aliases: List<String>) = union.values.count { hasConcept(it, aliases) }
        val both = union.values.filter { hasConcept(it, ECCHI_ALIASES) && hasConcept(it, ISEKAI_ALIASES) }

        val popUnique = popItems.size
        val latestUnique = latestItems.size

        return buildJsonObject {
            put("id", source.name)
            put("title", source.title)
            put("locale", source.locale)
            put("sorts", stringArray(sorts.map { it.name }))
            put("popular", popJson)
            put("newest", latestJson)
            put("union", buildJsonObject {
                put("popularUnique", popUnique)
                put("newestUnique", latestUnique)
                put("unionUnique", union.size)
                put("overlapPopularNewest", popUnique + latestUnique - union.size)
                put("ecchiInUnion", conceptCount(ECCHI_ALIASES))
                put("isekaiInUnion", conceptCount(ISEKAI_ALIASES))
                put("ecchiAndIsekaiInUnion", both.size)
                put("fantasyInUnion", conceptCount(FANTASY_ALIASES))
                put("romanceInUnion", conceptCount(ROMANCE_ALIASES))
                put("bothSamples", stringArray(both.take(15).map { it.title.take(80) }))
            })
        }
    }

    private fun characterizeJson(outcome: ScanOutcome): JsonObject = buildJsonObject {
        val page0 = outcome.pageKeys.getOrNull(0).orEmpty().toSet()
        val page1 = outcome.pageKeys.getOrNull(1).orEmpty().toSet()
        put("pages", outcome.pages)
        put("totalItems", outcome.totalItems)
        put("unique", outcome.items.size)
        put("duplicateItems", outcome.totalItems - outcome.items.size)
        put("pageSizes", intArray(outcome.pageSizes))
        put("newKeysPerPage", intArray(outcome.newKeysPerPage))
        put("page0Size", page0.size)
        put("page1Size", page1.size)
        put("page1OverlapWithPage0", page1.intersect(page0).size)
        put("page1NewKeys", page1.minus(page0).size)
        put("latencyMs", outcome.latencyMs)
        put("stopped", outcome.stopped)
        put("error", outcome.error?.let { JsonPrimitive(it) } ?: JsonNull)
    }

    // ---------------------------------------------------------------------------------------------
    // Bridge paging verification (uses the real SearchPaging + parser call pattern of the facade)
    // ---------------------------------------------------------------------------------------------

    private suspend fun probePagingForSource(source: ParserMangaSource, ctx: HostLoaderContext): JsonObject {
        val parser = ParsersBundleImpl.newParser(source, ctx)
        val sorts = runCatching { parser.availableSortOrders }.getOrDefault(emptySet())
        val popSort = pickSortOrder("popularity", false, sorts)
        val latestSort = pickSortOrder("newest", false, sorts)
        val options = timedCall(OPTIONS_TIMEOUT_MS) { parser.getFilterOptions() }.value
        val rawTags = options?.availableTags?.map { RawTagDto(key = it.key, title = it.title) }.orEmpty()
        val ecchiTag = findTagForAliases(ECCHI_ALIASES, rawTags)
        val isekaiTag = findTagForAliases(ISEKAI_ALIASES, rawTags)

        suspend fun sequence(sort: SortOrder, filter: MangaListFilter, label: String): JsonObject {
            val paged = pagingSequence(source, ctx, sort, filter, useBridgePaging = true)
            val legacy = pagingSequence(source, ctx, sort, filter, useBridgePaging = false)
            return buildJsonObject {
                put("label", label)
                put("sort", sort.name)
                put("bridgePaging", paged)
                put("legacyFixed20", legacy)
            }
        }

        val popular = sequence(popSort, MangaListFilter.EMPTY, "popular")
        val newest = sequence(latestSort, MangaListFilter.EMPTY, "newest")
        val tagJson = if (ecchiTag != null) {
            val mt = MangaTag(title = ecchiTag.title, key = ecchiTag.key, source = source)
            sequence(popSort, MangaListFilter.EMPTY.copy(tags = setOf(mt)), "ecchi")
        } else {
            JsonNull
        }
        return buildJsonObject {
            put("id", source.name)
            put("title", source.title)
            put("popular", popular)
            put("newest", newest)
            put("ecchiTag", tagJson)
            put("ecchiTagPresent", ecchiTag != null)
            put("isekaiTagPresent", isekaiTag != null)
        }
    }

    private suspend fun pagingSequence(
        source: ParserMangaSource,
        ctx: HostLoaderContext,
        sort: SortOrder,
        filter: MangaListFilter,
        useBridgePaging: Boolean,
    ): JsonObject {
        // Same parser instance for the whole signature (as the facade pool does for one request signature).
        val parser = ParsersBundleImpl.newParser(source, ctx)
        val paging = SearchPaging()
        val signature = "probe|${sort.name}|${filter.tags.joinToString(",") { it.key }}|${filter.query.orEmpty()}"
        val sourceLabel = source.name
        val pages = ArrayList<JsonObject>()
        val seen = HashSet<String>()
        var totalItems = 0
        var duplicateItems = 0
        var latency = 0L
        var stopped = "cap"
        var error: String? = null
        val adaptiveOffset = intArrayOf(0)
        for (page in 0 until PAGING_PAGES) {
            val offset = if (useBridgePaging) {
                paging.offsetFor(sourceLabel, signature, page)
            } else {
                page * 20
            }
            val out = timedCall(PER_CALL_TIMEOUT_MS) { parser.getList(offset, sort, filter) }
            latency += out.latencyMs
            if (out.error != null) {
                stopped = "error"
                error = out.error
                pages.add(buildJsonObject {
                    put("page", page); put("offset", offset); put("error", out.error); put("latencyMs", out.latencyMs)
                })
                break
            }
            val list = out.value.orEmpty()
            val keys = list.map { "${sourceLabel}:${it.id}" }
            val newKeys = keys.count { it !in seen }
            duplicateItems += keys.size - newKeys
            seen.addAll(keys)
            totalItems += keys.size
            var repeated = false
            if (useBridgePaging) {
                repeated = paging.record(sourceLabel, signature, page, offset, keys)
            }
            pages.add(buildJsonObject {
                put("page", page)
                put("offset", offset)
                put("count", list.size)
                put("newKeys", newKeys)
                put("duplicateKeys", list.size - newKeys)
                put("repeatedPage", repeated)
                put("latencyMs", out.latencyMs)
                put("firstTitle", list.firstOrNull()?.title?.take(60) ?: "")
            })
            if (list.isEmpty()) { stopped = "empty"; break }
            if (repeated) { stopped = "repeated-page"; break }
        }
        if (pages.size >= PAGING_PAGES && stopped == "cap") stopped = "cap"
        return buildJsonObject {
            put("pagesFetched", pages.size)
            put("totalItems", totalItems)
            put("uniqueTitles", seen.size)
            put("duplicateItems", duplicateItems)
            put("latencyMs", latency)
            put("stopped", stopped)
            put("error", error?.let { JsonPrimitive(it) } ?: JsonNull)
            put("pages", JsonArray(pages))
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Generic list scan
    // ---------------------------------------------------------------------------------------------

    private suspend fun scan(
        source: ParserMangaSource,
        ctx: HostLoaderContext,
        sort: SortOrder,
        filter: MangaListFilter,
        strategy: String,
        maxPages: Int,
        timeBudgetMs: Long,
    ): ScanOutcome {
        val parser = try {
            ParsersBundleImpl.newParser(source, ctx)
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            return ScanOutcome(strategy, sort, 0, 0, 0, emptyList(), emptyList(), emptyList(), 0, "error", errorSummary(t), LinkedHashMap())
        }
        val started = System.currentTimeMillis()
        val items = LinkedHashMap<String, Manga>()
        val pageSizes = ArrayList<Int>()
        val newKeysPerPage = ArrayList<Int>()
        val pageKeys = ArrayList<List<String>>()
        var offset = 0
        var pages = 0
        var totalItems = 0
        var latency = 0L
        var stopped = "cap"
        var error: String? = null
        var zeroNewStreak = 0
        var prevKeys: List<String>? = null

        for (pageIndex in 0 until maxPages) {
            if (System.currentTimeMillis() - started > timeBudgetMs) {
                stopped = "time"
                break
            }
            val requestOffset = if (strategy == STRATEGY_ADAPTIVE) offset else pageIndex * 20
            var out = timedCall(PER_CALL_TIMEOUT_MS) { parser.getList(requestOffset, sort, filter) }
            if (out.error != null) {
                // one retry for flaky sources (502/timeouts)
                delay(600)
                out = timedCall(PER_CALL_TIMEOUT_MS) { parser.getList(requestOffset, sort, filter) }
            }
            latency += out.latencyMs
            if (out.error != null) {
                stopped = "error"
                error = out.error
                break
            }
            val list = out.value.orEmpty()
            pages++
            if (list.isEmpty()) {
                pageSizes.add(0)
                newKeysPerPage.add(0)
                pageKeys.add(emptyList())
                stopped = "empty"
                break
            }
            val keys = list.map { "${source.name}:${it.id}" }
            val newKeys = keys.count { it !in items }
            pageSizes.add(list.size)
            newKeysPerPage.add(newKeys)
            pageKeys.add(keys)
            totalItems += list.size
            for ((i, manga) in list.withIndex()) items.putIfAbsent(keys[i], manga)
            if (prevKeys == keys) {
                stopped = "repeat-identical-page"
                break
            }
            prevKeys = keys
            if (newKeys == 0) {
                zeroNewStreak++
                if (zeroNewStreak >= 3) {
                    stopped = "no-new-items"
                    break
                }
            } else {
                zeroNewStreak = 0
            }
            if (strategy == STRATEGY_ADAPTIVE) offset += list.size
        }
        return ScanOutcome(strategy, sort, pages, totalItems, items.size, pageSizes, newKeysPerPage, pageKeys, latency, stopped, error, items)
    }

    // ---------------------------------------------------------------------------------------------
    // JSON merge / summary
    // ---------------------------------------------------------------------------------------------

    private fun mergeSections(section: String, items: List<JsonObject>, overrideState: String) {
        val file = File(projectRoot(), OUTPUT_FILE)
        val json = Json { prettyPrint = true }
        val existing = if (file.isFile) runCatching { Json.parseToJsonElement(file.readText()).jsonObject }.getOrNull() else null
        val sources = LinkedHashMap<String, JsonObject>()
        existing?.get("sources")?.jsonObject?.forEach { (k, v) -> sources[k] = v.jsonObject }
        for (item in items) {
            val id = item["id"]?.jsonPrimitive?.content ?: continue
            val prev = sources[id] ?: buildJsonObject { put("id", id) }
            val merged = LinkedHashMap<String, JsonElement>(prev)
            merged[section] = item
            sources[id] = JsonObject(merged)
        }
        val summary = buildSummary(sources)
        val root = buildJsonObject {
            put("generatedAt", java.time.Instant.now().toString())
            put("hostPublicSuffixOverride", overrideState)
            put("parserRevision", ParsersBundleImpl.revision)
            put("parsersVersion", ParsersBundleImpl.version)
            put("note", "Live host-JVM deep catalog probe (v0.3.0). Raw measurements; see docs/CATALOG_DEEP_AUDIT.md for analysis.")
            put("summary", summary)
            put("sources", JsonObject(sources))
        }
        file.writeText(json.encodeToString(JsonElement.serializer(), root))
        println("DEEP_AUDIT_WRITTEN ${file.absolutePath} (${file.length()} bytes)")
    }

    private fun buildSummary(sources: Map<String, JsonObject>): JsonObject = buildJsonObject {
        val rows = buildJsonArray {
            for ((id, src) in sources.toSortedMap()) {
                val depth = src["catalogDepth"]?.takeIf { it !is JsonNull }?.jsonObject
                val tags = src["capabilitiesAndTags"]?.takeIf { it !is JsonNull }?.jsonObject
                add(buildJsonObject {
                    put("id", id)
                    depth?.get("union")?.let { u ->
                        val uo = u.jsonObject
                        put("popularUnique", uo["popularUnique"]?.jsonPrimitive?.intOrNull ?: 0)
                        put("newestUnique", uo["newestUnique"]?.jsonPrimitive?.intOrNull ?: 0)
                        put("unionUnique", uo["unionUnique"]?.jsonPrimitive?.intOrNull ?: 0)
                        put("ecchiInUnion", uo["ecchiInUnion"]?.jsonPrimitive?.intOrNull ?: 0)
                        put("isekaiInUnion", uo["isekaiInUnion"]?.jsonPrimitive?.intOrNull ?: 0)
                        put("ecchiAndIsekaiInUnion", uo["ecchiAndIsekaiInUnion"]?.jsonPrimitive?.intOrNull ?: 0)
                    }
                    tags?.get("tagsProbe")?.takeIf { it !is JsonNull }?.jsonObject?.let { tp ->
                        fun uniq(name: String): Int = tp[name]?.takeIf { it !is JsonNull }?.jsonObject?.get("unique")?.jsonPrimitive?.intOrNull ?: 0
                        put("tagEcchiUnique", uniq("ecchi"))
                        put("tagIsekaiUnique", uniq("isekai"))
                        put("tagBothUnique", uniq("both"))
                        put("tagIntersectionVerified", tp["intersectionVerifiedInUnion"]?.jsonPrimitive?.intOrNull ?: 0)
                    }
                })
            }
        }
        put("rows", rows)
        val totalUnion = rows.sumOf { it.jsonObject["unionUnique"]?.jsonPrimitive?.intOrNull ?: 0 }
        put("totalUnionUniqueAcrossSources", totalUnion)
    }

    private fun tagsSummaryLine(item: JsonObject): String {
        val id = item["id"]?.jsonPrimitive?.content
        val err = item["error"]
        if (err != null && err !is JsonNull) return "$id error=${err.jsonPrimitive.content}"
        val caps = item["capabilities"]?.jsonObject
        val fo = item["filterOptions"]?.jsonObject
        val tp = item["tagsProbe"]?.jsonObject
        fun uniq(name: String): String {
            val o = tp?.get(name)?.takeIf { it !is JsonNull }?.jsonObject ?: return "-"
            return "${o["unique"]?.jsonPrimitive?.intOrNull ?: 0}/${o["totalItems"]?.jsonPrimitive?.intOrNull ?: 0}p${o["pages"]?.jsonPrimitive?.intOrNull ?: 0}"
        }
        return "$id multi=${caps?.get("multipleTags")} excl=${caps?.get("tagsExclusion")} search=${caps?.get("search")} tags=${fo?.get("tagCount")}" +
            " ecchiTag=${fo?.get("hasEcchi")} isekaiTag=${fo?.get("hasIsekai")}" +
            " ecchi=${uniq("ecchi")} isekai=${uniq("isekai")} both=${uniq("both")}" +
            " inter=${tp?.get("intersectionVerifiedInUnion")?.jsonPrimitive?.intOrNull ?: 0}" +
            " fantasy=${uniq("fantasy")} romance=${uniq("romance")}"
    }

    private fun depthSummaryLine(item: JsonObject): String {
        val id = item["id"]?.jsonPrimitive?.content
        val err = item["error"]
        if (err != null && err !is JsonNull) return "$id error=${err.jsonPrimitive.content}"
        fun ord(name: String): String {
            val o = item[name]?.jsonObject ?: return "-"
            val deep = o["deep"]?.jsonObject
            val ch20 = o["characterizeStep20"]?.jsonObject
            val chAd = o["characterizeAdaptive"]?.jsonObject
            return "${o["sort"]?.jsonPrimitive?.content}: deep=${deep?.get("unique")?.jsonPrimitive?.intOrNull}/${deep?.get("totalItems")?.jsonPrimitive?.intOrNull}" +
                "p${deep?.get("pages")?.jsonPrimitive?.intOrNull}(${deep?.get("stopped")?.jsonPrimitive?.content},${deep?.get("strategy")?.jsonPrimitive?.content})" +
                " ch20=${ch20?.get("unique")?.jsonPrimitive?.intOrNull}ov${ch20?.get("page1OverlapWithPage0")?.jsonPrimitive?.intOrNull}" +
                " chAd=${chAd?.get("unique")?.jsonPrimitive?.intOrNull}ov${chAd?.get("page1OverlapWithPage0")?.jsonPrimitive?.intOrNull}"
        }
        val u = item["union"]?.jsonObject
        return "$id pop[${ord("popular")}] new[${ord("newest")}] union=${u?.get("unionUnique")?.jsonPrimitive?.intOrNull}" +
            " ecchi=${u?.get("ecchiInUnion")?.jsonPrimitive?.intOrNull} isekai=${u?.get("isekaiInUnion")?.jsonPrimitive?.intOrNull}" +
            " both=${u?.get("ecchiAndIsekaiInUnion")?.jsonPrimitive?.intOrNull}"
    }

    private fun pagingSummaryLine(item: JsonObject): String {
        val id = item["id"]?.jsonPrimitive?.content
        val err = item["error"]
        if (err != null && err !is JsonNull) return "$id error=${err.jsonPrimitive.content}"
        fun seq(name: String): String {
            val o = item[name]?.takeIf { it !is JsonNull }?.jsonObject ?: return "$name=-"
            val a = o["bridgePaging"]?.jsonObject
            val l = o["legacyFixed20"]?.jsonObject
            val aDup = a?.get("duplicateItems")?.jsonPrimitive?.intOrNull
            val lDup = l?.get("duplicateItems")?.jsonPrimitive?.intOrNull
            val aUniq = a?.get("uniqueTitles")?.jsonPrimitive?.intOrNull
            val lUniq = l?.get("uniqueTitles")?.jsonPrimitive?.intOrNull
            return "$name: new=${aUniq}u/${aDup}dup(${a?.get("stopped")?.jsonPrimitive?.content}) old=${lUniq}u/${lDup}dup(${l?.get("stopped")?.jsonPrimitive?.content})"
        }
        return "$id ${seq("popular")} | ${seq("newest")} | ${seq("ecchiTag")}"
    }

    // ---------------------------------------------------------------------------------------------
    // Concepts / helpers
    // ---------------------------------------------------------------------------------------------

    private fun hasConcept(manga: Manga, aliases: List<String>): Boolean {
        val wanted = aliases.map { normalizeTagText(it) }.filter { it.isNotEmpty() }.toSet()
        return manga.tags.any { tag ->
            normalizeTagText(tag.title) in wanted || normalizeTagText(tag.key) in wanted
        }
    }

    private fun targetSources(): List<ParserMangaSource> {
        val all = ParsersBundleImpl.sources.distinctBy { it.name }.associateBy { it.name }
        val filter = System.getenv("CATALOG_AUDIT_SOURCES")
            ?.split(',')?.map { it.trim().uppercase(Locale.ROOT) }?.filter { it.isNotEmpty() }?.toSet()
            .orEmpty()
        return if (filter.isNotEmpty()) {
            filter.mapNotNull { all[it] }
        } else {
            TARGET_IDS.mapNotNull { all[it] }
        }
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

    private class CallOutcome<T>(val value: T?, val latencyMs: Long, val error: String?)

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
        if (!completed) return CallOutcome(null, elapsed, "timeout ${timeoutMs}ms")
        val err = failure
        if (err != null) return CallOutcome(null, elapsed, errorSummary(err))
        return CallOutcome(value, elapsed, null)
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
        return sb.toString().replace(WHITESPACE, " ").trim().take(200).ifEmpty { t.javaClass.simpleName }
    }

    private fun logUrl(line: String) {
        synchronized(URL_LOG_LOCK) {
            val f = File(System.getProperty("java.io.tmpdir") ?: ".", "catalog-audit-urls.log")
            f.appendText(line + "\n")
        }
    }

    private fun intArray(values: List<Int>): JsonArray = buildJsonArray { for (v in values) add(JsonPrimitive(v)) }

    private fun stringArray(values: List<String>): JsonArray = buildJsonArray { for (v in values) add(JsonPrimitive(v)) }

    private data class TagScan(
        val requestedTagCount: Int,
        val sort: SortOrder,
        val pages: Int,
        val totalItems: Int,
        val unique: Int,
        val pageSizes: List<Int>,
        val latencyMs: Long,
        val stopped: String,
        val error: String?,
        val items: LinkedHashMap<String, Manga>,
    )

    private data class ScanOutcome(
        val strategy: String,
        val sort: SortOrder,
        val pages: Int,
        val totalItems: Int,
        val unique: Int,
        val pageSizes: List<Int>,
        val newKeysPerPage: List<Int>,
        val pageKeys: List<List<String>>,
        val latencyMs: Long,
        val stopped: String,
        val error: String?,
        val items: LinkedHashMap<String, Manga>,
    )

    // ---------------------------------------------------------------------------------------------
    // Loader context / OkHttp / PublicSuffix workaround (same approach as SourceAuditTest)
    // ---------------------------------------------------------------------------------------------

    private fun createLoaderContext(): HostLoaderContext {
        val cookieJar = InMemoryCookieJar()
        val client = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(12, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .cookieJar(cookieJar)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .addInterceptor { chain ->
                val request = chain.request()
                val builder = request.newBuilder()
                if (request.header("User-Agent") == null) builder.header("User-Agent", BROWSER_UA)
                val response = chain.proceed(builder.build())
                if (LOG_HOSTS.any { request.url.host.lowercase(Locale.ROOT).contains(it) }) {
                    logUrl(request.url.toString() + " -> " + response.code + " len=" + (response.body?.contentLength() ?: -1))
                }
                response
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
            val raw = CatalogDeepAuditTest::class.java.classLoader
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
        const val OUTPUT_FILE = "catalog-deep-audit.json"
        const val PUBLIC_SUFFIX_RESOURCE = "okhttp-publicsuffix/PublicSuffixDatabase.list"
        const val SECTION_TAGS = "capabilitiesAndTags"
        const val SECTION_DEPTH = "catalogDepth"
        const val SECTION_PAGING = "paginationFix"
        const val BROWSER_UA =
            "Mozilla/5.0 (Linux; Android 16; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
        const val STRATEGY_ADAPTIVE = "adaptive"
        const val STRATEGY_STEP20 = "step20"
        val CONCURRENCY = 4
        val DEPTH_CONCURRENCY = 4
        const val PER_CALL_TIMEOUT_MS = 25_000L
        const val OPTIONS_TIMEOUT_MS = 25_000L
        val URL_LOG_LOCK = Any()
        val LOG_HOSTS: List<String> = System.getenv("CATALOG_AUDIT_LOG_HOSTS")
            ?.split(',')?.map { it.trim().lowercase(Locale.ROOT) }?.filter { it.isNotEmpty() }.orEmpty()
        val TAG_MAX_PAGES = (System.getenv("CATALOG_AUDIT_TAG_PAGES")?.toIntOrNull() ?: 30)
        val TAG_TIME_BUDGET_MS = 60_000L
        val CHARACTERIZE_PAGES = 10
        val CHARACTERIZE_TIME_BUDGET_MS = 45_000L
        val PAGING_PAGES = 8
        val WHITESPACE = Regex("\\s+")

        // Deep page cap per ordering (popular / newest) and time budget per ordering.
        val DEEP_MAX_PAGES = (System.getenv("CATALOG_AUDIT_MAX_PAGES")?.toIntOrNull() ?: 80)
        val DEEP_TIME_BUDGET_MS = (System.getenv("CATALOG_AUDIT_TIME_MS")?.toLongOrNull() ?: 95_000L)

        val ECCHI_ALIASES = listOf("Ecchi", "Этти", "Эчи", "エッチ")
        val ISEKAI_ALIASES = listOf("Isekai", "Исекай", "異世界", "isekai", "Попаданец", "В другом мире", "Other World", "Another World")
        val FANTASY_ALIASES = listOf("Fantasy", "Фэнтези", "Фентези", "ファンタジー")
        val ROMANCE_ALIASES = listOf("Romance", "Романтика", "Романтические отношения", "Love Story", "ラブストーリー")

        val TARGET_IDS = listOf(
            "SEIMANGA", "MANGABUFF", "READMANGA_RU", "REMANGA", "SELFMANGA", "MANGACHAN", "ZENMANGA",
            "XCOMIC_RU", "TOMILOLIB", "WAMANGA", "DESUME", "MANGABALL_RU", "COMX", "SENKURO",
            "MANGAPLUSPARSER_RU", "TWOKINDS_RU", "TWOKINDS", "YAKSHACOMICS",
            "MANGALIB", "ACOMICS", "USAGI", "HENCHAN",
        )
    }
}
