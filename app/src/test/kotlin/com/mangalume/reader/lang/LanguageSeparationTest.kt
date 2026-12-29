package com.mangalume.reader.lang

import com.mangalume.reader.languageCodeOf
import com.mangalume.reader.sources.TitleDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM checks for content-language separation (docs/LANGUAGE_SEPARATION.md).
 * Only top-level pure helpers are called here: no Android runtime, Robolectric or SharedPreferences.
 */
class LanguageSeparationTest {

    private fun title(
        name: String,
        sourceId: String = "SRC",
        altTitles: List<String> = emptyList(),
    ) = TitleDto(
        key = "$sourceId:${name.hashCode()}",
        sourceId = sourceId,
        sourceName = sourceId,
        title = name,
        altTitles = altTitles,
    )

    // ------------------------------------------------------------------ baseLanguage / displayLanguage

    @Test
    fun baseLanguageNormalizesLocaleAndBucketsUnknown() {
        assertEquals("ru", baseLanguage("ru-RU"))
        assertEquals("ru", baseLanguage("ru"))
        assertEquals("ru", baseLanguage(" RU_ru "))
        assertEquals("en", baseLanguage("en-US"))
        assertEquals("ja", baseLanguage("ja"))
        assertEquals("zh", baseLanguage("zh-Hans"))
        assertEquals("pt", baseLanguage("pt-BR"))
        assertEquals("other", baseLanguage(""))
        assertEquals("other", baseLanguage("   "))
        assertEquals("other", baseLanguage(null))
        assertEquals("other", baseLanguage("und"))
        assertEquals("other", baseLanguage("unknown"))
        assertEquals("other", baseLanguage("multi"))
        assertEquals("other", baseLanguage("all"))
        assertEquals("other", baseLanguage("uk"))
    }

    @Test
    fun baseLanguageStaysConsistentWithSourceRepositoryLanguageCode() {
        val samples = listOf(
            "ru-RU", "ru", "en-US", "en", "ja", "ko-KR", "zh-Hans", "zh-TW", "es-419",
            "pt-BR", "fr-FR", "id", "tr-TR", "ar-SA", "", "  ", "und", "unknown", "multi", "other", "uk", "vi-VN",
        )
        for (raw in samples) {
            assertEquals("mismatch for '$raw'", languageCodeOf(raw), baseLanguage(raw))
        }
    }

    @Test
    fun displayLanguageCoversAllLabels() {
        assertEquals("Русский", displayLanguage("ru"))
        assertEquals("English", displayLanguage("en"))
        assertEquals("日本語", displayLanguage("ja"))
        assertEquals("한국어", displayLanguage("ko"))
        assertEquals("中文", displayLanguage("zh"))
        assertEquals("Español", displayLanguage("es"))
        assertEquals("Português", displayLanguage("pt"))
        assertEquals("Français", displayLanguage("fr"))
        assertEquals("Deutsch", displayLanguage("de"))
        assertEquals("Italiano", displayLanguage("it"))
        assertEquals("Indonesia", displayLanguage("id"))
        assertEquals("Türkçe", displayLanguage("tr"))
        assertEquals("العربية", displayLanguage("ar"))
        assertEquals("Другие", displayLanguage("other"))
        assertEquals("Другие", displayLanguage(""))
        assertEquals("Другие", displayLanguage("und"))
        assertEquals("Другие", displayLanguage("xx-YY"))
        assertEquals("Русский", displayLanguage("ru-RU"))
        assertEquals("Português", displayLanguage("pt-BR"))
    }

    @Test
    fun searchLanguageValueHelpersNormalizeAndDefaultToRussian() {
        assertEquals("ru", parseSearchLanguage("ru"))
        assertEquals("ru", parseSearchLanguage("ru-RU"))
        assertEquals("ru", parseSearchLanguage(" RU_ru "))
        assertEquals("en", parseSearchLanguage("en-US"))
        assertEquals("all", parseSearchLanguage("ALL"))
        assertNull(parseSearchLanguage("ja"))
        assertNull(parseSearchLanguage(""))
        assertNull(parseSearchLanguage(null))

        // Defensive default: missing / unknown / blank -> Russian-first.
        assertEquals("ru", normalizeSearchLanguage(null))
        assertEquals("ru", normalizeSearchLanguage(""))
        assertEquals("ru", normalizeSearchLanguage("ja"))
        assertEquals("ru", normalizeSearchLanguage("bogus"))
        assertEquals("en", normalizeSearchLanguage("en-GB"))
        assertEquals("all", normalizeSearchLanguage("All"))

        assertEquals("Русский", searchLanguageLabel("ru"))
        assertEquals("English", searchLanguageLabel("en"))
        assertEquals("Все языки", searchLanguageLabel("all"))
        assertEquals("Русский", searchLanguageLabel("bogus"))

        assertEquals("all", normalizeLibraryLanguage(null))
        assertEquals("all", normalizeLibraryLanguage(""))
        assertEquals("all", normalizeLibraryLanguage("ALL"))
        assertEquals("ru", normalizeLibraryLanguage("ru-RU"))
        assertEquals("en", normalizeLibraryLanguage("en"))
        assertEquals("other", normalizeLibraryLanguage("und"))
    }

