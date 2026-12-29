package com.mangalume.reader.sources

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Fast offline tests for single-filter native tag mapping across RU sources.
 * Native tag titles below are the real ones recorded in docs/CATALOG_DEEP_AUDIT.md (allTagTitles).
 */
class FilterTagMappingTest {

    /** Alias group the app builds from the Rust dictionary: [id, label, ...aliases]. */
    private val eroticaAliases = listOf(
        "erotica", "Эротика", "Erotica", "Эротикa", "Эротический", "Эротическое", "Smut", "Смут",
    )
    private val postApocalypticAliases = listOf(
        "post-apocalyptic", "Постапокалипсис", "Post-Apocalyptic", "Post Apocalyptic",
        "Постапокалипсис", "Апокалипсис", "Post-Apocalypse", "Постапокалиптика",
        "Постапокалиптическое", "Апокалиптический",
    )

    private fun native(vararg titles: String): List<RawTagDto> = titles.map { RawTagDto(key = it, title = it) }

    // Real native tag subsets per source (from the live audit).
    private val seimangaTags = native(
        "Этти", "Пародия", "Нуар", "Сэйнэн", "Боевые искусства", "Исэкай", "Приключения", "Спорт", "Комедия",
        "Криминал", "Сверхъестественное", "Сёдзё", "Ужасы", "Музыка", "Триллер", "Трагедия", "Фэнтези", "Гарем",
        "История", "Школа", "Повседневность", "Психология", "Эротика", "Детектив", "Постапокалиптика", "Драма",
        "Гендерная интрига", "Дзёсэй", "Сёнэн", "Романтика", "Научная фантастика", "Боевик", "Киберпанк",
    )
    private val readmangaTags = native(
        "Нуар", "Сэйнэн", "Боевые искусства", "Исэкай", "Приключения", "Спорт", "Комедия", "Криминал",
        "Сверхъестественное", "Сёдзё", "Ужасы", "Музыка", "Триллер", "Трагедия", "Фэнтези", "Гарем",
        "Постапокалиптика", "История",
        "Школа", "Повседневность", "Мистика", "Психология", "Любовный роман", "Детектив", "Драма",
        "Гендерная интрига", "Дзёсэй", "Сёнэн", "Романтика", "Научная фантастика", "Боевик", "Киберпанк",
        "Этти", "Кодомо", "Пародия", "Эротика",
    )
    private val mangachanTags = native(
        "Психология", "Сянься", "Сверхъестественное", "Трагедия", "Романтика", "Комедия", "Боевые искусства",
        "Магия", "Веб", "Гарем", "Фантастика", "История", "ЛитРПГ", "Постапокалиптика", "Демоны", "Боевик",
        "Игра", "Сэйнэн", "Фэнтези", "Гендерная интрига", "Сёдзё", "Сёнэн", "18 плюс", "Мистика", "Эротика",
        "Этти", "Драма", "Инцест", "Супергерои", "Героическое фэнтези", "Супер сила", "Вампиры", "Ужасы",
        "Приключения", "Безумие", "Военное", "Повседневность", "Школа", "Научная фантастика", "В цвете",
    )
    private val xcomicTags = native(
        "Revenge", "Game", "Doujinshi", "Boys Love", "Oneshot", "Drama", "School Life", "Historical", "Isekai",
        "Demons", "Ninja", "Smut", "Wuxia", "Fantasy", "Reverse Harem", "Ecchi", "Superhero", "Monsters",
        "Supernatural", "Romance", "Girls Love", "Thriller", "Survival", "Adult", "Reincarnation", "Shoujo Ai",
        "Cultivation", "Post-Apocalyptic", "Hentai", "Police", "Adventure", "Martial Arts", "Comedy", "Genderswap",
        "Shounen Ai", "Harem", "Mystery", "Mature", "Sci-Fi", "Full Color", "Action", "Crime", "Xuanhuan",
        "Magical Girls", "4-Koma", "Mafia", "Military", "Dementia", "Web Comic", "Webtoon", "Smut",
    )
    private val mangaballTags = native(
        "4-Koma", "Full Color", "Web Comic", "Long Strip", "Oneshot", "Doujinshi", "Action", "Comedy",
        "Adventure", "Isekai", "Fantasy", "Sci-Fi", "Romance", "Drama", "Slice of Life", "Mystery", "Girls' Love",
        "Boys' Love", "Ecchi", "Mature", "Smut", "Yaoi", "Adult", "Yuri", "Shoujo(G)", "Josei(W)", "Shounen Ai",
        "Harem", "Magic", "Supernatural", "Post-Apocalyptic", "Reverse Harem", "Hentai", "Superhero", "Crime",
        "Revenge", "Magical Girls", "Gyaru", "Mafia", "Seinen", "Web Comic",
    )
    private val remangaTags = native(
        "Дзёсэй", "Комедия", "Драма", "Додзинси", "Юри", "Яой", "Меха", "Ужасы", "Трагедия", "Детектив",
        "Героическое фэнтези", "Экшен", "Приключения", "Этти", "Фэнтези", "Студенты", "Элементы юмора",
        "Постапокалиптика", "Гендерная интрига", "Научная фантастика", "Фантастика", "Школьники", "История",
        "Сёдзё-ай", "Психология", "Сёнэн-ай", "Боевые искусства", "Повседневность", "Сверхъестественное",
        "Сэйнэн", "Триллер", "Кодомо", "Мурим", "Спорт", "Гарем", "Махо-сёдзё", "Романтика", "Сёдзё", "Сёнэн",
        "Киберпанк", "Мистика",
    )
    private val desumeTags = native(
        "Аристократия", "Трагедия", "Безумие", "Героическое фэнтези", "Стимпанк", "Научная фантастика",
        "Фэнтези", "Супергерои", "Выживание", "Путешествие во времени", "Романтика", "Монстродевушки", "Детектив",
        "Вампиры", "Приключения", "Боевые искусства", "Постапокалиптика", "В цвете", "Военные", "Антиутопия",
        "Самураи", "Мистика", "Медицина", "Виртуальная реальность", "Система", "Магическая академия", "Монстры",
        "Геймеры", "Веб", "Гяру", "Игры", "Меха", "Этти", "Кулинария", "Обратный Гарем", "Триллер", "Зомби",
        "Магия", "Мафия", "Месть", "Мурим", "Спорт", "Ужасы", "Школа", "Экшен", "Хентай", "Культивирование",
        "Дзёсей", "Исекай", "Драма", "Гарем", "Сёдзе", "Сёнен", "Школьники", "Сейнен", "Космос", "Киберпанк",
        "Фантастика", "ЛитRPG", "Игровые элементы", "Роботы", "Полноцветный", "Ёнкома", "Пародия", "Волшебники / маги",
        "Исторический", "Психологическое", "Полиция", "Комедия", "Философия", "Пираты", "Ниндзя", "Музыка",
        "Яндере", "Повседневность", "Сверхъестественное", "Реинкарнация", "Демоны", "Военные", "Апокалипсис",
    )

