package com.mangalume.reader.ui.screens

import com.mangalume.reader.data.StatsOverview
import com.mangalume.reader.data.StatsTopSource
import com.mangalume.reader.data.StatsTopTag
import com.mangalume.reader.sources.SourceDto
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
    fun statsSourceNamesPreferDisplayTitleOverParserId() {
        val sources = listOf(
            SourceDto(id = "XCOMIC_RU", name = "XCOMIC_RU", title = "XComic (Russian)", locale = "ru", contentType = "MANGA"),
            SourceDto(id = "READMANGA_RU", name = "ReadManga", title = "  ", locale = "ru", contentType = "MANGA"),
            SourceDto(id = "BLANK", name = " ", title = "", locale = "en", contentType = "MANGA"),
        )
        val names = statsSourceNameMap(sources)
        assertEquals("XComic (Russian)", names["XCOMIC_RU"])
        assertEquals("ReadManga", names["READMANGA_RU"])
        assertEquals("BLANK", names["BLANK"])
        // Bar labels use the display title instead of the raw parser id when the source is known.
        assertEquals("XComic (Russian)", statsSourceLabel("XCOMIC_RU", names))
        assertEquals("md", statsSourceLabel("md", names))
    }

    @Test
    fun statsBarRowsFilterNonPositiveCountsMapLabelsAndRespectLimit() {
        val tags = listOf(
            StatsTopTag(id = "action", count = 3),
            StatsTopTag(id = "zero", count = 0),
            StatsTopTag(id = "neg", count = -2),
            StatsTopTag(id = "mystery", count = 2),
            StatsTopTag(id = "drama", count = 1),
        )
        val labels = mapOf("action" to "Экшен", "drama" to "Драма")
        assertEquals(
            listOf("Экшен" to 3, "mystery" to 2, "Драма" to 1),
            statsTopTagRows(tags, labels, limit = 10),
        )
        assertEquals(listOf("Экшен" to 3, "mystery" to 2), statsTopTagRows(tags, labels, limit = 2))
        assertTrue(statsTopTagRows(tags, labels, limit = 0).isEmpty())
        assertTrue(statsTopTagRows(tags, labels, limit = -1).isEmpty())
        assertTrue(statsTopTagRows(emptyList(), labels).isEmpty())

        val sources = listOf(
            StatsTopSource(sourceId = "XCOMIC_RU", count = 4),
            StatsTopSource(sourceId = "skipped", count = 0),
            StatsTopSource(sourceId = "unknown", count = 1),
        )
        val names = mapOf("XCOMIC_RU" to "XComic (Russian)")
        assertEquals(
            listOf("XComic (Russian)" to 4, "unknown" to 1),
            statsTopSourceRows(sources, names, limit = 10),
        )
        assertEquals(listOf("XComic (Russian)" to 4), statsTopSourceRows(sources, names, limit = 1))
        assertTrue(statsTopSourceRows(sources, names, limit = 0).isEmpty())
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
