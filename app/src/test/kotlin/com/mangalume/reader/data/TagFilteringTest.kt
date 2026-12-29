package com.mangalume.reader.data

import com.mangalume.reader.SearchCoordinator
import com.mangalume.reader.mergeCatalogAndLive
import com.mangalume.reader.sources.TitleDto
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Pure-JVM tests for single-filter behaviour across sources: the «Эротика» genre, alias expansion for
 * native parser tags, adult gating, genre-picker search and native filter compilation (AND / OR).
 */
class TagFilteringTest {

    private fun tag(id: String, label: String, vararg aliases: String) =
        TagInfo(id = id, label = label, aliases = aliases.toList())

    /** Mirrors the Rust dictionary entries relevant to these tests (rust/src/tags.rs is asserted separately). */
    private val dictionary: List<TagInfo> = listOf(
        tag("isekai", "Исекай", "Isekai", "Исекай", "Исэкай"),
        tag("fantasy", "Фэнтези", "Fantasy", "Фэнтези", "Героическое фэнтези"),
        tag("romance", "Романтика", "Romance", "Романтика", "Любовный роман"),
        tag("ecchi", "Этти", "Ecchi", "Этти", "Эчи"),
        tag("erotica", "Эротика", "Эротика", "Erotica", "Эротикa", "Эротический", "Smut", "Смут"),
        tag("adult", "18+", "Adult", "18+", "18 плюс", "NSFW"),
        tag("hentai", "Хентай", "Hentai", "Хентай"),
        tag("mature", "Для взрослых", "Mature", "Для взрослых"),
        tag("yaoi", "Яой", "Yaoi", "Яой", "Boys Love", "Сёнэн-ай", "Сенен-ай", "Shounen Ai"),
        tag("yuri", "Юри", "Yuri", "Юри", "Girls Love", "Сёдзё-ай", "Седзе-ай", "Shoujo Ai"),
        tag("post-apocalyptic", "Постапокалипсис", "Post-Apocalyptic", "Постапокалипсис", "Постапокалиптика"),
        tag("josei", "Дзёсэй", "Josei", "Дзёсэй", "Дзёсей", "Josei(W)"),
        tag("seinen", "Сэйнэн", "Seinen", "Сэйнэн", "Сейнен"),
        tag("harem", "Гарем", "Harem", "Гарем", "Обратный гарем", "Reverse Harem"),
        tag("webtoon", "Вебтун", "Webtoon", "Вебтун", "Веб", "Web Comic", "Webcomic"),
        tag("yonkoma", "Ёнкома", "Ёнкома", "Енкома", "Yonkoma", "4-Koma"),
        tag("system", "Система", "System", "Система", "ЛитРПГ", "ЛитRPG", "LitRPG"),
        tag("colored", "В цвете", "В цвете", "Full Color", "Полноцветный"),
    )

    // ------------------------------------------------------------------ genre picker search

    @Test
    fun genreSearchFindsEroticaByRuLabelEnglishAliasAndPrefix() {
        val erotica = dictionary.first { it.id == "erotica" }
        for (q in listOf("эротика", "Эротика", "ЭРОТИКА", "эрот", "Эротик", "erotica", "Erotica", "erot", "smut", "Smut", "смут")) {
            assertTrue("query '$q' should match erotica", matchesTagQuery(erotica, q))
        }
        assertFalse(matchesTagQuery(erotica, "этти"))
        assertFalse(matchesTagQuery(erotica, "хентай"))
        // An empty or whitespace-only query shows everything.
        assertTrue(matchesTagQuery(erotica, ""))
        assertTrue(matchesTagQuery(erotica, "   "))
    }

    @Test
    fun genreSearchHandlesYoNormalizationAndNativeSpellings() {
        val yonkoma = dictionary.first { it.id == "yonkoma" }
        assertTrue(matchesTagQuery(yonkoma, "енкома")) // ё folded to е
        assertTrue(matchesTagQuery(yonkoma, "Ёнкома"))
        assertTrue(matchesTagQuery(yonkoma, "4-koma"))
        val postApocalyptic = dictionary.first { it.id == "post-apocalyptic" }
        assertTrue(matchesTagQuery(postApocalyptic, "постапокалиптика"))
        assertTrue(matchesTagQuery(postApocalyptic, "апокалипсис"))
        val josei = dictionary.first { it.id == "josei" }
        assertTrue(matchesTagQuery(josei, "дзёсей"))
        assertTrue(matchesTagQuery(josei, "дзесей")) // normalized spelling of Дзёсей / Дзёсэй
        val joi = dictionary.first { it.id == "yaoi" }
        assertTrue(matchesTagQuery(joi, "сенен-ай"))
        assertTrue(matchesTagQuery(joi, "shounen ai"))
        // Unrelated query finds nothing.
        assertTrue(dictionary.none { matchesTagQuery(it, "квантовая гравитация") })
    }

