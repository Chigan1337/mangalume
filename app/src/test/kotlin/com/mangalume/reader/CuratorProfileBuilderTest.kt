package com.mangalume.reader

import com.mangalume.reader.data.CategoryDto
import com.mangalume.reader.data.HistoryEntryDto
import com.mangalume.reader.data.TagInfo
import com.mangalume.reader.data.buildAliasIndex
import com.mangalume.reader.sources.ChapterDto
import com.mangalume.reader.sources.RawTagDto
import com.mangalume.reader.sources.TitleDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM tests for the v0.9.0 top-level helpers in AppViewModel.kt: [buildCuratorProfile]
 * (taste profile for the AI curator), [titleShareText] and [titleGenreChips].
 * No Android framework is involved.
 */
class CuratorProfileBuilderTest {

    private fun title(
        key: String = "k",
        name: String = "Берсерк",
        rating: Float = 0f,
        publicUrl: String = "",
        url: String = "",
        sourceName: String = "Source",
        sourceId: String = "SRC",
        contentRating: String? = null,
        contentType: String? = null,
        tags: List<Pair<String, String>> = emptyList(),
    ): TitleDto = TitleDto(
        key = key,
        sourceId = sourceId,
        sourceName = sourceName,
        title = name,
        publicUrl = publicUrl,
        url = url,
        rating = rating,
        contentRating = contentRating,
        contentType = contentType,
        tags = tags.map { RawTagDto(key = it.first, title = it.second) },
    )

    private fun historyEntry(title: TitleDto, readAt: Long = 0L): HistoryEntryDto = HistoryEntryDto(
        title = title,
        chapter = ChapterDto(
            key = "c_${title.key}",
            id = "c_${title.key}",
            sourceId = title.sourceId,
            title = "Глава 1",
        ),
        readAt = readAt,
        updatedAt = readAt,
    )

    // ------------------------------------------------------------ curator profile

    @Test
    fun profileCombinesLibraryHistoryTagsRatingsAndShelves() {
        val library = listOf(
            title("k1", "Solo Leveling", rating = 0.9f, tags = listOf("action" to "Экшен", "fantasy" to "Фэнтези")),
            title("k2", "Маг-целитель", rating = 8.5f, tags = listOf("action" to "Экшен", "romance" to "Романтика")),
            title("k3", "Без рейтинга", rating = 0f, tags = listOf("unknown" to "Unknown")),
        )
        val history = listOf(
            // Same title as in the library: excluded once, tags counted once (not double-counted).
            historyEntry(title("k1", "Solo Leveling", tags = listOf("action" to "Экшен"))),
            historyEntry(title("h1", "Берсерк", tags = listOf("action" to "Экшен", "dark" to "Тёмное фэнтези"))),
            historyEntry(title("h2", "  берсерк! ", tags = emptyList())), // normalized duplicate of «Берсерк»
            historyEntry(title("h3", "   ", tags = emptyList())), // blank title: ignored everywhere
        )
        val categories = listOf(
            CategoryDto(id = "s1", name = " Любимое "),
            CategoryDto(id = "s2", name = "Позже"),
            CategoryDto(id = "s3", name = "Любимое"),
            CategoryDto(id = "s4", name = "   "),
        )

        val profile = buildCuratorProfile(
            library = library,
            history = history,
            categories = categories,
            adultAllowed = true,
            language = "en",
        )

        // Library titles = library + history titles, deduped by normalized title (case/punctuation/space-insensitive).
        assertEquals(
            listOf("Solo Leveling", "Маг-целитель", "Без рейтинга", "Берсерк"),
            profile.libraryTitles,
        )
        // Recent = newest-first history titles, deduped and without blank rows.
        assertEquals(listOf("Solo Leveling", "Берсерк"), profile.recentTitles)
        // Top tags = frequency across distinct library + history titles; «Unknown» junk skipped;
        // count desc, ties keep first-seen order; label is the raw display title.
        assertEquals(listOf("Экшен", "Фэнтези", "Романтика", "Тёмное фэнтези"), profile.topTags)
        // Top rated = ratingValue desc (0.9 -> 9.0 beats 8.5), unrated last, stable ties.
        assertEquals(listOf("Solo Leveling", "Маг-целитель", "Без рейтинга"), profile.topRatedTitles)
        // Shelves: trimmed, non-blank, distinct, core order.
        assertEquals(listOf("Любимое", "Позже"), profile.shelfNames)
        assertTrue(profile.adultAllowed)
        assertEquals("en", profile.language)
    }

