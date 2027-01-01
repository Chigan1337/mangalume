package com.mangalume.reader.update

import com.mangalume.reader.ai.FakePrefs
import com.mangalume.reader.data.UpdatesInboxItem
import com.mangalume.reader.sources.ChapterDto
import com.mangalume.reader.sources.TitleDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure-JVM tests for the notification helpers (v0.9.0): quiet hours, interval, keys, prefs and wording. */
class NotificationHelpersTest {

    // ----------------------------------------------------------------------------- quiet hours

    @Test
    fun quietHoursWrapAroundMidnight() {
        assertTrue(isInQuietHours(23, 23, 8))
        assertTrue(isInQuietHours(0, 23, 8))
        assertTrue(isInQuietHours(3, 23, 8))
        assertTrue(isInQuietHours(7, 23, 8))
        assertFalse(isInQuietHours(8, 23, 8))
        assertFalse(isInQuietHours(12, 23, 8))
        assertFalse(isInQuietHours(22, 23, 8))
    }

    @Test
    fun quietHoursSameDayWindow() {
        assertTrue(isInQuietHours(13, 13, 15))
        assertTrue(isInQuietHours(14, 13, 15))
        assertFalse(isInQuietHours(12, 13, 15))
        assertFalse(isInQuietHours(15, 13, 15))
        assertFalse(isInQuietHours(0, 13, 15))
    }

    @Test
    fun quietHoursEqualOrDisabledBoundsAreNeverQuiet() {
        assertFalse(isInQuietHours(0, 0, 0))
        assertFalse(isInQuietHours(23, 23, 23))
        assertFalse(isInQuietHours(5, 5, 5))
        assertFalse(isInQuietHours(12, 8, 8))
    }

    @Test
    fun quietHoursNormalizesOutOfRangeHours() {
        assertTrue(isInQuietHours(25, 23, 8)) // 01:00
        assertTrue(isInQuietHours(24, 23, 8)) // 00:00
        assertTrue(isInQuietHours(-1, 23, 8)) // 23:00
        assertFalse(isInQuietHours(9, 23, 32)) // end 32 -> 8
        assertTrue(isInQuietHours(12, 35, 20)) // start 35 -> 11, 12 inside [11, 20)
    }

    @Test
    fun quietHourNormalizationFallsBackToDefault() {
        assertEquals(23, normalizeQuietHour(23))
        assertEquals(0, normalizeQuietHour(0, 8))
        assertEquals(8, normalizeQuietHour(24, 8))
        assertEquals(8, normalizeQuietHour(-1, 8))
        assertEquals(8, normalizeQuietHour(99, 8))
        assertEquals(23, normalizeQuietHour(99, 99))
    }

    @Test
    fun quietHoursRemainingMinutesUntilWindowEnds() {
        // Wrap-around window 23..8.
        assertEquals(510, quietHoursRemainingMinutes(23, 30, 23, 8)) // 8.5 h
        assertEquals(360, quietHoursRemainingMinutes(2, 0, 23, 8)) // 6 h
        assertEquals(1, quietHoursRemainingMinutes(7, 59, 23, 8))
        assertNull(quietHoursRemainingMinutes(8, 0, 23, 8)) // already outside
        assertNull(quietHoursRemainingMinutes(22, 59, 23, 8))
        // Same-day window 13..15.
        assertEquals(50, quietHoursRemainingMinutes(14, 10, 13, 15))
        assertEquals(120, quietHoursRemainingMinutes(13, 0, 13, 15))
        assertNull(quietHoursRemainingMinutes(15, 0, 13, 15))
        // Equal bounds disable quiet hours entirely.
        assertNull(quietHoursRemainingMinutes(12, 0, 8, 8))
        // Out-of-range hours are normalized like isInQuietHours.
        assertEquals(360, quietHoursRemainingMinutes(26, 0, 23, 8)) // 02:00
    }

    // ----------------------------------------------------------------------------- interval

    @Test
    fun intervalNormalizationAcceptsOnly6_12_24() {
        assertEquals(6, normalizeNotificationIntervalHours(6))
        assertEquals(12, normalizeNotificationIntervalHours(12))
        assertEquals(24, normalizeNotificationIntervalHours(24))
        assertEquals(12, normalizeNotificationIntervalHours(0))
        assertEquals(12, normalizeNotificationIntervalHours(1))
        assertEquals(12, normalizeNotificationIntervalHours(8))
        assertEquals(12, normalizeNotificationIntervalHours(18))
        assertEquals(12, normalizeNotificationIntervalHours(-6))
        assertEquals(12, normalizeNotificationIntervalHours(48))
    }