    // ------------------------------------------------------------------ script detection

    @Test
    fun detectScriptLanguageRecognizesCyrillic() {
        assertEquals("ru", detectScriptLanguage("Муж точно был паладином"))
        assertEquals("ru", detectScriptLanguage("Маг битвы: Том 1"))
        assertEquals("ru", detectScriptLanguage("  «Ванпанчмен»!  "))
        assertEquals("ru", detectScriptLanguage("Berserk Берсерк и друг"))
    }

    @Test
    fun detectScriptLanguageRecognizesJapaneseKoreanChinese() {
        // Kana (even mixed with kanji) -> Japanese.
        assertEquals("ja", detectScriptLanguage("ワンピース"))
        assertEquals("ja", detectScriptLanguage("進撃の巨人"))
        assertEquals("ja", detectScriptLanguage("ナルト"))
        // Hangul -> Korean.
        assertEquals("ko", detectScriptLanguage("나 혼자만 레벨업"))
        assertEquals("ko", detectScriptLanguage("서울"))
        // Han without kana -> Chinese (kanji-only Japanese titles are indistinguishable; documented limitation).
        assertEquals("zh", detectScriptLanguage("斗破苍穹"))
        assertEquals("zh", detectScriptLanguage("東京"))
        assertEquals("zh", detectScriptLanguage("我的英雄学院 1"))
    }

    @Test
    fun detectScriptLanguageNeverGuessesEnglishForLatin() {
        assertNull(detectScriptLanguage("Berserk"))
        assertNull(detectScriptLanguage("Solo Leveling"))
        assertNull(detectScriptLanguage("One Piece"))
        assertNull(detectScriptLanguage(""))
        assertNull(detectScriptLanguage("12345 !!! ---"))
        // Latin letters outnumber Cyrillic letters -> not Russian.
        assertNull(detectScriptLanguage("Berserk Манга"))
        // Exactly 50% Cyrillic is not a dominance (> 50% required).
        assertNull(detectScriptLanguage("Berserk Берсерк"))
        // A single Cyrillic letter is not enough to claim Russian.
        assertNull(detectScriptLanguage("Я"))
        assertNull(detectScriptLanguage("Manga Я"))
    }

    // ------------------------------------------------------------------ title hints / verdicts

    @Test
    fun titleLanguageHintPrefersSpecificSourceLocale() {
        assertEquals("ru", titleLanguageHint(title("Berserk"), "ru-RU"))
        assertEquals("en", titleLanguageHint(title("Муж точно был паладином"), "en-US"))
        assertEquals("ja", titleLanguageHint(title("Berserk"), "ja"))
        // Ambiguous source: script detection decides, Latin-only stays unknown (null), never "en".
        assertEquals("ru", titleLanguageHint(title("Муж точно был паладином"), ""))
        assertEquals("ja", titleLanguageHint(title("進撃の巨人"), "multi"))
        assertEquals("ko", titleLanguageHint(title("나 혼자만 레벨업"), null))
        assertEquals("zh", titleLanguageHint(title("斗破苍穹"), "und"))
        assertNull(titleLanguageHint(title("Berserk"), ""))
        assertNull(titleLanguageHint(title("Solo Leveling"), "multi"))
        // altTitles are intentionally ignored for detection (originals of EN releases would misclassify).
        assertNull(titleLanguageHint(title("Berserk", altTitles = listOf("Берсерк", "ベルセルク")), ""))
        // Library bucket maps unknown to "other" instead of null.
        assertEquals("other", titleLanguageBucket(title("Berserk"), ""))
        assertEquals("ru", titleLanguageBucket(title("Муж точно был паладином"), ""))
        assertEquals("en", titleLanguageBucket(title("Berserk"), "en"))
    }

