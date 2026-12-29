package com.mangalume.reader.data

import com.mangalume.reader.sources.ChapterDto
import com.mangalume.reader.sources.TitleDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelsTest {

    private fun chapter(id: String, number: Float, date: Long = 0L) = ChapterDto(
        key = "SRC:$id",
        id = id,
        sourceId = "SRC",
        title = id,
        number = number,
        uploadDate = date,
    )

    @Test
    fun prologueWithoutNumberStaysFirstInReadingOrder() {
        // Parser returns numbered chapters plus an unnumbered prologue; reading order must start with Prologue.
        val raw = listOf(chapter("ch2", 2f), chapter("ch1", 1f), chapter("prologue", 0f))
        val ordered = readingOrderChapters(raw)
        assertEquals(listOf("prologue", "ch1", "ch2"), ordered.map { it.id })
        // The newest-first UI reverses reading order, so the prologue is last, never first.
        assertEquals("ch2", ordered.reversed().first().id)
    }

    @Test
    fun unnumberedDatedChaptersUseUploadDate() {
        val raw = listOf(chapter("new", 0f, 2_000L), chapter("old", 0f, 1_000L), chapter("mid", 0f, 1_500L))
        assertEquals(listOf("old", "mid", "new"), readingOrderChapters(raw).map { it.id })
    }

    @Test
    fun adultFilterIsSanitizedWhenAdultModeIsOff() {
        val filter = FilterDto(
            includeTags = listOf("isekai", "hentai"),
            excludeTags = listOf("adult", "harem"),
            tagMode = "all",
            states = listOf("ONGOING"),
            types = listOf("MANGA", "HENTAI", "DOUJINSHI"),
            contentRatings = listOf("SAFE", "ADULT"),
        )
        val safe = filter.sanitized(adultEnabled = false)
        assertEquals(listOf("isekai"), safe.includeTags)
        // Exclusions are kept even for adult-only tags: excluding "adult" only hides titles.
        assertEquals(listOf("adult", "harem"), safe.excludeTags)
        assertEquals(listOf("MANGA"), safe.types)
        assertEquals(listOf("SAFE"), safe.contentRatings)
        // Enabling adult mode keeps the selections that are still there.
        assertEquals(safe, safe.sanitized(adultEnabled = true))
    }

    @Test
    fun adultTitleDetectionCoversRatingsAndTypes() {
        val adult = TitleDto(
            key = "S:1", sourceId = "S", sourceName = "S", title = "x",
            contentRating = "ADULT", contentType = "MANGA",
        )
        val doujin = TitleDto(
            key = "S:2", sourceId = "S", sourceName = "S", title = "y",
            contentRating = "SAFE", contentType = "DOUJINSHI",
        )
        val safe = TitleDto(
            key = "S:3", sourceId = "S", sourceName = "S", title = "z",
            contentRating = "SAFE", contentType = "MANGA",
        )
        assertTrue(adult.isAdultContent())
        assertTrue(doujin.isAdultContent())
        assertFalse(safe.isAdultContent())
    }
}
