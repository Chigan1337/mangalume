package com.mangalume.reader.ai

import com.mangalume.reader.sources.RawTagDto
import com.mangalume.reader.sources.TitleDto
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AiRankingTest {

    private val tags = AiTagCatalog.tags

    private fun title(
        id: String,
        name: String,
        alt: List<String> = emptyList(),
        rating: Float = 0f,
        tags: List<Pair<String, String>> = emptyList(),
    ) = TitleDto(
        key = "SRC:$id",
        sourceId = "SRC",
        sourceName = "SRC",
        title = name,
        altTitles = alt,
        rating = rating,
        tags = tags.map { RawTagDto(it.first, it.second) },
    )

    private fun raw(key: String, label: String = key.replaceFirstChar { it.uppercase() }) = key to label

    private fun plan(
        queries: List<String> = listOf("исекай оружие"),
        include: List<String> = listOf("isekai", "action", "fantasy"),
        exclude: List<String> = emptyList(),
        hints: List<String> = emptyList(),
        tagMode: String = "all",
        sort: String = "relevance",
    ) = AiSearchPlan(
        queries = queries,
        includeTags = include,
        excludeTags = exclude,
        tagMode = tagMode,
        sort = sort,
        explanation = "Тест",
        titleHints = hints,
    )

    @Test
    fun localRankingScoresTagOverlapAndQueryMatchAboveUnrelatedTitles() {
        val isekai = title(
            "1", "Исекай: Владыка клинков", rating = 8.5f,
            tags = listOf(raw("isekai", "Isekai"), raw("action", "Action"), raw("fantasy", "Fantasy")),
        )
        val romance = title("2", "Романтика на крыше", rating = 6.0f, tags = listOf(raw("romance", "Romance"), raw("school", "School")))
        val weak = title("3", "Хроники другого мира", rating = 7.0f, tags = listOf(raw("isekai", "Isekai")))
        val ranked = AiRanking.rankLocalTitles(
            listOf(LocalCandidate(romance), LocalCandidate(weak), LocalCandidate(isekai)),
            plan(),
            "манга про исекай с оружием",
            tags,
        )
        assertEquals(listOf("SRC:1", "SRC:3", "SRC:2"), ranked.map { it.title.key })
        val top = ranked.first()
        assertEquals(listOf("isekai", "action", "fantasy"), top.canonicalTags.toList())
        assertEquals(listOf("Исекай", "Экшен", "Фэнтези"), top.matchedTags)
        assertTrue(top.reason.contains("Исекай"))
        assertTrue(top.reason.contains("совпадение с запросом"))
        assertTrue(ranked[2].reason.contains("тематике"))
    }

    @Test
    fun localRankingDropsTitlesWithExcludedTags() {
        val harem = title("1", "Гарем в другом мире", tags = listOf(raw("isekai", "Isekai"), raw("harem", "Harem"), raw("fantasy", "Fantasy")))
        val clean = title("2", "Исекай без гарема", tags = listOf(raw("isekai", "Isekai"), raw("fantasy", "Fantasy")))
        val ranked = AiRanking.rankLocalTitles(
            listOf(LocalCandidate(harem), LocalCandidate(clean)),
            plan(exclude = listOf("harem")),
            "исекай",
            tags,
        )
        assertEquals(listOf("SRC:2"), ranked.map { it.title.key })
    }

    @Test
    fun titleHintBoostsMatchingAlternateTitle() {
        val hinted = title("1", "Поднятие уровня в одиночку", alt = listOf("Solo Leveling"), tags = listOf(raw("system", "System"), raw("action", "Action")))
        val isekai = title("2", "Обычный исекай с системой", tags = listOf(raw("isekai", "Isekai"), raw("system", "System"), raw("action", "Action")))
        val ranked = AiRanking.rankLocalTitles(
            listOf(LocalCandidate(isekai), LocalCandidate(hinted)),
            plan(queries = listOf("исекай система"), include = listOf("isekai", "system"), hints = listOf("Solo Leveling")),
            "манга где гг попаданец и у него система, как Solo Leveling",
            tags,
        )
        assertEquals("SRC:1", ranked.first().title.key)
        assertTrue(ranked.first().score > ranked[1].score)
    }

    @Test
    fun ratingBreaksTiesAndSortRatingIncreasesItsWeight() {
        val low = title("1", "Исекай A", rating = 6.0f, tags = listOf(raw("isekai", "Isekai")))
        val high = title("2", "Исекай B", rating = 9.0f, tags = listOf(raw("isekai", "Isekai")))
        val ranked = AiRanking.rankLocalTitles(
            listOf(LocalCandidate(low), LocalCandidate(high)),
            plan(queries = listOf("исекай"), include = listOf("isekai"), sort = "rating"),
            "исекай",
            tags,
        )
        assertEquals(listOf("SRC:2", "SRC:1"), ranked.map { it.title.key })
        val highTie = AiRanking.rankLocalTitles(
            listOf(LocalCandidate(low), LocalCandidate(high)),
            plan(queries = listOf("исекай"), include = listOf("isekai"), sort = "rating"),
            "исекай",
            tags,
        ).first().score
        val highRelevance = AiRanking.rankLocalTitles(
            listOf(LocalCandidate(low), LocalCandidate(high)),
            plan(queries = listOf("исекай"), include = listOf("isekai"), sort = "relevance"),
            "исекай",
            tags,
        ).first().score
        assertTrue(highTie > highRelevance)
    }

    @Test
    fun webRankingCanonicalizesProviderLabelsAndDropsExcludedTags() {
        val isekai = WebMention(
            id = "web:anilist:1",
            title = "Isekai Sword Story",
            provider = AiWebProvider.ANILIST,
            kind = WebMentionKind.TITLE,
            tags = listOf("Action", "Fantasy", "Isekai", "Swordplay", "Super Power"),
            score = 8.2f,
            popularity = 50000,
        )
        val harem = WebMention(
            id = "web:anilist:2",
            title = "Harem Isekai",
            provider = AiWebProvider.ANILIST,
            kind = WebMentionKind.TITLE,
            tags = listOf("Isekai", "Female Harem"),
        )
        val romance = WebMention(
            id = "web:anilist:3",
            title = "Школьная романтика",
            provider = AiWebProvider.SHIKIMORI,
            kind = WebMentionKind.TITLE,
            tags = listOf("Романтика", "Школа"),
        )
        val ranked = AiRanking.rankWebMentions(listOf(romance, harem, isekai), plan(exclude = listOf("harem")), "исекай оружие", tags)
        assertEquals(listOf("web:anilist:1", "web:anilist:3"), ranked.map { it.mention.id })
        val top = ranked.first()
        assertTrue("isekai" in top.canonicalTags && "action" in top.canonicalTags && "fantasy" in top.canonicalTags && "super-power" in top.canonicalTags)
        assertEquals(listOf("Исекай", "Экшен", "Фэнтези"), top.matchedLabels)
        assertTrue(top.reason.contains("AniList"))
        assertTrue(ranked[1].reason.contains("Shikimori"))
    }

    @Test
    fun llmCandidatesCapCountsMergeWebInfoAndSkipDuplicates() {
        val localCandidates = (1..30).map { i ->
            title("$i", "Исекай тайтл $i", tags = listOf(raw("isekai", "Isekai")))
        }
        val rankedLocal = AiRanking.rankLocalTitles(localCandidates.map { LocalCandidate(it) }, plan(queries = listOf("исекай"), include = listOf("isekai")), "исекай", tags)
        val web = (1..15).map { i ->
            WebMention(
                id = "web:anilist:$i",
                title = if (i == 1) "Исекай тайтл 1" else "Web Isekai $i",
                provider = AiWebProvider.ANILIST,
                kind = WebMentionKind.TITLE,
                tags = listOf("Isekai", "Action"),
                score = 8.0f,
                popularity = 1000 - i,
            )
        }
        val rankedWeb = AiRanking.rankWebMentions(web, plan(queries = listOf("исекай"), include = listOf("isekai")), "исекай", tags)
        val matchedKey = rankedLocal.first().title.key
        val matched = mapOf(matchedKey to listOf(web[0]))
        val candidates = AiRanking.buildLlmCandidates(rankedLocal, rankedWeb, matched, tags)
        assertEquals(AiRanking.MAX_LLM_LOCAL, candidates.count { it.origin.startsWith("catalog") || it.origin.startsWith("live") || it.origin.startsWith("web-resolved") })
        assertEquals(AiRanking.MAX_LLM_WEB, candidates.count { it.origin == "web" })
        assertEquals(AiRanking.MAX_LLM_LOCAL + AiRanking.MAX_LLM_WEB, candidates.size)
        assertFalse(candidates.any { it.id == "web:anilist:1" }) // deduped against local title
        val first = candidates.first { it.id == matchedKey }
        assertTrue(first.web.contains("AniList"))
        assertTrue(first.origin.contains("+web"))
        assertTrue("action" in first.tags)
        assertEquals(candidates.size, candidates.map { it.id }.distinct().size)

        val json = AiJson.parseJsonElement(AiRanking.encodeLlmCandidates(candidates)) as JsonArray
        assertEquals(candidates.size, json.size)
        val firstObj = json[0] as JsonObject
        assertEquals(matchedKey, AiJson.stringField(firstObj, "id"))
        assertNotNull(firstObj["title"])
    }

    @Test
    fun llmCandidateBuilderHandlesWebOnlyTitlesWithoutLocalResults() {
        val web = listOf(
            WebMention(
                id = "web:anilist:7", title = "Sword Isekai", altTitle = "Меч исекая",
                provider = AiWebProvider.ANILIST, kind = WebMentionKind.TITLE, tags = listOf("Isekai", "Action"), score = 8.0f,
            ),
        )
        val rankedWeb = AiRanking.rankWebMentions(web, plan(queries = listOf("исекай")), "исекай", tags)
        val candidates = AiRanking.buildLlmCandidates(emptyList(), rankedWeb, emptyMap(), tags)
        assertEquals(1, candidates.size)
        assertEquals("web", candidates[0].origin)
        assertEquals("web:anilist:7", candidates[0].id)
        assertEquals("AniList", candidates[0].web)
        assertTrue("isekai" in candidates[0].tags)
    }

    @Test
    fun parseRankingResultValidatesIdsDeduplicatesAndTruncates() {
        val longReason = "Очень длинная причина ".repeat(20)
        val raw = """
            ```json
            {"picks":[
              {"id":"web:anilist:5","reason":"  Исекай с мечом  "},
              {"id":"MANGALIB:1","reason":"$longReason"},
              {"id":"MANGALIB:1","reason":"дубликат"},
              {"id":"unknown:9","reason":"нельзя"},
              {"id":"","reason":"пусто"},
              "garbage",
              {"id":"MANGALIB:2","reason":""}
            ],"extraQueries":["  исекай мечник ","ISEKAI МЕЧНИК","isekai sword","третий лишний"],"webSummary":"  AniList нашёл исекаи с мечами.  "}
            ```
        """.trimIndent()
        val valid = setOf("web:anilist:5", "MANGALIB:1", "MANGALIB:2")
        val result = AiRanking.parseRankingResult(raw, valid)
        assertNotNull(result)
        assertEquals(listOf("web:anilist:5", "MANGALIB:1", "MANGALIB:2"), result!!.picks.map { it.id })
        assertEquals("Исекай с мечом", result.picks[0].reason)
        assertTrue(result.picks[1].reason.length <= 140)
        assertEquals("Подходит под запрос", result.picks[2].reason)
        assertEquals(2, result.extraQueries.size)
        assertEquals("исекай мечник", result.extraQueries[0])
        assertEquals("AniList нашёл исекаи с мечами.", result.webSummary)

        assertNull(AiRanking.parseRankingResult("не json", valid))
        assertNull(AiRanking.parseRankingResult("""{"webSummary":"без picks"}""", valid))
        assertNull(AiRanking.parseRankingResult("""{"picks":"oops"}""", valid))
        val empty = AiRanking.parseRankingResult("""{"picks":[],"extraQueries":[],"webSummary":""}""", valid)
        assertNotNull(empty)
        assertTrue(empty!!.picks.isEmpty())
        assertNull(empty.webSummary)
    }

    @Test
    fun assembleFinalResultsUsesLlmOrderAndReasons() {
        val a = title("1", "Первый", tags = listOf(raw("isekai", "Isekai")))
        val b = title("2", "Второй", tags = listOf(raw("isekai", "Isekai")))
        val c = title("3", "Третий", tags = listOf(raw("isekai", "Isekai")))
        val rankedLocal = AiRanking.rankLocalTitles(listOf(LocalCandidate(a), LocalCandidate(b), LocalCandidate(c)), plan(queries = listOf("исекай")), "исекай", tags)
        val web = WebMention(
            id = "web:anilist:5", title = "Web Sword", provider = AiWebProvider.ANILIST,
            kind = WebMentionKind.TITLE, tags = listOf("Isekai"), url = "https://anilist.co/manga/5",
        )
        val rankedWeb = AiRanking.rankWebMentions(listOf(web), plan(queries = listOf("исекай")), "исекай", tags)
        val ranking = AiRankingResult(
            picks = listOf(
                AiPick("web:anilist:5", "В сети: меч и исекай"),
                AiPick("SRC:2", "Второй подходит"),
                AiPick("SRC:1", "Первый подходит"),
                AiPick("missing", "игнор"),
            ),
            extraQueries = listOf("исекай меч"),
            webSummary = "Сеть нашла Web Sword.",
        )
        val selection = AiRanking.assembleFinalResults(rankedLocal, rankedWeb, ranking)
        assertTrue(selection.usedLlmOrder)
        assertEquals(listOf("SRC:2", "SRC:1"), selection.items.map { it.title.key })
        assertEquals(listOf("Второй подходит", "Первый подходит"), selection.items.map { it.reason })
        assertEquals(1, selection.webOnly.size)
        assertEquals("web:anilist:5", selection.webOnly[0].id)
        assertEquals("В сети: меч и исекай", selection.webOnly[0].reason)
        assertEquals("https://anilist.co/manga/5", selection.webOnly[0].url)
        assertEquals(listOf("исекай меч"), selection.extraQueries)
    }

    @Test
    fun assembleFinalResultsFallsBackToLocalRankingWhenNoValidPicks() {
        val local = (1..30).map { title("$it", "Исекай $it", rating = 8f, tags = listOf(raw("isekai", "Isekai"))) }
        val rankedLocal = AiRanking.rankLocalTitles(local.map { LocalCandidate(it) }, plan(queries = listOf("исекай")), "исекай", tags)
        val web = (1..8).map {
            WebMention(id = "web:anilist:$it", title = "Web Isekai $it", provider = AiWebProvider.ANILIST, kind = WebMentionKind.TITLE)
        }
        val rankedWeb = AiRanking.rankWebMentions(web, plan(queries = listOf("исекай")), "исекай", tags)
        val fallback = AiRanking.assembleFinalResults(
            rankedLocal,
            rankedWeb,
            AiRankingResult(picks = listOf(AiPick("unknown", "x")), extraQueries = listOf("лишний"), webSummary = "x"),
        )
        assertFalse(fallback.usedLlmOrder)
        assertEquals(AiRanking.MAX_LOCAL_RESULTS, fallback.items.size)
        assertEquals(rankedLocal.take(AiRanking.MAX_LOCAL_RESULTS).map { it.title.key }, fallback.items.map { it.title.key })
        assertEquals(rankedLocal.first().reason, fallback.items.first().reason)
        assertEquals(AiRanking.MAX_WEB_ONLY, fallback.webOnly.size)
        assertTrue(fallback.extraQueries.isEmpty())

        val nullRanking = AiRanking.assembleFinalResults(rankedLocal, emptyList(), null)
        assertFalse(nullRanking.usedLlmOrder)
        assertEquals(AiRanking.MAX_LOCAL_RESULTS, nullRanking.items.size)
        assertTrue(nullRanking.webOnly.isEmpty())
    }

    @Test
    fun titlesLikelySameMatchesAlternateTitlesAndLoosePunctuation() {
        assertTrue(AiRanking.titlesLikelySame(listOf("Solo Leveling"), listOf("Na Honjaman Level Up", "Solo Leveling")))
        assertTrue(AiRanking.titlesLikelySame(listOf("Исекай: Владыка клинков"), listOf("Исекай Владыка клинков")))
        assertTrue(AiRanking.titlesLikelySame(listOf("Sousou no Frieren"), listOf("Sousou no Frieren: Beyond Journey's End")))
        assertTrue(AiRanking.titlesLikelySame(listOf("The Promised Neverland"), listOf("Yakusoku no Neverland", "The Promised Neverland")))
        assertFalse(AiRanking.titlesLikelySame(listOf("Романтика на крыше"), listOf("Исекай: Владыка клинков")))
        assertFalse(AiRanking.titlesLikelySame(emptyList(), listOf("x")))
    }

    @Test
    fun buildWebContextIncludesOnlyMentionPagesAndCapsThem() {
        val mentions = listOf(
            WebMention(id = "web:anilist:1", title = "Structured Title", provider = AiWebProvider.ANILIST, kind = WebMentionKind.TITLE, description = "ignored"),
            WebMention(id = "web:wiki:1", title = "Исекай", provider = AiWebProvider.WIKIPEDIA, kind = WebMentionKind.MENTION, description = "статья о жанре"),
            WebMention(id = "web:bing:1", title = "Подборка манги", provider = AiWebProvider.BING, kind = WebMentionKind.MENTION, description = "топ тайтлов"),
        )
        val context = AiRanking.buildWebContext(mentions)
        assertFalse(context.contains("Structured Title"))
        assertTrue(context.contains("[Википедия] Исекай: статья о жанре"))
        assertTrue(context.contains("[Bing] Подборка манги: топ тайтлов"))
        assertEquals("", AiRanking.buildWebContext(mentions, max = 0))
    }
}