    @Test
    fun languageVerdictForSpecificSourceLanguage() {
        val fromRu = title("Berserk") // even a Latin title belongs to its Russian source
        assertEquals(LanguageVerdict.MATCH, languageVerdict(fromRu, "ru-RU", "ru"))
        assertEquals(LanguageVerdict.MATCH, languageVerdict(fromRu, "ru-RU", "ru-RU"))
        assertEquals(LanguageVerdict.MATCH, languageVerdict(fromRu, "ru-RU", "ALL"))
        assertEquals(LanguageVerdict.MATCH, languageVerdict(fromRu, "ru-RU", "all"))
        assertEquals(LanguageVerdict.MISMATCH, languageVerdict(fromRu, "ru-RU", "en"))
        assertEquals(LanguageVerdict.MISMATCH, languageVerdict(fromRu, "ru-RU", "ja"))

        val fromEn = title("Муж точно был паладином")
        assertEquals(LanguageVerdict.MATCH, languageVerdict(fromEn, "en-US", "en"))
        assertEquals(LanguageVerdict.MISMATCH, languageVerdict(fromEn, "en-US", "ru"))
        assertEquals(LanguageVerdict.MATCH, languageVerdict(fromEn, "en-US", "all"))
    }

    @Test
    fun languageVerdictForAmbiguousSourceUsesScriptDetection() {
        val cyrillic = title("Муж точно был паладином")
        assertEquals(LanguageVerdict.MATCH, languageVerdict(cyrillic, "", "ru"))
        assertEquals(LanguageVerdict.MATCH, languageVerdict(cyrillic, "multi", "ru"))
        assertEquals(LanguageVerdict.MISMATCH, languageVerdict(cyrillic, "", "en"))
        assertEquals(LanguageVerdict.MATCH, languageVerdict(cyrillic, "", "all"))

        assertEquals(LanguageVerdict.MATCH, languageVerdict(title("進撃の巨人"), "", "ja"))
        assertEquals(LanguageVerdict.MISMATCH, languageVerdict(title("進撃の巨人"), "", "ru"))
        assertEquals(LanguageVerdict.MATCH, languageVerdict(title("나 혼자만 레벨업"), "und", "ko"))
        assertEquals(LanguageVerdict.MATCH, languageVerdict(title("斗破苍穹"), null, "zh"))
        assertEquals(LanguageVerdict.MISMATCH, languageVerdict(title("斗破苍穹"), null, "ja"))

        // Latin-only title from an ambiguous source: cannot be attributed to any language.
        val latin = title("Berserk")
        assertEquals(LanguageVerdict.UNKNOWN, languageVerdict(latin, "", "ru"))
        assertEquals(LanguageVerdict.UNKNOWN, languageVerdict(latin, "multi", "en"))
        assertEquals(LanguageVerdict.UNKNOWN, languageVerdict(latin, null, "ja"))
        assertEquals(LanguageVerdict.MATCH, languageVerdict(latin, "", "all"))
    }

    // ------------------------------------------------------------------ source matching

    @Test
    fun sourceMatchesLanguageStrictAllowsOnlySameSingleLanguage() {
        assertTrue(sourceMatchesLanguage("ru-RU", "ru", strict = true))
        assertTrue(sourceMatchesLanguage("ru", "ru", strict = true))
        assertTrue(sourceMatchesLanguage("en-US", "en", strict = true))
        // Clearly other single languages never match.
        assertFalse(sourceMatchesLanguage("en", "ru", strict = true))
        assertFalse(sourceMatchesLanguage("ru", "en", strict = true))
        assertFalse(sourceMatchesLanguage("ja", "ru", strict = true))
        // Ambiguous sources are excluded in strict mode.
        assertFalse(sourceMatchesLanguage("", "ru", strict = true))
        assertFalse(sourceMatchesLanguage("multi", "ru", strict = true))
        assertFalse(sourceMatchesLanguage("und", "ru", strict = true))
        assertFalse(sourceMatchesLanguage(null, "en", strict = true))
        // Strict "other" selects exactly the ambiguous sources.
        assertTrue(sourceMatchesLanguage("", "other", strict = true))
        assertFalse(sourceMatchesLanguage("en", "other", strict = true))
    }

    @Test
    fun sourceMatchesLanguageNonStrictKeepsAmbiguousButExcludesOtherSingleLanguages() {
        assertTrue(sourceMatchesLanguage("ru", "ru", strict = false))
        assertTrue(sourceMatchesLanguage("", "ru", strict = false))
        assertTrue(sourceMatchesLanguage("multi", "ru", strict = false))
        assertTrue(sourceMatchesLanguage("und", "ru", strict = false))
        assertTrue(sourceMatchesLanguage(null, "en", strict = false))
        // "ru, not strict" must still not pull pure English/Japanese sources.
        assertFalse(sourceMatchesLanguage("en-US", "ru", strict = false))
        assertFalse(sourceMatchesLanguage("en", "ru", strict = false))
        assertFalse(sourceMatchesLanguage("ja", "ru", strict = false))
        assertFalse(sourceMatchesLanguage("ru", "en", strict = false))
    }