    @Test
    fun intervalPrefsDefaultAndNormalize() {
        val prefs = FakePrefs()
        assertEquals(12, NotificationPrefs.intervalHours(prefs))
        NotificationPrefs.setIntervalHours(prefs, 6)
        assertEquals(6, NotificationPrefs.intervalHours(prefs))
        NotificationPrefs.setIntervalHours(prefs, 18) // rejected -> 12
        assertEquals(12, NotificationPrefs.intervalHours(prefs))
        NotificationPrefs.setIntervalHours(prefs, 24)
        assertEquals(24, NotificationPrefs.intervalHours(prefs))
        // Corrupt stored type falls back to the default instead of throwing.
        val corrupt = FakePrefs(mapOf(NotificationPrefs.KEY_INTERVAL_HOURS to "6"))
        assertEquals(12, NotificationPrefs.intervalHours(corrupt))
    }

    // ----------------------------------------------------------------------------- quiet prefs

    @Test
    fun quietPrefsDefaultsAndNormalization() {
        val prefs = FakePrefs()
        assertFalse(NotificationPrefs.quietEnabled(prefs))
        assertEquals(23, NotificationPrefs.quietStartHour(prefs))
        assertEquals(8, NotificationPrefs.quietEndHour(prefs))
        assertFalse(NotificationPrefs.isQuietNow(prefs, 2))

        NotificationPrefs.setQuietEnabled(prefs, true)
        assertTrue(NotificationPrefs.isQuietNow(prefs, 2))
        assertTrue(NotificationPrefs.isQuietNow(prefs, 23))
        assertFalse(NotificationPrefs.isQuietNow(prefs, 8))
        assertFalse(NotificationPrefs.isQuietNow(prefs, 12))

        NotificationPrefs.setQuietStartHour(prefs, 99) // invalid -> default 23
        assertEquals(23, NotificationPrefs.quietStartHour(prefs))
        NotificationPrefs.setQuietEndHour(prefs, -1) // invalid -> default 8
        assertEquals(8, NotificationPrefs.quietEndHour(prefs))

        NotificationPrefs.setQuietStartHour(prefs, 13)
        NotificationPrefs.setQuietEndHour(prefs, 15)
        assertTrue(NotificationPrefs.isQuietNow(prefs, 14))
        assertFalse(NotificationPrefs.isQuietNow(prefs, 15))
        assertFalse(NotificationPrefs.isQuietNow(prefs, 12))
    }

    // ----------------------------------------------------------------------------- keys / diff helpers

    @Test
    fun notifiedKeyFormatIsTitlePipeChapter() {
        assertEquals("t1|c1", notifiedChapterKey("t1", "c1"))
        assertEquals("title-1|chapter-2", notifiedChapterKey("title-1", "chapter-2"))
    }

    @Test
    fun addNotifiedKeysDedupesAndKeepsInsertionOrder() {
        assertEquals(listOf("a", "b", "c"), addNotifiedKeys(listOf("a", "b"), listOf("b", "c", "a", "")))
        assertEquals(listOf("a", "b"), addNotifiedKeys(listOf("a", "a"), listOf("b")))
        assertEquals(listOf("a", "b"), addNotifiedKeys(listOf("a", "b"), emptyList()))
    }

    @Test
    fun addNotifiedKeysCapsByDroppingOldest() {
        assertEquals(listOf("b", "c", "d"), addNotifiedKeys(listOf("a", "b", "c"), listOf("d"), cap = 3))
        assertEquals(listOf("d", "e"), addNotifiedKeys(listOf("a", "b", "c"), listOf("d", "e"), cap = 2))
        assertEquals(emptyList<String>(), addNotifiedKeys(listOf("a"), listOf("b"), cap = 0))
    }

    @Test
    fun pruneNotifiedKeysKeepsOnlyInboxKeys() {
        assertEquals(
            listOf("t1|c1", "t2|c2"),
            pruneNotifiedKeys(listOf("t1|c1", "t9|c9", "t2|c2"), setOf("t1|c1", "t2|c2", "t3|c3")),
        )
    }

    // ----------------------------------------------------------------------------- notified prefs