    @Test
    fun eroticaAliasGroupMapsToNativeGenreOnEverySourceThatHasIt() {
        // RU-titled sources: «Эротика» (and «Этти» stays a separate genre).
        assertEquals("Эротика", findTagForAliases(eroticaAliases, seimangaTags)?.title)
        assertEquals("Эротика", findTagForAliases(eroticaAliases, readmangaTags)?.title)
        assertEquals("Эротика", findTagForAliases(eroticaAliases, mangachanTags)?.title)
        assertEquals("Эротика", findTagForAliases(eroticaAliases, native("Этти", "Эротика", "Фэнтези"))?.title)
        assertEquals("Эротика", findTagForAliases(eroticaAliases, native("Эротика", "Этти"))?.title)
        // English-titled RU mirrors expose the genre as "Smut".
        assertEquals("Smut", findTagForAliases(eroticaAliases, xcomicTags)?.title)
        assertEquals("Smut", findTagForAliases(eroticaAliases, mangaballTags)?.title)
        // When a source has both spellings the Russian label (earlier alias) wins.
        assertEquals("Эротика", findTagForAliases(eroticaAliases, native("Smut", "Эротика"))?.title)
        // Sources without any erotica-like native tag return null (no false native filter is sent).
        assertNull(findTagForAliases(eroticaAliases, remangaTags))
        assertNull(findTagForAliases(eroticaAliases, desumeTags))
        assertNull(findTagForAliases(eroticaAliases, emptyList()))
        // "Этти" (ecchi) alone must never be mapped to erotica.
        assertNull(findTagForAliases(eroticaAliases, native("Этти", "Ecchi", "Хентай", "Hentai")))
    }