    @Test
    fun profileAppliesCapsDedupeAndTagNormalization() {
        val manyTags = (0 until 14).map { "tag$it" to "Тег $it" }
        val library = (0 until 12).map { i ->
            title(
                key = "k$i",
                name = "Тайтл $i",
                // Use ratings > 1 so ratingValue() does not treat 1.0 as a 0..1 parser scale (→10).
                rating = if (i % 2 == 0) 0f else (20 - i).toFloat(),
                tags = if (i == 0) {
                    // Duplicate key with a different label inside the same title counts once (first label wins).
                    manyTags + listOf("tag0" to "Дубль")
                } else {
                    emptyList()
                },
            )
        }
        val history = (0 until 20).map { i -> historyEntry(title("h$i", "История $i")) }

        val profile = buildCuratorProfile(
            library = library,
            history = history,
            categories = emptyList(),
            adultAllowed = false,
            language = "ru",
        )

        assertEquals(12 + 20, profile.libraryTitles.size)
        assertEquals(15, profile.recentTitles.size)
        assertEquals("История 0", profile.recentTitles.first())
        assertEquals("История 14", profile.recentTitles.last())
        assertFalse(profile.recentTitles.contains("История 15"))

        assertEquals(12, profile.topTags.size)
        assertEquals("Тег 0", profile.topTags.first())
        assertFalse(profile.topTags.contains("Дубль"))
        assertFalse(profile.topTags.contains("Тег 13"))

        // Rated titles first (1, 3, 5, 7, 9), then unrated ones in library order; capped at 10 total.
        assertEquals(10, profile.topRatedTitles.size)
        assertEquals("Тайтл 1", profile.topRatedTitles.first())
        assertEquals(listOf("Тайтл 1", "Тайтл 3", "Тайтл 5", "Тайтл 7", "Тайтл 9"), profile.topRatedTitles.take(5))
        assertFalse(profile.adultAllowed)
        assertEquals("ru", profile.language)
    }

    @Test
    fun emptyInputsProduceEmptyProfile() {
        val profile = buildCuratorProfile(emptyList(), emptyList(), emptyList(), adultAllowed = false, language = "ru")
        assertTrue(profile.libraryTitles.isEmpty())
        assertTrue(profile.recentTitles.isEmpty())
        assertTrue(profile.topTags.isEmpty())
        assertTrue(profile.topRatedTitles.isEmpty())
        assertTrue(profile.shelfNames.isEmpty())
        assertFalse(profile.adultAllowed)
        assertEquals("ru", profile.language)
    }

    @Test
    fun profileHidesAdultTitlesTagsAndAdultSourceTitlesWhen18PlusOff() {
        val visible = title("ok", "Visible", rating = 9f, tags = listOf("fantasy" to "Фэнтези"))
        val adultRating = title(
            "adult", "Hidden Adult", rating = 10f, contentRating = "ADULT",
            tags = listOf("hentai" to "Хентай"),
        )
        val adultSource = title(
            "src", "Adult Source", sourceId = "ADULT_SRC", rating = 9.5f,
            tags = listOf("romance" to "Романтика"),
        )
        val adultTag = title("tag", "Tagged", tags = listOf("hentai" to "Хентай"))
        val library = listOf(visible, adultRating, adultSource, adultTag)
        val history = listOf(historyEntry(adultRating), historyEntry(adultSource), historyEntry(visible))
        val categories = listOf(CategoryDto(id = "s1", name = "Полка"))

        val safe = buildCuratorProfile(
            library = library,
            history = history,
            categories = categories,
            adultAllowed = false,
            language = "ru",
            adultSourceIds = setOf("ADULT_SRC"),
        )
        assertEquals(listOf("Visible"), safe.libraryTitles)
        assertEquals(listOf("Visible"), safe.recentTitles)
        assertEquals(listOf("Фэнтези"), safe.topTags)
        assertEquals(listOf("Visible"), safe.topRatedTitles)

        // With 18+ on nothing is hidden by the gate (adultSourceIds is ignored).
        val adult = buildCuratorProfile(
            library = library,
            history = history,
            categories = categories,
            adultAllowed = true,
            language = "ru",
            adultSourceIds = setOf("ADULT_SRC"),
        )
        assertEquals(4, adult.libraryTitles.size)
        assertEquals("Hidden Adult", adult.recentTitles.first())
        assertTrue(adult.topTags.contains("Хентай"))
        assertEquals(4, adult.topRatedTitles.size)
        assertTrue(adult.recentTitles.contains("Adult Source"))
    }