    @Test
    fun notifiedPrefsRoundTripDedupePruneAndAppend() {
        val prefs = FakePrefs()
        assertTrue(NotificationPrefs.notifiedKeys(prefs).isEmpty())

        NotificationPrefs.addNotified(prefs, listOf("t1|c1", "t1|c2", "t1|c1"))
        assertEquals(listOf("t1|c1", "t1|c2"), NotificationPrefs.notifiedKeys(prefs))

        NotificationPrefs.addNotified(prefs, listOf("t1|c2", "t2|c3"))
        assertEquals(listOf("t1|c1", "t1|c2", "t2|c3"), NotificationPrefs.notifiedKeys(prefs))

        // pruneTo drops keys no longer in the inbox, then appends the new key.
        NotificationPrefs.addNotified(prefs, listOf("t3|c4"), pruneTo = setOf("t1|c2", "t2|c3", "t3|c4"))
        assertEquals(listOf("t1|c2", "t2|c3", "t3|c4"), NotificationPrefs.notifiedKeys(prefs))
    }

    @Test
    fun notifiedPrefsCapKeepsNewestKeys() {
        val prefs = FakePrefs()
        NotificationPrefs.addNotified(prefs, (1..2005).map { "t|c$it" })
        val stored = NotificationPrefs.notifiedKeys(prefs)
        assertEquals(NOTIFIED_CHAPTERS_CAP, stored.size)
        assertEquals("t|c6", stored.first())
        assertEquals("t|c2005", stored.last())
    }

    @Test
    fun corruptNotifiedJsonReadsAsEmpty() {
        val prefs = FakePrefs(mapOf(NotificationPrefs.KEY_NOTIFIED_CHAPTERS to "{not json"))
        assertTrue(NotificationPrefs.notifiedKeys(prefs).isEmpty())
    }

    @Test
    fun markInboxSeenStoresKeysAndBaseline() {
        val prefs = FakePrefs()
        assertFalse(NotificationPrefs.baselineDone(prefs))
        val items = listOf(
            UpdatesInboxItem(title = title("t1"), newChapters = listOf(chapter("c1"), chapter("c2"))),
            UpdatesInboxItem(title = title("t2"), newChapters = listOf(chapter("c3"))),
            UpdatesInboxItem(title = title("t3"), newChapters = emptyList()),
        )
        NotificationPrefs.markInboxSeen(prefs, items)
        assertTrue(NotificationPrefs.baselineDone(prefs))
        assertEquals(listOf("t1|c1", "t1|c2", "t2|c3"), NotificationPrefs.notifiedKeys(prefs))
    }

    @Test
    fun disablingAndReEnablingResetsBaselineOnlyOnTransition() {
        val prefs = FakePrefs()
        assertFalse(NotificationPrefs.isEnabled(prefs))

        NotificationPrefs.setEnabled(prefs, true)
        assertTrue(NotificationPrefs.isEnabled(prefs))
        assertFalse(NotificationPrefs.baselineDone(prefs))

        NotificationPrefs.markInboxSeen(prefs, emptyList())
        assertTrue(NotificationPrefs.baselineDone(prefs))

        NotificationPrefs.setEnabled(prefs, true) // already on: baseline is kept
        assertTrue(NotificationPrefs.baselineDone(prefs))

        NotificationPrefs.setEnabled(prefs, false)
        assertFalse(NotificationPrefs.isEnabled(prefs))
        NotificationPrefs.setEnabled(prefs, true) // off -> on: baseline reset
        assertFalse(NotificationPrefs.baselineDone(prefs))
    }

    @Test
    fun lastCheckAtRoundTripAndReset() {
        val prefs = FakePrefs()
        assertEquals(0L, NotificationPrefs.lastCheckAt(prefs))
        NotificationPrefs.setLastCheckAt(prefs, 123_456L)
        assertEquals(123_456L, NotificationPrefs.lastCheckAt(prefs))
        NotificationPrefs.reset(prefs)
        assertEquals(0L, NotificationPrefs.lastCheckAt(prefs))
        assertFalse(NotificationPrefs.baselineDone(prefs))
        assertTrue(NotificationPrefs.notifiedKeys(prefs).isEmpty())
    }