    @Test
    fun sourceMatchesLanguageAllIgnoresStrictnessAndLocale() {
        for (strict in listOf(true, false)) {
            assertTrue(sourceMatchesLanguage("ru", "all", strict))
            assertTrue(sourceMatchesLanguage("en", "all", strict))
            assertTrue(sourceMatchesLanguage("", "all", strict))
            assertTrue(sourceMatchesLanguage(null, "all", strict))
            assertTrue(sourceMatchesLanguage("ja", "ALL", strict))
        }
    }

    // ------------------------------------------------------------------ list filtering

    private val locales = mapOf(
        "RU_SRC" to "ru-RU",
        "EN_SRC" to "en",
        "MULTI_SRC" to "",
        "JA_SRC" to "ja",
    )

    private val ruSource = title("Муж точно был паладином", "RU_SRC")
    private val enSource = title("Solo Leveling", "EN_SRC")
    private val multiCyrillic = title("Маг битвы", "MULTI_SRC")
    private val multiLatin = title("Berserk", "MULTI_SRC")
    private val multiJapanese = title("進撃の巨人", "MULTI_SRC")
    private val jaSource = title("進撃の巨人", "JA_SRC")
    private val unknownSource = title("Berserk", "UNKNOWN_SRC")
    private val allTitles = listOf(ruSource, enSource, multiCyrillic, multiLatin, multiJapanese, jaSource, unknownSource)
    private val lookup: (String) -> String? = { locales[it] }

    @Test
    fun titlesMatchingLanguageStrictRussianExcludesEnglishAndAmbiguousLatin() {
        val result = titlesMatchingLanguage(allTitles, lookup, "ru", strict = true)
        assertEquals(listOf(ruSource, multiCyrillic), result)
        assertFalse(result.contains(enSource))
        assertFalse(result.contains(multiLatin))
        assertFalse(result.contains(unknownSource))
        assertFalse(result.contains(jaSource))
    }

    @Test
    fun titlesMatchingLanguageNonStrictRussianKeepsUnknownButNeverOtherSingleLanguageSources() {
        val result = titlesMatchingLanguage(allTitles, lookup, "ru", strict = false)
        assertEquals(listOf(ruSource, multiCyrillic, multiLatin, unknownSource), result)
        // Single-language foreign sources stay excluded even in non-strict mode.
        assertFalse(result.contains(enSource))
        assertFalse(result.contains(jaSource))
        // Ambiguous-source Japanese script is a MISMATCH, not UNKNOWN, so it is excluded too.
        assertFalse(result.contains(multiJapanese))
    }

    @Test
    fun titlesMatchingLanguageStrictEnglishKeepsLatinUnknownBestEffort() {
        val result = titlesMatchingLanguage(allTitles, lookup, "en", strict = true)
        assertEquals(listOf(enSource, multiLatin, unknownSource), result)
        assertFalse(result.contains(ruSource))
        assertFalse(result.contains(multiCyrillic))
        assertFalse(result.contains(jaSource))
        assertFalse(result.contains(multiJapanese))
    }

    @Test
    fun titlesMatchingLanguageEnglishNonStrictStillDropsCyrillicScriptMismatch() {
        val result = titlesMatchingLanguage(allTitles, lookup, "en", strict = false)
        assertEquals(listOf(enSource, multiLatin, unknownSource), result)
        assertFalse(result.contains(multiCyrillic))
    }

    @Test
    fun titlesMatchingLanguageHandlesAllJapaneseAndOtherLanguages() {
        assertSame(allTitles, titlesMatchingLanguage(allTitles, lookup, "all", strict = true))
        assertSame(allTitles, titlesMatchingLanguage(allTitles, lookup, "ALL", strict = false))
        assertSame(allTitles, titlesMatchingLanguage(allTitles, lookup, "", strict = true))

        assertEquals(
            listOf(multiJapanese, jaSource),
            titlesMatchingLanguage(allTitles, lookup, "ja", strict = true),
        )
        // "other" is not a search language (ru/en/all only). If a caller passes it anyway: titles from ambiguous
        // sources are evaluated by script (ru/ja -> MISMATCH vs "other"; Latin -> UNKNOWN), single-language
        // sources are MISMATCH, so strict drops everything and non-strict keeps only the Latin UNKNOWN title.
        assertTrue(titlesMatchingLanguage(allTitles, lookup, "other", strict = true).isEmpty())
        // Both Latin titles from ambiguous/unknown sources are UNKNOWN and kept in non-strict mode.
        assertEquals(listOf(multiLatin, unknownSource), titlesMatchingLanguage(allTitles, lookup, "other", strict = false))
    }
}
