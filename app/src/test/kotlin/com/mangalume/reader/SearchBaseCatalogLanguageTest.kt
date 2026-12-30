package com.mangalume.reader

import com.mangalume.reader.sources.TitleDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * Pure-JVM tests for [filterBaseCatalogForLanguage]: the cached base catalog must already be language-filtered
 * before the first search publish (cold start while sources are still loading), using the script/unknown-locale
 * heuristic, and must use real source locales once they are known.
 */
class SearchBaseCatalogLanguageTest {

    private fun title(name: String, sourceId: String) = TitleDto(
        key = "$sourceId:$name",
        sourceId = sourceId,
        sourceName = sourceId,
        title = name,
    )

    private val locales = mapOf(
        "RU_SRC" to "ru-RU",
        "EN_SRC" to "en",
        "MULTI_SRC" to "",
    )
    private val lookup: (String) -> String? = { locales[it] }

    private val ruCyrillic = title("Маг битвы", "RU_SRC")
    private val ruLatin = title("Solo Leveling", "RU_SRC")
    private val enLatin = title("Solo Leveling 2", "EN_SRC")
    private val multiLatin = title("Berserk", "MULTI_SRC")
    private val multiJapanese = title("進撃の巨人", "MULTI_SRC")
    private val all = listOf(ruCyrillic, ruLatin, enLatin, multiLatin, multiJapanese)

    @Test
    fun coldStartStrictRussianDropsEnglishAndAmbiguousLatinBeforeSourcesLoad() {
        val result = filterBaseCatalogForLanguage(
            items = all,
            sourcesLoaded = false,
            sourceLocale = lookup,
            wantedLanguage = "ru",
            strict = true,
        )
        // With unknown locales every title is judged by script: only Cyrillic matches strict Russian.
        assertEquals(listOf(ruCyrillic), result)
    }

    @Test
    fun coldStartNonStrictRussianKeepsUnknownLatinButNeverForeignScript() {
        val result = filterBaseCatalogForLanguage(
            items = all,
            sourcesLoaded = false,
            sourceLocale = lookup,
            wantedLanguage = "ru",
            strict = false,
        )
        // Latin titles are UNKNOWN at cold start -> kept in non-strict mode; Japanese script is a MISMATCH.
        assertEquals(listOf(ruCyrillic, ruLatin, enLatin, multiLatin), result)
    }

    @Test
    fun coldStartStrictEnglishKeepsLatinUnknownBestEffort() {
        val result = filterBaseCatalogForLanguage(
            items = all,
            sourcesLoaded = false,
            sourceLocale = lookup,
            wantedLanguage = "en",
            strict = true,
        )
        // English has no script: Latin-only titles from unknown sources are kept, Cyrillic/Japanese drop.
        assertEquals(listOf(ruLatin, enLatin, multiLatin), result)
    }

    @Test
    fun loadedSourcesStrictRussianUsesSourceLocaleForLatinTitleOnRussianSource() {
        val result = filterBaseCatalogForLanguage(
            items = all,
            sourcesLoaded = true,
            sourceLocale = lookup,
            wantedLanguage = "ru",
            strict = true,
        )
        // Once loaded, the Russian source decides: its Latin-titled work MATCHes, English source is MISMATCH.
        assertEquals(listOf(ruCyrillic, ruLatin), result)
    }

    @Test
    fun loadedSourcesNonStrictRussianMatchesExactFilter() {
        val result = filterBaseCatalogForLanguage(
            items = all,
            sourcesLoaded = true,
            sourceLocale = lookup,
            wantedLanguage = "ru",
            strict = false,
        )
        assertEquals(listOf(ruCyrillic, ruLatin, multiLatin), result)
    }

    @Test
    fun languageAllReturnsTheSameList() {
        val result = filterBaseCatalogForLanguage(
            items = all,
            sourcesLoaded = false,
            sourceLocale = { _ -> null },
            wantedLanguage = "all",
            strict = true,
        )
        assertSame(all, result)
    }
}