    @Test
    fun checkOffsetRoundTripResetsOnReEnableAndNeverNegative() {
        val prefs = FakePrefs()
        assertEquals(0, NotificationPrefs.checkOffset(prefs))
        NotificationPrefs.setCheckOffset(prefs, 40)
        assertEquals(40, NotificationPrefs.checkOffset(prefs))
        NotificationPrefs.setCheckOffset(prefs, -5)
        assertEquals(0, NotificationPrefs.checkOffset(prefs))

        NotificationPrefs.setEnabled(prefs, true)
        NotificationPrefs.setCheckOffset(prefs, 40)
        NotificationPrefs.setEnabled(prefs, true) // already on: cursor kept
        assertEquals(40, NotificationPrefs.checkOffset(prefs))
        NotificationPrefs.setEnabled(prefs, false)
        NotificationPrefs.setEnabled(prefs, true) // off -> on: baseline + cursor restart
        assertEquals(0, NotificationPrefs.checkOffset(prefs))
        NotificationPrefs.setCheckOffset(prefs, 12)
        NotificationPrefs.reset(prefs)
        assertEquals(0, NotificationPrefs.checkOffset(prefs))
    }

    // ----------------------------------------------------------------------------- notifier wording

    @Test
    fun groupNewChaptersByTitleKeepsFirstAppearanceOrder() {
        val list = listOf(
            newChapter("t1", "One", "c1", "Глава 1"),
            newChapter("t2", "Two", "c2", "Глава 2"),
            newChapter("t1", "One", "c3", "Глава 3"),
            newChapter("t3", "Three", "c4", "Глава 4"),
            newChapter("t2", "Two", "c5", "Глава 5"),
        )
        val groups = groupNewChaptersByTitle(list)
        assertEquals(listOf("t1", "t2", "t3"), groups.map { it.titleKey })
        assertEquals(listOf("c1", "c3"), groups[0].items.map { it.chapterKey })
        assertEquals(listOf("c2", "c5"), groups[1].items.map { it.chapterKey })
        assertEquals(listOf("c4"), groups[2].items.map { it.chapterKey })
    }

    @Test
    fun regularTitleNotificationShowsNameAndChapter() {
        val one = newChapter("t1", "Однажды", "c1", "Глава 42")
        assertEquals("Однажды", notificationTitleFor(one, 1))
        assertEquals("Новая глава: Глава 42", notificationTextFor(one, 1))
        assertEquals("Однажды", notificationTitleFor(one, 3))
        assertEquals("Новых глав: 3", notificationTextFor(one, 3))

        val blankChapter = newChapter("t1", "Однажды", "c1", "")
        assertEquals("Новая глава: без названия", notificationTextFor(blankChapter, 1))

        val blankTitle = newChapter("t1", "  ", "c1", "Глава 1")
        assertEquals(ChapterNotifier.GENERIC_LIBRARY_TITLE, notificationTitleFor(blankTitle, 1))
    }

    @Test
    fun adultTitleNotificationIsAlwaysNeutral() {
        val adult = newChapter("ta", "Секретный тайтл 18+", "ca", "Секретная глава 18+", isAdult = true)
        for (count in listOf(1, 2, 5)) {
            val title = notificationTitleFor(adult, count)
            val text = notificationTextFor(adult, count)
            assertEquals("Новая глава в тайтле из вашей библиотеки", title)
            assertFalse(title.contains("Секретный"))
            assertFalse(title.contains("18+"))
            assertFalse(text.contains("Секретный"))
            assertFalse(text.contains("Секретная"))
            assertFalse(text.contains("18+"))
            assertTrue(text.isNotBlank())
        }
    }

    @Test
    fun summaryTextMentionsTotalInboxWhenLarger() {
        assertEquals("Новых глав: 3", summaryTextFor(3, 3))
        assertEquals("Новых глав: 3", summaryTextFor(3, 1)) // maxOf(newCount, inboxCount)
        assertEquals("Новая глава в вашей библиотеке", summaryTextFor(1, 1))
        assertEquals("Новых глав: 2 · всего новых: 5", summaryTextFor(2, 5))
        assertEquals("Новых глав: 0", summaryTextFor(0, 0))
        assertEquals(ChapterNotifier.SUMMARY_TITLE, "Вышли новые главы")
    }

    // ----------------------------------------------------------------------------- fixtures

    private fun title(key: String) = TitleDto(key = key, sourceId = "SRC", sourceName = "Source", title = key)

    private fun chapter(key: String) = ChapterDto(key = key, id = key, sourceId = "SRC", title = key)

    private fun newChapter(
        titleKey: String,
        titleName: String,
        chapterKey: String,
        chapterName: String,
        isAdult: Boolean = false,
    ) = NewChapter(
        titleKey = titleKey,
        titleName = titleName,
        sourceId = "SRC",
        chapterKey = chapterKey,
        chapterName = chapterName,
        isAdult = isAdult,
    )
}