    // ------------------------------------------------------------------ adult gating

    @Test
    fun adultGatingHidesOnlyAdultGenreTagsButKeepsEroticaAndEcchi() {
        val off = visibleFilterTags(dictionary, adultEnabled = false).map { it.id }
        assertFalse("adult" in off)
        assertFalse("hentai" in off)
        assertFalse("mature" in off)
        assertTrue("erotica" in off)
        assertTrue("ecchi" in off)
        assertTrue("yaoi" in off)
        assertTrue("yuri" in off)
        val on = visibleFilterTags(dictionary, adultEnabled = true).map { it.id }
        assertEquals(dictionary.map { it.id }, on)
    }

    @Test
    fun sanitizedKeepsEroticaButStripsAdultOnlyTagsTypesAndRatings() {
        val filter = FilterDto(
            includeTags = listOf("erotica", "adult", "hentai", "ecchi"),
            excludeTags = listOf("mature", "harem"),
            types = listOf("MANGA", "HENTAI", "DOUJINSHI"),
            contentRatings = listOf("SUGGESTIVE", "ADULT"),
        )
        val safe = filter.sanitized(adultEnabled = false)
        assertEquals(listOf("erotica", "ecchi"), safe.includeTags)
        assertEquals(listOf("harem"), safe.excludeTags)
        assertEquals(listOf("MANGA"), safe.types)
        assertEquals(listOf("SUGGESTIVE"), safe.contentRatings)
        // Adult mode keeps everything.
        assertEquals(filter, filter.sanitized(adultEnabled = true))
    }

    @Test
    fun adultTitleGateIsRatingAndTypeBasedNotGenreBased() {
        val eroticaTags = listOf(com.mangalume.reader.sources.RawTagDto(key = "эротика", title = "Эротика"))
        // A suggestive/SAFE erotica title is an ordinary genre result and stays visible with 18+ off.
        val suggestive = TitleDto(
            key = "SEIMANGA:1", sourceId = "SEIMANGA", sourceName = "SEIMANGA", title = "Erotica",
            contentRating = "SUGGESTIVE", contentType = "MANGA", tags = eroticaTags,
        )
        val unrated = suggestive.copy(key = "SEIMANGA:2", contentRating = null)
        assertFalse(suggestive.isAdultContent())
        assertFalse(unrated.isAdultContent())
        // Actual 18+ titles are blocked item-by-item regardless of which genre filter selected them.
        val adultRated = suggestive.copy(key = "XCOMIC_RU:1", contentRating = "ADULT")
        val hentaiType = suggestive.copy(key = "XCOMIC_RU:2", contentRating = "SAFE", contentType = "HENTAI")
        val doujinType = suggestive.copy(key = "XCOMIC_RU:3", contentRating = "SAFE", contentType = "DOUJINSHI")
        assertTrue(adultRated.isAdultContent())
        assertTrue(hentaiType.isAdultContent())
        assertTrue(doujinType.isAdultContent())
    }

    // ------------------------------------------------------------------ alias expansion / legacy filters

    @Test
    fun tagAliasesExpandEroticaForEveryNativeSpelling() {
        val aliases = tagAliasesFor("erotica", dictionary)
        assertEquals("erotica", aliases.first())
        for (expected in listOf("Эротика", "Erotica", "Smut")) {
            assertTrue("erotica aliases missing $expected: $aliases", expected in aliases)
        }
        // Legacy saved filter values (label / alias / mixed case) resolve to the same canonical group.
        assertEquals(aliases, tagAliasesFor("Эротика", dictionary))
        assertEquals(aliases, tagAliasesFor("Smut", dictionary))
        assertEquals(aliases, tagAliasesFor("EROTICA", dictionary))
        // Unknown tags still produce a single-item group so nothing is silently dropped.
        assertEquals(listOf("unknown-tag"), tagAliasesFor("unknown-tag", dictionary))
    }

