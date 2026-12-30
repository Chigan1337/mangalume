package com.mangalume.reader

import com.mangalume.reader.lang.LANGUAGE_ALL
import com.mangalume.reader.lang.effectiveSearchLanguageForSources
import com.mangalume.reader.lang.selectLanguageSources
import com.mangalume.reader.sources.SourceDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM tests for the graceful fallbacks that keep ordinary search working when only 18+ / foreign-language
 * sources are enabled:
 *  - content-language fallback (no source matches the wanted language -> search all selected sources as "all");
 *  - PINNED -> ALL scope fallback (no visible pinned sources left, but enabled sources exist);
 *  - refresh decision after source-set changes and the wording of the selection notices.
 */
class SearchAdultFallbackTest {

    private fun src(
        id: String,
        locale: String = "en",
        adult: Boolean = false,
    ) = SourceDto(
        id = id,
        name = id,
        title = id,
        locale = locale,
        contentType = if (adult) "HENTAI" else "MANGA",
        isAdult = adult,
    )

    @Test
    fun languageFallbackUsesAllSourcesWhenNoneMatchesWantedLanguage() {
        val sources = listOf(
            src("NHENTAI", "", adult = true),
            src("HENTAIFOX", "en", adult = true),
            src("HENTAI3", "other", adult = true),
        )
        val selection = selectLanguageSources(sources, wantedLanguage = "ru", strict = true)
        assertTrue(selection.fallback)
        assertEquals(LANGUAGE_ALL, selection.effectiveLanguage)
        assertEquals(listOf("NHENTAI", "HENTAIFOX", "HENTAI3"), selection.selected.map { it.id })
        assertEquals(0, selection.skippedByLanguage)
        assertEquals(LANGUAGE_ALL, effectiveSearchLanguageForSources(sources, "ru", strict = true))
    }

    @Test
    fun languageSelectionKeepsStrictSeparationWhenAtLeastOneSourceMatches() {
        val sources = listOf(
            src("SEIMANGA", "ru-RU"),
            src("MANGAPILL", "en"),
            src("GALLERY", "", adult = true),
        )
        val strict = selectLanguageSources(sources, wantedLanguage = "ru", strict = true)
        assertFalse(strict.fallback)
        assertEquals("ru", strict.effectiveLanguage)
        assertEquals(listOf("SEIMANGA"), strict.selected.map { it.id })
        assertEquals(2, strict.skippedByLanguage)
        assertEquals("ru", effectiveSearchLanguageForSources(sources, "ru", strict = true))

        // Non-strict Russian keeps ambiguous "other" sources too, still without fallback.
        val relaxed = selectLanguageSources(sources, wantedLanguage = "ru", strict = false)
        assertFalse(relaxed.fallback)
        assertEquals("ru", relaxed.effectiveLanguage)
        assertEquals(listOf("SEIMANGA", "GALLERY"), relaxed.selected.map { it.id })
        assertEquals(1, relaxed.skippedByLanguage)
    }

    @Test
    fun languageAllAndEmptyPoolsDoNotTriggerFallback() {
        val sources = listOf(src("A", "en"), src("B", "ru"))
        val all = selectLanguageSources(sources, wantedLanguage = "all", strict = true)
        assertFalse(all.fallback)
        assertEquals(LANGUAGE_ALL, all.effectiveLanguage)
        assertEquals(2, all.selected.size)

        val empty = selectLanguageSources(emptyList(), wantedLanguage = "ru", strict = true)
        assertFalse(empty.fallback)
        assertEquals("ru", empty.effectiveLanguage)
        assertTrue(empty.selected.isEmpty())
        assertEquals("ru", effectiveSearchLanguageForSources(emptyList(), "ru", strict = true))
    }

    @Test
    fun pinnedScopeFallsBackToAllOnlyWhenPinnedIsEmptyAndEnabledExist() {
        val adultSources = listOf(src("NHENTAI", "", adult = true), src("HENTAI3", "en", adult = true))
        val fallback = resolveScopeSources(
            selectedScope = SearchScope.PINNED,
            pinnedVisible = emptyList(),
            allVisible = adultSources,
        )
        assertTrue(fallback.scopeFallback)
        assertEquals(SearchScope.ALL, fallback.effectiveScope)
        assertEquals(adultSources, fallback.sources)

        // Pinned scope still works normally whenever at least one pinned source is visible.
        val pinned = listOf(src("HENCHAN", "ru", adult = true))
        val normal = resolveScopeSources(
            selectedScope = SearchScope.PINNED,
            pinnedVisible = pinned,
            allVisible = pinned + adultSources,
        )
        assertFalse(normal.scopeFallback)
        assertEquals(SearchScope.PINNED, normal.effectiveScope)
        assertEquals(pinned, normal.sources)

        val all = resolveScopeSources(SearchScope.ALL, pinned, pinned + adultSources)
        assertFalse(all.scopeFallback)
        assertEquals(SearchScope.ALL, all.effectiveScope)
        assertEquals(pinned + adultSources, all.sources)

        // Nothing enabled anywhere: keep the requested scope so the "no pinned sources" message stays accurate.
        val none = resolveScopeSources(SearchScope.PINNED, emptyList(), emptyList())
        assertFalse(none.scopeFallback)
        assertEquals(SearchScope.PINNED, none.effectiveScope)
        assertTrue(none.sources.isEmpty())
    }

