package com.mangalume.reader

import android.content.SharedPreferences
import com.mangalume.reader.sources.ChapterDto
import com.mangalume.reader.sources.FilterOptionsDto
import com.mangalume.reader.sources.NativeFilterRequest
import com.mangalume.reader.sources.PageDto
import com.mangalume.reader.sources.SourceDto
import com.mangalume.reader.sources.SourcePageResult
import com.mangalume.reader.sources.SourcesFacade
import com.mangalume.reader.sources.TitleDto
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Plain-JVM tests for [SourceRepository] selection behavior using in-memory [SharedPreferences] and a fake
 * [SourcesFacade]. No Android framework code is executed and no bridge parsers are loaded.
 *
 * v0.3.0 rules: first-run defaults include every audit-verified Russian source present in the catalogue plus
 * MANGAPILL and FLAMECOMICS; enableAll()/enableLanguage() enable only HEALTHY (verified / proven) sources and are
 * additive; enableAllIncludingUnverified() preserves the legacy "everything" behavior.
 */
class SourceRepositorySelectionTest {

    private fun src(
        id: String,
        locale: String,
        contentType: String = "MANGA",
        adult: Boolean = false,
        broken: Boolean = false,
    ) = SourceDto(
        id = id, name = id, title = id, locale = locale, contentType = contentType,
        isBroken = broken, isAdult = adult,
    )

    private val adultTypes = setOf("HENTAI", "DOUJINSHI", "GAME_CG", "ARTIST_CG")

    private val catalog: List<SourceDto> = listOf(
        // Russian non-adult
        src("SEIMANGA", "ru"), src("MANGABUFF", "ru"), src("READMANGA_RU", "ru"), src("REMANGA", "ru"),
        src("SELFMANGA", "ru", contentType = "OTHER"), src("MANGACHAN", "ru"), src("ZENMANGA", "ru"),
        src("XCOMIC_RU", "ru"), src("TOMILOLIB", "ru"), src("WAMANGA", "ru"), src("DESUME", "ru"),
        src("MANGABALL_RU", "ru"), src("ACOMICS", "ru", contentType = "COMICS"), src("USAGI", "ru"),
        src("MANGALIB", "ru"), src("YAOILIB", "ru"), src("YAOICHAN", "ru"),
        // Global non-adult
        src("MANGAPILL", "en"), src("FLAMECOMICS", "en"), src("COMICK_FUN", ""), src("TOONILY", "en"),
        src("XBATCAT", ""), src("HMANGABAT", "en"), src("ASURASCANS", "en"), src("MANGAPLUSPARSER_EN", "en"),
        src("MANGADOTNET", "en"), src("MANGADEX", ""),
        // 18+
        src("MANGA18", "en", "HENTAI", adult = true), src("MANGA_DISTRICT", "en", "HENTAI", adult = true),
        src("PORNCOMIC18", "en", "HENTAI", adult = true), src("NHENTAI", "", "HENTAI", adult = true),
        src("HENTAIFOX", "", "HENTAI", adult = true), src("HENTAI3", "", "HENTAI", adult = true),
        src("EXHENTAI", "", "HENTAI", adult = true), src("ALLHENTAI", "ru", "HENTAI", adult = true),
        src("HENCHAN", "ru", "HENTAI", adult = true),
        src("HANMAN18", "zh", "HENTAI", adult = true), src("MIHENTAI", "id", "HENTAI", adult = true),
        // Broken parser (hidden by listSources filtering)
        src("BROKEN_RU", "ru", broken = true),
    )

    /** Verified Russian ids present in this test catalogue: RU defaults + DESUME, MANGABALL_RU, YAOICHAN, YAOILIB. */
    private val expectedCuratedIds: List<String> =
        SourceRepository.DEFAULT_RU_SOURCE_IDS + listOf("DESUME", "MANGABALL_RU", "YAOICHAN", "YAOILIB", "MANGAPILL", "FLAMECOMICS")

    private val expectedPinned = listOf("SEIMANGA", "MANGABUFF", "READMANGA_RU", "REMANGA", "MANGAPILL", "FLAMECOMICS")

    private fun nonBroken(predicate: (SourceDto) -> Boolean): Set<String> =
        catalog.filter { !it.isBroken && predicate(it) }.map { it.id }.toSet()

    /** Audit-verified, non-broken sources matching [predicate]: what healthy-only bulk enabling targets. */
    private fun healthy(predicate: (SourceDto) -> Boolean): Set<String> =
        catalog.filter { !it.isBroken && it.id in VerifiedSources.OK_SOURCE_IDS && predicate(it) }.map { it.id }.toSet()

    private fun loadedRepo(prefs: FakePrefs = FakePrefs()): Pair<SourceRepository, FakePrefs> {
        val repo = SourceRepository(FakeFacade(catalog), prefs)
        runBlocking { repo.load() }
        return repo to prefs
    }

    @Test
    fun firstRunSeedsAllVerifiedRussianSourcesPlusGlobalCatalogs() = runBlocking {
        val (repo, prefs) = loadedRepo()
        assertEquals(expectedCuratedIds.toSet(), repo.state.value.enabledIds)
        assertEquals(expectedPinned.toSet(), repo.state.value.pinnedIds)
        assertEquals(17, expectedCuratedIds.size)
        assertEquals(17, repo.enabledCount())
        assertEquals(17, repo.enabledHealthyCount())
        assertEquals(6, repo.pinnedCount())
        assertEquals(1, repo.state.value.brokenCount)
        assertTrue(repo.state.value.sources.none { it.id == "BROKEN_RU" })
        assertNull(repo.languageFilter.value)
        assertEquals(expectedCuratedIds.toSet(), prefs.getStringSet(SourceRepository.KEY_ENABLED, null))
        assertTrue(prefs.getBoolean(SourceRepository.KEY_DEFAULTS_DONE, false))
        assertEquals(5, prefs.getInt(SourceRepository.KEY_DEFAULTS_VERSION, 0))
        // Russian verified sources lead the curated list; MANGAPILL + FLAMECOMICS fill the rest.
        assertTrue(repo.state.value.enabledIds.containsAll(SourceRepository.DEFAULT_RU_SOURCE_IDS))
        assertTrue(repo.state.value.enabledIds.containsAll(listOf("DESUME", "MANGABALL_RU", "YAOILIB", "MANGAPILL", "FLAMECOMICS")))
        assertTrue("MANGALIB" in SourceRepository.DEFAULT_RU_SOURCE_IDS)
        // Unverified / 18+ sources are never part of the first-run selection.
        for (excluded in listOf("ACOMICS", "USAGI", "MANGADEX", "MANGA18", "ALLHENTAI")) {
            assertFalse("$excluded must not be enabled by default", excluded in repo.state.value.enabledIds)
        }
    }