    @Test
    fun canonicalizedRewritesLegacyLabelsAndAliasesToCanonicalIds() {
        val legacy = FilterDto(
            includeTags = listOf("Эротика", "Smut", "erotica", "Дзёсей"),
            excludeTags = listOf("Эротика", "Сёнэн-ай", "harem"),
        )
        val canonical = legacy.canonicalized(dictionary)
        assertEquals(listOf("erotica", "josei"), canonical.includeTags)
        // Alias resolves to erotica which is already included, so it is dropped from excludes.
        assertEquals(listOf("yaoi", "harem"), canonical.excludeTags)
        // Already canonical filters are returned unchanged (same instance).
        val fresh = FilterDto(includeTags = listOf("erotica"), excludeTags = listOf("harem"))
        assertTrue(fresh === fresh.canonicalized(dictionary))
        // Empty dictionary leaves the filter untouched.
        assertTrue(legacy === legacy.canonicalized(emptyList()))
    }

    // ------------------------------------------------------------------ native filter compilation

    @Test
    fun singleEroticaFilterCompilesToOneNativeRequestWithAllAliases() {
        val filter = FilterDto(includeTags = listOf("erotica"))
        val requests = compileNativeFilters("", filter, dictionary)
        assertEquals(1, requests.size)
        val req = requests.single()
        assertEquals(1, req.includeTagAliases.size)
        val group = req.includeTagAliases.single()
        assertEquals("erotica", group.first())
        assertTrue("Эротика" in group)
        assertTrue("Smut" in group)
        assertTrue(req.excludeTagAliases.isEmpty())
        assertEquals("relevance", req.sort)
    }

    @Test
    fun singleFilterKeepsOtherConstraintsOnTheNativeRequest() {
        val filter = FilterDto(
            includeTags = listOf("Эротика"),
            excludeTags = listOf("yaoi"),
            tagMode = "all",
            states = listOf("ONGOING"),
            types = listOf("MANGA"),
            contentRatings = listOf("SUGGESTIVE"),
            sort = "popularity",
        )
        val req = compileNativeFilters("", filter, dictionary).single()
        assertEquals(
            listOf("erotica", "Эротика", "Erotica", "Эротикa", "Эротический", "Smut", "Смут"),
            req.includeTagAliases.single(),
        )
        assertEquals(1, req.excludeTagAliases.size)
        assertEquals("yaoi", req.excludeTagAliases.single().first())
        assertEquals(listOf("ONGOING"), req.includeStates)
        assertEquals(listOf("MANGA"), req.includeTypes)
        assertEquals(listOf("SUGGESTIVE"), req.includeContentRatings)
        assertEquals("popularity", req.sort)
    }

    @Test
    fun andModeSendsAllTagsInOneRequestWhileOrModeSendsOneVariantPerTag() {
        val both = FilterDto(includeTags = listOf("erotica", "ecchi"), tagMode = "all")
        val andReq = compileNativeFilters("", both, dictionary)
        assertEquals(1, andReq.size)
        assertEquals(2, andReq.single().includeTagAliases.size)
        assertEquals(listOf("erotica", "ecchi"), andReq.single().includeTagAliases.map { it.first() })

        val any = both.copy(tagMode = "any")
        val orReqs = compileNativeFilters("", any, dictionary)
        assertEquals(2, orReqs.size)
        assertEquals(listOf(listOf("erotica"), listOf("ecchi")), orReqs.map { r -> r.includeTagAliases.map { it.first() } })
        assertTrue(orReqs.all { it.includeStates == any.states && it.sort == any.sort })
        // Pages are shared across variants so an OR query stays within the per-source page budget.
        assertEquals(1, pagesPerNativeVariant(maxPages = 1, variants = 2))
        assertEquals(2, pagesPerNativeVariant(maxPages = 4, variants = 2))
        assertEquals(1, pagesPerNativeVariant(maxPages = 4, variants = 3))
        assertEquals(4, pagesPerNativeVariant(maxPages = 4, variants = 1))
        assertEquals(0, pagesPerNativeVariant(maxPages = 0, variants = 2))
    }

