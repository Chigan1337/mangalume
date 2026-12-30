package com.mangalume.reader.ai

import com.mangalume.reader.sources.SourcePageResult
import com.mangalume.reader.sources.TitleDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AiSafetyHelpersTest {

    private fun title(id: String, name: String, sourceId: String = "SRC") = TitleDto(
        key = "$sourceId:$id",
        sourceId = sourceId,
        sourceName = sourceId,
        title = name,
    )

    // ------------------------------------------------------------------ live health decisions

    @Test
    fun unsupportedSearchMessagesAreDetectedLikeSearchCoordinator() {
        assertTrue(isUnsupportedSearchMessage("Источник не поддерживает поиск по названию"))
        assertTrue(isUnsupportedSearchMessage("Источник «X»: не поддерживает поиск"))
        assertTrue(isUnsupportedSearchMessage("Search is not supported by this source"))
        assertTrue(isUnsupportedSearchMessage("UNSUPPORTED operation"))
        assertTrue(isUnsupportedSearchMessage("Источник не умеет искать"))
        assertTrue(isUnsupportedSearchMessage("Поиск недоступен для этого парсера"))
        assertTrue(isUnsupportedSearchMessage("No search endpoint"))

        assertFalse(isUnsupportedSearchMessage("Источник не ответил вовремя (таймаут)"))
        assertFalse(isUnsupportedSearchMessage("HTTP 500: внутренняя ошибка"))
        assertFalse(isUnsupportedSearchMessage(""))
    }

    @Test
    fun unsupportedTextSearchIsIgnoredByHealthWithoutPenalty() {
        val unsupported = SourcePageResult(errors = listOf("Источник не поддерживает поиск по названию"))
        val decision = decideLiveHealth(unsupported, null)
        assertEquals(LiveHealthAction.IGNORE, decision.action)
        // Even if the message also mentions a timeout, unsupported search wins (no penalty).
        val mixed = SourcePageResult(errors = listOf("Источник не поддерживает поиск по названию; timeout"))
        assertEquals(LiveHealthAction.IGNORE, decideLiveHealth(mixed, null).action)
        // Thrown unsupported error is also ignored.
        assertEquals(LiveHealthAction.IGNORE, decideLiveHealth(null, "Источник не поддерживает поиск").action)
    }

    @Test
    fun genuineErrorsTimeoutsAndSuccessKeepExistingHealthBehaviour() {
        val timeoutPage = SourcePageResult(errors = listOf("Источник не ответил вовремя (таймаут)"))
        val timeoutDecision = decideLiveHealth(timeoutPage, null)
        assertEquals(LiveHealthAction.TIMEOUT, timeoutDecision.action)
        assertEquals("Источник не ответил вовремя (таймаут)", timeoutDecision.message)

        val failurePage = SourcePageResult(errors = listOf("HTTP 500", "parse error"))
        val failureDecision = decideLiveHealth(failurePage, null)
        assertEquals(LiveHealthAction.FAILURE, failureDecision.action)
        assertEquals("HTTP 500; parse error", failureDecision.message)

        // Null page: per-call timeout when no exception was thrown.
        val nullDecision = decideLiveHealth(null, null)
        assertEquals(LiveHealthAction.TIMEOUT, nullDecision.action)
        assertNull(nullDecision.message)

        // Null page with exception: hard failure.
        val thrown = decideLiveHealth(null, "boom")
        assertEquals(LiveHealthAction.FAILURE, thrown.action)
        assertEquals("boom", thrown.message)

        // Titles returned (even with non-fatal errors) and empty clean pages are successes, as before.
        val withTitles = SourcePageResult(titles = listOf(title("1", "X")), errors = listOf("warning"))
        assertEquals(LiveHealthAction.SUCCESS, decideLiveHealth(withTitles, null).action)
        assertEquals(LiveHealthAction.SUCCESS, decideLiveHealth(SourcePageResult(), null).action)
    }

    // ------------------------------------------------------------------ language filter without source locales

    @Test
    fun unknownLocalesLanguageFilterKeepsAmbiguousLatinTitlesButDropsClearMismatches() {
        val ru = title("1", "Врата: Там бьются наши воины")
        val latin = title("2", "Solo Leveling")
        val jp = title("3", "ナナ")
        val titles = listOf(ru, latin, jp)

        // Russian wanted: Cyrillic matches, Latin is UNKNOWN (kept, e.g. Latin title in a RU source), Japanese mismatches.
        assertEquals(listOf(ru.key, latin.key), titlesMatchingLanguageWhenLocalesUnknown(titles, "ru").map { it.key })
        // English wanted: Latin is UNKNOWN (kept), Cyrillic and Japanese are clear mismatches.
        assertEquals(listOf(latin.key), titlesMatchingLanguageWhenLocalesUnknown(titles, "en").map { it.key })
        // "all" / blank wanted: nothing is filtered.
        assertEquals(titles.map { it.key }, titlesMatchingLanguageWhenLocalesUnknown(titles, "all").map { it.key })
        assertEquals(titles.map { it.key }, titlesMatchingLanguageWhenLocalesUnknown(titles, "").map { it.key })
        assertTrue(titlesMatchingLanguageWhenLocalesUnknown(emptyList(), "ru").isEmpty())
    }

    // ------------------------------------------------------------------ provisional publish throttle

    @Test
    fun provisionalPublishGateThrottlesHighFrequencyCallbacksButAlwaysForces() {
        val interval = AiSearchController.PROVISIONAL_THROTTLE_MS
        assertTrue(interval in 300L..450L)
        // First publish (lastPublishedAt == 0) and forced publishes always pass.
        assertTrue(shouldPublishProvisional(force = false, now = 1_000L, lastPublishedAt = 0L, minIntervalMs = interval))
        assertTrue(shouldPublishProvisional(force = true, now = 1_050L, lastPublishedAt = 1_000L, minIntervalMs = interval))
        // Inside the window a non-forced call is skipped; at/after the interval it passes.
        assertFalse(shouldPublishProvisional(force = false, now = 1_100L, lastPublishedAt = 1_000L, minIntervalMs = interval))
        assertFalse(shouldPublishProvisional(force = false, now = 1_000L + interval - 1, lastPublishedAt = 1_000L, minIntervalMs = interval))
        assertTrue(shouldPublishProvisional(force = false, now = 1_000L + interval, lastPublishedAt = 1_000L, minIntervalMs = interval))
        // Clock moving backwards never wedges publishing.
        assertTrue(shouldPublishProvisional(force = false, now = 900L, lastPublishedAt = 1_000L, minIntervalMs = interval))
    }

    // ------------------------------------------------------------------ adult history side-channel

    @Test
    fun adultHistoryHelperHidesAdultMarkedQueriesAndIsBackwardCompatible() {
        val prefs = FakePrefs()
        // Legacy/absent key: no adult-marked queries, full history visible.
        assertTrue(AiAdultHistory.load(prefs).isEmpty())
        val legacy = listOf("манга про исекай", "ромком в школе")
        assertEquals(legacy, AiAdultHistory.visibleHistory(legacy, emptySet(), adultAllowed = false))

        AiAdultHistory.markAdult(prefs, "  Манга   18+  ")
        val keys = AiAdultHistory.load(prefs)
        assertTrue(AiAdultHistory.queryKey("МАНГА 18+") in keys)
        assertFalse(AiAdultHistory.queryKey("манга про исекай") in keys)

        val history = listOf("Манга 18+", "манга про исекай", "ромком в школе")
        assertEquals(legacy, AiAdultHistory.visibleHistory(history, keys, adultAllowed = false))
        assertEquals(history, AiAdultHistory.visibleHistory(history, keys, adultAllowed = true))

        // Explicit removal and clear.
        AiAdultHistory.remove(prefs, "Манга 18+")
        assertTrue(AiAdultHistory.load(prefs).isEmpty())
        AiAdultHistory.markAdult(prefs, "взрослый запрос")
        AiAdultHistory.clear(prefs)
        assertTrue(AiAdultHistory.load(prefs).isEmpty())
        assertFalse(prefs.contains(AiAdultHistory.KEY_ADULT_HISTORY))
    }

    @Test
    fun adultHistoryHelperIgnoresCorruptOrOldPrefsValues() {
        val corrupt = FakePrefs(mapOf(AiAdultHistory.KEY_ADULT_HISTORY to "{not json"))
        assertTrue(AiAdultHistory.load(corrupt).isEmpty())
        val weird = FakePrefs(mapOf(AiAdultHistory.KEY_ADULT_HISTORY to "[\"  \", \"\", 5]"))
        assertTrue(AiAdultHistory.load(weird).isEmpty())
        val empty = FakePrefs(mapOf(AiAdultHistory.KEY_ADULT_HISTORY to "[]"))
        assertTrue(AiAdultHistory.load(empty).isEmpty())
    }

    // ------------------------------------------------------------------ adult plan cache scrub

    @Test
    fun planCacheAdultKeyDetectionAndRemovalOnlyDropsAdultPlans() {
        val adultKey = AiIntentParser.planCacheKey("манга 18+", true, "ru")
        val safeKey = AiIntentParser.planCacheKey("манга 18+", false, "ru")
        val trickySafeKey = AiIntentParser.planCacheKey("x|a=1|y", false, "ru")
        assertTrue(AiPlanCache.isAdultKey(adultKey))
        assertFalse(AiPlanCache.isAdultKey(safeKey))
        // "|a=1|" inside the user query must not be mistaken for the adult flag.
        assertFalse(AiPlanCache.isAdultKey(trickySafeKey))
        assertFalse(AiPlanCache.isAdultKey("garbage"))

        val prefs = FakePrefs()
        val adultPlan = AiSearchPlan(queries = listOf("взрослый"))
        val safePlan = AiSearchPlan(queries = listOf("безопасный"))
        AiPlanCache.put(prefs, adultKey, adultPlan)
        AiPlanCache.put(prefs, safeKey, safePlan)
        AiPlanCache.put(prefs, trickySafeKey, safePlan)

        AiPlanCache.removeAdult(prefs)
        assertNull(AiPlanCache.get(prefs, adultKey))
        assertEquals(safePlan, AiPlanCache.get(prefs, safeKey))
        assertEquals(safePlan, AiPlanCache.get(prefs, trickySafeKey))

        // Removing the last remaining plan when all are adult clears the prefs key.
        val onlyAdult = FakePrefs()
        AiPlanCache.put(onlyAdult, adultKey, adultPlan)
        AiPlanCache.removeAdult(onlyAdult)
        assertNull(AiPlanCache.get(onlyAdult, adultKey))
        assertFalse(onlyAdult.contains(AiConfigStore.KEY_PLAN_CACHE))
    }
}