    @Test
    fun untouchedLegacyDefaultsAreReseededOnce() = runBlocking {
        val prefs = FakePrefs()
        prefs.edit()
            .putBoolean(SourceRepository.KEY_DEFAULTS_DONE, true)
            .putStringSet(SourceRepository.KEY_ENABLED, SourceRepository.OLD_DEFAULT_SOURCE_IDS.toMutableSet())
            .putStringSet(SourceRepository.KEY_PINNED, SourceRepository.OLD_DEFAULT_SOURCE_IDS.take(6).toMutableSet())
            .apply()
        val repo = SourceRepository(FakeFacade(catalog), prefs)
        repo.load()
        assertEquals(expectedCuratedIds.toSet(), repo.state.value.enabledIds)
        assertEquals(expectedPinned.toSet(), repo.state.value.pinnedIds)
        assertEquals(5, prefs.getInt(SourceRepository.KEY_DEFAULTS_VERSION, 0))

        // After the one-time migration the user's own changes stick across reloads.
        repo.setEnabled("ACOMICS", true)
        val reloaded = SourceRepository(FakeFacade(catalog), prefs)
        reloaded.load()
        assertTrue("ACOMICS" in reloaded.state.value.enabledIds)
        assertTrue("SEIMANGA" in reloaded.state.value.enabledIds)
        assertEquals(expectedCuratedIds.toSet() + "ACOMICS", reloaded.state.value.enabledIds)
    }

    @Test
    fun emptyOrSubsetLegacySelectionIsReseeded() = runBlocking {
        // Empty stored selection with defaults already marked done.
        val prefs = FakePrefs()
        prefs.edit().putBoolean(SourceRepository.KEY_DEFAULTS_DONE, true).apply()
        val repo = SourceRepository(FakeFacade(catalog), prefs)
        repo.load()
        assertEquals(expectedCuratedIds.toSet(), repo.state.value.enabledIds)
        assertEquals(expectedPinned.toSet(), repo.state.value.pinnedIds)

        // A subset of the old default ids also counts as untouched legacy state.
        val prefs2 = FakePrefs()
        prefs2.edit()
            .putBoolean(SourceRepository.KEY_DEFAULTS_DONE, true)
            .putStringSet(SourceRepository.KEY_ENABLED, mutableSetOf("MANGADEX", "MANGAPILL", "COMICK_FUN"))
            .putStringSet(SourceRepository.KEY_PINNED, mutableSetOf("MANGADEX"))
            .apply()
        val repo2 = SourceRepository(FakeFacade(catalog), prefs2)
        repo2.load()
        assertEquals(expectedCuratedIds.toSet(), repo2.state.value.enabledIds)
        assertEquals(expectedPinned.toSet(), repo2.state.value.pinnedIds)

        // The untouched v0.2.0 curated set (10 RU + MANGAPILL + FLAMECOMICS) is upgraded to the current set.
        val prefs3 = FakePrefs()
        prefs3.edit()
            .putBoolean(SourceRepository.KEY_DEFAULTS_DONE, true)
            .putInt(SourceRepository.KEY_DEFAULTS_VERSION, 2)
            .putStringSet(
                SourceRepository.KEY_ENABLED,
                (SourceRepository.DEFAULT_RU_SOURCE_IDS + listOf("MANGAPILL", "FLAMECOMICS")).toMutableSet(),
            )
            .putStringSet(SourceRepository.KEY_PINNED, expectedPinned.toMutableSet())
            .apply()
        val repo3 = SourceRepository(FakeFacade(catalog), prefs3)
        repo3.load()
        assertEquals(expectedCuratedIds.toSet(), repo3.state.value.enabledIds)
        assertEquals(expectedPinned.toSet(), repo3.state.value.pinnedIds)
        assertEquals(5, prefs3.getInt(SourceRepository.KEY_DEFAULTS_VERSION, 0))
    }

