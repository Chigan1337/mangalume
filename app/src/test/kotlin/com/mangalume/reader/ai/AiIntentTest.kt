package com.mangalume.reader.ai

import com.mangalume.reader.data.TagInfo
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AiIntentTest {

    private val tags = AiTagCatalog.tags

    @Test
    fun jsonExtractionHandlesFencesProseAndNestedBraces() {
        val fenced = "```json\n{\"queries\":[\"исекай\"],\"explanation\":\"Ищем {не блок}\"}\n```"
        val obj = AiJson.extractJsonObject(fenced)
        assertNotNull(obj)
        assertEquals("Ищем {не блок}", AiJson.stringField(obj!!, "explanation"))

        val prose = "Вот план поиска:\n{\"a\":{\"b\":\"}\"}, \"c\":\"\\\"цитата\\\"\"}\nГотово!"
        val nested = AiJson.extractJsonObject(prose)
        assertNotNull(nested)
        assertEquals("}", AiJson.stringField(AiJson.objField(nested!!, "a")!!, "b"))
        assertEquals("\"цитата\"", AiJson.stringField(nested, "c"))

        val broken = "{\"queries\": [\"исекай\", ], }"
        assertNull(AiJson.extractJsonObject(broken))
        assertNull(AiJson.extractJsonObject("просто текст без json"))
        assertNull(AiJson.extractJsonObject(""))
    }

    @Test
    fun parsePlanCanonicalizesTagsDedupesCapsAndSanitizesFields() {
        val raw = """
            ```json
            {
              "queries": ["  исекай   оружие ", "isekai weapon", "ISekai   weapon", "", "reincarnated weapon"],
              "includeTags": ["isekai", "Исекай", "Isekai", "unknown-tag", "Sci Fi", "fantasy", "action", "adventure", "romance", "comedy"],
              "excludeTags": ["Гарем", "harem", "romance", "unknown"],
              "tagMode": "ANY",
              "sort": "rating",
              "explanation": "  Ищем   исекай-мангу   с оружием.  ",
              "titleHints": ["Solo Leveling", "solo leveling", "  "]
            }
            ```
        """.trimIndent()
        val plan = AiIntentParser.parsePlan(raw, "манга про исекай с оружием", tags, adultAllowed = false)
        assertEquals(listOf("исекай оружие", "isekai weapon", "reincarnated weapon"), plan.queries)
        assertEquals(listOf("isekai", "sci-fi", "fantasy", "action", "adventure"), plan.includeTags)
        // includeTags is capped at 5 (romance was 6th and dropped), so the explicit exclude "romance" stays.
        assertEquals(listOf("harem", "romance"), plan.excludeTags)
        assertEquals("any", plan.tagMode)
        assertEquals("rating", plan.sort)
        assertEquals("Ищем исекай-мангу с оружием.", plan.explanation)
        assertEquals(listOf("Solo Leveling"), plan.titleHints)
    }

    @Test
    fun parsePlanDropsAdultGatedTagsOnlyWhenAdultIsOff() {
        val raw = """{"queries":["тест"],"includeTags":["adult","hentai","mature","erotica","isekai"],"excludeTags":["adult","harem"]}"""
        val safe = AiIntentParser.parsePlan(raw, "запрос", tags, adultAllowed = false)
        assertEquals(listOf("erotica", "isekai"), safe.includeTags)
        assertEquals(listOf("harem"), safe.excludeTags)

        val all = AiIntentParser.parsePlan(raw, "запрос", tags, adultAllowed = true)
        assertEquals(listOf("adult", "hentai", "mature", "erotica", "isekai"), all.includeTags)
        assertEquals(listOf("harem"), all.excludeTags) // exclude overlaps include? adult-only drops from exclude when adult off only
    }

    @Test
    fun parsePlanFallsBackDeterministicallyWhenJsonIsBroken() {
        val raw = "```json\n{\"queries\": [\"исекай оружие\"], \"includeTags\": [\"isekai\"], ???"
        val plan = AiIntentParser.parsePlan(raw, "манга про исекай с оружием без гарема", tags, adultAllowed = false)
        assertTrue(plan.queries.isNotEmpty())
        assertEquals("исекай оружием", plan.queries.first())
        assertTrue("isekai" in plan.includeTags)
        assertTrue("harem" in plan.excludeTags)
        assertEquals("all", plan.tagMode)
        assertEquals("relevance", plan.sort)
        assertTrue(plan.explanation.startsWith("Подбираю по запросу"))
        assertTrue(plan.explanation.length <= AiIntentParser.MAX_EXPLANATION)
    }

    @Test
    fun fallbackPlanDoesNotDetectAdultTagsWhenAdultIsOff() {
        val plan = AiIntentParser.fallbackPlan("манга про исекай без хентая и без гарема", tags, adultAllowed = false)
        assertTrue("isekai" in plan.includeTags)
        assertTrue("harem" in plan.excludeTags)
        assertFalse("hentai" in plan.excludeTags)
        assertFalse("adult" in plan.excludeTags)
        val adultPlan = AiIntentParser.fallbackPlan("манга про исекай без хентая", tags, adultAllowed = true)
        assertTrue("hentai" in adultPlan.excludeTags)
    }

    @Test
    fun parsePlanFillsMissingQueriesFromRawQueryAndGenericExplanation() {
        val raw = """{"includeTags":["isekai"],"tagMode":"weird","sort":"unknown"}"""
        val plan = AiIntentParser.parsePlan(raw, "манга про исекай", tags, adultAllowed = false)
        assertEquals(listOf("исекай", "манга про исекай"), plan.queries)
        assertEquals("all", plan.tagMode)
        assertEquals("relevance", plan.sort)
        assertEquals("Подбираю: Исекай", plan.explanation)

        val empty = AiIntentParser.parsePlan("{}", "что-нибудь интересное", tags, adultAllowed = false)
        assertTrue(empty.queries.isNotEmpty())
        assertTrue(empty.includeTags.isEmpty())
        assertTrue(empty.queries.first().contains("интересное"))
        val notPlan = AiIntentParser.parsePlan("{\"foo\":\"bar\"}", "манга про исекай", tags, adultAllowed = false)
        assertTrue(notPlan.queries.isNotEmpty())
    }

    @Test
    fun filterForPlanSanitizesAdultSortAndTagMode() {
        val plan = AiSearchPlan(
            queries = listOf("q"),
            includeTags = listOf("isekai", "fantasy", "action"),
            excludeTags = listOf("harem"),
            tagMode = "any",
            sort = "rating",
        )
        val filter = AiIntentParser.filterForPlan(plan, adultAllowed = false)
        assertEquals(listOf("isekai", "fantasy", "action"), filter.includeTags)
        assertEquals(listOf("harem"), filter.excludeTags)
        assertEquals("any", filter.tagMode)
        assertEquals("rating", filter.sort)
        assertTrue(filter.contentRatings.isEmpty())

        val single = AiIntentParser.filterForPlan(plan.copy(includeTags = listOf("isekai"), tagMode = "any", sort = "weird"), false)
        assertEquals("all", single.tagMode)
        assertEquals("relevance", single.sort)
    }

    @Test
    fun planCacheKeyNormalizesCaseYoWhitespaceAdultAndLanguage() {
        val a = AiIntentParser.planCacheKey("  Манга ПРО Исёкай  ", false, "RU")
        val b = AiIntentParser.planCacheKey("манга про исекай", false, "ru")
        assertEquals(a, b)
        assertFalse(a == AiIntentParser.planCacheKey("манга про исекай", true, "ru"))
        assertFalse(a == AiIntentParser.planCacheKey("манга про исекай", false, "en"))
        assertTrue(a.startsWith("v2|"))
        assertTrue(a.endsWith("|a=0|l=ru"))
    }

    @Test
    fun parseTitleCandidatesAcceptsObjectsAndStringsNormalizesAndCaps() {
        val longWhy = "Очень длинное объяснение ".repeat(12)
        val raw = """
            {
              "titleCandidates": [
                {"title":"  Конец   света для гарема ","altTitles":["World's End Harem","worlds end harem","","Конец света для гарема","Shuumatsu no Harem","Canary","Fifth Alt"],"why":"  Мир,   где почти не осталось мужчин. ","confidence":1.5},
                {"title":"Рай наоборот","alt":"Parallel Paradise","reason":"$longWhy","confidence":"0.8"},
                "  Solo   Leveling ",
                {"title":"конец света для гарема","confidence":0.9},
                {"title":"World's End Harem","confidence":0.9},
                {"title":"   ","confidence":0.9},
                {"name":"Nana","alternativeTitles":["ナナ","Nana"],"confidence":"abc"},
                {"title":"Work 3","confidence":-2},
                {"title":"Work 4"},
                {"title":"Work 5"},
                {"title":"Work 6"},
                {"title":"Work 7"}
              ]
            }
        """.trimIndent()
        val plan = AiIntentParser.parsePlan(raw, "манга про мир без мужчин", tags, adultAllowed = false)

        // 12 entries -> deduped to 9 unique works, capped at 8; original LLM order preserved.
        assertEquals(
            listOf(
                "Конец света для гарема", "Рай наоборот", "Solo Leveling", "Nana",
                "Work 3", "Work 4", "Work 5", "Work 6",
            ),
            plan.titleCandidates.map { it.title },
        )
        val first = plan.titleCandidates[0]
        assertEquals("Мир, где почти не осталось мужчин.", first.why)
        assertEquals(1f, first.confidence, 0.0001f)
        // Alt titles: deduped, blank/title-echo dropped, capped at MAX_TITLE_ALT.
        assertEquals(
            listOf("World's End Harem", "Shuumatsu no Harem", "Canary", "Fifth Alt"),
            first.altTitles,
        )
        val second = plan.titleCandidates[1]
        assertEquals(listOf("Parallel Paradise"), second.altTitles)
        assertTrue(second.why.endsWith("…"))
        assertTrue(second.why.length <= AiIntentParser.MAX_WHY_CHARS)
        assertEquals(0.8f, second.confidence, 0.0001f)
        // Plain string candidate: default confidence, no alt titles.
        val third = plan.titleCandidates[2]
        assertEquals(AiIntentParser.DEFAULT_TITLE_CONFIDENCE, third.confidence, 0.0001f)
        assertTrue(third.altTitles.isEmpty())
        // "name" + "alternativeTitles" aliases; non-numeric confidence -> default; self-alt dropped.
        val nana = plan.titleCandidates[3]
        assertEquals("Nana", nana.title)
        assertEquals(listOf("ナナ"), nana.altTitles)
        assertEquals(AiIntentParser.DEFAULT_TITLE_CONFIDENCE, nana.confidence, 0.0001f)
        assertEquals(0f, plan.titleCandidates[4].confidence, 0.0001f) // -2 clamped to 0
    }

    @Test
    fun parseTitleCandidatesLengthCapsTruncateLongFields() {
        val raw = """{"titleCandidates":[{"title":"${"Т".repeat(200)}","altTitles":["${"A".repeat(200)}"],"why":"${"ы".repeat(300)}","confidence":0.7}]}"""
        val plan = AiIntentParser.parsePlan(raw, "запрос", tags, adultAllowed = false)
        val c = plan.titleCandidates.single()
        assertEquals(AiIntentParser.MAX_TITLE_CANDIDATE_CHARS, c.title.length)
        assertEquals(AiIntentParser.MAX_ALT_CHARS, c.altTitles.single().length)
        assertEquals(AiIntentParser.MAX_WHY_CHARS, c.why.length)
        assertTrue(c.title.endsWith("…"))
    }

    @Test
    fun parsePlanAcceptsTitleCandidatesOnlyAndMirrorsTitleHints() {
        val raw = """{"titleCandidates":[{"title":"Конец света для гарема","altTitles":["World's End Harem"],"confidence":0.95},"Рай наоборот"]}"""
        val plan = AiIntentParser.parsePlan(raw, "манга про то как в мире почти не осталось мужчин", tags, adultAllowed = false)
        assertEquals(listOf("Конец света для гарема", "Рай наоборот"), plan.titleCandidates.map { it.title })
        // Legacy titleHints mirror primary titles when the model returned none.
        assertEquals(listOf("Конец света для гарема", "Рай наоборот"), plan.titleHints)
        // Queries and plotKeywords are filled conservatively from the raw query.
        assertTrue(plan.queries.isNotEmpty())
        assertEquals(listOf("мире", "почти", "осталось", "мужчин"), plan.plotKeywords)
        assertTrue(plan.includeTags.isEmpty())
    }

    @Test
    fun parsePlanSanitizesPlotKeywordsAndCapsAtFive() {
        val raw = """{"queries":["мир без мужчин"],"plotKeywords":[" мир без мужчин ","Мир  без мужчин","  ","вымирание мужчин","гарем","постапокалипсис","лишнее","ещё одно"],"titleHints":["Свой заголовок"],"titleCandidates":["World's End Harem"]}"""
        val plan = AiIntentParser.parsePlan(raw, "запрос", tags, adultAllowed = false)
        assertEquals(
            listOf("мир без мужчин", "вымирание мужчин", "гарем", "постапокалипсис", "лишнее"),
            plan.plotKeywords,
        )
        // Explicit titleHints are kept as returned.
        assertEquals(listOf("Свой заголовок"), plan.titleHints)

        val single = AiIntentParser.parsePlan("""{"queries":["q"],"plotKeywords":"мир без мужчин"}""", "запрос", tags, false)
        assertEquals(listOf("мир без мужчин"), single.plotKeywords)

        val alias = AiIntentParser.parsePlan("""{"queries":["q"],"keywords":["вымирание мужчин"]}""", "запрос", tags, false)
        assertEquals(listOf("вымирание мужчин"), alias.plotKeywords)

        val long = AiIntentParser.parsePlan("""{"queries":["q"],"plotKeywords":["${"п".repeat(150)}"]}""", "запрос", tags, false)
        assertEquals(AiIntentParser.MAX_PLOT_KEYWORD_CHARS, long.plotKeywords.single().length)
    }

    @Test
    fun legacyJsonWithoutNewFieldsParsesWithDefaults() {
        val plan = AiIntentParser.parsePlan(
            """{"queries":["isekai"],"includeTags":["isekai"],"explanation":"ok"}""",
            "манга про исекай с оружием",
            tags,
            adultAllowed = false,
        )
        assertTrue(plan.titleCandidates.isEmpty())
        assertEquals(listOf("исекай", "оружием"), plan.plotKeywords)
        assertEquals("ok", plan.explanation)

        // Old cached JSON (no titleCandidates/plotKeywords keys) still deserializes via defaults.
        val decoded = Json { ignoreUnknownKeys = true }.decodeFromString(
            AiSearchPlan.serializer(),
            """{"queries":["исекай"],"includeTags":["isekai"],"tagMode":"all","sort":"relevance"}""",
        )
        assertTrue(decoded.titleCandidates.isEmpty())
        assertTrue(decoded.plotKeywords.isEmpty())
        assertEquals(listOf("исекай"), decoded.queries)
    }

    @Test
    fun fallbackPlanDerivesPlotKeywordsAndLeavesTitleCandidatesEmpty() {
        val plan = AiIntentParser.fallbackPlan("манга про исекай с оружием без гарема", tags, adultAllowed = false)
        assertTrue(plan.titleCandidates.isEmpty())
        assertEquals(listOf("исекай", "оружием"), plan.plotKeywords)

        val plot = AiIntentParser.fallbackPlan("манга про то как в мире почти не осталось мужчин", tags, adultAllowed = false)
        assertTrue(plot.titleCandidates.isEmpty())
        assertTrue("мужчин" in plot.plotKeywords)
        assertTrue(plot.plotKeywords.size <= 4)
        // «не» in the middle of a plot sentence is not treated as an exclusion clause.
        assertTrue("осталось" in plot.plotKeywords)

        val empty = AiIntentParser.fallbackPlan("   ", tags, adultAllowed = false)
        assertTrue(empty.plotKeywords.isEmpty())
        assertTrue(empty.titleCandidates.isEmpty())
    }

    @Test
    fun catalogSearchTermsIncludeQueriesHintsAndSignificantTokens() {
        val plan = AiSearchPlan(
            queries = listOf("исекай оружие", "isekai weapon"),
            includeTags = listOf("isekai", "action"),
            titleHints = listOf("Solo Leveling"),
        )
        val terms = AiIntentParser.catalogSearchTerms(plan, "манга про исекай с оружием")
        assertTrue("исекай оружие" in terms)
        assertTrue("isekai weapon" in terms)
        assertTrue("Solo Leveling" in terms)
        assertTrue("исекай" in terms)
        assertTrue("оружие" in terms)
        assertTrue("isekai" in terms)
        assertTrue(terms.size <= 9)
        assertEquals(terms.map { it.lowercase() }.distinct().size, terms.size)
    }

    @Test
    fun modelsPayloadParserReadsIdsAndIgnoresGarbage() {
        val body = """{"object":"list","data":[{"id":"deepseek-v4.1-flash"},{"id":"glm-5.3"},{"nope":1},"x"]}"""
        assertEquals(listOf("deepseek-v4.1-flash", "glm-5.3"), AiModels.parseIds(body))
        assertTrue(AiModels.parseIds("not json").isEmpty())
        assertTrue(AiModels.parseIds("{\"data\":[]}").isEmpty())
    }

    @Test
    fun chatRequestBodyIncludesVerifiedReasoningAndJsonMode() {
        val messages = listOf(AiChatMessage("system", "sys"), AiChatMessage("user", "usr"))
        val body = buildChatRequestBody(
            model = "deepseek-v4.1-flash",
            messages = messages,
            temperature = 0.25,
            maxTokens = 3000,
            reasoningEffort = "high",
            jsonMode = true,
        )
        assertEquals("deepseek-v4.1-flash", AiJson.stringField(body, "model"))
        assertEquals("high", AiJson.stringField(body, "reasoning_effort"))
        assertEquals("json_object", AiJson.objField(body, "response_format")?.let { AiJson.stringField(it, "type") })
        assertEquals(3000, AiJson.int(body, "max_tokens"))
        val sent = body["messages"] as JsonArray
        assertEquals(2, sent.size)
        assertEquals("sys", AiJson.stringField(sent[0] as JsonObject, "content"))

        val without = buildChatRequestBody(
            model = "m",
            messages = messages,
            temperature = 0.0,
            maxTokens = 64,
            reasoningEffort = "high",
            jsonMode = false,
            includeReasoning = false,
            useMaxCompletionTokens = true,
        )
        assertNull(without["reasoning_effort"])
        assertNull(without["response_format"])
        assertNull(without["max_tokens"])
        assertEquals(64, AiJson.int(without, "max_completion_tokens"))

        val droppedFormat = buildChatRequestBody("m", messages, 0.2, 100, "medium", jsonMode = true, includeResponseFormat = false)
        assertEquals("medium", AiJson.stringField(droppedFormat, "reasoning_effort"))
        assertNull(droppedFormat["response_format"])
    }

    @Test
    fun httpErrorsMapToFriendlyKindsAndRussianMessages() {
        val auth = mapAiHttpError(401, """{"error":{"code":"invalid_api_key","message":"API key is missing or malformed"}}""", "deepseek-v4.1-flash")
        assertEquals(AiErrorKind.AUTH, auth.kind)
        assertTrue(auth.message!!.contains("API-ключ"))

        val model = mapAiHttpError(404, """{"error":{"message":"unknown model","code":"model_not_found"}}""", "nope")
        assertEquals(AiErrorKind.MODEL_NOT_FOUND, model.kind)
        assertTrue(model.message!!.contains("nope"))

        assertEquals(AiErrorKind.RATE_LIMIT, mapAiHttpError(429, "{}", "m").kind)
        assertEquals(AiErrorKind.SERVER, mapAiHttpError(503, "bad gateway", "m").kind)
        val bad = mapAiHttpError(400, """{"error":{"message":"temperature is too high"}}""", "m")
        assertEquals(AiErrorKind.BAD_REQUEST, bad.kind)
        assertTrue(bad.message!!.contains("temperature is too high"))
        assertEquals(AiErrorKind.CONFIG, mapAiHttpError(404, "not found", "m").kind)
    }

    @Test
    fun tagCanonicalizationWorksWithCustomDictionary() {
        val dict = listOf(
            TagInfo("isekai", "Исекай", listOf("Isekai", "Попаданец")),
            TagInfo("harem", "Гарем", listOf("Harem")),
            TagInfo("fantasy", "Фэнтези"),
        )
        val plan = AiIntentParser.parsePlan(
            """{"queries":["исекай"],"includeTags":["Попаданец","Фэнтези","unknown"],"excludeTags":["Harem"]}""",
            "исекай",
            dict,
            adultAllowed = false,
        )
        assertEquals(listOf("isekai", "fantasy"), plan.includeTags)
        assertEquals(listOf("harem"), plan.excludeTags)
    }
}
