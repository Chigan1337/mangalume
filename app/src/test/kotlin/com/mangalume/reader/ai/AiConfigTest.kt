package com.mangalume.reader.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AiConfigTest {

    private val defaults = AiDefaults(
        baseUrl = "https://api.example.test/v1",
        apiKey = "sk-test-default-key-0001",
        model = "deepseek-v4.1-flash",
        reasoningEffort = "high",
    )

    @Test
    fun normalizeBaseUrlHandlesSlashesSchemeAndCompletionsSuffix() {
        assertEquals("https://api.airaw.top/v1", normalizeAiBaseUrl("  https://api.airaw.top/v1/// "))
        assertEquals("https://api.airaw.top/v1", normalizeAiBaseUrl("api.airaw.top/v1/"))
        assertEquals("https://api.airaw.top/v1", normalizeAiBaseUrl("https://api.airaw.top/v1/chat/completions"))
        assertEquals("http://10.0.2.2:8080/v1", normalizeAiBaseUrl("http://10.0.2.2:8080/v1/"))
        assertEquals(AiDefaults.BUILTIN_BASE_URL, normalizeAiBaseUrl("   "))
    }

    @Test
    fun reasoningEffortNormalizesToSupportedValues() {
        assertEquals("high", normalizeAiReasoning("high"))
        assertEquals("low", normalizeAiReasoning("minimal"))
        assertEquals("medium", normalizeAiReasoning("MEDIUM"))
        assertEquals("low", normalizeAiReasoning("низкое"))
        assertEquals("high", normalizeAiReasoning("unknown"))
        assertEquals("high", normalizeAiReasoning(null))
        assertEquals("deepseek-v4.1-flash", normalizeAiModel("  "))
    }

    @Test
    fun endpointBuilderJoinsBaseAndPath() {
        assertEquals("https://api.airaw.top/v1/models", aiEndpoint("https://api.airaw.top/v1/", "/models"))
        assertEquals("https://api.airaw.top/v1/chat/completions", aiEndpoint("https://api.airaw.top/v1", "chat/completions"))
    }

    @Test
    fun maskKeyNeverExposesTheWholeKey() {
        val key = "sk-demo-super-secret-value-9876"
        val masked = maskAiKey(key)
        assertEquals("••••••••9876", masked)
        assertFalse(masked.contains("super"))
        assertEquals("не задан", maskAiKey("  "))
        assertEquals("••••••••", maskAiKey("short"))
    }

    @Test
    fun emptyPrefsReturnBuildDefaults() {
        val prefs = FakePrefs()
        val config = AiConfigStore.load(prefs, defaults)
        assertEquals("https://api.example.test/v1", config.baseUrl)
        assertEquals("sk-test-default-key-0001", config.apiKey)
        assertEquals("deepseek-v4.1-flash", config.model)
        assertEquals("high", config.reasoningEffort)
        assertTrue(config.webSearchEnabled)
        assertTrue(config.isConfigured)
    }

    @Test
    fun savePersistsOverridesAndDropsValuesEqualToDefaults() {
        val prefs = FakePrefs()
        val custom = AiConfig(
            baseUrl = "https://custom.test/v1/",
            apiKey = "sk-user-key",
            model = "my-model",
            reasoningEffort = "low",
            webSearchEnabled = false,
        )
        AiConfigStore.save(prefs, custom, defaults)
        assertEquals("https://custom.test/v1", prefs.getString(AiConfigStore.KEY_BASE, null))
        assertEquals("sk-user-key", prefs.getString(AiConfigStore.KEY_API_KEY, null))
        assertEquals("my-model", prefs.getString(AiConfigStore.KEY_MODEL, null))
        assertEquals("low", prefs.getString(AiConfigStore.KEY_REASONING, null))
        assertFalse(prefs.getBoolean(AiConfigStore.KEY_WEB_SEARCH, true))

        val loaded = AiConfigStore.load(prefs, defaults)
        assertEquals(custom.normalized(), loaded)

        // Values equal to the defaults are removed, so an empty pref means "use defaults".
        val sameAsDefaults = AiConfig(
            baseUrl = defaults.baseUrl,
            apiKey = defaults.apiKey,
            model = defaults.model,
            reasoningEffort = "high",
            webSearchEnabled = true,
        )
        AiConfigStore.save(prefs, sameAsDefaults, defaults)
        assertNull(prefs.getString(AiConfigStore.KEY_BASE, null))
        assertNull(prefs.getString(AiConfigStore.KEY_API_KEY, null))
        assertNull(prefs.getString(AiConfigStore.KEY_MODEL, null))
        assertNull(prefs.getString(AiConfigStore.KEY_REASONING, null))
        assertTrue(prefs.getBoolean(AiConfigStore.KEY_WEB_SEARCH, true))
        assertEquals(AiConfig.fromDefaults(defaults), AiConfigStore.load(prefs, defaults))
    }

    @Test
    fun resetRestoresDefaultsAndWebToggle() {
        val prefs = FakePrefs()
        AiConfigStore.save(
            prefs,
            AiConfig(baseUrl = "https://x.test/v1", apiKey = "k", model = "m", reasoningEffort = "medium", webSearchEnabled = false),
            defaults,
        )
        AiConfigStore.recordHistory(prefs, "манга про исекай")
        AiConfigStore.reset(prefs)
        val loaded = AiConfigStore.load(prefs, defaults)
        assertEquals(AiConfig.fromDefaults(defaults), loaded)
        assertTrue(loaded.webSearchEnabled)
        // reset() keeps user history; clearAll() wipes it too.
        assertEquals(listOf("манга про исекай"), AiConfigStore.loadHistory(prefs))
        AiConfigStore.clearAll(prefs)
        assertTrue(AiConfigStore.loadHistory(prefs).isEmpty())
    }

    @Test
    fun historyDedupesNewestFirstCapsAtTenAndPersists() {
        val prefs = FakePrefs()
        assertTrue(AiConfigStore.loadHistory(prefs).isEmpty())
        AiConfigStore.recordHistory(prefs, "  манга   про исекай  ")
        AiConfigStore.recordHistory(prefs, "ромком в школе")
        AiConfigStore.recordHistory(prefs, "МАНГА ПРО ИСЕКАЙ")
        assertEquals(listOf("МАНГА ПРО ИСЕКАЙ", "ромком в школе"), AiConfigStore.loadHistory(prefs))
        for (i in 1..14) AiConfigStore.recordHistory(prefs, "запрос $i")
        val history = AiConfigStore.loadHistory(prefs)
        assertEquals(10, history.size)
        assertEquals("запрос 14", history.first())
        assertEquals("запрос 5", history.last())
        assertTrue(AiConfigStore.recordHistory(prefs, "   ").size == 10)

        AiConfigStore.saveHistory(prefs, listOf("один", "один", "два"))
        assertEquals(listOf("один", "два"), AiConfigStore.loadHistory(prefs))
        assertTrue(AiConfigStore.clearHistory(prefs).isEmpty())
        assertTrue(AiConfigStore.loadHistory(prefs).isEmpty())
    }

    @Test
    fun planCacheStoresLastFortyPlansAndReadsThemBack() {
        val prefs = FakePrefs()
        val plan = AiSearchPlan(
            queries = listOf("исекай оружие"),
            includeTags = listOf("isekai"),
            explanation = "Ищем исекай",
        )
        AiPlanCache.put(prefs, "key-1", plan)
        assertEquals(plan, AiPlanCache.get(prefs, "key-1"))
        assertNull(AiPlanCache.get(prefs, "missing"))
        for (i in 0 until 45) {
            AiPlanCache.put(prefs, "k-$i", plan.copy(explanation = "план $i"))
        }
        val kept = AiPlanCache.get(prefs, "k-44")
        assertNotNull(kept)
        assertEquals("план 44", kept?.explanation)
        // The oldest entries are evicted beyond the 40-entry cap.
        assertNull(AiPlanCache.get(prefs, "key-1"))
        AiPlanCache.clear(prefs)
        assertNull(AiPlanCache.get(prefs, "k-44"))
    }
}