    @Test
    fun untouchedV3CuratedSetIsUpgradedToV4IncludingMangaLibAndYaoiLib() = runBlocking {
        // Untouched v0.3.x curated default set: 10 RU priority + 6 verified RU + MANGAPILL + FLAMECOMICS (18 ids).
        val v3Curated = (
            (SourceRepository.DEFAULT_RU_SOURCE_IDS - "MANGALIB") + listOf(
                "COMX", "DESUME", "MANGABALL_RU", "MANGAPLUSPARSER_RU", "SENKURO", "TWOKINDS_RU",
                "MANGAPILL", "FLAMECOMICS",
            )
            ).toMutableSet()
        assertEquals(18, v3Curated.size)
        val prefs = FakePrefs()
        prefs.edit()
            .putBoolean(SourceRepository.KEY_DEFAULTS_DONE, true)
            .putInt(SourceRepository.KEY_DEFAULTS_VERSION, 3)
            .putStringSet(SourceRepository.KEY_ENABLED, v3Curated)
            .putStringSet(SourceRepository.KEY_PINNED, expectedPinned.toMutableSet())
            .apply()
        val repo = SourceRepository(FakeFacade(catalog), prefs)
        repo.load()
        assertEquals(expectedCuratedIds.toSet(), repo.state.value.enabledIds)
        assertTrue("MANGALIB must be enabled after the v0.4.0 upgrade", "MANGALIB" in repo.state.value.enabledIds)
        assertTrue("YAOILIB must be enabled after the v0.4.0 upgrade", "YAOILIB" in repo.state.value.enabledIds)
        assertEquals(5, prefs.getInt(SourceRepository.KEY_DEFAULTS_VERSION, 0))

        // Any manual deviation from the curated set (e.g. an extra unverified source) stops the migration.
        val catalogIds = catalog.filter { !it.isBroken }.map { it.id }.toSet()
        val manual = (v3Curated.filter { it in catalogIds } + "ACOMICS").toSet()
        val prefs2 = FakePrefs()
        prefs2.edit()
            .putBoolean(SourceRepository.KEY_DEFAULTS_DONE, true)
            .putInt(SourceRepository.KEY_DEFAULTS_VERSION, 3)
            .putStringSet(SourceRepository.KEY_ENABLED, manual.toMutableSet())
            .putStringSet(SourceRepository.KEY_PINNED, expectedPinned.toMutableSet())
            .apply()
        val repo2 = SourceRepository(FakeFacade(catalog), prefs2)
        repo2.load()
        assertEquals(manual, repo2.state.value.enabledIds)
        assertFalse("MANGALIB" in repo2.state.value.enabledIds)
        assertEquals(5, prefs2.getInt(SourceRepository.KEY_DEFAULTS_VERSION, 0))
    }

    @Test
    fun customizedSelectionIsLeftUntouchedByMigration() = runBlocking {
        // Manual selection (e.g. user picked a few sources or enabled everything): must not be re-seeded.
        val manual = setOf("MANGADEX", "ACOMICS", "MANGA18", "NHENTAI")
        val manualPinned = setOf("ACOMICS", "MANGA18")
        val prefs = FakePrefs()
        prefs.edit()
            .putBoolean(SourceRepository.KEY_DEFAULTS_DONE, true)
            .putStringSet(SourceRepository.KEY_ENABLED, manual.toMutableSet())
            .putStringSet(SourceRepository.KEY_PINNED, manualPinned.toMutableSet())
            .apply()
        val repo = SourceRepository(FakeFacade(catalog), prefs)
        repo.load()
        assertEquals(manual, repo.state.value.enabledIds)
        assertEquals(manualPinned, repo.state.value.pinnedIds)
        assertEquals(5, prefs.getInt(SourceRepository.KEY_DEFAULTS_VERSION, 0))

        // The "enable everything" state from the bug report contains non-legacy ids, so it is not touched either.
        val allNonAdult = nonBroken { !it.isAdult }
        val prefs2 = FakePrefs()
        prefs2.edit()
            .putBoolean(SourceRepository.KEY_DEFAULTS_DONE, true)
            .putStringSet(SourceRepository.KEY_ENABLED, allNonAdult.toMutableSet())
            .putStringSet(SourceRepository.KEY_PINNED, mutableSetOf("MANGADEX"))
            .apply()
        val repo2 = SourceRepository(FakeFacade(catalog), prefs2)
        repo2.load()
        assertEquals(allNonAdult, repo2.state.value.enabledIds)
        assertEquals(setOf("MANGADEX"), repo2.state.value.pinnedIds)
    }

    @Test
    fun enableAllEnablesOnlyHealthySourcesAndIsAdditive() = runBlocking {
        val (repo, _) = loadedRepo()
        repo.disableAll()
        assertEquals(0, repo.enabledCount())
        assertEquals(0, repo.pinnedCount())
        repo.enableAll()
        val expected = healthy { !it.isAdult }
        assertEquals(expected, repo.state.value.enabledIds)
        assertEquals(expected.size, repo.enabledCount())
        assertEquals(expected.size, repo.enabledHealthyCount())
        // Unverified (ACOMICS, USAGI, MANGADEX) and 18+ sources are not enabled while 18+ mode is off.
        for (excluded in listOf("MANGA18", "NHENTAI", "ALLHENTAI", "HANMAN18", "MANGADEX", "ACOMICS", "USAGI")) {
            assertFalse("$excluded must not be enabled by healthy enableAll", excluded in repo.state.value.enabledIds)
        }
        assertTrue(repo.state.value.enabledIds.containsAll(listOf("SEIMANGA", "MANGABUFF", "MANGAPILL", "COMICK_FUN")))

        // Additive: a previously enabled (even unverified) source is kept and nothing is disabled.
        repo.setEnabled("MANGADEX", true)
        repo.enableAll()
        assertTrue("MANGADEX" in repo.state.value.enabledIds)
        assertEquals(expected + "MANGADEX", repo.state.value.enabledIds)
        assertEquals(expected.size, repo.enabledHealthyCount())
    }

    @Test
    fun enableAllIncludingUnverifiedRestoresLegacyBehavior() = runBlocking {
        val (repo, _) = loadedRepo()
        repo.disableAll()
        repo.enableAllIncludingUnverified()
        assertEquals(nonBroken { !it.isAdult }, repo.state.value.enabledIds)
        assertTrue("MANGADEX" in repo.state.value.enabledIds)
        assertTrue("ACOMICS" in repo.state.value.enabledIds)
        assertTrue("USAGI" in repo.state.value.enabledIds)
        assertTrue(repo.state.value.enabledIds.none { it in setOf("MANGA18", "NHENTAI", "ALLHENTAI", "HANMAN18") })
    }

