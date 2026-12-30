package com.mangalume.reader.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure-JVM tests for the compact query chips of the AI plan card (no Compose or Android runtime). */
class AiPlanDisplayTest {

    @Test
    fun fiveQueriesShowThreeChipsAndCollapseTheRest() {
        val out = aiQueryChipDisplays(
            listOf(
                "манга про мир без мужчин",
                "манга про исекай с огнестрелом",
                "романтическая комедия в школе",
                "психологическое выживание в пустоши",
                "злодейка-аристократка переродилась",
            )
        )
        assertEquals(5, out.labels.size)
        assertEquals(3, out.visibleCount)
        assertEquals(3, out.visible.size)
        assertEquals(2, out.hiddenCount)
        assertEquals("манга про мир без мужчин", out.visible.first())
    }

    @Test
    fun queriesAreCleanedDedupedAndCappedAtThreeByDefault() {
        val out = aiQueryChipDisplays(
            listOf(
                "  манга   про   драконов ",
                "",
                "   ",
                "Манга про драконов",
                "второй запрос",
                "третий запрос",
                "четвёртый запрос",
                "пятый запрос",
            )
        )
        assertEquals(5, out.labels.size)
        assertEquals(
            listOf("манга про драконов", "второй запрос", "третий запрос"),
            out.visible,
        )
        assertEquals(2, out.hiddenCount)
        assertEquals(5, out.labels.size)
    }

    @Test
    fun longQueriesAreClippedWithEllipsisAndStayWithinTheLabelLimit() {
        val long = "  манга   про   магическую академию, где герой скрывает древнюю силу дракона  "
        val clipped = clipAiChipLabel(long)
        assertEquals("манга про магическую академию, где…", clipped)
        assertTrue(clipped.length <= AI_PLAN_QUERY_LABEL_MAX)
        assertTrue(clipped.endsWith("…"))
        assertFalse(clipped.contains("  "))
    }

    @Test
    fun shortQueriesAreUnchangedAndBlankBecomesEmpty() {
        assertEquals("ромком в школе", clipAiChipLabel("  ромком   в школе "))
        assertEquals("", clipAiChipLabel("   "))
        assertEquals("", clipAiChipLabel("что угодно", maxChars = 0))
        assertEquals("…", clipAiChipLabel("длинный текст", maxChars = 1))
    }

    @Test
    fun fewerQueriesThanLimitHaveNoHiddenCountAndZeroMaxHidesAll() {
        val small = aiQueryChipDisplays(listOf("один", "два"))
        assertEquals(2, small.visibleCount)
        assertEquals(0, small.hiddenCount)
        assertEquals(listOf("один", "два"), small.visible)

        val none = aiQueryChipDisplays(listOf("один", "два"), max = 0)
        assertEquals(0, none.visibleCount)
        assertTrue(none.visible.isEmpty())
        assertEquals(2, none.hiddenCount)

        assertEquals(0, aiQueryChipDisplays(emptyList()).labels.size)
        assertEquals(0, aiQueryChipDisplays(emptyList()).hiddenCount)
    }
}
