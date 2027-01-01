package com.mangalume.reader.ai

import com.mangalume.reader.sources.RawTagDto
import com.mangalume.reader.sources.TitleDto
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure JVM tests for the «Что почитать дальше» AI curator (no Android framework, no real network). */
class AiCuratorTest {

    private val cacheJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private fun title(
        key: String,
        name: String,
        alt: List<String> = emptyList(),
        rating: Float = 0f,
        contentRating: String? = null,
        contentType: String? = null,
        tags: List<Pair<String, String>> = emptyList(),
        sourceId: String = "SRC",
    ): TitleDto = TitleDto(
        key = key,
        sourceId = sourceId,
        sourceName = sourceId,
        title = name,
        altTitles = alt,
        rating = rating,
        contentRating = contentRating,
        contentType = contentType,
        tags = tags.map { RawTagDto(it.first, it.second) },
    )

    private fun prefsCurator(
        prefs: FakePrefs = FakePrefs(),
        clock: () -> Long = { 1_000L },
        config: AiConfig = AiConfig(),
        catalogSearch: suspend (String, Boolean) -> List<TitleDto> = { _, _ -> emptyList() },
    ): AiCurator = AiCurator(
        prefs = prefs,
        configProvider = { config },
        clock = clock,
        catalogSearch = catalogSearch,
    )

    private fun chatJson(content: String): String =
        """{"model":"test-model","choices":[{"index":0,"message":{"role":"assistant","content":${JsonPrimitive(content)}},"finish_reason":"stop"}]}"""