    @Test
    fun enableAllRespectsLanguageFilter() = runBlocking {
        val (repo, prefs) = loadedRepo()
        repo.disableAll()
        repo.setLanguageFilter("ru-RU")
        assertEquals("ru", repo.languageFilter.value)
        assertEquals("ru", prefs.getString(SourceRepository.KEY_LANGUAGE_FILTER, null))
        repo.enableAll()
        val expectedRu = healthy { !it.isAdult && it.languageCode() == "ru" }
        assertEquals(expectedRu, repo.state.value.enabledIds)
        assertTrue("SEIMANGA" in repo.state.value.enabledIds)
        assertTrue("DESUME" in repo.state.value.enabledIds)
        assertFalse("ACOMICS" in repo.state.value.enabledIds)
        assertFalse("USAGI" in repo.state.value.enabledIds)
        assertFalse("ALLHENTAI" in repo.state.value.enabledIds)
        assertFalse("MANGAPILL" in repo.state.value.enabledIds)
        assertFalse("COMICK_FUN" in repo.state.value.enabledIds)

        // The legacy including-unverified action enables every non-adult Russian source.
        repo.disableAll()
        repo.enableAllIncludingUnverified()
        assertEquals(nonBroken { !it.isAdult && it.languageCode() == "ru" }, repo.state.value.enabledIds)
        assertTrue("ACOMICS" in repo.state.value.enabledIds)
        assertTrue("USAGI" in repo.state.value.enabledIds)

        // "all" clears the filter and restores the unfiltered healthy behavior.
        repo.setLanguageFilter("all")
        assertNull(repo.languageFilter.value)
        assertFalse(prefs.contains(SourceRepository.KEY_LANGUAGE_FILTER))
        repo.disableAll()
        repo.enableAll()
        assertEquals(healthy { !it.isAdult }, repo.state.value.enabledIds)
    }

    @Test
    fun enableLanguageRuEnablesHealthyRussianSourcesAndPinsVerifiedDefaults() = runBlocking {
        val (repo, _) = loadedRepo()
        repo.disableAll()
        repo.enableLanguage("ru-RU")
        assertEquals("ru", repo.languageFilter.value)
        assertEquals(healthy { !it.isAdult && it.languageCode() == "ru" }, repo.state.value.enabledIds)
        assertEquals(SourceRepository.DEFAULT_RU_SOURCE_IDS.take(6).toSet(), repo.state.value.pinnedIds)
        assertEquals(
            listOf("SEIMANGA", "MANGALIB", "MANGABUFF", "READMANGA_RU", "REMANGA", "SELFMANGA"),
            repo.state.value.pinnedIds.sortedBy { SourceRepository.DEFAULT_RU_SOURCE_IDS.indexOf(it) },
        )
        assertFalse("ALLHENTAI" in repo.state.value.enabledIds)
        assertFalse("MANGAPILL" in repo.state.value.enabledIds)
        assertFalse("ACOMICS" in repo.state.value.enabledIds)

        // includeUnverified = true enables every non-adult Russian source (legacy behavior).
        repo.disableAll()
        repo.enableLanguage("ru", includeUnverified = true)
        assertEquals(nonBroken { !it.isAdult && it.languageCode() == "ru" }, repo.state.value.enabledIds)
        assertTrue("ACOMICS" in repo.state.value.enabledIds)
        assertTrue("USAGI" in repo.state.value.enabledIds)
    }

    @Test
    fun enableLanguageEnEnablesEnglishAndPinsGlobalDefaults() = runBlocking {
        val (repo, _) = loadedRepo()
        repo.disableAll()
        repo.enableLanguage("en")
        assertEquals("en", repo.languageFilter.value)
        val enHealthy = healthy { !it.isAdult && it.languageCode() == "en" }
        assertEquals(enHealthy, repo.state.value.enabledIds)
        assertEquals(
            setOf("MANGAPILL", "FLAMECOMICS", "TOONILY", "HMANGABAT", "ASURASCANS", "MANGAPLUSPARSER_EN"),
            repo.state.value.pinnedIds,
        )
        // Empty-locale global catalogs belong to "other", not to "en"; unverified MANGADEX is excluded.
        assertFalse("COMICK_FUN" in repo.state.value.enabledIds)
        assertFalse("XBATCAT" in repo.state.value.enabledIds)
        assertFalse("MANGADEX" in repo.state.value.enabledIds)

        // Switching to Russian is additive; pins switch to the Russian verified defaults.
        repo.enableLanguage("ru")
        assertEquals("ru", repo.languageFilter.value)
        assertTrue(repo.state.value.enabledIds.containsAll(enHealthy))
        assertTrue(repo.state.value.enabledIds.containsAll(SourceRepository.DEFAULT_RU_SOURCE_IDS))
        assertEquals(SourceRepository.DEFAULT_RU_SOURCE_IDS.take(6).toSet(), repo.state.value.pinnedIds)

        // "other" pins the verified empty-locale catalogs.
        repo.disableAll()
        repo.enableLanguage("other")
        assertEquals("other", repo.languageFilter.value)
        assertEquals(healthy { !it.isAdult && it.languageCode() == "other" }, repo.state.value.enabledIds)
        assertEquals(setOf("COMICK_FUN", "XBATCAT"), repo.state.value.pinnedIds)
    }

    @Test
    fun enableLanguageWithNoVerifiedPinsKeepsExistingPins() = runBlocking {
        val (repo, _) = loadedRepo()
        val pinsBefore = repo.state.value.pinnedIds
        repo.enableLanguage("zh")
        assertEquals("zh", repo.languageFilter.value)
        // Only an adult zh source exists in the catalog and 18+ is off -> nothing enabled, pins stay.
        assertTrue(repo.state.value.enabledIds.containsAll(expectedCuratedIds))
        assertEquals(expectedCuratedIds.toSet(), repo.state.value.enabledIds)
        assertEquals(pinsBefore, repo.state.value.pinnedIds)
    }