    @Test
    fun nativeKeysAndTitlesAreBothMatchedAndNormalizationFoldsYo() {
        val byKey = listOf(RawTagDto(key = "erotica", title = "Жанр 18"))
        assertEquals("erotica", findTagForAliases(eroticaAliases, byKey)?.key)
        val byTitleOnly = listOf(RawTagDto(key = "g:42", title = "ЭРОТИКА"))
        assertEquals("g:42", findTagForAliases(eroticaAliases, byTitleOnly)?.key)
        val mixedLatin = listOf(RawTagDto(key = "", title = "Эротикa"))
        assertEquals("Эротикa", findTagForAliases(eroticaAliases, mixedLatin)?.title)
    }

    @Test
    fun previouslyUnmappedCommonRuGenresMapToTheirAliasGroups() {
        // «Постапокалиптика» was unmapped on 8 RU sources with the old dictionary.
        assertEquals("Постапокалиптика", findTagForAliases(postApocalypticAliases, seimangaTags)?.title)
        assertEquals("Постапокалиптика", findTagForAliases(postApocalypticAliases, readmangaTags)?.title)
        assertEquals("Постапокалиптика", findTagForAliases(postApocalypticAliases, mangachanTags)?.title)
        assertEquals("Постапокалиптика", findTagForAliases(postApocalypticAliases, remangaTags)?.title)
        assertEquals("Post-Apocalyptic", findTagForAliases(postApocalypticAliases, xcomicTags)?.title)
        assertEquals("Post-Apocalyptic", findTagForAliases(postApocalypticAliases, mangaballTags)?.title)

        val postApoc = findTagForAliases(postApocalypticAliases, desumeTags)?.title
        assertTrue("DESUME should map to a post-apocalyptic tag, got $postApoc", postApoc == "Постапокалиптика" || postApoc == "Апокалипсис")

        val fantasy = listOf("fantasy", "Фэнтези", "Героическое фэнтези")
        assertEquals("Фэнтези", findTagForAliases(fantasy, seimangaTags)?.title)
        assertEquals("Фэнтези", findTagForAliases(fantasy, mangachanTags)?.title)
        assertEquals("Фэнтези", findTagForAliases(fantasy, remangaTags)?.title)
        assertEquals("Героическое фэнтези", findTagForAliases(fantasy, native("Героическое фэнтези"))?.title)

        val josei = listOf("josei", "Дзёсэй", "Дзёсей", "Josei(W)")
        assertEquals("Дзёсэй", findTagForAliases(josei, seimangaTags)?.title)
        assertEquals("Дзёсей", findTagForAliases(josei, desumeTags)?.title)
        assertEquals("Josei(W)", findTagForAliases(josei, mangaballTags)?.title)

        val seinen = listOf("seinen", "Сэйнэн", "Сейнен")
        assertEquals("Сэйнэн", findTagForAliases(seinen, seimangaTags)?.title)
        assertEquals("Сейнен", findTagForAliases(seinen, desumeTags)?.title)

        val harem = listOf("harem", "Гарем", "Обратный гарем", "Reverse Harem")
        assertEquals("Гарем", findTagForAliases(harem, seimangaTags)?.title)
        assertEquals("Гарем", findTagForAliases(harem, desumeTags)?.title)
        assertEquals("Harem", findTagForAliases(harem, xcomicTags)?.title)
        assertEquals("Harem", findTagForAliases(harem, mangaballTags)?.title)

        val yuri = listOf("yuri", "Юри", "Girls Love", "Сёдзё-ай", "Shoujo Ai")
        assertEquals("Юри", findTagForAliases(yuri, remangaTags)?.title)
        assertEquals("Girls Love", findTagForAliases(yuri, xcomicTags)?.title)
        assertEquals("Сёдзё-ай", findTagForAliases(yuri, native("Сёдзё-ай"))?.title)
        assertEquals("Shoujo Ai", findTagForAliases(yuri, native("Shoujo Ai"))?.title)

        val yaoi = listOf("yaoi", "Яой", "Boys Love", "Сёнэн-ай", "Shounen Ai")
        assertEquals("Яой", findTagForAliases(yaoi, remangaTags)?.title)
        assertEquals("Boys Love", findTagForAliases(yaoi, xcomicTags)?.title)
        assertEquals("Сёнэн-ай", findTagForAliases(yaoi, native("Сёнэн-ай"))?.title)
        assertEquals("Shounen Ai", findTagForAliases(yaoi, native("Shounen Ai"))?.title)

        val webtoon = listOf("webtoon", "Вебтун", "Webtoon", "Webtoons", "Веб-тун", "Web Comic", "Webcomic", "Веб-комикс", "Веб", "Long Strip")
        assertEquals("Веб", findTagForAliases(webtoon, mangachanTags)?.title)
        assertEquals("Веб", findTagForAliases(webtoon, desumeTags)?.title)
        assertEquals("Web Comic", findTagForAliases(webtoon, mangaballTags)?.title)
        assertEquals("Webtoon", findTagForAliases(webtoon, xcomicTags)?.title)
        assertEquals("Веб-комикс", findTagForAliases(webtoon, native("Веб-комикс"))?.title)
        assertEquals("Webcomic", findTagForAliases(webtoon, native("Webcomic"))?.title)

        val yonkoma = listOf("yonkoma", "Ёнкома", "Yonkoma", "4-Koma")
        assertEquals("4-Koma", findTagForAliases(yonkoma, xcomicTags)?.title)
        assertEquals("4-Koma", findTagForAliases(yonkoma, mangaballTags)?.title)
        assertEquals("Ёнкома", findTagForAliases(yonkoma, desumeTags)?.title)
        assertEquals("Ёнкома", findTagForAliases(yonkoma, native("Ёнкома"))?.title)
    }

