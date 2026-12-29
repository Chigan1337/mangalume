package com.mangalume.reader

import com.mangalume.reader.sources.SourceDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure JVM checks for the source language helpers and the verified default sets (no Android deps). */
class SourceLanguageTest {

    private fun source(locale: String, id: String = "S") = SourceDto(
        id = id,
        name = id,
        title = id,
        locale = locale,
        contentType = "MANGA",
    )

    @Test
    fun languageCodeNormalizesLocaleToSelectableBucket() {
        assertEquals("ru", languageCodeOf("ru-RU"))
        assertEquals("ru", languageCodeOf("ru"))
        assertEquals("ru", languageCodeOf(" RU_ru "))
        assertEquals("en", languageCodeOf("en-US"))
        assertEquals("ja", languageCodeOf("ja"))
        assertEquals("ko", languageCodeOf("ko-KR"))
        assertEquals("zh", languageCodeOf("zh-Hans"))
        assertEquals("zh", languageCodeOf("zh-TW"))
        assertEquals("es", languageCodeOf("es-419"))
        assertEquals("es", languageCodeOf("ES"))
        assertEquals("pt", languageCodeOf("pt-BR"))
        assertEquals("fr", languageCodeOf("fr-FR"))
        assertEquals("id", languageCodeOf("id"))
        assertEquals("tr", languageCodeOf("tr-TR"))
        assertEquals("ar", languageCodeOf("ar-SA"))
        // Empty, missing and unsupported bases all land in "other" so every source is selectable.
        assertEquals("other", languageCodeOf(""))
        assertEquals("other", languageCodeOf("   "))
        assertEquals("other", languageCodeOf(null))
        assertEquals("other", languageCodeOf("-RU"))
        assertEquals("other", languageCodeOf("uk"))
        assertEquals("other", languageCodeOf("vi-VN"))
        assertEquals("other", languageCodeOf("und"))
        assertEquals("other", languageCodeOf("other"))
    }

    @Test
    fun sourceDtoLanguageCodeUsesLocale() {
        assertEquals("ru", source("ru-RU").languageCode())
        assertEquals("en", source("en").languageCode())
        assertEquals("pt", source("pt-BR").languageCode())
        assertEquals("other", source("").languageCode())
        assertEquals("other", source("multi").languageCode())
    }

    @Test
    fun languageCodeAlwaysMatchesSelectableList() {
        val samples = listOf("ru-RU", "en-US", "ja", "ko", "zh-Hans", "es-419", "pt-BR", "fr", "id", "tr", "ar", "", "uk", "vi", "und")
        for (raw in samples) {
            val code = languageCodeOf(raw)
            assertTrue("unexpected code $code for $raw", code in SELECTABLE_LANGUAGES)
        }
    }

    @Test
    fun selectableLanguagesAreOrderedAsContract() {
        assertEquals(
            listOf("ru", "en", "ja", "ko", "zh", "es", "pt", "fr", "id", "tr", "ar", "other"),
            SELECTABLE_LANGUAGES,
        )
        assertEquals(SELECTABLE_LANGUAGES.size, SELECTABLE_LANGUAGES.distinct().size)
    }

    @Test
    fun labelsCoverEverySelectableLanguage() {
        assertEquals("Русский", languageLabel("ru"))
        assertEquals("English", languageLabel("en"))
        assertEquals("日本語", languageLabel("ja"))
        assertEquals("한국어", languageLabel("ko"))
        assertEquals("中文", languageLabel("zh"))
        assertEquals("Español", languageLabel("es"))
        assertEquals("Português", languageLabel("pt"))
        assertEquals("Français", languageLabel("fr"))
        assertEquals("Indonesia", languageLabel("id"))
        assertEquals("Türkçe", languageLabel("tr"))
        assertEquals("العربية", languageLabel("ar"))
        assertEquals("Другие", languageLabel("other"))
        for (code in SELECTABLE_LANGUAGES) {
            assertTrue("empty label for $code", languageLabel(code).isNotBlank())
        }
        // Raw locales and unknown codes degrade gracefully.
        assertEquals("Русский", languageLabel("ru-RU"))
        assertEquals("Português", languageLabel("pt-BR"))
        assertEquals("Другие", languageLabel(""))
        assertEquals("Другие", languageLabel("und"))
        assertEquals("Другие", languageLabel("uk"))
    }

    @Test
    fun normalizeLanguageFilterHandlesAllAndRawLocales() {
        assertNull(normalizeLanguageFilter(null))
        assertNull(normalizeLanguageFilter(""))
        assertNull(normalizeLanguageFilter("   "))
        assertNull(normalizeLanguageFilter("all"))
        assertNull(normalizeLanguageFilter("ALL"))
        assertEquals("ru", normalizeLanguageFilter("ru"))
        assertEquals("ru", normalizeLanguageFilter("ru-RU"))
        assertEquals("ru", normalizeLanguageFilter(" RU "))
        assertEquals("en", normalizeLanguageFilter("en-US"))
        assertEquals("pt", normalizeLanguageFilter("pt-BR"))
        assertEquals("other", normalizeLanguageFilter("other"))
        assertEquals("other", normalizeLanguageFilter("und"))
        assertEquals("other", normalizeLanguageFilter("xx-YY"))
    }