    @Test
    fun adultDefaultsWithoutFilterUseLegacyList() = runBlocking {
        val (repo, _) = loadedRepo()
        assertTrue(repo.state.value.enabledIds.none { id -> catalog.first { it.id == id }.isAdult })
        repo.setAdultEnabled(true)
        val adultDefaults = listOf("HENCHAN", "NHENTAI", "HENTAIFOX", "HENTAI3", "MANGA18", "MANGA_DISTRICT", "EXHENTAI")
        assertTrue(repo.state.value.enabledIds.containsAll(adultDefaults))
        assertTrue(repo.state.value.pinnedIds.containsAll(adultDefaults.take(4)))
        assertEquals(17 + 7, repo.enabledCount())
        assertEquals(6 + 4, repo.pinnedCount())
    }

    @Test
    fun adultDefaultsRespectEnglishLanguageFilter() = runBlocking {
        val (repo, _) = loadedRepo()
        repo.disableAll()
        repo.setLanguageFilter("en")
        repo.setAdultEnabled(true)
        // English verified 18+ defaults present in the test catalog.
        val enAdultDefaults = setOf("MANGA18", "MANGA_DISTRICT", "PORNCOMIC18")
        assertEquals(enAdultDefaults, repo.state.value.enabledIds)
        assertEquals(enAdultDefaults, repo.state.value.pinnedIds)
        // "other"-locale 18+ defaults (NHENTAI etc.) are not used when the filter is "en".
        assertFalse("NHENTAI" in repo.state.value.enabledIds)

        repo.enableAll()
        assertEquals(healthy { it.languageCode() == "en" }, repo.state.value.enabledIds)
        assertFalse("SEIMANGA" in repo.state.value.enabledIds)
        assertFalse("NHENTAI" in repo.state.value.enabledIds)
    }

    @Test
    fun enableAllWithAdultModeOnPreservesExistingSelection() = runBlocking {
        val (repo, _) = loadedRepo()
        repo.disableAll()
        repo.setEnabled("MANGADEX", true)
        repo.setAdultEnabled(true)
        assertTrue("MANGADEX" in repo.state.value.enabledIds)
        repo.enableAll()
        assertTrue("MANGADEX" in repo.state.value.enabledIds)
        // Every healthy verified source (adult + non-adult, no language filter) is added; nothing is removed.
        val expected = healthy { true } + "MANGADEX"
        assertEquals(expected, repo.state.value.enabledIds)
        assertTrue("ALLHENTAI" !in repo.state.value.enabledIds)
        assertTrue("ACOMICS" !in repo.state.value.enabledIds)
    }

    @Test
    fun adultDefaultsForRussianFilterEnableHencanAndEnableAllIncludesAdultRu() = runBlocking {
        val (repo, _) = loadedRepo()
        repo.disableAll()
        repo.setLanguageFilter("ru")
        repo.setAdultEnabled(true)
        // v0.7.0: HENCHAN is the verified Russian-language 18+ source (search/details/pages work).
        assertEquals(setOf("HENCHAN"), repo.state.value.enabledIds)
        assertEquals(setOf("HENCHAN"), repo.state.value.pinnedIds)
        assertEquals(1, repo.enabledCount())

        repo.enableAll()
        assertEquals(healthy { it.languageCode() == "ru" }, repo.state.value.enabledIds)
        assertTrue("HENCHAN" in repo.state.value.enabledIds)
        assertFalse("ALLHENTAI" in repo.state.value.enabledIds)

        repo.enableAllIncludingUnverified()
        val allRu = nonBroken { it.languageCode() == "ru" }
        assertEquals(allRu, repo.state.value.enabledIds)
        assertTrue("ALLHENTAI" in repo.state.value.enabledIds)
        assertTrue("ACOMICS" in repo.state.value.enabledIds)
        assertTrue(repo.state.value.enabledIds.none { catalog.first { s -> s.id == it }.languageCode() != "ru" })
    }

    @Test
    fun adultDefaultsAreNotReseededAfterDisableAllAndReload() = runBlocking {
        val (repo, prefs) = loadedRepo()
        repo.setAdultEnabled(true)
        val seededAdults = SourceRepository.DEFAULT_ADULT_IDS.toSet()
        assertTrue(repo.state.value.enabledIds.containsAll(seededAdults))
        assertEquals(7, seededAdults.size)
        assertTrue(prefs.getBoolean(SourceRepository.KEY_ADULT_DEFAULTS_SEEDED, false))
        assertEquals(SourceRepository.ADULT_DEFAULTS_VERSION, prefs.getInt(SourceRepository.KEY_ADULT_DEFAULTS_VERSION, 0))

        repo.disableAll()
        assertEquals(emptySet<String>(), repo.state.value.enabledIds)
        assertEquals(emptySet<String>(), repo.state.value.pinnedIds)

        // Restart/reload with 18+ still enabled: the six/seven adult defaults must NOT come back.
        val reloaded = SourceRepository(FakeFacade(catalog), prefs)
        reloaded.load()
        assertEquals(emptySet<String>(), reloaded.state.value.enabledIds)
        assertEquals(emptySet<String>(), reloaded.state.value.pinnedIds)
        assertTrue(reloaded.state.value.enabledIds.none { it in seededAdults })

        // Toggling 18+ off and on again is no longer a first-time seed either.
        reloaded.setAdultEnabled(false)
        reloaded.setAdultEnabled(true)
        assertEquals(emptySet<String>(), reloaded.state.value.enabledIds)
        assertEquals(emptySet<String>(), reloaded.state.value.pinnedIds)
    }

