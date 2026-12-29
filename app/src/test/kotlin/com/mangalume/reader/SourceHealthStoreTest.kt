package com.mangalume.reader

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Plain-JVM tests for [SourceHealthStore] using an in-memory [SharedPreferences] and a fake clock. */
class SourceHealthStoreTest {

    private var now = 1_700_000_000_000L

    private fun store(prefs: HealthFakePrefs = HealthFakePrefs()): SourceHealthStore =
        SourceHealthStore(prefs) { now }

    @Test
    fun seedMarksAuditVerifiedSourcesHealthy() {
        assertEquals(400, VerifiedSources.OK_SOURCE_IDS.size)
        assertEquals(400, VerifiedSources.OK_COUNT)
        assertEquals(308, VerifiedSources.OK_NON_ADULT_COUNT)
        assertEquals(92, VerifiedSources.OK_ADULT_COUNT)
        assertEquals(92, VerifiedSources.OK_ADULT_SOURCE_IDS.size)
        assertEquals(16, VerifiedSources.OK_RU_COUNT)
        assertEquals(16, VerifiedSources.OK_RU_SOURCE_IDS.size)
        assertTrue(VerifiedSources.OK_ADULT_SOURCE_IDS.all { it in VerifiedSources.OK_SOURCE_IDS })
        assertTrue(VerifiedSources.OK_RU_SOURCE_IDS.all { it in VerifiedSources.OK_SOURCE_IDS })
        assertTrue("MANGACHAN" in VerifiedSources.OK_RU_SOURCE_IDS)
        assertTrue("SEIMANGA" in VerifiedSources.OK_RU_SOURCE_IDS)
        assertFalse("ALLHENTAI" in VerifiedSources.OK_SOURCE_IDS)
        assertFalse("MANGADEX" in VerifiedSources.OK_SOURCE_IDS)

        val s = store()
        for (id in listOf("SEIMANGA", "MANGACHAN", "MANGAPILL", "COMICK_FUN", "NHENTAI")) {
            assertTrue("$id must be verified", id in VerifiedSources.OK_SOURCE_IDS)
            assertTrue("$id must be healthy after seed", s.isHealthy(id))
            assertTrue("$id must be searchable after seed", s.isSearchable(id))
            assertEquals(true, s.info(id)?.verified)
            assertEquals(0, s.info(id)?.failures)
        }
        // Unverified sources are unknown and neither healthy nor searchable.
        assertFalse(s.isHealthy("MANGADEX"))
        assertFalse(s.isSearchable("MANGADEX"))
        assertNull(s.info("MANGADEX"))
        assertTrue(SourceHealthStore.SOURCE_HEALTH_KEY == SOURCE_HEALTH_KEY && SOURCE_HEALTH_KEY == "source_health_v1")
    }

    @Test
    fun successResetsFailuresAndUpdatesMovingAverage() {
        val s = store()
        s.recordFailure("SEIMANGA", "boom", 400)
        var info = s.info("SEIMANGA")!!
        assertEquals(1, info.failures)
        assertEquals("boom", info.lastError)
        assertEquals(now, info.lastFailAt)
        assertEquals(400L, info.avgLatencyMs)
        assertEquals(0L, info.cooldownUntil)
        assertTrue(s.isHealthy("SEIMANGA"))

        now += 1000
        s.recordSuccess("SEIMANGA", 600)
        info = s.info("SEIMANGA")!!
        assertEquals(0, info.failures)
        assertEquals(1, info.successes)
        assertNull(info.lastError)
        assertEquals(now, info.lastOkAt)
        assertEquals(0L, info.cooldownUntil)
        // 0.7 * 400 + 0.3 * 600 = 460
        assertEquals(460L, info.avgLatencyMs)
        assertTrue(s.isHealthy("SEIMANGA"))

        now += 1000
        s.recordSuccess("SEIMANGA", 1000)
        info = s.info("SEIMANGA")!!
        assertEquals(2, info.successes)
        // 0.7 * 460 + 0.3 * 1000 = 622
        assertEquals(622L, info.avgLatencyMs)

        // First-ever success uses the raw sample as the average.
        s.recordSuccess("MANGADEX", 333)
        assertEquals(333L, s.info("MANGADEX")?.avgLatencyMs)
        assertEquals(622L, s.info("SEIMANGA")?.avgLatencyMs)
    }

    @Test
    fun twoFailuresTriggerCooldownAndSuccessClearsIt() {
        val s = store()
        s.recordFailure("MANGABUFF", "timeout", 100)
        assertTrue("one failure is tolerated", s.isHealthy("MANGABUFF"))
        now += 5000
        s.recordFailure("MANGABUFF", "timeout", 100)
        var info = s.info("MANGABUFF")!!
        assertEquals(2, info.failures)
        assertEquals(now + SourceHealthStore.COOLDOWN_MS, info.cooldownUntil)
        assertFalse(s.isHealthy("MANGABUFF"))
        assertFalse(s.isSearchable("MANGABUFF"))

        now += SourceHealthStore.COOLDOWN_MS + 1
        assertFalse("failures >= 2 stays unhealthy until reset or success", s.isHealthy("MANGABUFF"))

        // A successful retry (e.g. manual/pinned search) resets failures, error and cooldown.
        s.recordSuccess("MANGABUFF", 150)
        info = s.info("MANGABUFF")!!
        assertEquals(0, info.failures)
        assertEquals(0L, info.cooldownUntil)
        assertNull(info.lastError)
        assertTrue(s.isHealthy("MANGABUFF"))
    }