    @Test
    fun russianVerifiedDefaultsArePresentAndDistinct() {
        val ru = SourceRepository.DEFAULT_RU_SOURCE_IDS
        assertTrue("expected at least 6 verified Russian defaults, got ${ru.size}", ru.size in 6..12)
        assertEquals(ru.size, ru.distinct().size)
        assertTrue("Seimanga must be a Russian default", "SEIMANGA" in ru)
        for (expected in listOf("MANGABUFF", "READMANGA_RU", "REMANGA", "SELFMANGA", "MANGACHAN", "MANGALIB")) {
            assertTrue("$expected should be a Russian default", expected in ru)
        }
        // Unverified / failing Russian sources must never be defaults.
        // MANGALIB moved to defaults in v0.4.0: fixed via api.cdnlibs.org Referer/Site-Id shim (live probe WORKS).
        for (bad in listOf("MINTMANGA", "USAGI", "ALLHENTAI", "ACOMICS", "HENCHAN", "MANGAZAVR", "NUDEMOON")) {
            assertFalse("$bad must not be a default", bad in ru)
        }
        for (fixed in listOf("MANGALIB", "YAOILIB")) {
            assertTrue("$fixed must be a verified Russian source", fixed in ru || fixed in VerifiedSources.OK_RU_SOURCE_IDS)
        }
    }

    @Test
    fun globalVerifiedDefaultsAreDistinctAndDisjointFromRussianList() {
        val ru = SourceRepository.DEFAULT_RU_SOURCE_IDS
        val global = SourceRepository.DEFAULT_SOURCE_IDS
        assertTrue("expected at least 6 verified global defaults, got ${global.size}", global.size in 6..12)
        assertEquals(global.size, global.distinct().size)
        assertTrue(global.intersect(ru.toSet()).isEmpty())
        for (expected in listOf("MANGAPILL", "FLAMECOMICS", "COMICK_FUN", "TOONILY")) {
            assertTrue("$expected should be a global verified default", expected in global)
        }
        // First-run selection: Russian verified first, then global fill, capped at 12 and always full in practice.
        val combined = (ru + global).distinct()
        assertTrue("curated defaults should fill 12 slots, got ${combined.size}", combined.size >= 12)
        assertEquals(ru, combined.take(ru.size))
    }

    @Test
    fun legacyDefaultsAreKeptSeparatelyForMigration() {
        val legacy = SourceRepository.OLD_DEFAULT_SOURCE_IDS
        assertEquals(legacy.size, legacy.distinct().size)
        assertTrue("MANGADEX" in legacy)
        // The legacy list was English-first: only the three Russian sources it already had overlap with the RU defaults.
        assertEquals(setOf("MANGABUFF", "MANGACHAN", "SELFMANGA"), legacy.intersect(SourceRepository.DEFAULT_RU_SOURCE_IDS.toSet()))
        // The new curated selection is not equal to the legacy one (it leads with Russian sources).
        assertFalse(legacy == SourceRepository.DEFAULT_SOURCE_IDS)
        assertFalse(legacy.take(4) == (SourceRepository.DEFAULT_RU_SOURCE_IDS + SourceRepository.DEFAULT_SOURCE_IDS).take(4))
    }

    @Test
    fun adultDefaultsAreConsistentAcrossFilterVariants() {
        val adult = SourceRepository.DEFAULT_ADULT_IDS
        assertEquals(7, adult.size)
        assertEquals(adult.size, adult.distinct().size)
        assertEquals("HENCHAN", adult.first())
        val byLang = SourceRepository.DEFAULT_ADULT_IDS_BY_LANGUAGE
        assertTrue(byLang.keys.all { it in SELECTABLE_LANGUAGES })
        for ((lang, ids) in byLang) {
            assertEquals("duplicate adult ids for $lang", ids.size, ids.distinct().size)
            if (lang != "ru") assertTrue("expected adult defaults for $lang", ids.isNotEmpty() || lang in setOf("ja", "ko", "es", "fr", "tr", "ar"))
        }
        // v0.7.0: HENCHAN is the verified Russian-language 18+ default (live search/details/pages work).
        assertEquals(listOf("HENCHAN"), byLang.getValue("ru"))
        // The unfiltered list is covered by the per-language lists (en + other + ru).
        val covered = (byLang.getValue("en") + byLang.getValue("other") + byLang.getValue("ru")).toSet()
        assertTrue(adult.all { it in covered })
        // Russian non-adult defaults must never contain 18+ source types.
        assertFalse("MANGA18" in SourceRepository.DEFAULT_RU_SOURCE_IDS)
        assertFalse("HENCHAN" in SourceRepository.DEFAULT_RU_SOURCE_IDS)
        assertFalse("HENCHAN" in VerifiedSources.OK_RU_SOURCE_IDS)
    }
}