    // ------------------------------------------------------------ share text

    @Test
    fun titleShareTextPrefersPublicUrlThenUrlThenSourceName() {
        val base = title(
            name = "Берсерк",
            publicUrl = "https://public.example/b",
            url = "https://src.example/b",
            sourceName = "Манга-стрим",
        )
        assertEquals("Берсерк — https://public.example/b", titleShareText(base))
        // publicUrl blank -> url fallback.
        assertEquals("Берсерк — https://src.example/b", titleShareText(base.copy(publicUrl = "   ")))
        // Both links blank -> source name fallback.
        assertEquals("Берсерк — Манга-стрим", titleShareText(base.copy(publicUrl = "", url = "")))
        // Blank primary title -> link only (no dangling dash).
        assertEquals("https://public.example/b", titleShareText(base.copy(title = "   ")))
        // Blank link and source -> title only.
        assertEquals("Берсерк", titleShareText(base.copy(publicUrl = "", url = "", sourceName = " ")))
        // Everything blank -> empty string.
        assertEquals("", titleShareText(base.copy(title = "", publicUrl = "", url = "", sourceName = "  ")))
    }

    // ------------------------------------------------------------ genre chips

    @Test
    fun genreChipsResolveCanonicalIdsDedupeAndGateAdultTags() {
        val aliasIndex = buildAliasIndex(
            listOf(
                TagInfo(id = "action", label = "Экшен", aliases = listOf("Action")),
                TagInfo(id = "romance", label = "Романтика", aliases = listOf("Romance")),
                TagInfo(id = "hentai", label = "Хентай", aliases = listOf("Hentai")),
            )
        )
        val t = title(
            tags = listOf(
                "g:1" to "Action", // resolves via alias -> canonical "action"
                "action" to "Экшен", // same canonical id -> deduped
                "g:2" to "Сёдзё", // no canonical id -> non-clickable
                "hentai" to "Хентай", // adult-only canonical tag
                "" to "Unknown", // junk placeholder -> hidden
            )
        )

        val safe = titleGenreChips(t, aliasIndex, adultEnabled = false)
        assertEquals(listOf("Экшен", "Сёдзё", "Хентай"), safe.map { it.label })
        assertEquals("action", safe[0].tagId)
        assertNull(safe[1].tagId) // canonical id unknown -> disabled/non-clickable
        assertNull(safe[2].tagId) // adult-only tag while 18+ off -> disabled/non-clickable

        val adult = titleGenreChips(t, aliasIndex, adultEnabled = true)
        assertEquals("action", adult[0].tagId)
        assertNull(adult[1].tagId) // still unknown canonical id
        assertEquals("hentai", adult[2].tagId) // adult tag becomes clickable in 18+ mode
    }

    @Test
    fun genreChipsAreEmptyForTitleWithoutTagsOrAliasIndex() {
        val t = title(tags = listOf("action" to "Экшен"))
        assertTrue(titleGenreChips(title(tags = emptyList()), emptyMap(), adultEnabled = true).isEmpty())
        // Without a tag dictionary nothing resolves to a canonical id: labels stay visible but non-clickable.
        val unresolved = titleGenreChips(t, emptyMap(), adultEnabled = true)
        assertEquals(listOf("Экшен"), unresolved.map { it.label })
        assertNull(unresolved.single().tagId)
    }
}
