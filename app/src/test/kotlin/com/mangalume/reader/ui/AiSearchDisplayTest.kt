package com.mangalume.reader.ui

import com.mangalume.reader.ai.AiOrigin
import com.mangalume.reader.ai.AiPhase
import com.mangalume.reader.ai.AiTitleCandidate
import com.mangalume.reader.ui.screens.AI_EXAMPLE_PROMPTS
import com.mangalume.reader.ui.screens.AI_FALLBACK_SUGGESTIONS
import com.mangalume.reader.ui.screens.aiProgressHint
import com.mangalume.reader.ui.screens.aiReasonLabel
import com.mangalume.reader.ui.screens.aiTitleCandidateDisplays
import com.mangalume.reader.ui.screens.plotKeywordChips
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure-JVM tests for the display helpers behind AiSearchScreen (no Compose runtime). */
class AiSearchDisplayTest {

    @Test
    fun worldWithoutMenExampleIsFirstAndInsertsDescriptiveQuery() {
        val chip = AI_EXAMPLE_PROMPTS.first()
        assertEquals("Мир без мужчин", chip.label)
        assertEquals("манга про то, как в мире почти не осталось мужчин", chip.prompt)
        assertTrue("example label should stay short", chip.label.length <= 28)
        assertTrue("example prompt should be descriptive", chip.prompt.length > chip.label.length)
    }

    @Test
    fun existingExampleChipsAreKeptAndValid() {
        val labels = AI_EXAMPLE_PROMPTS.map { it.label }
        assertTrue("Мир без мужчин" in labels)
        assertTrue("Исекай с огнестрелом" in labels)
        val firearms = AI_EXAMPLE_PROMPTS.first { it.label == "Исекай с огнестрелом" }
        assertEquals("манга про исекай с огнестрельным оружием", firearms.prompt)
        assertTrue("Ромком в школе" in labels)
        assertTrue("Психологическое выживание" in labels)
        assertTrue("Злодейка-аристократка" in labels)
        assertTrue("Как Solo Leveling" in labels)
        assertEquals(labels.size, labels.map { it.lowercase() }.distinct().size)
        AI_EXAMPLE_PROMPTS.forEach { example ->
            assertTrue(example.label.isNotBlank())
            assertTrue(example.prompt.isNotBlank())
            assertFalse(example.prompt.contains('\n'))
        }
    }

    @Test
    fun fallbackSuggestionsLeadWithSemanticExample() {
        assertEquals("манга про то, как в мире почти не осталось мужчин", AI_FALLBACK_SUGGESTIONS.first())
        AI_FALLBACK_SUGGESTIONS.forEach { assertTrue(it.isNotBlank()) }
    }

    @Test
    fun titleCandidatesFormatPrimaryWithFirstDistinctAltTitle() {
        val out = aiTitleCandidateDisplays(
            listOf(
                AiTitleCandidate(
                    title = "  Конец света для гарема ",
                    altTitles = listOf("конец света для гарема", "Harem in the End of the World", "World's End Harem"),
                    why = "  Мир, где почти\nне осталось мужчин  ",
                    confidence = 0.9f,
                ),
                AiTitleCandidate(
                    title = "Рай наоборот",
                    altTitles = listOf(" ", "Reverse Paradise"),
                    why = "",
                    confidence = 0.7f,
                ),
                AiTitleCandidate(
                    title = "Одинокий остров",
                    altTitles = emptyList(),
                    why = "Героиня ищет мужчин",
                    confidence = 0.5f,
                ),
            )
        )
        assertEquals(3, out.size)
        assertEquals("Конец света для гарема", out[0].primary)
        assertEquals("Harem in the End of the World", out[0].alt)
        assertEquals("Конец света для гарема (Harem in the End of the World)", out[0].label)
        assertEquals("Мир, где почти не осталось мужчин", out[0].why)
        assertEquals("Рай наоборот (Reverse Paradise)", out[1].label)
        assertNull(out[1].why)
        assertEquals("Одинокий остров", out[2].label)
        assertNull(out[2].alt)
        assertEquals("Героиня ищет мужчин", out[2].why)
    }

    @Test
    fun titleCandidatesDropBlanksDedupeAndCapAtFour() {
        val out = aiTitleCandidateDisplays(
            listOf(
                AiTitleCandidate(title = "   "),
                AiTitleCandidate(title = "Рай наоборот", altTitles = listOf("Reverse Paradise")),
                AiTitleCandidate(title = "рай наоборот", altTitles = listOf("Другое имя")),
                AiTitleCandidate(title = "A"),
                AiTitleCandidate(title = "B"),
                AiTitleCandidate(title = "C"),
                AiTitleCandidate(title = "D"),
            )
        )
        assertEquals(listOf("Рай наоборот", "A", "B", "C"), out.map { it.primary })
        assertEquals("Reverse Paradise", out[0].alt)
        assertEquals(emptyList<String>(), aiTitleCandidateDisplays(emptyList()))
        assertEquals(emptyList<String>(), aiTitleCandidateDisplays(listOf(AiTitleCandidate(title = "X")), max = 0))
        assertEquals(1, aiTitleCandidateDisplays(listOf(AiTitleCandidate(title = "X"), AiTitleCandidate(title = "Y")), max = 1).size)
    }

    @Test
    fun plotKeywordChipsCleanDedupeAgainstQueriesAndCapAtThree() {
        val out = plotKeywordChips(
            plotKeywords = listOf(
                "  «мир без мужчин» ",
                "Мир без мужчин",
                "манга про исекай",
                "выживание в пустоши",
                "четвёртая фраза",
                "   ",
            ),
            queries = listOf("Манга про исекай"),
        )
        assertEquals(listOf("мир без мужчин", "выживание в пустоши", "четвёртая фраза"), out)
        assertEquals(emptyList<String>(), plotKeywordChips(emptyList(), queries = listOf("x")))
        assertEquals(listOf("один"), plotKeywordChips(listOf("один", "два"), max = 1))
        assertEquals(emptyList<String>(), plotKeywordChips(listOf("один"), max = 0))
    }

    @Test
    fun reasonLabelKeepsWebResolvedWordingAndMarksAiTitle() {
        assertEquals("Почему подходит · найден в сети", aiReasonLabel(AiOrigin.WEB_RESOLVED))
        assertEquals("Почему подходит · подбор ИИ", aiReasonLabel(AiOrigin.AI_TITLE))
        assertEquals("Почему подходит", aiReasonLabel(AiOrigin.CATALOG))
        assertEquals("Почему подходит", aiReasonLabel(AiOrigin.LIVE))
    }

    @Test
    fun progressHintsDescribeSemanticStages() {
        val planning = aiProgressHint(AiPhase.PLANNING)
        val searching = aiProgressHint(AiPhase.SEARCHING)
        val ranking = aiProgressHint(AiPhase.RANKING)
        assertNotNull(planning)
        assertNotNull(searching)
        assertNotNull(ranking)
        assertTrue(planning!!.contains("произведения"))
        assertTrue(searching!!.contains("сети"))
        assertTrue(ranking!!.contains("сюжет"))
        assertNull(aiProgressHint(AiPhase.IDLE))
        assertNull(aiProgressHint(AiPhase.DONE))
        assertNull(aiProgressHint(AiPhase.ERROR))
    }
}
