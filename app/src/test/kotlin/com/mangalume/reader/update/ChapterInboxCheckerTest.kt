package com.mangalume.reader.update

import com.mangalume.reader.data.UpdatesInboxItem
import com.mangalume.reader.sources.ChapterDto
import com.mangalume.reader.sources.TitleDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM tests for the inbox-check selection/visibility/diff helpers (v0.9.0). The suspend checker itself needs
 * the Android core/bridge and is exercised through these pure functions.
 */
class ChapterInboxCheckerTest {

    // ----------------------------------------------------------------------------- title selection

    @Test
    fun selectionExcludesAdultContentAndAdultSourcesWhen18PlusOff() {
        val normal = title("n1", sourceId = "SAFE")
        val adultRating = title("a1", sourceId = "SAFE", contentRating = "ADULT")
        val adultType = title("a2", sourceId = "SAFE", contentType = "HENTAI")
        val adultSource = title("a3", sourceId = "HENTAI_SRC", contentRating = "SAFE")
        val library = listOf(normal, adultRating, adultType, adultSource)
        val lookup: (String) -> Boolean = { it == "HENTAI_SRC" }

        assertEquals(
            listOf("n1"),
            selectLibraryTitlesForCheck(library, adultEnabled = false, adultSourceLookup = lookup).map { it.key },
        )
        assertEquals(
            listOf("n1", "a1", "a2", "a3"),
            selectLibraryTitlesForCheck(library, adultEnabled = true, adultSourceLookup = lookup).map { it.key },
        )
    }

    @Test
    fun selectionSkipsBlankKeysBlankSourcesUnsearchableSourcesAndDuplicates() {
        val ok = title("ok", sourceId = "S1", name = "First")
        val duplicate = title("ok", sourceId = "S1", name = "Duplicate")
        val blankKey = title(" ", sourceId = "S1")
        val blankSource = title("b2", sourceId = " ")
        val dead = title("dead", sourceId = "DEAD")
        val result = selectLibraryTitlesForCheck(
            library = listOf(blankKey, dead, ok, blankSource, duplicate),
            adultEnabled = false,
            maxTitles = 10,
            isSourceSearchable = { it != "DEAD" },
        )
        assertEquals(listOf("ok"), result.map { it.key })
        assertEquals("First", result.single().title)
    }

    @Test
    fun selectionLimitsAndPrioritizesOngoingStably() {
        val library = listOf(
            title("f1", state = "FINISHED"),
            title("o1", state = "ONGOING"),
            title("f2", state = null),
            title("o2", state = "ongoing"),
            title("o3", state = "ONGOING"),
        )
        assertEquals(
            listOf("o1", "o2", "o3", "f1", "f2"),
            selectLibraryTitlesForCheck(library, adultEnabled = false).map { it.key },
        )
        assertEquals(
            listOf("o1", "o2", "o3", "f1"),
            selectLibraryTitlesForCheck(library, adultEnabled = false, maxTitles = 4).map { it.key },
        )
        assertTrue(selectLibraryTitlesForCheck(library, adultEnabled = false, maxTitles = 0).isEmpty())
        assertTrue(selectLibraryTitlesForCheck(library, adultEnabled = false, maxTitles = -3).isEmpty())
    }

    @Test
    fun selectionCapsAtDefaultMaxTitles() {
        val many = (1..45).map { title("t$it", state = "ONGOING") }
        val limited = selectLibraryTitlesForCheck(many, adultEnabled = false)
        assertEquals(DEFAULT_MAX_INBOX_TITLES, limited.size)
        assertEquals("t1", limited.first().key)
        assertEquals("t40", limited.last().key)
    }

    @Test
    fun selectionRotatesWindowWithOffsetSoLargeLibrariesAreCovered() {
        val many = (1..45).map { title("t$it", state = "ONGOING") }
        val first = selectLibraryTitlesForCheck(many, adultEnabled = false)
        val next = selectLibraryTitlesForCheck(many, adultEnabled = false, offset = 40)
        assertEquals("t1", first.first().key)
        assertEquals(40, first.size)
        // A rotated window starts at t41, wraps around and still fills up to the 40-title cap.
        assertEquals(40, next.size)
        assertEquals(listOf("t41", "t42", "t43", "t44", "t45", "t1"), next.take(6).map { it.key })
        assertFalse(next.map { it.key }.contains("t40"))
        // Wrapping around the end returns to the start; negative offsets are normalized too.
        assertEquals(first.map { it.key }, selectLibraryTitlesForCheck(many, adultEnabled = false, offset = 45).map { it.key })
        assertEquals(first.map { it.key }, selectLibraryTitlesForCheck(many, adultEnabled = false, offset = -45).map { it.key })
        assertEquals(45, eligibleLibraryTitlesForCheck(many, adultEnabled = false).size)
    }

    // ----------------------------------------------------------------------------- inbox visibility / keys