    @Test
    fun legacyOldAdultDefaultsGetHenchanViaVersion2Migration() = runBlocking {
        val oldAdults = setOf("NHENTAI", "HENTAIFOX", "HENTAI3", "MANGA18", "MANGA_DISTRICT", "EXHENTAI")
        assertEquals(oldAdults, SourceRepository.OLD_ADULT_DEFAULT_IDS)
        val legacyEnabled = expectedCuratedIds.toSet() + oldAdults
        val oldAdultPins = setOf("NHENTAI", "HENTAIFOX", "HENTAI3", "MANGA18")
        val legacyPinned = expectedPinned.toSet() + oldAdultPins
        val prefs = FakePrefs()
        prefs.edit()
            .putBoolean(SourceRepository.KEY_ADULT, true)
            .putBoolean(SourceRepository.KEY_DEFAULTS_DONE, true)
            .putInt(SourceRepository.KEY_DEFAULTS_VERSION, 5)
            .putStringSet(SourceRepository.KEY_ENABLED, legacyEnabled.toMutableSet())
            .putStringSet(SourceRepository.KEY_PINNED, legacyPinned.toMutableSet())
            .apply()

        // No adult-defaults flags yet: load() recognises the untouched old set and adds only HENCHAN.
        val repo = SourceRepository(FakeFacade(catalog), prefs)
        repo.load()
        assertEquals(legacyEnabled + "HENCHAN", repo.state.value.enabledIds)
        assertEquals(legacyPinned + "HENCHAN", repo.state.value.pinnedIds)
        assertTrue(prefs.getBoolean(SourceRepository.KEY_ADULT_DEFAULTS_SEEDED, false))
        assertEquals(2, prefs.getInt(SourceRepository.KEY_ADULT_DEFAULTS_VERSION, 0))

        // One-time: disabling HENCHAN afterwards sticks across a reload.
        repo.setEnabled("HENCHAN", false)
        val reloaded = SourceRepository(FakeFacade(catalog), prefs)
        reloaded.load()
        assertEquals(legacyEnabled, reloaded.state.value.enabledIds)
        assertEquals(legacyPinned, reloaded.state.value.pinnedIds)

        // Same legacy selection but no adult pin: HENCHAN is enabled and NOT pinned.
        val prefs2 = FakePrefs()
        prefs2.edit()
            .putBoolean(SourceRepository.KEY_ADULT, true)
            .putBoolean(SourceRepository.KEY_DEFAULTS_DONE, true)
            .putInt(SourceRepository.KEY_DEFAULTS_VERSION, 5)
            .putStringSet(SourceRepository.KEY_ENABLED, (expectedCuratedIds.toSet() + "NHENTAI").toMutableSet())
            .putStringSet(SourceRepository.KEY_PINNED, expectedPinned.toMutableSet())
            .apply()
        val repo2 = SourceRepository(FakeFacade(catalog), prefs2)
        repo2.load()
        assertEquals(expectedCuratedIds.toSet() + setOf("NHENTAI", "HENCHAN"), repo2.state.value.enabledIds)
        assertEquals(expectedPinned.toSet(), repo2.state.value.pinnedIds)

        // Legacy prefs without KEY_ADULT set: load() does nothing while 18+ is off; enabling 18+ migrates once.
        val prefsToggle = FakePrefs()
        prefsToggle.edit()
            .putBoolean(SourceRepository.KEY_DEFAULTS_DONE, true)
            .putInt(SourceRepository.KEY_DEFAULTS_VERSION, 5)
            .putStringSet(SourceRepository.KEY_ENABLED, legacyEnabled.toMutableSet())
            .putStringSet(SourceRepository.KEY_PINNED, legacyPinned.toMutableSet())
            .apply()
        val repoToggle = SourceRepository(FakeFacade(catalog), prefsToggle)
        repoToggle.load()
        assertFalse("HENCHAN" in repoToggle.state.value.enabledIds)
        assertFalse(prefsToggle.contains(SourceRepository.KEY_ADULT_DEFAULTS_SEEDED))
        repoToggle.setAdultEnabled(true)
        assertEquals(legacyEnabled + "HENCHAN", repoToggle.state.value.enabledIds)
        assertEquals(legacyPinned + "HENCHAN", repoToggle.state.value.pinnedIds)
        assertTrue(prefsToggle.getBoolean(SourceRepository.KEY_ADULT_DEFAULTS_SEEDED, false))
        assertEquals(2, prefsToggle.getInt(SourceRepository.KEY_ADULT_DEFAULTS_VERSION, 0))

        // Seeded flag already present at version 1 (e.g. partially migrated): still adds HENCHAN once.
        val prefs3 = FakePrefs()
        prefs3.edit()
            .putBoolean(SourceRepository.KEY_ADULT, true)
            .putBoolean(SourceRepository.KEY_ADULT_DEFAULTS_SEEDED, true)
            .putInt(SourceRepository.KEY_ADULT_DEFAULTS_VERSION, 1)
            .putBoolean(SourceRepository.KEY_DEFAULTS_DONE, true)
            .putInt(SourceRepository.KEY_DEFAULTS_VERSION, 5)
            .putStringSet(SourceRepository.KEY_ENABLED, legacyEnabled.toMutableSet())
            .putStringSet(SourceRepository.KEY_PINNED, legacyPinned.toMutableSet())
            .apply()
        val repo3 = SourceRepository(FakeFacade(catalog), prefs3)
        repo3.load()
        assertEquals(legacyEnabled + "HENCHAN", repo3.state.value.enabledIds)
        assertEquals(legacyPinned + "HENCHAN", repo3.state.value.pinnedIds)
        assertEquals(2, prefs3.getInt(SourceRepository.KEY_ADULT_DEFAULTS_VERSION, 0))
    }