    @Test
    fun orModeWithTooManyTagsFallsBackToSingleBroadRequest() {
        val many = dictionary.take(MAX_OR_NATIVE_VARIANTS + 1).map { it.id }
        val filter = FilterDto(includeTags = many, tagMode = "any", excludeTags = listOf("hentai"))
        val reqs = compileNativeFilters("", filter, dictionary)
        assertEquals(1, reqs.size)
        assertTrue("no native include tags can be pushed for a broad OR", reqs.single().includeTagAliases.isEmpty())
        // Excludes are still pushed; the Rust evaluator applies the OR exactly.
        assertEquals(1, reqs.single().excludeTagAliases.size)
        assertEquals("hentai", reqs.single().excludeTagAliases.single().first())
    }

    @Test
    fun noTagsCompilesToSingleRequestWithExcludesOnly() {
        val filter = FilterDto(excludeTags = listOf("yaoi"), states = listOf("ONGOING"))
        val reqs = compileNativeFilters("query", filter, dictionary)
        assertEquals(1, reqs.size)
        assertTrue(reqs.single().includeTagAliases.isEmpty())
        assertEquals(1, reqs.single().excludeTagAliases.size)
        assertEquals("query", reqs.single().query)
    }

    // ------------------------------------------------------------------ result merge cap

    @Test
    fun fullCatalogPageDoesNotCrowdOutLiveHitsFromOtherSources() {
        assertTrue(SearchCoordinator.MAX_RESULT_ITEMS > SearchCoordinator.CATALOG_LIMIT)
        val catalog = (0 until SearchCoordinator.CATALOG_LIMIT).map { i ->
            TitleDto(key = "CAT:$i", sourceId = "CAT", sourceName = "CAT", title = "Catalog $i")
        }
        val live = listOf(
            TitleDto(key = "LIVE:1", sourceId = "LIVE", sourceName = "LIVE", title = "Live hit"),
        )
        val merged = mergeCatalogAndLive(catalog, live, SearchCoordinator.MAX_RESULT_ITEMS)
        assertEquals(SearchCoordinator.CATALOG_LIMIT + 1, merged.size)
        assertEquals("LIVE:1", merged.last().key)
    }

    // ------------------------------------------------------------------ dictionary drift guard

    @Test
    fun rustTagDictionaryContainsEroticaAndExpectedAliases() {
        val candidates = listOf(
            File("../rust/src/tags.rs"),
            File("rust/src/tags.rs"),
            File("C:/Users/Administrator/projects/mangalume/rust/src/tags.rs"),
        )
        val file = candidates.firstOrNull { it.isFile }
        assumeTrue("rust/src/tags.rs is not reachable from the test working directory", file != null)
        val source = file!!.readText(Charsets.UTF_8)
        val entries = Regex("""TagDef\s*\{\s*id:\s*"([^"]+)",\s*label:\s*"([^"]+)",\s*aliases:\s*&\[(.*?)]\s*}""", RegexOption.DOT_MATCHES_ALL)
            .findAll(source)
            .associate { m ->
                val aliases = Regex("\"([^\"]+)\"").findAll(m.groupValues[3]).map { it.groupValues[1] }.toList()
                m.groupValues[1] to TagInfo(m.groupValues[1], m.groupValues[2], aliases)
            }
        val erotica = entries["erotica"]
        assertNotNull("erotica tag missing from rust/src/tags.rs", erotica)
        assertEquals("Эротика", erotica!!.label)
        for (alias in listOf("Эротика", "Erotica", "Smut")) {
            assertTrue("erotica alias $alias missing", alias in erotica.aliases)
        }
        // Existing genres stay separate and keep their labels.
        assertEquals("Этти", entries["ecchi"]?.label)
        assertEquals("Исекай", entries["isekai"]?.label)
        assertTrue(entries.size >= 80)
        // The app-side search helper finds the real dictionary entry by the queries a user would type.
        assertTrue(matchesTagQuery(erotica, "эротика"))
        assertTrue(matchesTagQuery(erotica, "smut"))
        assertTrue(matchesTagQuery(entries.getValue("post-apocalyptic"), "постапокалиптика"))
        // Every alias of erotica yields a compilable native group.
        val group = tagAliasesFor("erotica", entries.values.toList())
        assertEquals("erotica", group.first())
        assertTrue("Smut" in group)
        assertNull(resolveTagInfo("совсем неизвестный жанр", entries.values.toList()))
    }
}