    @Test
    fun unverifiedNeedsLiveSuccessAndErrorIsTrimmed() {
        val s = store()
        val longError = "  " + "x".repeat(300) + "  "
        s.recordFailure("MANGADEX", longError, 50)
        var info = s.info("MANGADEX")!!
        assertFalse(info.verified)
        assertEquals(160, info.lastError?.length)
        assertEquals("x".repeat(160), info.lastError)
        assertEquals(50L, info.avgLatencyMs)
        assertEquals(1, info.failures)
        assertFalse(s.isHealthy("MANGADEX"))

        // Failure avg latency is only filled when unknown; it stays at the first sample.
        s.recordFailure("MANGADEX", "   ", 80)
        info = s.info("MANGADEX")!!
        assertNull(info.lastError)
        assertEquals(50L, info.avgLatencyMs)
        assertEquals(2, info.failures)
        assertFalse(s.isHealthy("MANGADEX"))

        // Reset removes the unverified entry completely.
        s.resetSource("MANGADEX")
        assertNull(s.info("MANGADEX"))
        assertFalse(s.isHealthy("MANGADEX"))

        // A live success makes an unverified source healthy; one later failure is tolerated.
        s.recordSuccess("MANGADEX", 200)
        assertTrue(s.isHealthy("MANGADEX"))
        assertEquals(1, s.info("MANGADEX")?.successes)
        assertFalse(s.info("MANGADEX")!!.verified)
        s.recordFailure("MANGADEX", "flaky", 100)
        assertTrue(s.isHealthy("MANGADEX"))
        assertEquals(1, s.info("MANGADEX")?.failures)
        s.recordFailure("MANGADEX", "flaky", 100)
        assertFalse(s.isHealthy("MANGADEX"))
        assertEquals(2, s.info("MANGADEX")?.failures)
    }

    @Test
    fun persistsRuntimeStatsAndSurvivesCorruptJson() {
        val prefs = HealthFakePrefs()
        val s1 = store(prefs)
        s1.recordFailure("SEIMANGA", "timeout", 300)
        s1.recordFailure("SEIMANGA", "timeout", 300)
        s1.recordSuccess("MANGADEX", 222)
        assertTrue(prefs.contains(SourceHealthStore.SOURCE_HEALTH_KEY))
        val raw = prefs.getString(SourceHealthStore.SOURCE_HEALTH_KEY, null)!!
        assertTrue(raw.contains("SEIMANGA"))
        assertTrue(raw.contains("MANGADEX"))
        // Untouched verified entries are part of the deterministic seed and are not persisted.
        assertFalse(raw.contains("MANGABUFF"))

        now += 1000
        val s2 = store(prefs)
        val restored = s2.info("SEIMANGA")!!
        assertEquals(2, restored.failures)
        assertEquals("timeout", restored.lastError)
        assertTrue(restored.verified)
        assertEquals(now + SourceHealthStore.COOLDOWN_MS - 1000, restored.cooldownUntil)
        assertFalse(s2.isHealthy("SEIMANGA"))
        assertEquals(1, s2.info("MANGADEX")?.successes)
        assertEquals(222L, s2.info("MANGADEX")?.avgLatencyMs)
        assertFalse(s2.info("MANGADEX")!!.verified)
        assertTrue(s2.isHealthy("MANGADEX"))
        assertTrue(s2.isHealthy("MANGABUFF"))

        // Corrupt JSON never crashes; the clean seed is used.
        val corrupt = HealthFakePrefs()
        corrupt.edit().putString(SourceHealthStore.SOURCE_HEALTH_KEY, "{not-json").apply()
        val s3 = store(corrupt)
        assertTrue(s3.isHealthy("SEIMANGA"))
        assertNull(s3.info("SEIMANGA")?.lastError)
        assertEquals(0, s3.info("SEIMANGA")?.failures)
        assertFalse(s3.isHealthy("MANGADEX"))
    }

    @Test
    fun resetSourceAndResetAllReturnToSeed() {
        val prefs = HealthFakePrefs()
        val s = store(prefs)
        s.recordFailure("SEIMANGA", "x", 1)
        s.recordFailure("SEIMANGA", "x", 1)
        s.recordSuccess("MANGADEX", 100)
        assertFalse(s.isHealthy("SEIMANGA"))

        s.resetSource("SEIMANGA")
        assertTrue(s.isHealthy("SEIMANGA"))
        assertEquals(0, s.info("SEIMANGA")?.failures)
        assertEquals(0, s.info("SEIMANGA")?.successes)
        assertNull(s.info("SEIMANGA")?.lastError)
        assertEquals(true, s.info("SEIMANGA")?.verified)

        s.resetAll()
        assertNull(s.info("MANGADEX"))
        assertTrue(s.isHealthy("MANGABUFF"))
        assertTrue(s.isHealthy("SEIMANGA"))
        assertFalse(prefs.contains(SourceHealthStore.SOURCE_HEALTH_KEY))
    }

    // ---------------------------------------------------------------------------------------------

    private class HealthFakePrefs : SharedPreferences {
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