    @Test
    fun languageFallbackMessageAnnouncesRelaxedLanguageAndScope() {
        val message = searchSelectionMessage(
            sourceLoadError = null,
            selectedScope = SearchScope.PINNED,
            scopeFallback = true,
            poolSize = 3,
            languageFallback = true,
            wantedLanguage = "ru",
            languageSkipped = 0,
            attemptedEmpty = false,
            skipped = 0,
            skippedNotHealthy = 0,
            skippedByCap = 0,
        )
        assertTrue(message != null)
        assertTrue(message!!.contains("Язык «Русский»"))
        assertTrue(message.contains("по всем проверенным источникам (3)"))
        assertFalse(message.contains("не участвуют источники других языков"))

        val inScope = searchSelectionMessage(
            sourceLoadError = null,
            selectedScope = SearchScope.ALL,
            scopeFallback = false,
            poolSize = 2,
            languageFallback = true,
            wantedLanguage = "ru",
            languageSkipped = 0,
            attemptedEmpty = false,
            skipped = 0,
            skippedNotHealthy = 0,
            skippedByCap = 0,
        )
        assertTrue(inScope != null)
        assertTrue(inScope!!.contains("Язык «Русский»"))
        assertTrue(inScope.contains("по всем выбранным источникам (2)"))
    }

    @Test
    fun scopeFallbackAndEmptyPoolMessagesStaySpecific() {
        val scopeOnly = searchSelectionMessage(
            sourceLoadError = null,
            selectedScope = SearchScope.PINNED,
            scopeFallback = true,
            poolSize = 4,
            languageFallback = false,
            wantedLanguage = "ru",
            languageSkipped = 0,
            attemptedEmpty = false,
            skipped = 0,
            skippedNotHealthy = 0,
            skippedByCap = 0,
        )
        assertTrue(scopeOnly != null)
        assertTrue(scopeOnly!!.contains("Закреплённых источников нет"))
        assertTrue(scopeOnly.contains("(4)"))

        val noPinned = searchSelectionMessage(
            sourceLoadError = null,
            selectedScope = SearchScope.PINNED,
            scopeFallback = false,
            poolSize = 0,
            languageFallback = false,
            wantedLanguage = "ru",
            languageSkipped = 0,
            attemptedEmpty = false,
            skipped = 0,
            skippedNotHealthy = 0,
            skippedByCap = 0,
        )
        assertTrue(noPinned!!.contains("Нет закреплённых источников"))

        val noEnabled = searchSelectionMessage(
            sourceLoadError = null,
            selectedScope = SearchScope.ALL,
            scopeFallback = false,
            poolSize = 0,
            languageFallback = false,
            wantedLanguage = "ru",
            languageSkipped = 0,
            attemptedEmpty = false,
            skipped = 0,
            skippedNotHealthy = 0,
            skippedByCap = 0,
        )
        assertTrue(noEnabled!!.contains("Нет включённых источников"))

        val cooldown = searchSelectionMessage(
            sourceLoadError = null,
            selectedScope = SearchScope.ALL,
            scopeFallback = false,
            poolSize = 2,
            languageFallback = true,
            wantedLanguage = "ru",
            languageSkipped = 0,
            attemptedEmpty = true,
            skipped = 2,
            skippedNotHealthy = 2,
            skippedByCap = 0,
        )
        assertTrue(cooldown!!.contains("Нет доступных источников: 2"))
        assertTrue(cooldown.contains("рассматривались все выбранные источники"))

        val normal = searchSelectionMessage(
            sourceLoadError = null,
            selectedScope = SearchScope.PINNED,
            scopeFallback = false,
            poolSize = 2,
            languageFallback = false,
            wantedLanguage = "ru",
            languageSkipped = 0,
            attemptedEmpty = false,
            skipped = 0,
            skippedNotHealthy = 0,
            skippedByCap = 0,
        )
        assertNull(normal)
    }

    @Test
    fun sourceChangesRefreshASearchOnlyWhenOneExists() {
        assertFalse(shouldRefreshSearchOnSourcesChanged(0L))
        assertTrue(shouldRefreshSearchOnSourcesChanged(1L))
        assertTrue(shouldRefreshSearchOnSourcesChanged(42L))
    }
}
