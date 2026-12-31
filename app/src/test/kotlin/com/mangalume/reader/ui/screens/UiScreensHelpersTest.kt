package com.mangalume.reader.ui.screens

import com.mangalume.reader.data.StatsOverview
import com.mangalume.reader.data.StatsTopSource
import com.mangalume.reader.data.StatsTopTag
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM tests for the v0.9.0 formatting helpers defined in StatsScreen.kt and SettingsScreen.kt:
 * stats labels/empty detection and notification last-check / quiet-hour formatting.
 */
class UiScreensHelpersTest {

    @Test
    fun statsHelpersFormatLabelsAndDetectEmptyOverview() {
        assertTrue(isStatsOverviewEmpty(StatsOverview()))
        assertFalse(isStatsOverviewEmpty(StatsOverview(libraryCount = 1)))
        assertFalse(isStatsOverviewEmpty(StatsOverview(historyCount = 1)))
        assertFalse(isStatsOverviewEmpty(StatsOverview(chaptersRead = 1)))
        assertFalse(isStatsOverviewEmpty(StatsOverview(finishedChapters = 1)))
        assertFalse(isStatsOverviewEmpty(StatsOverview(savedSearches = 1)))
        assertFalse(isStatsOverviewEmpty(StatsOverview(topTags = listOf(StatsTopTag(id = "action", count = 2)))))
        assertFalse(isStatsOverviewEmpty(StatsOverview(topSources = listOf(StatsTopSource(sourceId = "md", count = 1)))))

        assertEquals("Экшен", statsTagLabel("action", mapOf("action" to "Экшен")))
        assertEquals("mystery", statsTagLabel("mystery", emptyMap()))
        assertEquals("mystery", statsTagLabel(" mystery ", mapOf("mystery" to "  ")))
        assertEquals("Без жанра", statsTagLabel("   ", emptyMap()))

        assertEquals("MangaDex", statsSourceLabel("md", mapOf("md" to "MangaDex")))
        assertEquals("md", statsSourceLabel("md", emptyMap()))
        assertEquals("Источник", statsSourceLabel("  ", emptyMap()))
    }

    @Test
    fun notificationLastCheckAndQuietHourFormatting() {
        assertEquals("ещё не было", formatNotificationLastCheck(0L))
        assertEquals("ещё не было", formatNotificationLastCheck(-1L))
        val ts = 1_700_000_000_000L
        val expected = SimpleDateFormat("dd.MM HH:mm", Locale.US).format(Date(ts))
        assertEquals(expected, formatNotificationLastCheck(ts))
        assertTrue(Regex("\\d{2}\\.\\d{2} \\d{2}:\\d{2}").matches(formatNotificationLastCheck(ts)))

        assertEquals("00:00", formatQuietHour(0))
        assertEquals("08:00", formatQuietHour(8))
        assertEquals("23:00", formatQuietHour(23))
        assertEquals("23:00", formatQuietHour(99))
        assertEquals("00:00", formatQuietHour(-3))
    }
}