    @Test
    fun manualAdultSelectionIsUntouchedByMigrationButVersionIsWritten() = runBlocking {
        // Manual selection contains an adult id outside OLD_ADULT_DEFAULT_IDS (ALLHENTAI).
        val manualEnabled = expectedCuratedIds.toSet() + setOf("MANGA18", "ALLHENTAI")
        val manualPinned = expectedPinned.toSet() + setOf("MANGA18", "ALLHENTAI")
        val prefs = FakePrefs()
        prefs.edit()
            .putBoolean(SourceRepository.KEY_ADULT, true)
            .putBoolean(SourceRepository.KEY_DEFAULTS_DONE, true)
            .putInt(SourceRepository.KEY_DEFAULTS_VERSION, 5)
            .putStringSet(SourceRepository.KEY_ENABLED, manualEnabled.toMutableSet())
            .putStringSet(SourceRepository.KEY_PINNED, manualPinned.toMutableSet())
            .apply()
        val repo = SourceRepository(FakeFacade(catalog), prefs)
        repo.load()
        assertEquals(manualEnabled, repo.state.value.enabledIds)
        assertEquals(manualPinned, repo.state.value.pinnedIds)
        assertFalse("HENCHAN must not be added to a manual adult selection", "HENCHAN" in repo.state.value.enabledIds)
        assertTrue(prefs.getBoolean(SourceRepository.KEY_ADULT_DEFAULTS_SEEDED, false))
        assertEquals(2, prefs.getInt(SourceRepository.KEY_ADULT_DEFAULTS_VERSION, 0))

        // Seeded flag present, old version, custom-only adult selection: untouched, version bumped.
        val prefs2 = FakePrefs()
        prefs2.edit()
            .putBoolean(SourceRepository.KEY_ADULT, true)
            .putBoolean(SourceRepository.KEY_ADULT_DEFAULTS_SEEDED, true)
            .putInt(SourceRepository.KEY_ADULT_DEFAULTS_VERSION, 1)
            .putBoolean(SourceRepository.KEY_DEFAULTS_DONE, true)
            .putInt(SourceRepository.KEY_DEFAULTS_VERSION, 5)
            .putStringSet(SourceRepository.KEY_ENABLED, (expectedCuratedIds.toSet() + "ALLHENTAI").toMutableSet())
            .putStringSet(SourceRepository.KEY_PINNED, mutableSetOf("ALLHENTAI"))
            .apply()
        val repo2 = SourceRepository(FakeFacade(catalog), prefs2)
        repo2.load()
        assertEquals(expectedCuratedIds.toSet() + "ALLHENTAI", repo2.state.value.enabledIds)
        assertEquals(setOf("ALLHENTAI"), repo2.state.value.pinnedIds)
        assertEquals(2, prefs2.getInt(SourceRepository.KEY_ADULT_DEFAULTS_VERSION, 0))
    }

    @Test
    fun freshRussianFilterAdultUserGetsHenchanOnceAndNotAfterReload() = runBlocking {
        val prefs = FakePrefs()
        val repo = SourceRepository(FakeFacade(catalog), prefs)
        repo.load()
        repo.disableAll()
        repo.setLanguageFilter("ru")
        repo.setAdultEnabled(true)
        assertEquals(setOf("HENCHAN"), repo.state.value.enabledIds)
        assertEquals(setOf("HENCHAN"), repo.state.value.pinnedIds)
        assertTrue(prefs.getBoolean(SourceRepository.KEY_ADULT_DEFAULTS_SEEDED, false))
        assertEquals(2, prefs.getInt(SourceRepository.KEY_ADULT_DEFAULTS_VERSION, 0))

        // Reload with 18+ on and the language filter kept: exactly HENCHAN stays, nothing extra is seeded.
        val reloaded = SourceRepository(FakeFacade(catalog), prefs)
        reloaded.load()
        assertEquals(setOf("HENCHAN"), reloaded.state.value.enabledIds)
        assertEquals(setOf("HENCHAN"), reloaded.state.value.pinnedIds)

        // Disable all adult sources, restart with 18+ on: HENCHAN must not be re-added.
        reloaded.disableAll()
        val reloaded2 = SourceRepository(FakeFacade(catalog), prefs)
        reloaded2.load()
        assertEquals(emptySet<String>(), reloaded2.state.value.enabledIds)
        assertEquals(emptySet<String>(), reloaded2.state.value.pinnedIds)
    }

    @Test
    fun untouchedV4CuratedSetIsUpgradedToV5AddingYaoiChan() = runBlocking {
        // Untouched v0.4.0-v0.6.0 curated set = current curated set minus the v0.7.0 addition YAOICHAN.
        val v4Curated = (expectedCuratedIds - "YAOICHAN").toMutableSet()
        assertTrue("MANGALIB" in v4Curated)
        assertTrue("YAOILIB" in v4Curated)
        assertFalse("YAOICHAN" in v4Curated)
        val prefs = FakePrefs()
        prefs.edit()
            .putBoolean(SourceRepository.KEY_DEFAULTS_DONE, true)
            .putInt(SourceRepository.KEY_DEFAULTS_VERSION, 4)
            .putStringSet(SourceRepository.KEY_ENABLED, v4Curated)
            .putStringSet(SourceRepository.KEY_PINNED, expectedPinned.toMutableSet())
            .apply()
        val repo = SourceRepository(FakeFacade(catalog), prefs)
        repo.load()
        assertEquals(expectedCuratedIds.toSet(), repo.state.value.enabledIds)
        assertTrue("YAOICHAN must be enabled after the v0.7.0 upgrade", "YAOICHAN" in repo.state.value.enabledIds)
        assertEquals(5, prefs.getInt(SourceRepository.KEY_DEFAULTS_VERSION, 0))

        // A manual deviation (extra source) keeps the user's selection untouched.
        val manual = (v4Curated.toSet() + "ACOMICS")
        val prefs2 = FakePrefs()
        prefs2.edit()
            .putBoolean(SourceRepository.KEY_DEFAULTS_DONE, true)
            .putInt(SourceRepository.KEY_DEFAULTS_VERSION, 4)
            .putStringSet(SourceRepository.KEY_ENABLED, manual.toMutableSet())
            .putStringSet(SourceRepository.KEY_PINNED, expectedPinned.toMutableSet())
            .apply()
        val repo2 = SourceRepository(FakeFacade(catalog), prefs2)
        repo2.load()
        assertEquals(manual, repo2.state.value.enabledIds)
        assertFalse("YAOICHAN" in repo2.state.value.enabledIds)
    }