    private fun clientReturning(content: String, onRequest: (String) -> Unit = {}): AiClient {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val buffer = Buffer()
            request.body?.writeTo(buffer)
            onRequest(buffer.readUtf8())
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(chatJson(content).toResponseBody("application/json".toMediaType()))
                .build()
        }.build()
        return AiClient(client = http)
    }

    // ------------------------------------------------------------------ profile hash

    @Test
    fun profileHashIsStableNormalizedAndSensitiveToKeyFields() {
        val base = CuratorProfileInput(
            libraryTitles = listOf("Solo Leveling", "Маг-целитель: Новый старт"),
            recentTitles = listOf("Берсерк"),
            topTags = listOf("Экшен", "Фэнтези"),
            topRatedTitles = listOf("Ванпанчмен"),
            shelfNames = listOf("Любимое"),
            adultAllowed = false,
            language = "ru",
        )
        val hash = curatorProfileHash(base)
        assertEquals(64, hash.length)
        assertTrue(hash.all { it in "0123456789abcdef" })
        assertEquals(hash, curatorProfileHash(base.copy()))

        // Order, case, punctuation, extra spaces and ё/е are normalized away.
        val messy = base.copy(
            libraryTitles = listOf("  маг-целитель:   новый старт ", "SOLO   LEVELING!", "", "solo-leveling"),
            topTags = listOf("фэнтези", "ЭКШЕН"),
            recentTitles = listOf("  БЕРСЕРК "),
            shelfNames = listOf("любимое"),
        )
        assertEquals(hash, curatorProfileHash(messy))
        // Language region suffix is normalized ("ru-RU" == "ru").
        assertEquals(hash, curatorProfileHash(base.copy(language = "ru-RU")))
        // topRatedTitles only enriches the prompt and is not part of the cache key.
        assertEquals(hash, curatorProfileHash(base.copy(topRatedTitles = listOf("Другое"))))

        // Every key field changes the hash.
        assertTrue(hash != curatorProfileHash(base.copy(adultAllowed = true)))
        assertTrue(hash != curatorProfileHash(base.copy(language = "en")))
        assertTrue(hash != curatorProfileHash(base.copy(libraryTitles = listOf("Solo Leveling"))))
        assertTrue(hash != curatorProfileHash(base.copy(recentTitles = listOf("Ванпанчмен"))))
        assertTrue(hash != curatorProfileHash(base.copy(topTags = listOf("Экшен"))))
        assertTrue(hash != curatorProfileHash(base.copy(shelfNames = listOf("Позже"))))
    }

    // ------------------------------------------------------------------ prompt building

    @Test
    fun buildCuratorMessagesIncludesProfileRulesSchemaAndAdultBan() {
        val profile = CuratorProfileInput(
            libraryTitles = listOf("Solo Leveling", "Маг-целитель: Новый старт"),
            recentTitles = listOf("Берсерк"),
            topTags = listOf("Экшен", "Фэнтези"),
            topRatedTitles = listOf("Ванпанчмен"),
            shelfNames = listOf("Любимое", "В читаю"),
            adultAllowed = false,
            language = "ru",
        )
        val messages = buildCuratorMessages(profile)
        assertEquals(listOf("system", "user"), messages.map { it.role })
        val system = messages[0].content
        val user = messages[1].content

        // System: role, task, hallucination ban, 18+ ban, language, spoilers, schema, altTitles cap.
        assertTrue(system.contains("книжный куратор манги, манхвы и вебтунов"))
        assertTrue(Regex("5.6 РЕАЛЬНО существующих").containsMatchIn(system))
        assertTrue(system.contains("НИКОГДА не выдумывай"))
        assertTrue(system.contains("пропусти"))
        assertTrue(system.contains("18+ контент запрещён"))
        assertTrue(system.contains("хентай"))
        assertTrue(system.contains("эротик"))
        assertFalse(system.contains("18+ контент разрешён"))
        assertTrue(system.contains("русский (ru)"))
        assertTrue(system.contains("спойлеров"))
        assertTrue(system.contains("до 4 других РЕАЛЬНЫХ названий"))
        assertTrue(system.contains("почему вам"))
        assertTrue(system.contains("\"picks\""))
        assertTrue(system.contains("\"title\""))
        assertTrue(system.contains("\"altTitles\""))
        assertTrue(system.contains("\"why\""))
        assertTrue(system.contains("\"query\""))
        assertTrue(system.contains("библиотеке"))

        // User: compact profile + exclusion note + schema reminder.
        assertTrue(user.contains("В библиотеке: 2 тайтла"))
        assertTrue(user.contains("Solo Leveling"))
        assertTrue(user.contains("Маг-целитель: Новый старт"))
        assertTrue(user.contains("НЕ рекомендуй"))
        assertTrue(user.contains("Берсерк"))
        assertTrue(user.contains("Ванпанчмен"))
        assertTrue(user.contains("Экшен; Фэнтези"))
        assertTrue(user.contains("Любимое; В читаю"))
        assertTrue(user.contains("18+ контент запрещён"))
        assertTrue(user.contains("русский (ru)"))
        assertTrue(user.contains("уже есть в библиотеке"))
        assertTrue(user.contains("\"picks\""))
        assertTrue(user.contains("\"altTitles\""))
        assertTrue(user.contains("почему вам"))
    }

    @Test
    fun buildCuratorMessagesCoversEmptyProfileAdultAllowedAndLanguages() {
        val adultEn = buildCuratorMessages(CuratorProfileInput(adultAllowed = true, language = "en"))
        val system = adultEn[0].content
        val user = adultEn[1].content
        assertTrue(system.contains("18+ контент разрешён"))
        assertFalse(system.contains("18+ контент запрещён"))
        assertTrue(system.contains("английский (en)"))
        assertTrue(user.contains("В библиотеке: 0 тайтлов"))
        assertTrue(user.contains("Библиотека пуста"))
        assertTrue(user.contains("популярные"))
        assertFalse(user.contains("НЕ рекомендуй"))
        assertTrue(user.contains("18+ режим: разрешён"))
        assertTrue(user.contains("английский (en)"))

        val allRu = buildCuratorMessages(CuratorProfileInput(language = "all"))
        assertTrue(allRu[0].content.contains("Язык не ограничен (all)"))
        assertTrue(allRu[1].content.contains("любой (all)"))
        assertTrue(allRu[0].content.contains("18+ контент запрещён"))

        val blankLang = buildCuratorMessages(CuratorProfileInput(language = "  "))
        assertTrue(blankLang[0].content.contains("русский (ru)"))
    }

    @Test
    fun curatorPromptCapsLongProfileListsCompactly() {
        val profile = CuratorProfileInput(
            libraryTitles = (1..40).map { "Тайтл библиотеки номер $it" },
            recentTitles = (1..30).map { "Недавнее $it" },
            topTags = (1..30).map { "Тег $it" },
            shelfNames = (1..20).map { "Полка $it" },
        )
        val user = buildCuratorMessages(profile)[1].content
        assertTrue(user.contains("В библиотеке: 40 тайтлов"))
        assertTrue(user.contains("Тайтл библиотеки номер 25"))
        assertFalse(user.contains("Тайтл библиотеки номер 26"))
        assertTrue(user.contains("… и ещё 15"))
        assertTrue(user.contains("Недавнее 12"))
        assertFalse(user.contains("Недавнее 13"))
        assertTrue(user.contains("Тег 12"))
        assertFalse(user.contains("Тег 13"))
        assertTrue(user.contains("Полка 10"))
        assertFalse(user.contains("Полка 11"))
    }

    // ------------------------------------------------------------------ tolerant parsing

    @Test
    fun parseCuratorResponseAcceptsFencedJsonAndFlexibleAltTitles() {
        val fenced = """
            Вот подборка:
            ```json
            {"picks":[
              {"title":"  Поднятие   уровня в одиночку ","altTitles":["Solo Leveling","Na Honjaman Level Up"],"why":"  Любите   экшен и прокачку. ","query":"solo leveling"},
              {"title":"Врата: Там бьются наши воины","alt":"GATE / Gate: Jieitai Kanochi nite, Kaku Tatakaeri","alternativeTitles":["Врата"],"reason":"Похоже на ваши военные фэнтези.","searchQuery":"поиск: gate"},
              {"title":"Берсерк"}
            ]}
            ```
            Готово
        """.trimIndent()
        val picks = parseCuratorResponse(fenced)
        assertEquals(3, picks.size)
        assertEquals("Поднятие уровня в одиночку", picks[0].title)
        assertEquals(listOf("Solo Leveling", "Na Honjaman Level Up"), picks[0].altTitles)
        assertEquals("Любите экшен и прокачку.", picks[0].why)
        assertEquals("solo leveling", picks[0].query)
        assertEquals("Врата: Там бьются наши воины", picks[1].title)
        assertEquals(listOf("GATE", "Gate: Jieitai Kanochi nite, Kaku Tatakaeri", "Врата"), picks[1].altTitles)
        assertEquals("Похоже на ваши военные фэнтези.", picks[1].why)
        assertEquals("gate", picks[1].query)
        assertEquals("Берсерк", picks[2].title)
        assertTrue(picks[2].altTitles.isEmpty())
        assertEquals("", picks[2].why)
        assertEquals("", picks[2].query)
    }

    @Test
    fun parseCuratorResponseAcceptsTopLevelArrayAndPlainStringPicks() {
        val raw = """Подборка: [{"title":"Берсерк","why":"Классика тёмного фэнтези."}, "Ванпанчмен", {"title":"  "}, 42, null]"""
        val picks = parseCuratorResponse(raw)
        assertEquals(listOf("Берсерк", "Ванпанчмен"), picks.map { it.title })
        assertEquals("Классика тёмного фэнтези.", picks[0].why)

        val fencedArray = "```json\n[{\"title\":\"Берсерк\"}]\n```"
        assertEquals(listOf("Берсерк"), parseCuratorResponse(fencedArray).map { it.title })
    }

    @Test
    fun parseCuratorResponseSanitizesDedupesAndCaps() {
        val longTitle = "А".repeat(200)
        val longWhy = "Б".repeat(400)
        val longAlt = "В".repeat(200)
        val raw = """
            {"picks":[
              {"title":"$longTitle","why":"$longWhy","altTitles":["$longAlt","Альт 2","Альт 3","Альт 4","Альт 5","Альт 6"]},
              {"title":"  "},
              {"title":"Solo Leveling","altTitles":["Поднятие уровня в одиночку"]},
              {"title":"solo   leveling!"},
              {"title":"Поднятие уровня в одиночку"},
              {"title":"Другой тайтл","altTitles":["Solo Leveling"]},
              {"title":"Тайтл 1"},{"title":"Тайтл 2"},{"title":"Тайтл 3"},{"title":"Тайтл 4"},
              {"title":"Тайтл 5"},{"title":"Тайтл 6"},{"title":"Тайтл 7"},{"title":"Тайтл 8"},
              {"title":"Тайтл 9"},{"title":"Тайтл 10"}
            ]}
        """.trimIndent()
        val picks = parseCuratorResponse(raw)
        assertEquals(8, picks.size)
        val first = picks[0]
        assertEquals(140, first.title.length)
        assertTrue(first.title.endsWith("…"))
        assertEquals(160, first.why.length)
        assertEquals(4, first.altTitles.size)
        assertEquals(120, first.altTitles[0].length)
        assertEquals(listOf("Альт 2", "Альт 3", "Альт 4"), first.altTitles.drop(1))
        // Duplicates by title and by previously seen alt titles are dropped; LLM order is preserved.
        assertEquals(
            listOf("Solo Leveling", "Тайтл 1", "Тайтл 2", "Тайтл 3", "Тайтл 4", "Тайтл 5", "Тайтл 6"),
            picks.drop(1).map { it.title },
        )
    }

    @Test
    fun parseCuratorResponseReturnsEmptyForGarbageOrMissingPicks() {
        assertTrue(parseCuratorResponse("").isEmpty())
        assertTrue(parseCuratorResponse("просто текст без json").isEmpty())
        assertTrue(parseCuratorResponse("{}").isEmpty())
        assertTrue(parseCuratorResponse("""{"picks":"oops"}""").isEmpty())
        assertTrue(parseCuratorResponse("""{"picks":[{"why":"без названия"},{"title":"  "}]}""").isEmpty())
        assertTrue(parseCuratorResponse("""{"error":{"message":"bad"}}""").isEmpty())
        assertTrue(parseCuratorResponse("""{"picks":[]}""").isEmpty())
        assertTrue(parseCuratorResponse("[1, 2, null]").isEmpty())
    }

    // ------------------------------------------------------------------ filtering / matching

    @Test
    fun filterResolvedCandidatesDropsAdultBlankKeysDuplicatesAndLibraryTitles() {
        val solo = title("SRC:solo", "Поднятие уровня в одиночку", alt = listOf("Solo Leveling"))
        val gates = title("SRC:gate", "Врата: Там бьются наши воины", alt = listOf("GATE"))
        val berserk = title("SRC:berserk", "Берсерк")
        val adultRating = title("SRC:a1", "Взрослый тайтл", contentRating = "ADULT")
        val hentaiType = title("SRC:a2", "Хентай-тайтл", contentType = "HENTAI")
        val matureTag = title("SRC:a3", "Тайтл с тегом", tags = listOf("Mature" to "Для взрослых"))
        val hentaiTagRu = title("SRC:a4", "Тайтл с хентаем", tags = listOf("hentai" to "Хентай"))
        val dupKey = title("SRC:gate", "Дубликат ключа")
        val blankKey = title("  ", "Без ключа")

        val candidates = listOf(
            solo to "  Почему   вам:   экшен и прокачка. ",
            adultRating to "18+",
            hentaiType to "18+",
            matureTag to "18+",
            hentaiTagRu to "18+",
            gates to "",
            dupKey to "дубликат",
            blankKey to "x",
            berserk to "Тёмное фэнтези.",
        )

        // 18+ off + Solo Leveling already in the library (matched by alt title).
        val safe = filterResolvedCuratorCandidates(candidates, CuratorProfileInput(libraryTitles = listOf("solo leveling")))
        assertEquals(listOf("SRC:gate", "SRC:berserk"), safe.map { it.key })
        assertEquals("Подходит под ваш вкус", safe[0].why)
        assertEquals("Тёмное фэнтези.", safe[1].why)

        // Library match is fuzzy on the Russian title as well.
        val libraryRu = filterResolvedCuratorCandidates(
            listOf(gates to "почему", berserk to "почему"),
            CuratorProfileInput(libraryTitles = listOf("Врата: Там бьются наши воины")),
        )
        assertEquals(listOf("SRC:berserk"), libraryRu.map { it.key })

        // 18+ on + empty library: adult picks pass and the list is capped at MAX_PICKS in LLM order.
        val adult = filterResolvedCuratorCandidates(
            candidates,
            CuratorProfileInput(adultAllowed = true),
        )
        assertEquals(5, adult.size)
        assertEquals(listOf("SRC:solo", "SRC:a1", "SRC:a2", "SRC:a3", "SRC:a4"), adult.map { it.key })
        assertEquals("Почему вам: экшен и прокачка.", adult[0].why)

        assertTrue(isCuratorAdultTitle(adultRating))
        assertTrue(isCuratorAdultTitle(hentaiType))
        assertTrue(isCuratorAdultTitle(matureTag))
        assertTrue(isCuratorAdultTitle(hentaiTagRu))
        assertFalse(isCuratorAdultTitle(gates))
        assertFalse(isCuratorAdultTitle(berserk))
    }

    @Test
    fun curatorSearchTermsPreferPrimaryAndCrossScriptAltsThenQuery() {
        val terms = curatorSearchTerms(
            RawCuratorPick(
                title = "Врата: Там бьются наши воины",
                altTitles = listOf("Gate: Jieitai Kanochi nite, Kaku Tatakaeri", "Врата", "GATE", "Лишний альт"),
                why = "",
                query = "gate military",
            )
        )
        assertEquals(4, terms.size)
        assertEquals("Врата: Там бьются наши воины", terms[0])
        // Cross-script (Latin) alternatives are preferred over same-script ones and capped at two.
        assertTrue(terms.subList(1, 3).contains("GATE"))
        assertTrue(terms.subList(1, 3).contains("Gate: Jieitai Kanochi nite, Kaku Tatakaeri"))
        assertFalse(terms.contains("Врата"))
        assertEquals("gate military", terms[3])

        // Query equal to the title is deduplicated; blank pick gives no terms.
        assertEquals(listOf("Берсерк"), curatorSearchTerms(RawCuratorPick(title = "Берсерк", query = "  берсерк ")))
        assertTrue(curatorSearchTerms(RawCuratorPick(title = "  ", query = " ")).isEmpty())
    }

    @Test
    fun curatorTitleMatchScoreAndLibraryFuzzyHelpers() {
        val gates = title(
            "SRC:gate",
            "Врата: Там бьются наши воины",
            alt = listOf("GATE", "Gate: Jieitai Kanochi nite, Kaku Tatakaeri"),
        )
        assertEquals(2, curatorTitleMatchScore(gates, listOf("GATE")))
        assertEquals(2, curatorTitleMatchScore(gates, listOf("  gate! ")))
        assertEquals(1, curatorTitleMatchScore(gates, listOf("Врата: Там бьются наши воины (манга)")))
        assertEquals(0, curatorTitleMatchScore(gates, listOf("Берсерк")))
        assertEquals(0, curatorTitleMatchScore(gates, emptyList()))

        assertFalse(curatorNamesMatchLibrary(listOf("GATE"), listOf("Берсерк", "Solo Leveling")))
        assertTrue(curatorNamesMatchLibrary(listOf("GATE"), listOf("solo leveling", "Gate: Jieitai Kanochi nite, Kaku Tatakaeri")))
        assertFalse(curatorNamesMatchLibrary(listOf("Берсерк"), emptyList()))
    }

    // ------------------------------------------------------------------ cache validity / persistence

    @Test
    fun cacheUsabilityEnforcesTtlAdultAndLanguage() {
        val cache = CuratorCache(
            profileHash = "abc",
            createdAt = 1_000_000L,
            adult = false,
            language = "ru",
            picks = listOf(CuratorPick(key = "SRC:1", title = title("SRC:1", "Берсерк"), why = "Подходит под ваш вкус")),
        )
        assertFalse(isCuratorCacheUsable(null, false, "ru", 1_000_000L))
        assertTrue(isCuratorCacheUsable(cache, false, "ru", 1_000_000L))
        assertTrue(isCuratorCacheUsable(cache, false, "ru", 1_000_000L + AiCurator.CACHE_TTL_MS))
        assertFalse(isCuratorCacheUsable(cache, false, "ru", 1_000_000L + AiCurator.CACHE_TTL_MS + 1))
        // Adult mode must match in both directions.
        assertFalse(isCuratorCacheUsable(cache, true, "ru", 1_000_000L))
        assertFalse(isCuratorCacheUsable(cache.copy(adult = true), false, "ru", 1_000_000L))
        assertTrue(isCuratorCacheUsable(cache.copy(adult = true), true, "ru", 1_000_000L))
        // Language must match (case/region normalized).
        assertFalse(isCuratorCacheUsable(cache, false, "en", 1_000_000L))
        assertTrue(isCuratorCacheUsable(cache, false, "ru-RU", 1_000_000L))
        assertTrue(isCuratorCacheUsable(cache.copy(language = "RU"), false, "ru", 1_000_000L))
        // Invalid timestamp.
        assertFalse(isCuratorCacheUsable(cache.copy(createdAt = 0L), false, "ru", 1_000_000L))
        // Defense in depth: an adult pick is never usable while 18+ is off.
        val tainted = cache.copy(picks = listOf(CuratorPick("SRC:a", title("SRC:a", "X", contentRating = "ADULT"), "why")))
        assertFalse(isCuratorCacheUsable(tainted, false, "ru", 1_000_000L))
    }

    @Test
    fun adultSourceTitlesAreRejectedInPicksAndCacheWhile18PlusOff() {
        val adultSource = title("ADULTSRC:1", "Safe-looking", sourceId = "ADULTSRC")
        val normal = title("SRC:ok", "Normal")
        val profile = CuratorProfileInput(adultAllowed = false)
        val candidates = listOf(adultSource to "why", normal to "why")
        // With the adult-source catalogue loaded, the adult-source title is filtered out.
        val safe = filterResolvedCuratorCandidates(candidates, profile, adultSourceIds = setOf("ADULTSRC"))
        assertEquals(listOf("SRC:ok"), safe.map { it.key })
        // Unfiltered list sanity: content-only checks alone would have allowed it.
        assertEquals(2, filterResolvedCuratorCandidates(candidates, profile).size)

        val cache = CuratorCache(
            profileHash = "h",
            createdAt = 1_000L,
            adult = false,
            language = "ru",
            picks = listOf(CuratorPick("ADULTSRC:1", adultSource, "why")),
        )
        assertTrue(isCuratorCacheUsable(cache, false, "ru", 2_000L))
        assertFalse(isCuratorCacheUsable(cache, false, "ru", 2_000L, setOf("ADULTSRC")))
        // With 18+ on the same pick is fine.
        assertTrue(isCuratorCacheUsable(cache.copy(adult = true), true, "ru", 2_000L, setOf("ADULTSRC")))
    }

    @Test
    fun cachedReadsValidCacheAndRejectsExpiredWrongModeWrongLanguageAndCorrupt() {
        val prefs = FakePrefs()
        var now = 5_000_000_000L
        val curator = prefsCurator(prefs = prefs, clock = { now })
        assertNull(curator.cached(false, "ru"))

        val pick = CuratorPick(
            key = "SRC:berserk",
            title = title("SRC:berserk", "Берсерк", alt = listOf("Berserk")),
            why = "Тёмное фэнтези.",
        )
        val cache = CuratorCache(profileHash = "hash", createdAt = now, adult = false, language = "ru", picks = listOf(pick))
        prefs.edit().putString(AiCurator.KEY_CURATOR_CACHE, cacheJson.encodeToString(CuratorCache.serializer(), cache)).apply()

        val loaded = curator.cached(false, "ru")
        assertNotNull(loaded)
        assertEquals(cache, loaded)
        assertEquals(listOf(pick), loaded!!.picks)
        assertNull(curator.cached(true, "ru"))
        assertNull(curator.cached(false, "en"))

        // onAdultDisabled keeps a non-adult cache.
        curator.onAdultDisabled()
        assertNotNull(curator.cached(false, "ru"))

        // Expired exactly after TTL.
        now += AiCurator.CACHE_TTL_MS + 1
        assertNull(curator.cached(false, "ru"))
        now = 5_000_000_000L
        assertNotNull(curator.cached(false, "ru"))

        // Corrupt value is treated as absent and never crashes; onAdultDisabled cleans it up.
        prefs.edit().putString(AiCurator.KEY_CURATOR_CACHE, "{not json").apply()
        assertNull(curator.cached(false, "ru"))
        curator.onAdultDisabled()
        assertFalse(prefs.contains(AiCurator.KEY_CURATOR_CACHE))
    }

    @Test
    fun onAdultDisabledRemovesAdultCacheAndClearCacheAlwaysRemoves() {
        val prefs = FakePrefs()
        val now = 7_000_000_000L
        val curator = prefsCurator(prefs = prefs, clock = { now })
        val adultCache = CuratorCache(profileHash = "h", createdAt = now, adult = true, language = "ru", picks = emptyList())
        prefs.edit().putString(AiCurator.KEY_CURATOR_CACHE, cacheJson.encodeToString(CuratorCache.serializer(), adultCache)).apply()

        // An adult cache is never returned while 18+ is off.
        assertNull(curator.cached(false, "ru"))
        assertEquals(adultCache, curator.cached(true, "ru"))
        curator.onAdultDisabled()
        assertFalse(prefs.contains(AiCurator.KEY_CURATOR_CACHE))
        assertNull(curator.cached(true, "ru"))

        prefs.edit().putString(
            AiCurator.KEY_CURATOR_CACHE,
            cacheJson.encodeToString(CuratorCache.serializer(), adultCache.copy(adult = false)),
        ).apply()
        curator.clearCache()
        assertFalse(prefs.contains(AiCurator.KEY_CURATOR_CACHE))
    }

    // ------------------------------------------------------------------ refresh() end-to-end (fake HTTP + fake catalog)

    @Test
    fun refreshCallsLlmWithLowReasoningJsonModeResolvesPicksAndPersistsCache() = runBlocking {
        val prefs = FakePrefs()
        val now = 9_000_000_000L
        var requestedBody = ""
        val content = """{"picks":[
            {"title":"Поднятие уровня в одиночку","altTitles":["Solo Leveling"],"why":"Любите прокачку и экшен.","query":"solo leveling"},
            {"title":"Неизвестный тайтл","altTitles":[],"why":"Не найдётся.","query":"unknown"},
            {"title":"Врата: Там бьются наши воины","altTitles":["GATE"],"why":"Военное фэнтези.","query":"gate"}
        ]}"""
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val buffer = Buffer()
            request.body?.writeTo(buffer)
            requestedBody = buffer.readUtf8()
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(chatJson(content).toResponseBody("application/json".toMediaType()))
                .build()
        }.build()
        val catalog = mapOf(
            "поднятие уровня в одиночку" to listOf(
                title("SRC:solo", "Поднятие уровня в одиночку", alt = listOf("Solo Leveling"), rating = 9.1f),
            ),
            "solo leveling" to listOf(title("SRC:solo2", "Solo Leveling", rating = 8.0f)),
            "gate" to listOf(title("SRC:gate", "Врата: Там бьются наши воины", alt = listOf("GATE"))),
        )
        val queries = ArrayList<String>()
        val config = AiConfig(baseUrl = "https://example.test/v1", apiKey = "test-key", model = "test-model")
        val curator = AiCurator(
            prefs = prefs,
            configProvider = { config },
            client = AiClient(client = http),
            clock = { now },
            catalogSearch = { query, includeAdult ->
                queries.add(query)
                assertFalse(includeAdult)
                catalog[query.lowercase()].orEmpty()
            },
        )
        val profile = CuratorProfileInput(
            libraryTitles = listOf("Берсерк"),
            recentTitles = listOf("Берсерк"),
            adultAllowed = false,
            language = "ru",
        )
        val result = curator.refresh(profile)
        assertTrue(result.isSuccess)
        val cache = result.getOrThrow()
        assertEquals(curatorProfileHash(profile), cache.profileHash)
        assertEquals(now, cache.createdAt)
        assertFalse(cache.adult)
        assertEquals("ru", cache.language)
        assertEquals(listOf("SRC:solo", "SRC:gate"), cache.picks.map { it.key })
        assertEquals("Любите прокачку и экшен.", cache.picks[0].why)
        assertEquals("Поднятие уровня в одиночку", cache.picks[0].title.title)
        assertEquals("Военное фэнтези.", cache.picks[1].why)

        // Request shape: low reasoning effort + JSON mode + temperature 0.4 + 4000 tokens + curator prompt.
        assertTrue(requestedBody.contains("\"reasoning_effort\":\"low\""))
        assertTrue(requestedBody.contains("\"response_format\":{\"type\":\"json_object\"}"))
        assertTrue(requestedBody.contains("\"temperature\":0.4"))
        assertTrue(requestedBody.contains("\"max_tokens\":4000"))
        assertTrue(requestedBody.contains("книжный куратор"))

        // Catalog lookups: primary title first; an exact match stops further terms for that pick.
        assertEquals(
            listOf(
                "Поднятие уровня в одиночку",
                "Неизвестный тайтл",
                "unknown",
                "Врата: Там бьются наши воины",
                "GATE",
            ),
            queries,
        )

        // Cache persisted and readable only in the same mode/language.
        val cached = curator.cached(false, "ru")
        assertNotNull(cached)
        assertEquals(cache, cached)
        assertNull(curator.cached(true, "ru"))
        assertNull(curator.cached(false, "en"))
    }

    @Test
    fun resolveCuratorPicksValidatesCatalogFiltersAdultAndLibraryAndDropsUnresolved() = runBlocking {
        val catalog = listOf(
            title("SRC:solo", "Поднятие уровня в одиночку", alt = listOf("Solo Leveling")),
            title("SRC:adult", "Взрослый тайтл", alt = listOf("Adult Title"), contentRating = "ADULT"),
            title("SRC:berserk", "Берсерк"),
            title("SRC:gate", "Врата: Там бьются наши воины", alt = listOf("GATE")),
            title("SRC:other", "Совсем другое"),
        )
        val searches = ArrayList<Pair<String, Boolean>>()
        val curator = prefsCurator(
            clock = { 1L },
            catalogSearch = { query, includeAdult ->
                searches.add(query to includeAdult)
                catalog
            },
        )
        val raw = listOf(
            RawCuratorPick(title = "Solo Leveling", why = "уже в библиотеке"),
            RawCuratorPick(title = "Взрослый тайтл", why = "взрослое"),
            RawCuratorPick(title = "Берсерк", why = ""),
            RawCuratorPick(title = "GATE", why = "Военное фэнтези."),
            RawCuratorPick(title = "Несуществующий тайтл", why = "нет в каталоге"),
        )
        val profile = CuratorProfileInput(libraryTitles = listOf("Solo Leveling"), adultAllowed = false, language = "ru")
        val picks = curator.resolveCuratorPicks(raw, profile)
        assertEquals(listOf("SRC:berserk", "SRC:gate"), picks.map { it.key })
        assertEquals("Подходит под ваш вкус", picks[0].why)
        assertEquals("Военное фэнтези.", picks[1].why)
        // The library pick is skipped before any catalog call; 18+ off is passed through as includeAdult=false.
        assertFalse(searches.any { it.first.contains("Solo Leveling") })
        assertTrue(searches.isNotEmpty())
        assertTrue(searches.all { !it.second })

        // With 18+ allowed and an empty library the adult title is a valid pick and includeAdult=true is passed.
        val adultSearches = ArrayList<Pair<String, Boolean>>()
        val adultCurator = prefsCurator(
            clock = { 1L },
            catalogSearch = { query, includeAdult ->
                adultSearches.add(query to includeAdult)
                catalog
            },
        )
        val adultPicks = adultCurator.resolveCuratorPicks(
            listOf(RawCuratorPick(title = "Взрослый тайтл", altTitles = listOf("Adult Title"), why = "Подходит вам.")),
            CuratorProfileInput(adultAllowed = true, language = "ru"),
        )
        assertEquals(listOf("SRC:adult"), adultPicks.map { it.key })
        assertTrue(adultSearches.isNotEmpty())
        assertTrue(adultSearches.all { it.second })
    }

    @Test
    fun refreshFailsFastWhenNotConfigured() = runBlocking {
        val curator = prefsCurator(
            config = AiConfig(apiKey = ""),
            catalogSearch = { _, _ -> throw AssertionError("catalog must not be called") },
        )
        val result = curator.refresh(CuratorProfileInput())
        assertTrue(result.isFailure)
        val error = result.exceptionOrNull()
        assertTrue(error is IllegalStateException)
        assertTrue(error!!.message!!.contains("не настроен"))
    }

    @Test
    fun refreshSurfacesHttpErrorAsFailureWithoutCaching() = runBlocking {
        val prefs = FakePrefs()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(401)
                .message("Unauthorized")
                .body("""{"error":{"message":"invalid api key"}}""".toResponseBody("application/json".toMediaType()))
                .build()
        }.build()
        val config = AiConfig(apiKey = "bad", model = "m")
        val curator = AiCurator(
            prefs = prefs,
            configProvider = { config },
            client = AiClient(client = http),
            clock = { 1L },
            catalogSearch = { _, _ -> throw AssertionError("catalog must not be called") },
        )
        val result = curator.refresh(CuratorProfileInput(), config)
        assertTrue(result.isFailure)
        val error = result.exceptionOrNull()
        assertTrue(error is AiException)
        assertEquals(AiErrorKind.AUTH, (error as AiException).kind)
        assertTrue(error.message!!.contains("API-ключ"))
        assertNull(curator.cached(false, "ru"))
    }

    @Test
    fun refreshWithUnparseableContentReturnsSuccessWithEmptyPicksAndCachesIt() = runBlocking {
        val prefs = FakePrefs()
        val now = 11_000_000_000L
        val curator = AiCurator(
            prefs = prefs,
            configProvider = { AiConfig(apiKey = "k", model = "m") },
            client = clientReturning("К сожалению, не могу подобрать."),
            clock = { now },
            catalogSearch = { _, _ -> throw AssertionError("catalog must not be called") },
        )
        assertNull(curator.cached(false, "ru"))
        val profile = CuratorProfileInput(libraryTitles = listOf("Берсерк"), adultAllowed = false, language = "ru")
        val result = curator.refresh(profile)
        assertTrue(result.isSuccess)
        val cache = result.getOrThrow()
        assertTrue(cache.picks.isEmpty())
        assertEquals(curatorProfileHash(profile), cache.profileHash)
        assertEquals(now, cache.createdAt)
        assertFalse(cache.adult)
        assertNotNull(curator.cached(false, "ru"))
    }

    @Test
    fun refreshFailsWhenCatalogFailsForEveryPick() = runBlocking {
        val content = """{"picks":[{"title":"Берсерк","altTitles":[],"why":"Классика.","query":"berserk"}]}"""
        val curator = AiCurator(
            prefs = FakePrefs(),
            configProvider = { AiConfig(apiKey = "k", model = "m") },
            client = clientReturning(content),
            clock = { 1L },
            catalogSearch = { _, _ -> throw IllegalStateException("core unavailable") },
        )
        val result = curator.refresh(CuratorProfileInput())
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is AiException)
        assertNull(curator.cached(false, "ru"))
    }
}
