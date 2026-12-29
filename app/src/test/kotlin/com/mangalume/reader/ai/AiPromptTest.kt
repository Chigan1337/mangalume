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