    @Test
    fun healthCooldownExcludesSourceFromEnableAllUntilReset() = runBlocking {
        val (repo, _) = loadedRepo()
        repo.disableAll()
        repo.healthStore.recordFailure("SEIMANGA", "timeout", 100)
        assertTrue("one failure is not yet a cooldown", repo.isHealthySource("SEIMANGA"))
        repo.healthStore.recordFailure("SEIMANGA", "timeout", 100)
        assertFalse("two consecutive failures put the source in cooldown", repo.isHealthySource("SEIMANGA"))

        repo.enableAll()
        val expected = healthy { !it.isAdult } - "SEIMANGA"
        assertEquals(expected, repo.state.value.enabledIds)
        assertEquals(expected.size, repo.enabledHealthyCount())
        assertTrue(repo.state.value.enabledIds.containsAll(listOf("MANGABUFF", "MANGAPILL")))

        repo.healthStore.resetSource("SEIMANGA")
        assertTrue(repo.isHealthySource("SEIMANGA"))
        repo.enableAll()
        assertTrue("SEIMANGA" in repo.state.value.enabledIds)
        assertEquals(healthy { !it.isAdult }, repo.state.value.enabledIds)
    }

    @Test
    fun unverifiedSourceBecomesEligibleAfterLiveSuccess() = runBlocking {
        val (repo, _) = loadedRepo()
        repo.disableAll()
        assertFalse(repo.isHealthySource("MANGADEX"))
        repo.healthStore.recordSuccess("MANGADEX", 250)
        assertTrue(repo.isHealthySource("MANGADEX"))
        repo.enableAll()
        assertTrue("MANGADEX" in repo.state.value.enabledIds)
        assertEquals(healthy { !it.isAdult } + "MANGADEX", repo.state.value.enabledIds)
    }

    @Test
    fun languageFilterPersistsAcrossRepositoryInstances() = runBlocking {
        val (repo, prefs) = loadedRepo()
        repo.setLanguageFilter("ru-RU")
        assertEquals("ru", prefs.getString(SourceRepository.KEY_LANGUAGE_FILTER, null))

        val second = SourceRepository(FakeFacade(catalog), prefs)
        assertEquals("ru", second.languageFilter.value)
        second.load()
        assertEquals("ru", second.languageFilter.value)

        second.setLanguageFilter("all")
        assertNull(second.languageFilter.value)
        assertFalse(prefs.contains(SourceRepository.KEY_LANGUAGE_FILTER))
    }

    // ---------------------------------------------------------------------------------------------

    private class FakeFacade(private val catalog: List<SourceDto>) : SourcesFacade {
        override suspend fun listSources(): List<SourceDto> = catalog

        override suspend fun popular(sourceId: String, page: Int): List<TitleDto> = emptyList()

        override suspend fun latest(sourceId: String, page: Int): List<TitleDto> = emptyList()

        override suspend fun search(
            sourceId: String,
            query: String,
            nativeFilter: NativeFilterRequest?,
            page: Int,
        ): SourcePageResult = SourcePageResult()

        override suspend fun details(sourceId: String, title: TitleDto): TitleDto = title

        override suspend fun chapters(sourceId: String, title: TitleDto): List<ChapterDto> = emptyList()

        override suspend fun pages(sourceId: String, chapter: ChapterDto): List<PageDto> = emptyList()

        override suspend fun pageUrl(sourceId: String, chapter: ChapterDto, page: PageDto): String = page.url

        override suspend fun filterOptions(sourceId: String): FilterOptionsDto = FilterOptionsDto()

        override fun imageHttpClient(): OkHttpClient = OkHttpClient()

        override fun close() = Unit
    }

    private class FakePrefs : SharedPreferences {
        private val data = HashMap<String, Any?>()

        override fun getAll(): MutableMap<String, *> = HashMap(data)

        override fun getString(key: String, defValue: String?): String? = data[key] as? String ?: defValue

        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? =
            (data[key] as? Set<String>)?.toMutableSet() ?: defValues

        override fun getInt(key: String, defValue: Int): Int = data[key] as? Int ?: defValue

        override fun getLong(key: String, defValue: Long): Long = data[key] as? Long ?: defValue

        override fun getFloat(key: String, defValue: Float): Float = data[key] as? Float ?: defValue

        override fun getBoolean(key: String, defValue: Boolean): Boolean = data[key] as? Boolean ?: defValue

        override fun contains(key: String): Boolean = data.containsKey(key)

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = HashMap<String, Any?>()
            private var clearRequested = false

            override fun putString(key: String, value: String?): SharedPreferences.Editor = applyPut(key, value)

            override fun putStringSet(key: String, values: MutableSet<String>?): SharedPreferences.Editor =
                applyPut(key, values?.toSet())

            override fun putInt(key: String, value: Int): SharedPreferences.Editor = applyPut(key, value)

            override fun putLong(key: String, value: Long): SharedPreferences.Editor = applyPut(key, value)

            override fun putFloat(key: String, value: Float): SharedPreferences.Editor = applyPut(key, value)

            override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor = applyPut(key, value)

            override fun remove(key: String): SharedPreferences.Editor = applyPut(key, null)

            override fun clear(): SharedPreferences.Editor {
                clearRequested = true
                return this
            }

            override fun commit(): Boolean {
                apply()
                return true
            }

            override fun apply() {
                if (clearRequested) data.clear()
                for ((key, value) in pending) {
                    if (value == null) data.remove(key) else data[key] = value
                }
                pending.clear()
                clearRequested = false
            }

            private fun applyPut(key: String, value: Any?): SharedPreferences.Editor {
                pending[key] = value
                return this
            }
        }

        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    }
}
