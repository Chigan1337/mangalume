package com.mangalume.reader.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure-JVM tests for display-only tag filtering used by TitleScreen, TitleCard and FilterSheet. */
class TitleTagsTest {

    @Test
    fun junkPlaceholdersAreDetected() {
        val junk = listOf(
            "", "   ", "Unknown", "unknown", "UNKNOWN", " Unknown ", "Unknown genre", "unknown / n/a",
            "неизвестно", "Неизвестно", "Неизвестный жанр", "неизвестная", "NULL", "null", "none",
            "undefined", "n/a", "N/A", "na", "-", "--", "—", "–", "#", "?", "???", "...", "…",
            "без жанра", "без тегов", ".", "·",
        )
        junk.forEach { raw -> assertTrue("expected junk: '$raw'", isJunkTagLabel(raw)) }
    }

    @Test
    fun realTagsAreKept() {
        val real = listOf(
            "Фэнтези", "Романтика", "Экшен", "18+", "Sci-Fi", "C#", "Slow Life", "Ёкай", "Постапокалипсис",
            "Boys Love", "#Экшен",
        )
        real.forEach { raw -> assertFalse("expected real tag: '$raw'", isJunkTagLabel(raw)) }
    }

    @Test
    fun unknownIsRemovedFromSingleJunkList() {
        assertEquals(emptyList<String>(), visibleTitleTags(listOf("Unknown")))
        assertEquals(emptyList<String>(), visibleTitleTags(listOf("Unknown", "null", "#", " ")))
        assertEquals(emptyList<String>(), visibleTitleTags(emptyList()))
    }

    @Test
    fun junkDoesNotConsumeMaxSlots() {
        val labels = listOf("Unknown", "Фэнтези", "n/a", "Романтика", "Экшен")
        assertEquals(listOf("Фэнтези", "Романтика"), visibleTitleTags(labels, max = 2))
        assertEquals(listOf("Фэнтези", "Романтика", "Экшен"), visibleTitleTags(labels, max = 10))
    }

    @Test
    fun trimsCollapsesWhitespaceAndDedupesCaseInsensitively() {
        val labels = listOf("  Фэнтези  ", "фэнтези", "Science   Fiction", "Science Fiction", "Ёкай", "екай", "Экшен")
        assertEquals(
            listOf("Фэнтези", "Science Fiction", "Ёкай", "Экшен"),
            visibleTitleTags(labels),
        )
    }

    @Test
    fun maxSmallerThanOneReturnsEmpty() {
        assertEquals(emptyList<String>(), visibleTitleTags(listOf("Фэнтези"), max = 0))
        assertEquals(emptyList<String>(), visibleTitleTags(listOf("Фэнтези"), max = -3))
    }

    @Test
    fun orderIsPreserved() {
        val labels = listOf("Романтика", "Unknown", "Экшен", "Фэнтези")
        assertEquals(listOf("Романтика", "Экшен", "Фэнтези"), visibleTitleTags(labels))
    }
}
