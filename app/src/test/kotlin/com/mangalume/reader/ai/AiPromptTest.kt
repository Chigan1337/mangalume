package com.mangalume.reader.ai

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
        assertTrue(system.contains("Конец света для гарема"))
        assertTrue(system.contains("World's End Harem"))
        assertTrue(system.contains("Parallel Paradise"))
        assertTrue(system.contains("СЕМАНТИЧЕСКИХ"))
        assertTrue(system.contains("НЕ жанровые"))
        assertTrue(system.contains("ВСПОМОГАТЕЛЬНОЕ"))
        assertTrue(system.contains("НИКОГДА не выдумывай названия"))
        assertTrue(user.contains("сначала вспомни конкретные существующие произведения"))
        assertTrue(user.contains("plotKeywords"))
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