    @Test
    fun inboxVisibilityMirrorsForegroundFilter() {
        val safeTitle = title("s1")
        val adultTitle = title("a1", contentRating = "ADULT")
        val adultSrcTitle = title("a2", sourceId = "HENTAI_SRC")
        val items = listOf(
            inboxItem(safeTitle, chapter("c1")),
            inboxItem(adultTitle, chapter("c2")),
            inboxItem(adultSrcTitle, chapter("c3")),
            inboxItem(title("empty")),
            inboxItem(title(" ", name = "blank"), chapter("c4")),
        )
        val lookup: (String) -> Boolean = { it == "HENTAI_SRC" }

        assertEquals(
            listOf("s1"),
            filterVisibleInboxItems(items, adultEnabled = false, adultSourceLookup = lookup).map { it.title.key },
        )
        assertEquals(
            listOf("s1", "a1", "a2"),
            filterVisibleInboxItems(items, adultEnabled = true, adultSourceLookup = lookup).map { it.title.key },
        )
    }

    @Test
    fun inboxChapterKeysSkipsBlankKeysAndDedupes() {
        val items = listOf(
            inboxItem(title("t1"), chapter("c1"), chapter(""), chapter("c2"), chapter("c1")),
            inboxItem(title(" "), chapter("c9")),
            inboxItem(title("t2"), chapter("c3")),
            inboxItem(title("t3")),
        )
        assertEquals(listOf("t1|c1", "t1|c2", "t2|c3"), inboxChapterKeys(items))
    }

    // ----------------------------------------------------------------------------- new-chapter diff

    @Test
    fun diffNewChaptersReturnsOnlyUnseenKeysInOrder() {
        val one = title("t1", sourceId = "S1", name = "One")
        val two = title("t2", sourceId = "S2", name = "Two")
        val items = listOf(
            inboxItem(one, chapter("c1"), chapter("c2", title = "Глава 2", number = 2f), chapter("c1")),
            inboxItem(two, chapter("c3", number = 7f)),
        )
        val fresh = diffNewChapters(items, notified = setOf("t1|c1"))
        assertEquals(listOf("t1|c2", "t2|c3"), fresh.map { notifiedChapterKey(it.titleKey, it.chapterKey) })
        assertEquals(
            NewChapter(
                titleKey = "t1",
                titleName = "One",
                sourceId = "S1",
                chapterKey = "c2",
                chapterName = "Глава 2",
                isAdult = false,
            ),
            fresh[0],
        )
        assertEquals(
            NewChapter(
                titleKey = "t2",
                titleName = "Two",
                sourceId = "S2",
                chapterKey = "c3",
                chapterName = "Глава 7",
                isAdult = false,
            ),
            fresh[1],
        )

        // Everything already announced -> nothing new.
        assertTrue(diffNewChapters(items, setOf("t1|c1", "t1|c2", "t2|c3")).isEmpty())
        // Blank chapter keys and blank title keys are ignored.
        assertTrue(diffNewChapters(listOf(inboxItem(one, chapter(" "))), emptySet()).isEmpty())
        assertTrue(diffNewChapters(listOf(inboxItem(title(" "), chapter("c9"))), emptySet()).isEmpty())
    }

    @Test
    fun diffNewChaptersFallsBackToTitleKeyForBlankTitleName() {
        val fresh = diffNewChapters(listOf(inboxItem(title("t9", name = ""), chapter("c1"))), emptySet())
        assertEquals("t9", fresh.single().titleName)
    }

    @Test
    fun diffMarksAdultFlagFromContentOrSource() {
        val regular = title("r", sourceId = "SAFE")
        val adultContent = title("a1", sourceId = "SAFE", contentRating = "ADULT")
        val adultType = title("a2", sourceId = "SAFE", contentType = "DOUJINSHI")
        val adultSrc = title("a3", sourceId = "HENTAI_SRC")
        val items = listOf(
            inboxItem(regular, chapter("c1")),
            inboxItem(adultContent, chapter("c2")),
            inboxItem(adultType, chapter("c3")),
            inboxItem(adultSrc, chapter("c4")),
        )
        val fresh = diffNewChapters(items, emptySet(), adultSourceLookup = { it == "HENTAI_SRC" })
        assertEquals(listOf("c1", "c2", "c3", "c4"), fresh.map { it.chapterKey })
        assertEquals(listOf(false, true, true, true), fresh.map { it.isAdult })
        assertFalse(fresh.first().isAdult)
    }

    // ----------------------------------------------------------------------------- fixtures

    private fun title(
        key: String,
        sourceId: String = "SRC",
        name: String = "Title $key",
        state: String? = null,
        contentRating: String? = null,
        contentType: String? = null,
    ) = TitleDto(
        key = key,
        sourceId = sourceId,
        sourceName = "Source",
        title = name,
        contentRating = contentRating,
        contentType = contentType,
        state = state,
    )

    private fun chapter(key: String, title: String = "", number: Float = -1f) = ChapterDto(
        key = key,
        id = key,
        sourceId = "SRC",
        title = title,
        number = number,
    )

    private fun inboxItem(title: TitleDto, vararg chapters: ChapterDto) =
        UpdatesInboxItem(title = title, newChapters = chapters.toList())
}
