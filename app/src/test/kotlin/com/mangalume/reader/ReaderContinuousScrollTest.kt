package com.mangalume.reader

import com.mangalume.reader.data.ReaderPrefKeys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM tests for the scrolling helpers behind ReaderScreen: VERTICAL and WEBTOON share the
 * continuous vertical strip (LazyColumn), only PAGED keeps the snapping pager; taps and volume keys
 * move a fixed fraction of the viewport. No Android framework or Compose code is involved.
 */
class ReaderContinuousScrollTest {

    @Test
    fun verticalAndWebtoonScrollContinuouslyWhilePagedUsesPager() {
        assertFalse(readerUsesContinuousScroll(ReaderMode.PAGED))
        assertTrue(readerUsesContinuousScroll(ReaderMode.VERTICAL))
        assertTrue(readerUsesContinuousScroll(ReaderMode.WEBTOON))

        // Tie the helper to the layouts resolved by ReadingPreferences: only PAGED layouts snap.
        assertFalse(readerUsesContinuousScroll(ReadingLayout.PAGED_LTR.mode))
        assertFalse(readerUsesContinuousScroll(ReadingLayout.PAGED_RTL.mode))
        assertTrue(readerUsesContinuousScroll(ReadingLayout.VERTICAL.mode))
        assertTrue(readerUsesContinuousScroll(ReadingLayout.WEBTOON.mode))

        // VERTICAL still resolves to VERTICAL + LTR (prefs/back-compat contract).
        val resolved = resolveReadingLayout("SRC:1") { key ->
            if (key == ReaderPrefKeys.DEFAULT_LAYOUT) ReadingLayout.VERTICAL.prefKey else null
        }
        assertEquals(ReaderMode.VERTICAL, resolved.mode)
        assertEquals(ReadingDirection.LTR, resolved.direction)
        assertTrue(readerUsesContinuousScroll(resolved.mode))
    }

    @Test
    fun verticalSeparatesPagesWhileWebtoonStaysFullBleed() {
        assertTrue("VERTICAL needs a visible 2..4dp page separator", readerPageGapDp(ReaderMode.VERTICAL) in 2..4)
        assertEquals("WEBTOON must stay gap-less", 0, readerPageGapDp(ReaderMode.WEBTOON))
        assertEquals("PAGED does not use strip separators", 0, readerPageGapDp(ReaderMode.PAGED))
    }

    @Test
    fun tapZonesSplitTheWidthIntoThirds() {
        assertEquals(ReaderTapZone.LEFT, readerTapZone(0f, 900f))
        assertEquals(ReaderTapZone.LEFT, readerTapZone(299.9f, 900f))
        // Boundaries match the old paged tap logic: exactly 1/3 and 2/3 belong to the centre zone.
        assertEquals(ReaderTapZone.CENTER, readerTapZone(300f, 900f))
        assertEquals(ReaderTapZone.CENTER, readerTapZone(450f, 900f))
        assertEquals(ReaderTapZone.CENTER, readerTapZone(600f, 900f))
        assertEquals(ReaderTapZone.RIGHT, readerTapZone(600.1f, 900f))
        assertEquals(ReaderTapZone.RIGHT, readerTapZone(899.9f, 900f))
        // Degenerate width cannot crash or produce a side zone.
        assertEquals(ReaderTapZone.CENTER, readerTapZone(10f, 0f))
        assertEquals(ReaderTapZone.CENTER, readerTapZone(10f, -100f))
    }

    @Test
    fun scrollStepIsEightyFivePercentOfViewportInBothDirections() {
        assertEquals(0.85f, READER_SCROLL_FRACTION, 0.0001f)
        // Forward = volume down / right-third tap → positive delta, down the strip.
        assertEquals(1700f, readerScrollDistancePx(2000, forward = true), 0.001f)
        // Backward = volume up / left-third tap → negative delta, up the strip.
        assertEquals(-1700f, readerScrollDistancePx(2000, forward = false), 0.001f)
        // Before the first layout pass the viewport height is 0 → fixed fallback instead of 0 px.
        assertEquals(1600f * 0.85f, readerScrollDistancePx(0, forward = true), 0.001f)
        assertEquals(-1600f * 0.85f, readerScrollDistancePx(0, forward = false), 0.001f)
        assertEquals(1600f * 0.85f, readerScrollDistancePx(-5, forward = true), 0.001f)
        // Custom fraction stays symmetric.
        assertEquals(500f, readerScrollDistancePx(1000, forward = true, fraction = 0.5f), 0.001f)
        assertEquals(-500f, readerScrollDistancePx(1000, forward = false, fraction = 0.5f), 0.001f)
    }
}