    @Test
    fun mangabuffIsTreatedAsIgnoringNativeTagFilters() {
        // Verified live: MANGABUFF returns the unfiltered popular page for genre filters. The bridge must not
        // send native tags there (nor merge them into returned cards), otherwise every popular title would
        // falsely pass strict verification as a match.
        assertTrue(sourceIgnoresNativeTagFilters("MANGABUFF"))
        for (source in listOf("SEIMANGA", "READMANGA_RU", "MANGACHAN", "XCOMIC_RU", "MANGABALL_RU", "DESUME", "REMANGA", "ZENMANGA", "SELFMANGA")) {
            assertFalse(source, sourceIgnoresNativeTagFilters(source))
        }
    }

    @Test
    fun mergeNativeTagsKeepsCardTagsAndAddsAppliedNativeTagOnce() {
        val card = listOf(RawTagDto(key = "комедия", title = "Комедия"))
        val applied = listOf(RawTagDto(key = "эротика", title = "Эротика"))
        val merged = mergeNativeTags(card, applied)
        assertEquals(listOf("Комедия", "Эротика"), merged.map { it.title })
        // Re-merging the same tag (different spelling/case) does not duplicate it.
        assertEquals(merged, mergeNativeTags(merged, listOf(RawTagDto(key = "Эротика", title = "ЭРОТИКА"))))
        // Card tags already containing the genre are left untouched.
        assertEquals(listOf("Эротика"), mergeNativeTags(applied, applied).map { it.title })
    }
}
