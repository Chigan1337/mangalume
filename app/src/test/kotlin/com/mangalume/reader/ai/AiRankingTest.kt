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
        description: String? = null,
    ) = TitleDto(
        key = "SRC:$id",
        sourceId = "SRC",
        sourceName = "SRC",
        title = name,
        altTitles = alt,
        rating = rating,
        tags = tags.map { RawTagDto(it.first, it.second) },
        description = description,
    )

    private fun raw(key: String, label: String = key.replaceFirstChar { it.uppercase() }) = key to label

    private fun plan(
        queries: List<String> = listOf("исекай оружие"),
        include: List<String> = listOf("isekai", "action", "fantasy"),
        exclude: List<String> = emptyList(),
        hints: List<String> = emptyList(),
        tagMode: String = "all",
        sort: String = "relevance",
        titleCandidates: List<AiTitleCandidate> = emptyList(),
        plotKeywords: List<String> = emptyList(),
    ) = AiSearchPlan(
        queries = queries,
        includeTags = include,
        excludeTags = exclude,
        tagMode = tagMode,
        sort = sort,
        explanation = "Тест",
        titleHints = hints,
        titleCandidates = titleCandidates,
        plotKeywords = plotKeywords,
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
        assertTrue(top.hasSemanticMatch)
        assertTrue(top.reason.contains("Совпадает с описанием"))
        assertTrue(top.reason.contains("Исекай"))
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
        val localCandidates = (1..60).map { i ->
            title("$i", "Исекай тайтл $i", tags = listOf(raw("isekai", "Isekai")))
        }
        val rankedLocal = AiRanking.rankLocalTitles(localCandidates.map { LocalCandidate(it) }, plan(queries = listOf("исекай"), include = listOf("isekai")), "исекай", tags)
        val web = (1..25).map { i ->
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
        assertEquals(3, result.extraQueries.size)
        assertEquals("исекай мечник", result.extraQueries[0])
        assertTrue(result.extraQueries.contains("isekai sword"))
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
        val local = (1..60).map { title("$it", "Исекай $it", rating = 8f, tags = listOf(raw("isekai", "Isekai"))) }
        val rankedLocal = AiRanking.rankLocalTitles(local.map { LocalCandidate(it) }, plan(queries = listOf("исекай")), "исекай", tags)
        val web = (1..12).map {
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
        // Short single-word names link to titles that START with that word (GATE), not mid-title occurrences.
        assertTrue(AiRanking.titlesLikelySame(listOf("GATE: Where the JSDF Fought"), listOf("Gate")))
        assertTrue(AiRanking.titlesLikelySame(listOf("GATE - Jieitai Kanochi nite, Kaku Tatakaeri"), listOf("Gate")))
        assertTrue(AiRanking.titlesLikelySame(listOf("Врата: Там бьются наши воины"), listOf("Врата")))
        assertFalse(AiRanking.titlesLikelySame(listOf("Steins;Gate 0"), listOf("Gate")))
        assertFalse(AiRanking.titlesLikelySame(listOf("The New Gate"), listOf("Gate")))
        assertFalse(AiRanking.titlesLikelySame(listOf("Врата Штейна"), listOf("Врата")))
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

    @Test
    fun exactTitleCandidateWithNoTagsOutranksFiveTagPopularTitle() {
        val worldEnd = title("1", "Конец света для гарема", alt = listOf("World's End Harem"))
        val junk = title(
            "2", "Исекайный гарем героя", rating = 9.8f,
            tags = listOf(raw("isekai"), raw("action"), raw("fantasy"), raw("romance"), raw("ecchi")),
        )
        val p = plan(
            queries = listOf("мужчины вымирают"),
            include = listOf("isekai", "action", "fantasy", "romance", "ecchi"),
            titleCandidates = listOf(
                AiTitleCandidate(
                    title = "Конец света для гарема",
                    altTitles = listOf("World's End Harem", "Shuumatsu no Harem"),
                    why = "Мир, где мужчины почти вымерли",
                    confidence = 0.95f,
                )
            ),
            plotKeywords = listOf("мир без мужчин", "вымирание мужчин"),
        )
        val rawQuery = "Манга про то, как в мире почти не осталось мужчин"
        val input = listOf(LocalCandidate(junk, AiOrigin.CATALOG), LocalCandidate(worldEnd, AiOrigin.AI_TITLE))
        val ranked = AiRanking.rankLocalTitles(input, p, rawQuery, tags)
        assertEquals(listOf("SRC:1", "SRC:2"), ranked.map { it.title.key })
        val best = ranked[0]
        val tagJunk = ranked[1]
        assertTrue(best.titleMatch)
        assertTrue(best.hasSemanticMatch)
        assertEquals("Конец света для гарема", best.semanticTitleMatch?.title)
        assertFalse(tagJunk.titleMatch)
        assertFalse(tagJunk.hasSemanticMatch)
        assertNull(tagJunk.semanticTitleMatch)
        assertTrue(best.score >= 90f)
        assertTrue(best.score > tagJunk.score)
        assertTrue(best.reason.startsWith("Совпадает с «Конец света для гарема» — "))
        assertTrue(best.reason.contains("Мир, где мужчины почти вымерли"))
        assertTrue(tagJunk.reason.startsWith("Жанры: "))
        assertEquals(listOf("Исекай", "Экшен"), tagJunk.matchedTags.take(2))
        assertEquals(listOf("isekai", "action", "fantasy", "romance", "ecchi"), tagJunk.canonicalTags.toList())
        assertTrue(tagJunk.score <= 22f)

        // Even with sort=rating the popular tag-only title cannot jump over the exact semantic match.
        val rankedByRating = AiRanking.rankLocalTitles(input, p.copy(sort = "rating"), rawQuery, tags)
        assertEquals(listOf("SRC:1", "SRC:2"), rankedByRating.map { it.title.key })
        assertTrue(rankedByRating[0].score > rankedByRating[1].score)

        // Deterministic repeated run: keys and canonical tag order stay identical.
        val repeated = AiRanking.rankLocalTitles(input, p, rawQuery, tags)
        assertEquals(ranked.map { it.title.key }, repeated.map { it.title.key })
        assertEquals(ranked.map { it.canonicalTags.toList() }, repeated.map { it.canonicalTags.toList() })
    }

    @Test
    fun titleCandidateMatchesByEnglishAltTitleAndContainmentRanksBelowExact() {
        val exact = title("1", "Конец света для гарема", alt = listOf("World's End Harem"))
        val containment = title("2", "World's End Harem: After Story")
        val junk = title("3", "Обычный гарем", rating = 9f, tags = listOf(raw("harem"), raw("ecchi"), raw("romance")))
        val p = plan(
            queries = emptyList(),
            include = listOf("harem", "ecchi", "romance"),
            titleCandidates = listOf(
                AiTitleCandidate(
                    title = "World's End Harem",
                    altTitles = listOf("Shuumatsu no Harem"),
                    why = "Гарем после вымирания мужчин",
                    confidence = 0.8f,
                )
            ),
            plotKeywords = emptyList(),
        )
        val ranked = AiRanking.rankLocalTitles(
            listOf(LocalCandidate(exact), LocalCandidate(containment), LocalCandidate(junk)),
            p,
            "манга про мужчин",
            tags,
        )
        assertEquals(listOf("SRC:1", "SRC:2", "SRC:3"), ranked.map { it.title.key })
        assertEquals("World's End Harem", ranked[0].semanticTitleMatch?.title)
        assertEquals("World's End Harem", ranked[1].semanticTitleMatch?.title)
        assertTrue(ranked[0].titleMatch && ranked[1].titleMatch)
        assertTrue(ranked[0].score > ranked[1].score)
        assertTrue(ranked[1].score >= 62f)
        assertTrue(ranked[0].reason.contains("World's End Harem"))
        assertTrue(ranked[0].reason.contains("Гарем после вымирания мужчин"))
        assertFalse(ranked[2].hasSemanticMatch)
        assertTrue(ranked[1].score > ranked[2].score)
    }

    @Test
    fun titleCandidateTokenOverlapTierRespectsConfidence() {
        val local = title("1", "Хроники героя меча огня света ночи")
        val low = plan(
            queries = emptyList(),
            include = emptyList(),
            titleCandidates = listOf(
                AiTitleCandidate(title = "Хроники героя меча огня тьмы ночи", why = "Похожая история", confidence = 0.5f)
            ),
        )
        val high = low.copy(titleCandidates = listOf(low.titleCandidates[0].copy(confidence = 1f)))
        val lowRanked = AiRanking.rankLocalTitles(listOf(LocalCandidate(local)), low, "запрос", tags).single()
        val highRanked = AiRanking.rankLocalTitles(listOf(LocalCandidate(local)), high, "запрос", tags).single()
        assertTrue(lowRanked.titleMatch)
        assertTrue(lowRanked.hasSemanticMatch)
        assertEquals("Хроники героя меча огня тьмы ночи", lowRanked.semanticTitleMatch?.title)
        assertTrue(lowRanked.score >= 42f)
        assertTrue(highRanked.score > lowRanked.score)
    }

    @Test
    fun plotPhraseInDescriptionOutranksTagOnlyCandidate() {
        val semantic = title(
            "1", "Тихий город",
            rating = 5.0f,
            description = "В мире случилось вымирание мужчин, и почти не осталось мужчин.",
        )
        val tagOnly = title(
            "2", "Гаремный экшен", rating = 9.5f,
            tags = listOf(raw("harem"), raw("ecchi"), raw("romance"), raw("drama"), raw("isekai")),
        )
        val unrelated = title("3", "Романтика на крыше", rating = 6.0f, tags = listOf(raw("school"), raw("sports")))
        val p = plan(
            queries = listOf("мужчины вымирают"),
            include = listOf("harem", "ecchi", "romance", "drama", "isekai"),
            titleCandidates = emptyList(),
            plotKeywords = listOf("мир без мужчин", "вымирание мужчин"),
        )
        val ranked = AiRanking.rankLocalTitles(
            listOf(LocalCandidate(tagOnly), LocalCandidate(unrelated), LocalCandidate(semantic)),
            p,
            "в мире почти не осталось мужчин",
            tags,
        )
        assertEquals(listOf("SRC:1", "SRC:2", "SRC:3"), ranked.map { it.title.key })
        val sem = ranked[0]
        val tagsOnly = ranked[1]
        assertTrue(sem.hasSemanticMatch)
        assertFalse(sem.titleMatch)
        assertNull(sem.semanticTitleMatch)
        assertFalse(tagsOnly.hasSemanticMatch)
        assertTrue(sem.score > tagsOnly.score)
        assertTrue(sem.reason.startsWith("Совпадает с описанием: "))
        assertTrue(sem.reason.contains("вымирание мужчин"))
        assertTrue(tagsOnly.reason.startsWith("Жанры: "))
        assertTrue(tagsOnly.reason.contains("Гарем"))
        assertTrue(tagsOnly.matchedTags.isNotEmpty())
        assertTrue(ranked[2].reason.contains("тематике"))
    }

    @Test
    fun excludeTagsStillDropsExactTitleCandidateMatch() {
        val exact = title(
            "1", "Конец света для гарема", alt = listOf("World's End Harem"),
            tags = listOf(raw("harem"), raw("ecchi"), raw("isekai")),
        )
        val other = title("2", "Другой мир", tags = listOf(raw("isekai")))
        val p = plan(
            queries = emptyList(),
            include = listOf("isekai"),
            exclude = listOf("harem"),
            titleCandidates = listOf(
                AiTitleCandidate(title = "Конец света для гарема", altTitles = listOf("World's End Harem"), why = "Гарем", confidence = 1f)
            ),
        )
        val ranked = AiRanking.rankLocalTitles(listOf(LocalCandidate(exact), LocalCandidate(other)), p, "мужчины", tags)
        assertEquals(listOf("SRC:2"), ranked.map { it.title.key })
    }

    @Test
    fun llmCandidatesMapAiTitleOriginAndEncodeIt() {
        val input = listOf(
            LocalCandidate(title("1", "Конец света для гарема"), AiOrigin.AI_TITLE),
            LocalCandidate(title("2", "Исекай A"), AiOrigin.CATALOG),
            LocalCandidate(title("3", "Исекай B"), AiOrigin.LIVE),
            LocalCandidate(title("4", "Исекай C"), AiOrigin.WEB_RESOLVED),
        )
        val p = plan(
            queries = emptyList(),
            include = emptyList(),
            titleCandidates = listOf(AiTitleCandidate(title = "Конец света для гарема", why = "Вымирание мужчин")),
        )
        val ranked = AiRanking.rankLocalTitles(input, p, "мужчины", tags)
        assertEquals("SRC:1", ranked.first().title.key)
        assertEquals(AiOrigin.AI_TITLE, ranked.first().origin)
        val candidates = AiRanking.buildLlmCandidates(ranked, emptyList(), emptyMap(), tags)
        assertEquals("ai-title", candidates.first { it.id == "SRC:1" }.origin)
        assertEquals("catalog", candidates.first { it.id == "SRC:2" }.origin)
        assertEquals("live", candidates.first { it.id == "SRC:3" }.origin)
        assertEquals("web-resolved", candidates.first { it.id == "SRC:4" }.origin)
        val json = AiJson.parseJsonElement(AiRanking.encodeLlmCandidates(candidates)) as JsonArray
        val origins = json.map { AiJson.stringField(it as JsonObject, "origin") }.toSet()
        assertTrue("ai-title" in origins)
        assertTrue("web-resolved" in origins)

        val selection = AiRanking.assembleFinalResults(ranked, emptyList(), null)
        val aiItem = selection.items.first { it.origin == AiOrigin.AI_TITLE }
        assertFalse(aiItem.webInformed)
        val webItem = selection.items.first { it.origin == AiOrigin.WEB_RESOLVED }
        assertTrue(webItem.webInformed)
    }

    private fun rankedWeb(
        id: String,
        name: String,
        kind: WebMentionKind = WebMentionKind.TITLE,
        reason: String = "Найдено в сети: AniList",
    ) = RankedWeb(
        mention = WebMention(id = id, title = name, provider = AiWebProvider.ANILIST, kind = kind, url = "https://example.test/$id"),
        canonicalTags = emptySet(),
        score = 1f,
        matchedLabels = emptyList(),
        matchedTitles = false,
        reason = reason,
    )

    @Test
    fun resultLimitsExpandedForWiderResultLists() {
        assertEquals(48, AiRanking.MAX_LOCAL_RESULTS)
        assertEquals(48, AiRanking.MAX_LLM_LOCAL)
        assertEquals(16, AiRanking.MAX_LLM_WEB)
        assertEquals(8, AiRanking.MAX_WEB_ONLY)
    }

    @Test
    fun shortTitleCandidateGateMatchesLeadingWordTitlesOnly() {
        val gate = title("1", "GATE: Where the JSDF Fought")
        val gateAlt = title("2", "GATE - Jieitai Kanochi nite, Kaku Tatakaeri")
        val gateZero = title("3", "Gate 0: Jieitai Kanochi nite")
        val steinsGate = title("4", "Steins;Gate 0")
        val newGate = title("5", "The New Gate")
        val p = plan(
            queries = emptyList(),
            include = emptyList(),
            titleCandidates = listOf(
                AiTitleCandidate(title = "GATE", why = "Исекай с военными и огнестрельным оружием", confidence = 0.9f)
            ),
        )
        val ranked = AiRanking.rankLocalTitles(
            listOf(gate, gateAlt, gateZero, steinsGate, newGate).map { LocalCandidate(it) },
            p,
            "исекай с огнестрельным оружием",
            tags,
        )
        val byKey = ranked.associateBy { it.title.key }
        for (key in listOf("SRC:1", "SRC:2", "SRC:3")) {
            val item = byKey.getValue(key)
            assertTrue(item.titleMatch)
            assertTrue(item.hasSemanticMatch)
            assertEquals("GATE", item.semanticTitleMatch?.title)
            assertTrue(item.score >= 62f)
        }
        // All three GATE editions share the leading-word match and form the top group.
        assertEquals(setOf("SRC:1", "SRC:2", "SRC:3"), ranked.take(3).map { it.title.key }.toSet())
        assertTrue(ranked.take(3).all { it.titleMatch })
        for (key in listOf("SRC:4", "SRC:5")) {
            val item = byKey.getValue(key)
            assertFalse(item.titleMatch)
            assertFalse(item.hasSemanticMatch)
            assertNull(item.semanticTitleMatch)
        }
    }

    @Test
    fun assembleFinalResultsAppendsSemanticTailAfterPicksAndExcludesTagOnly() {
        val gate = title("1", "GATE: Where the JSDF Fought", alt = listOf("Врата: там бьются наши воины"))
        val gate2 = title("2", "GATE - Jieitai Kanochi nite, Kaku Tatakaeri")
        val gate3 = title("3", "Gate 0: Jieitai Kanochi nite")
        val desc = title("4", "Тихий город", description = "Исекай с огнестрельным оружием: солдаты и воины.")
        val tagOnly = (10..13).map { i ->
            title("$i", "Гаремный экшен $i", rating = 9.0f, tags = listOf(raw("isekai"), raw("action"), raw("fantasy"), raw("romance")))
        }
        val p = plan(
            queries = listOf("исекай огнестрельное оружие"),
            include = listOf("isekai", "action", "fantasy"),
            titleCandidates = listOf(
                AiTitleCandidate(
                    title = "GATE",
                    altTitles = listOf("Врата: там бьются наши воины"),
                    why = "Исекай с армией и оружием",
                    confidence = 0.9f,
                )
            ),
            plotKeywords = listOf("огнестрельное оружие"),
        )
        val ranked = AiRanking.rankLocalTitles(
            listOf(LocalCandidate(gate, AiOrigin.AI_TITLE), LocalCandidate(gate2), LocalCandidate(gate3), LocalCandidate(desc)) +
                tagOnly.map { LocalCandidate(it, AiOrigin.CATALOG) },
            p,
            "Исекай с огнестрельным оружием",
            tags,
        )
        val semanticKeys = ranked.filter { it.hasSemanticMatch || it.origin == AiOrigin.AI_TITLE }.map { it.title.key }
        assertTrue(semanticKeys.containsAll(listOf("SRC:1", "SRC:2", "SRC:3", "SRC:4")))
        val tagKeys = tagOnly.map { it.key }.toSet()
        val tagOnlyRanked = ranked.filter { it.title.key in tagKeys }
        assertEquals(4, tagOnlyRanked.size)
        assertTrue(tagOnlyRanked.none { it.hasSemanticMatch || it.origin == AiOrigin.AI_TITLE })
        assertEquals(4, semanticKeys.size)
        // Every semantic title outranks every tag-only filler.
        assertTrue(ranked.take(4).all { it.title.key in semanticKeys })
        assertTrue(ranked.drop(4).all { it.title.key in tagKeys })

        // The LLM picked only 2 works (one description match + the exact GATE).
        val ranking = AiRankingResult(
            picks = listOf(
                AiPick("SRC:4", "Описание подходит"),
                AiPick("SRC:1", "Точное совпадение"),
            ),
            extraQueries = listOf("исекай оружие"),
        )
        val selection = AiRanking.assembleFinalResults(ranked, emptyList(), ranking)
        assertTrue(selection.usedLlmOrder)
        // Picks first (LLM order + pick reasons), then the remaining semantic titles (AI_TITLE/semantic),
        // never the tag-only fillers.
        assertEquals(listOf("SRC:4", "SRC:1", "SRC:2", "SRC:3"), selection.items.map { it.title.key })
        assertEquals("Описание подходит", selection.items[0].reason)
        assertEquals("Точное совпадение", selection.items[1].reason)
        val gate2Ranked = ranked.first { it.title.key == "SRC:2" }
        assertEquals(gate2Ranked.reason, selection.items[2].reason)
        assertEquals(gate2Ranked.origin, selection.items[2].origin)
        assertEquals(gate2Ranked.score, selection.items[2].score, 0.001f)
        assertEquals(gate2Ranked.matchedTags, selection.items[2].matchedTags)
        assertTrue(selection.items.none { it.title.key in tagKeys })
        assertEquals(listOf("исекай оружие"), selection.extraQueries)

        // A tag-only title explicitly picked by the LLM stays, but no further tag-only titles are appended.
        val tagKey = tagOnly.first().key
        val withTagPick = AiRanking.assembleFinalResults(
            ranked,
            emptyList(),
            AiRankingResult(picks = listOf(AiPick("SRC:1", "Точное совпадение"), AiPick(tagKey, "Выбран ИИ"))),
        )
        assertEquals(listOf("SRC:1", tagKey, "SRC:2", "SRC:3", "SRC:4"), withTagPick.items.map { it.title.key })
    }

    @Test
    fun assembleFinalResultsCapsSemanticTailAndAppendsWebTailAfterPickedWeb() {
        val local = (1..60).map { i ->
            title("$i", "Гаремный экшен $i", rating = 7f, tags = listOf(raw("isekai", "Isekai")), description = "Исекай с огнестрельным оружием, том $i.")
        }
        val p = plan(
            queries = listOf("огнестрельное оружие"),
            include = listOf("isekai"),
            plotKeywords = listOf("огнестрельное оружие"),
        )
        val rankedLocal = AiRanking.rankLocalTitles(local.map { LocalCandidate(it) }, p, "исекай с огнестрельным оружием", tags)
        assertTrue(rankedLocal.all { it.hasSemanticMatch })

        val web = (1..12).map { rankedWeb("web:anilist:$it", "Gun Isekai Story $it") } +
            rankedWeb("web:bing:1", "Подборка исекаев", kind = WebMentionKind.MENTION)
        val firstPick = rankedLocal[0].title.key
        val secondPick = rankedLocal[5].title.key
        val ranking = AiRankingResult(
            picks = listOf(AiPick("web:anilist:3", "В сети: подходит"), AiPick(firstPick, "Первый"), AiPick(secondPick, "Шестой")),
        )
        // Duplicate by normalized title under a different id must be deduped from the web tail.
        val webWithDuplicate = web + rankedWeb("web:anilist:99", "gun isekai story 4")
        val selection = AiRanking.assembleFinalResults(rankedLocal, webWithDuplicate, ranking)
        assertTrue(selection.usedLlmOrder)
        // Local: 2 picks + 46 semantic tail items, capped at 48.
        assertEquals(48, selection.items.size)
        assertEquals(listOf(firstPick, secondPick), selection.items.take(2).map { it.title.key })
        assertEquals(48, selection.items.map { it.title.key }.distinct().size)
        assertEquals("Первый", selection.items[0].reason)
        // Web: picked web first (pick reason), then the remaining TITLE mentions, capped at 8, deduped.
        assertEquals(8, selection.webOnly.size)
        assertEquals("web:anilist:3", selection.webOnly[0].id)
        assertEquals("В сети: подходит", selection.webOnly[0].reason)
        assertEquals(8, selection.webOnly.map { it.id }.distinct().size)
        assertEquals(8, selection.webOnly.map { it.title.lowercase() }.distinct().size)
        assertTrue(selection.webOnly.none { it.id == "web:anilist:99" })
        assertTrue(selection.webOnly.none { it.id == "web:bing:1" })
        // Tiny local cap still keeps picked web + web tail up to maxWeb.
        val small = AiRanking.assembleFinalResults(rankedLocal, webWithDuplicate, ranking, maxLocal = 3, maxWeb = 4)
        assertEquals(3, small.items.size)
        assertEquals(4, small.webOnly.size)
        assertEquals("web:anilist:3", small.webOnly[0].id)
    }

    @Test
    fun descriptionEnrichmentTargetsPreferAiTitlesAndSkipDescribedOrSourceless() {
        assertTrue(AiRanking.needsDescription(title("1", "Без описания")))
        assertTrue(AiRanking.needsDescription(title("2", "Короткое", description = "  мало текста  ")))
        assertFalse(AiRanking.needsDescription(title("3", "С описанием", description = "Достаточно длинное описание сюжета для ранжирования.")))

        val described = title("1", "С описанием", description = "Достаточно длинное описание сюжета для ранжирования.")
        val ai = (2..5).map { i -> title("$i", "AI $i") }
        val plain = (6..12).map { i -> title("$i", "Обычный $i") }
        val blankSource = TitleDto(key = "NO:1", sourceId = "", sourceName = "", title = "Без источника")
        val ranked = (
            ai.mapIndexed { i, t -> RankedLocal(t, emptySet(), AiOrigin.AI_TITLE, 60f - i, emptyList(), "r", hasSemanticMatch = true) } +
                RankedLocal(described, emptySet(), AiOrigin.AI_TITLE, 90f, emptyList(), "r", hasSemanticMatch = true) +
                plain.mapIndexed { i, t -> RankedLocal(t, emptySet(), AiOrigin.CATALOG, 30f - i, emptyList(), "r") } +
                RankedLocal(blankSource, emptySet(), AiOrigin.AI_TITLE, 99f, emptyList(), "r", hasSemanticMatch = true)
            ).sortedByDescending { it.score }
        val targets = AiRanking.selectDescriptionEnrichmentTargets(ranked, maxAiTitles = 3, maxTotal = 5)
        // AI_TITLE matches first (blank sourceId and already-described titles skipped), then the top-ranked remainder.
        assertEquals(listOf("SRC:2", "SRC:3", "SRC:4", "SRC:5", "SRC:6"), targets.map { it.key })
        val defaults = AiRanking.selectDescriptionEnrichmentTargets(ranked)
        assertEquals(40, AiRanking.ENRICH_MAX_TARGETS)
        assertEquals(20, AiRanking.ENRICH_MAX_AI_TITLES)
        assertTrue(defaults.size <= 40)
        assertEquals(listOf("SRC:2", "SRC:3", "SRC:4", "SRC:5"), defaults.take(4).map { it.key })
        assertTrue(AiRanking.selectDescriptionEnrichmentTargets(emptyList()).isEmpty())
    }

    @Test
    fun prepareTitleCandidatesNormalizesDedupesClampsAndSkipsEmptyWorks() {
        val prepared = AiRanking.prepareTitleCandidates(
            listOf(
                AiTitleCandidate(
                    title = "  Solo   Leveling ",
                    altTitles = listOf("Solo Leveling", "Поднятие уровня в одиночку", "!!!"),
                    confidence = 1.5f,
                ),
                AiTitleCandidate(title = "!!!", altTitles = listOf("???")),
                AiTitleCandidate(title = "Nana", altTitles = listOf("ナナ"), confidence = Float.NaN),
                AiTitleCandidate(title = "Low", confidence = -2f),
            )
        )
        assertEquals(3, prepared.size)
        val solo = prepared[0]
        assertEquals("  Solo   Leveling ", solo.candidate.title)
        assertEquals(listOf("solo leveling", "поднятие уровня в одиночку"), solo.norms)
        assertEquals(listOf("sololeveling", "поднятиеуровняводиночку"), solo.compacts)
        assertEquals(2, solo.tokenSets.size)
        assertTrue("solo" in solo.tokenSets[0])
        assertTrue("leveling" in solo.tokenSets[0])
        assertTrue(solo.tokenSets[1].isNotEmpty())
        assertEquals(1f, solo.confidence, 0.0001f)

        val nana = prepared[1]
        assertEquals(listOf("nana", "ナナ"), nana.norms)
        assertEquals(0f, nana.confidence, 0.0001f) // NaN -> 0
        assertEquals(0f, prepared[2].confidence, 0.0001f) // negative -> 0

        assertTrue(AiRanking.prepareTitleCandidates(emptyList()).isEmpty())
        assertTrue(AiRanking.prepareTitleCandidates(listOf(AiTitleCandidate(title = "  "))).isEmpty())
    }

    @Test
    fun prepareTitleHintsNormalizesAndPrecomputesMeaningfulTokensOnce() {
        val hints = AiRanking.prepareTitleHints(listOf("  Solo   Leveling ", "!!!", "", "Врата: Там бьются наши воины"))
        assertEquals(2, hints.size)
        val solo = hints[0]
        assertEquals("solo leveling", solo.norm)
        assertEquals("Solo   Leveling", solo.raw)
        assertTrue("solo" in solo.tokens && "leveling" in solo.tokens)
        val gate = hints[1]
        assertEquals("врата там бьются наши воины", gate.norm)
        assertTrue(gate.tokens.isNotEmpty())
        assertTrue(AiRanking.prepareTitleHints(emptyList()).isEmpty())
    }

    @Test
    fun preparedPlanStructuresKeepCandidateAndHintRankingResultsIdentical() {
        // Multiple calls over the same plan/pool (as the controller does) stay deterministic and keep the
        // exact title-candidate / hint / plot scores after the per-call precompute refactor.
        val exact = title("1", "Конец света для гарема", alt = listOf("World's End Harem"))
        val hinted = title("2", "Поднятие уровня в одиночку", alt = listOf("Solo Leveling"))
        val desc = title("3", "Тихий город", description = "В мире случилось вымирание мужчин, и почти не осталось мужчин.")
        val p = plan(
            queries = listOf("мужчины вымирают"),
            include = listOf("harem"),
            hints = listOf("Solo Leveling"),
            titleCandidates = listOf(
                AiTitleCandidate(
                    title = "World's End Harem",
                    altTitles = listOf("Конец света для гарема", "Shuumatsu no Harem"),
                    why = "Мир, где мужчины почти вымерли",
                    confidence = 0.8f,
                )
            ),
            plotKeywords = listOf("мир без мужчин", "вымирание мужчин"),
        )
        val input = listOf(LocalCandidate(desc), LocalCandidate(hinted), LocalCandidate(exact))
        val first = AiRanking.rankLocalTitles(input, p, "Манга про то, как в мире почти не осталось мужчин", tags)
        val second = AiRanking.rankLocalTitles(input, p, "Манга про то, как в мире почти не осталось мужчин", tags)
        assertEquals(first.map { it.title.key to it.score }, second.map { it.title.key to it.score })
        assertEquals("SRC:1", first[0].title.key)
        assertTrue(first[0].titleMatch)
        assertTrue(first[0].score >= 90f)
        assertEquals("World's End Harem", first[0].semanticTitleMatch?.title)
        assertTrue(first.first { it.title.key == "SRC:2" }.titleMatch)
        assertTrue(first.first { it.title.key == "SRC:3" }.hasSemanticMatch)
        assertFalse(first.first { it.title.key == "SRC:3" }.titleMatch)
    }
}
