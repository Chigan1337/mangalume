package com.mangalume.reader.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AiPromptTest {

    private val tags = AiTagCatalog.tags

    @Test
    fun planMessagesContainSchemaTagsRulesAndAdultContext() {
        val messages = AiPrompt.planMessages(
            rawQuery = "манга про исекай с оружием без гарема",
            tags = tags,
            adultAllowed = false,
            language = "ru",
            webSearchEnabled = true,
        )
        val system = messages.first { it.role == "system" }.content
        val user = messages.first { it.role == "user" }.content
        assertTrue(system.contains("\"queries\""))
        assertTrue(system.contains("\"includeTags\""))
        assertTrue(system.contains("\"excludeTags\""))
        assertTrue(system.contains("\"tagMode\""))
        assertTrue(system.contains("\"explanation\""))
        assertTrue(system.contains("\"titleHints\""))
        assertTrue(system.contains("isekai — Исекай"))
        assertTrue(system.contains("harem — Гарем"))
        assertTrue(system.contains("military — Военное"))
        assertTrue(system.contains("18+ контент запрещён"))
        // Adult-gated tags are omitted from the prompt list while 18+ is off.
        assertFalse(system.contains("adult — 18+"))
        assertFalse(system.contains("hentai — Хентай"))
        assertFalse(system.contains("mature — Для взрослых"))
        assertTrue(user.contains("манга про исекай с оружием без гарема"))
        assertTrue(user.contains("запрещён"))
        assertTrue(user.contains("русский"))
        assertTrue(user.contains("включён"))
        // Semantic-first schema: concrete recalled works and plot keywords are requested before tags.
        assertTrue(system.contains("\"titleCandidates\""))
        assertTrue(system.contains("\"plotKeywords\""))
        assertTrue(system.contains("\"altTitles\""))
        assertTrue(system.contains("\"confidence\""))
        assertTrue(system.contains("8–12 РЕАЛЬНО существующих произведений"))
        assertTrue(system.contains("канонические/популярные произведения жанра, так и менее известные точные совпадения"))
        assertTrue(system.contains("Конец света для гарема"))
        assertTrue(system.contains("World's End Harem"))
        assertTrue(system.contains("Parallel Paradise"))
        // Isekai + firearms niche: GATE must be recalled with RU/EN/romaji alternative titles.
        assertTrue(system.contains("Врата: Там бьёт дальнобойная артиллерия"))
        assertTrue(system.contains("GATE"))
        assertTrue(system.contains("Gate: Jieitai Kanochi nite, Kaku Tatakaeri"))
        assertTrue(system.contains("Врата: Там бьются наши воины"))
        assertTrue(system.contains("до 5 других РЕАЛЬНЫХ названий"))
        assertTrue(system.contains("аниме или ранобэ"))
        assertTrue(system.contains("НИКОГДА не выдумывай названия"))
        // Queries: 3–5, semantic + genre/device combinations + English variants, nominative forms.
        assertTrue(system.contains("3–5 коротких поисковых запросов"))
        assertTrue(system.contains("исекай огнестрельное оружие"))
        assertTrue(system.contains("попаданец армия оружие"))
        assertTrue(system.contains("guns military isekai"))
        assertTrue(system.contains("firearms fantasy world"))
        assertTrue(system.contains("НЕ просто перечень жанров"))
        assertTrue(system.contains("именительном падеже"))
        // Plot keywords: 4–8 nouns/synonyms/English equivalents from the niche example.
        assertTrue(system.contains("4–8 коротких ключевых слов/фраз/синонимов"))
        assertTrue(system.contains("«огнестрельное оружие», «автомат», «пистолет», «армия», «военные», «перестрелка», «guns», «military»"))
        assertTrue(system.contains("мир без мужчин"))
        // Tags are supporting only (0–4), never a hard filter on recalled works.
        assertTrue(system.contains("0–4 id канонических жанров"))
        assertTrue(system.contains("isekai, action, military, fantasy"))
        assertTrue(system.contains("ВСПОМОГАТЕЛЬНОЕ"))
        assertTrue(system.contains("НИКОГДА не должны отсекать произведения"))
        // User prompt nudge mirrors the broader recall request.
        assertTrue(user.contains("сначала вспомни конкретные существующие произведения"))
        assertTrue(user.contains("8–12"))
        assertTrue(user.contains("3–5 поисковых запросов"))
        assertTrue(user.contains("4–8 plotKeywords"))
        assertTrue(user.contains("0–4 includeTags"))
        assertTrue(user.contains("plotKeywords"))
        assertTrue(user.contains("Врата: Там бьёт дальнобойная артиллерия"))
        assertTrue(user.contains("GATE"))
        assertTrue(user.contains("жанры (includeTags) — только вспомогательно"))
    }

    @Test
    fun planMessagesIncludeAdultTagsWhenAdultAllowed() {
        val messages = AiPrompt.planMessages(
            rawQuery = "18+ фэнтези",
            tags = tags,
            adultAllowed = true,
            language = "all",
            webSearchEnabled = false,
        )
        val system = messages.first { it.role == "system" }.content
        val user = messages.first { it.role == "user" }.content
        assertTrue(system.contains("adult — 18+"))
        assertTrue(system.contains("hentai — Хентай"))
        assertTrue(system.contains("18+ контент разрешён"))
        assertTrue(user.contains("разрешён"))
        assertTrue(user.contains("все языки"))
        assertTrue(user.contains("выключен"))
    }

    @Test
    fun rankingMessagesCarryCandidatesWebContextAndStrictSchema() {
        val plan = AiSearchPlan(
            queries = listOf("исекай оружие"),
            includeTags = listOf("isekai", "action"),
            excludeTags = listOf("harem"),
            explanation = "Ищем исекай с оружием",
        )
        val candidates = """[{"id":"MANGALIB:1","title":"Исекай: Владыка клинков","tags":["isekai","action"]},{"id":"web:anilist:5","title":"Isekai Weapon","origin":"web"}]"""
        val messages = AiPrompt.rankingMessages(
            rawQuery = "манга про исекай с оружием",
            plan = plan,
            candidatesJson = candidates,
            adultAllowed = false,
            webUsed = true,
            providers = listOf("AniList", "Shikimori"),
            webContext = "- [Википедия] Исекай: список манг",
        )
        val system = messages.first { it.role == "system" }.content
        val user = messages.first { it.role == "user" }.content
        assertTrue(system.contains("\"picks\""))
        assertTrue(system.contains("\"extraQueries\""))
        assertTrue(system.contains("\"webSummary\""))
        assertTrue(system.contains("Не выдумывай id"))
        assertTrue(system.contains("18+ контент запрещён"))
        assertTrue(system.contains("до 110 символов"))
        assertTrue(user.contains("манга про исекай с оружием"))
        assertTrue(user.contains("MANGALIB:1"))
        assertTrue(user.contains("web:anilist:5"))
        assertTrue(user.contains("AniList, Shikimori"))
        assertTrue(user.contains("НЕ кандидаты"))
        assertTrue(user.contains("Исекай: список манг"))
        // Ranking must judge by plot/meaning, not by shared tags.
        assertTrue(system.contains("НЕЛЬЗЯ выбирать только за то, что у него совпадают жанры или теги"))
        assertTrue(system.contains("titleCandidates"))
        assertTrue(system.contains("пустой picks"))
        assertTrue(system.contains("СВЯЗЬ СЮЖЕТА"))
        assertTrue(system.contains("другое произведение с другим сюжетом"))
        // v0.7: select ALL genuinely matching candidates, up to 40, not just a handful.
        assertEquals(40, AiPrompt.MAX_PICKS)
        assertEquals(3, AiPrompt.MAX_EXTRA_QUERIES)
        assertTrue(system.contains("до 40"))
        assertTrue(system.contains("ВСЕХ подходящих кандидатов"))
        assertTrue(system.contains("Не ограничивайся парой-тройкой лучших"))
        assertTrue(system.contains("больший список лучше, чем потеря подходящих работ"))
        assertTrue(system.contains("2–3 запроса"))
        assertTrue(system.contains("называй конкретные произведения"))
        assertTrue(system.contains("точные названия"))
        assertTrue(user.contains("до 40"))
        assertTrue(user.contains("не ограничивайся несколькими лучшими"))
        // Without recalled works the user prompt still names the guidance sections.
        assertTrue(user.contains("titleCandidates"))
        assertTrue(user.contains("plotKeywords"))
        assertTrue(user.contains("конкретных совпадений нет"))
    }

    @Test
    fun rankingUserPromptListsRecalledWorksAndPlotKeywordsAsHighSignalGuidance() {
        val plan = AiSearchPlan(
            queries = listOf("мир без мужчин", "world without men"),
            plotKeywords = listOf("мир без мужчин", "вымирание мужчин"),
            includeTags = listOf("sci-fi"),
            explanation = "Ищем историю о мире, где почти не осталось мужчин",
            titleCandidates = listOf(
                AiTitleCandidate(
                    title = "Конец света для гарема",
                    altTitles = listOf("World's End Harem", "Shuumatsu no Harem"),
                    why = "Почти все мужчины вымерли, герой — один из немногих.",
                    confidence = 0.95f,
                ),
                AiTitleCandidate(
                    title = "Рай наоборот",
                    altTitles = listOf("Parallel Paradise"),
                    why = "Мир остался без мужчин.",
                    confidence = 0.8f,
                ),
            ),
        )
        val candidates = """[{"id":"MANGALIB:1","title":"Конец света для гарема","tags":["sci-fi"]}]"""
        val user = AiPrompt.rankingUserPrompt(
            rawQuery = "манга про то как в мире почти не осталось мужчин",
            plan = plan,
            candidatesJson = candidates,
            adultAllowed = false,
            webUsed = true,
            providers = listOf("AniList"),
            webContext = "- [Википедия] World's End Harem — манга о мире без мужчин",
        )
        assertTrue(user.contains("Произведения, которые эксперт вспомнил по описанию сюжета"))
        assertTrue(user.contains("titleCandidates"))
        assertTrue(user.contains("«Конец света для гарема»"))
        assertTrue(user.contains("(альт.: World's End Harem; Shuumatsu no Harem)"))
        assertTrue(user.contains("Почти все мужчины вымерли, герой — один из немногих."))
        assertTrue(user.contains("[уверенность 0.95]"))
        assertTrue(user.contains("«Рай наоборот»"))
        assertTrue(user.contains("[уверенность 0.80]"))
        assertTrue(user.contains("Ключевые слова сюжета (plotKeywords): мир без мужчин, вымирание мужчин"))
        assertTrue(user.contains(candidates))
        assertTrue(user.contains("НЕ кандидаты"))
        assertTrue(user.contains("World's End Harem — манга о мире без мужчин"))
        assertFalse(user.contains("конкретных совпадений нет"))
        assertTrue(user.indexOf("«Конец света для гарема»") < user.indexOf(candidates))
    }

    @Test
    fun rankingUserPromptStaysCompactWithTwelveCandidatesAndEightKeywords() {
        val candidates = (1..12).map { i ->
            AiTitleCandidate(
                title = "Произведение $i",
                altTitles = listOf("Work $i", "Romaji $i", "日本語 $i", "Альт $i", "Alt $i"),
                why = "Краткое объяснение номер $i, почему сюжет подходит под запрос.",
                confidence = 0.9f - i * 0.02f,
            )
        }
        val keywords = listOf(
            "огнестрельное оружие", "автомат", "пистолет", "армия",
            "военные", "перестрелка", "guns", "military",
        )
        assertEquals(12, candidates.size)
        assertEquals(8, keywords.size)
        val plan = AiSearchPlan(
            queries = listOf("исекай огнестрельное оружие", "попаданец армия оружие", "guns military isekai"),
            plotKeywords = keywords,
            includeTags = listOf("isekai", "military", "action", "fantasy"),
            explanation = "Ищем исекай с огнестрельным оружием",
            titleCandidates = candidates,
        )
        val user = AiPrompt.rankingUserPrompt(
            rawQuery = "Исекай с огнестрельным оружием",
            plan = plan,
            candidatesJson = "[]",
            adultAllowed = false,
            webUsed = false,
            providers = emptyList(),
        )
        // Every recalled work is listed once as one compact line, before the candidates JSON.
        for (candidate in candidates) {
            val marker = "«${candidate.title}»"
            assertEquals(1, user.split(marker).size - 1)
            val n = candidate.title.substringAfterLast(' ')
            assertTrue(user.contains("(альт.: Work $n; Romaji $n; 日本語 $n; Альт $n; Alt $n)"))
        }
        assertTrue(user.contains("Ключевые слова сюжета (plotKeywords): ${keywords.joinToString(", ")}"))
        assertTrue(user.contains("Веб-поиск: нет"))
        val candidateBlockStart = user.indexOf("Произведения, которые эксперт вспомнил")
        val keywordsStart = user.indexOf("Ключевые слова сюжета (plotKeywords):")
        val candidatesJsonStart = user.indexOf("Кандидаты (JSON-массив")
        assertTrue(candidateBlockStart in 0 until keywordsStart)
        assertTrue(keywordsStart < candidatesJsonStart)
        // 12 compact candidate lines + 8 keywords: no giant line, whole prompt stays well bounded.
        assertTrue(user.substring(candidateBlockStart, keywordsStart).lines().all { it.length < 360 })
        assertTrue(user.length < 5000)
    }

    @Test
    fun rankingMessagesForDisabledOrUnavailableWebDoNotClaimWebData() {
        val plan = AiSearchPlan(queries = listOf("q"))
        val disabled = AiPrompt.rankingMessages("q", plan, "[]", adultAllowed = true, webUsed = false, providers = emptyList())
        assertTrue(disabled.last().content.contains("Веб-поиск: нет"))
        assertTrue(disabled.first().content.contains("18+ контент разрешён"))
        assertFalse(disabled.last().content.contains("Веб-контекст"))

        val unavailable = AiPrompt.rankingMessages("q", plan, "[]", adultAllowed = false, webUsed = true, providers = emptyList())
        assertTrue(unavailable.last().content.contains("источники сети не ответили"))
    }
}
