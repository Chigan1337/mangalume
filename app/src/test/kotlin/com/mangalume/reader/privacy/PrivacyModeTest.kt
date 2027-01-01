package com.mangalume.reader.privacy

import com.mangalume.reader.ai.FakePrefs
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM tests for the «Инкогнито 18+» privacy mode:
 *  - every persistence gate in [PrivacyPolicy];
 *  - PBKDF2 PIN hashing / verification and format robustness;
 *  - [PrivacyStore] session + SharedPreferences behaviour (via [FakePrefs]).
 */
class PrivacyModeTest {

    // ------------------------------------------------------------ persistence gates

    @Test
    fun incognitoDisablesEveryPersistenceGate() {
        val gates: List<(Boolean) -> Boolean> = listOf(
            PrivacyPolicy::shouldPersistProgress,
            PrivacyPolicy::shouldPersistReadMarks,
            PrivacyPolicy::shouldPersistLibrary,
            PrivacyPolicy::shouldPersistSearch,
            PrivacyPolicy::shouldPersistSavedSearches,
            PrivacyPolicy::shouldPersistAiHistory,
            PrivacyPolicy::shouldPersistAiPlanCache,
            PrivacyPolicy::shouldPersistDownloads,
        )
        for (gate in gates) {
            assertFalse("incognito must gate persistence", gate(true))
            assertTrue("normal mode must persist", gate(false))
        }
    }

    @Test
    fun blurCoversOnlyWhenIncognitoAndBlurEnabled() {
        assertTrue(PrivacyPolicy.shouldBlurCovers(incognito = true, blurCoversEnabled = true))
        assertFalse(PrivacyPolicy.shouldBlurCovers(incognito = true, blurCoversEnabled = false))
        assertFalse(PrivacyPolicy.shouldBlurCovers(incognito = false, blurCoversEnabled = true))
        assertFalse(PrivacyPolicy.shouldBlurCovers(incognito = false, blurCoversEnabled = false))
    }

    @Test
    fun screenshotsAreBlockedByIncognitoOrLock() {
        assertTrue(PrivacyPolicy.shouldBlockScreenshots(incognito = true, lockActive = false))
        assertTrue(PrivacyPolicy.shouldBlockScreenshots(incognito = false, lockActive = true))
        assertTrue(PrivacyPolicy.shouldBlockScreenshots(incognito = true, lockActive = true))
        assertFalse(PrivacyPolicy.shouldBlockScreenshots(incognito = false, lockActive = false))
    }

    @Test
    fun lockOnBackgroundRequiresSettingAndStoredPin() {
        assertTrue(PrivacyPolicy.shouldLockOnBackground(requirePin = true, hasPin = true))
        assertFalse(PrivacyPolicy.shouldLockOnBackground(requirePin = true, hasPin = false))
        assertFalse(PrivacyPolicy.shouldLockOnBackground(requirePin = false, hasPin = true))
        assertFalse(PrivacyPolicy.shouldLockOnBackground(requirePin = false, hasPin = false))
    }

    // ------------------------------------------------------------ PIN validation / hashing

    @Test
    fun validPinIsExactlyFourAsciiDigits() {
        assertTrue(PrivacyPolicy.isValidPin("0000"))
        assertTrue(PrivacyPolicy.isValidPin("1234"))
        assertTrue(PrivacyPolicy.isValidPin("9876"))
        assertFalse(PrivacyPolicy.isValidPin(""))
        assertFalse(PrivacyPolicy.isValidPin("123"))
        assertFalse(PrivacyPolicy.isValidPin("12345"))
        assertFalse(PrivacyPolicy.isValidPin("12a4"))
        assertFalse(PrivacyPolicy.isValidPin(" 1234"))
        assertFalse(PrivacyPolicy.isValidPin("1234 "))
        assertFalse(PrivacyPolicy.isValidPin("١٢٣٤"))
    }

    @Test
    fun hashFormatIsVersionedSaltAndHash() {
        val salt = ByteArray(PrivacyPolicy.PIN_SALT_BYTES) { it.toByte() }
        val stored = PrivacyPolicy.hashPin("1234", salt)
        val parts = stored.split('$')
        assertEquals(3, parts.size)
        assertEquals("v1", parts[0])
        assertEquals(PrivacyPolicy.PIN_HASH_VERSION, parts[0])
        val decodedSalt = Base64.getDecoder().decode(parts[1])
        val decodedHash = Base64.getDecoder().decode(parts[2])
        assertTrue(decodedSalt.contentEquals(salt))
        assertEquals(PrivacyPolicy.PIN_HASH_BITS / 8, decodedHash.size)
        assertFalse(stored.contains("1234"))
    }

    @Test
    fun hashIsDeterministicPerSaltAndChangesWithSalt() {
        val saltA = ByteArray(16) { 1 }
        val saltB = ByteArray(16) { 2 }
        val a1 = PrivacyPolicy.hashPin("1234", saltA)
        val a2 = PrivacyPolicy.hashPin("1234", saltA)
        val b = PrivacyPolicy.hashPin("1234", saltB)
        assertEquals(a1, a2)
        assertNotEquals(a1, b)
        assertTrue(PrivacyPolicy.verifyPin("1234", a1))
        assertTrue(PrivacyPolicy.verifyPin("1234", b))
    }

    @Test
    fun verifyPinAcceptsCorrectAndRejectsWrongPin() {
        val stored = PrivacyPolicy.hashPin("4821", PrivacyPolicy.generateSalt())
        assertTrue(PrivacyPolicy.verifyPin("4821", stored))
        assertFalse(PrivacyPolicy.verifyPin("4822", stored))
        assertFalse(PrivacyPolicy.verifyPin("0000", stored))
        assertFalse(PrivacyPolicy.verifyPin("", stored))
        assertFalse(PrivacyPolicy.verifyPin("48210", stored))
    }

    @Test
    fun verifyPinRejectsMalformedStoredValues() {
        val salt = Base64.getEncoder().withoutPadding().encodeToString(ByteArray(16) { 3 })
        val hash = Base64.getEncoder().withoutPadding().encodeToString(ByteArray(32) { 4 })
        assertFalse(PrivacyPolicy.verifyPin("1234", null))
        assertFalse(PrivacyPolicy.verifyPin("1234", ""))
        assertFalse(PrivacyPolicy.verifyPin("1234", "   "))
        assertFalse(PrivacyPolicy.verifyPin("1234", "garbage"))
        assertFalse(PrivacyPolicy.verifyPin("1234", "v1\$$salt"))
        assertFalse(PrivacyPolicy.verifyPin("1234", "v2\$$salt\$$hash"))
        assertFalse(PrivacyPolicy.verifyPin("1234", "v1\$$salt\$$hash\$extra"))
        assertFalse(PrivacyPolicy.verifyPin("1234", "v1\$!!!\$$hash"))
        assertFalse(PrivacyPolicy.verifyPin("1234", "v1\$$salt\$!!!"))
        assertFalse(PrivacyPolicy.verifyPin("1234", "v1\$\$"))
    }

    // ------------------------------------------------------------ PrivacyStore (FakePrefs)

    @Test
    fun storeDefaultsMatchSpec() {
        val prefs = FakePrefs()
        val store = PrivacyStore(prefs)
        assertFalse(store.incognito.value)
        assertFalse(store.isIncognito)
        assertTrue(store.blurCovers.value)
        assertFalse(store.requirePin.value)
        assertFalse(store.hasPin())
        assertFalse(store.hasPinFlow.value)
    }

    @Test
    fun incognitoIsInMemoryOnlyAndNeverPersisted() {
        val prefs = FakePrefs()
        val store = PrivacyStore(prefs)
        store.enterIncognito()
        assertTrue(store.incognito.value)
        assertTrue(store.isIncognito)
        store.exitIncognito()
        assertFalse(store.incognito.value)

        store.enterIncognito()
        // Entering incognito wrote nothing to SharedPreferences.
        assertTrue(prefs.getAll().isEmpty())
        // A new store over the same prefs represents a fresh process: incognito must start off.
        val afterProcessDeath = PrivacyStore(prefs)
        assertFalse(afterProcessDeath.isIncognito)
    }

    @Test
    fun prefsKeysAreStable() {
        assertEquals("incognito_blur_covers", KEY_INCOGNITO_BLUR_COVERS)
        assertEquals("incognito_require_pin", KEY_INCOGNITO_REQUIRE_PIN)
        assertEquals("incognito_pin_hash", KEY_INCOGNITO_PIN_HASH)
    }

    @Test
    fun blurCoversAndRequirePinArePersisted() {
        val prefs = FakePrefs()
        val store = PrivacyStore(prefs)
        store.setBlurCovers(false)
        assertFalse(store.blurCovers.value)
        assertFalse(prefs.getBoolean("incognito_blur_covers", true))

        store.setRequirePin(true)
        assertTrue(store.requirePin.value)
        assertTrue(prefs.getBoolean("incognito_require_pin", false))

        val reloaded = PrivacyStore(prefs)
        assertFalse(reloaded.blurCovers.value)
        assertTrue(reloaded.requirePin.value)
    }

    @Test
    fun setPinRejectsInvalidPinWithoutWriting() {
        val prefs = FakePrefs()
        val store = PrivacyStore(prefs)
        assertFalse(store.setPin("123"))
        assertFalse(store.setPin("12345"))
        assertFalse(store.setPin("12a4"))
        assertFalse(store.setPin(""))
        assertFalse(store.hasPin())
        assertFalse(store.hasPinFlow.value)
        assertFalse(prefs.contains("incognito_pin_hash"))
    }

    @Test
    fun setPinStoresHashAndVerifies() {
        val prefs = FakePrefs()
        val store = PrivacyStore(prefs)
        assertTrue(store.setPin("2468"))
        assertTrue(store.hasPin())
        assertTrue(store.hasPinFlow.value)
        assertTrue(store.verifyPin("2468"))
        assertFalse(store.verifyPin("2469"))
        assertFalse(store.verifyPin("24680"))

        val stored = prefs.getString("incognito_pin_hash", null)
        assertTrue(stored != null && stored.startsWith("v1\$"))
        assertFalse(stored!!.contains("2468"))

        val reloaded = PrivacyStore(prefs)
        assertTrue(reloaded.hasPin())
        assertTrue(reloaded.verifyPin("2468"))
        assertFalse(reloaded.verifyPin("0000"))
    }

    @Test
    fun clearPinRemovesHashAndDisablesRequirePin() {
        val prefs = FakePrefs()
        val store = PrivacyStore(prefs)
        assertTrue(store.setPin("1357"))
        store.setRequirePin(true)
        assertTrue(store.hasPin())
        assertTrue(store.requirePin.value)

        store.clearPin()
        assertFalse(store.hasPin())
        assertFalse(store.hasPinFlow.value)
        assertFalse(store.requirePin.value)
        assertFalse(store.verifyPin("1357"))
        assertNull(prefs.getString("incognito_pin_hash", null))
        assertFalse(prefs.getBoolean("incognito_require_pin", false))
    }

    @Test
    fun corruptStoredHashIsNotTreatedAsAConfiguredPin() {
        val prefs = FakePrefs()
        val salt = Base64.getEncoder().withoutPadding().encodeToString(ByteArray(16) { 3 })
        val wrongHash = Base64.getEncoder().withoutPadding().encodeToString(ByteArray(32) { 4 })
        for (bad in listOf("garbage", "v1\$$salt", "v2\$$salt\$$wrongHash", "v1\$\$", "v1\$$salt\$!!!")) {
            prefs.edit().putString("incognito_pin_hash", bad).apply()
            assertFalse(PrivacyPolicy.isValidStoredPin(bad))
            val store = PrivacyStore(prefs)
            assertFalse("corrupt hash must count as no PIN: $bad", store.hasPin())
            assertFalse(store.hasPinFlow.value)
            assertFalse(store.verifyPin("1234"))
        }
        // A valid stored hash is recognized.
        val valid = PrivacyPolicy.hashPin("1234", PrivacyPolicy.generateSalt())
        assertTrue(PrivacyPolicy.isValidStoredPin(valid))
        prefs.edit().putString("incognito_pin_hash", valid).apply()
        assertTrue(PrivacyStore(prefs).hasPin())
    }

    @Test
    fun lockArmedPersistsAcrossProcessDeathAndClearsOnDisarm() {
        val prefs = FakePrefs()
        val store = PrivacyStore(prefs)
        assertFalse(store.isLockArmed)
        // Cannot arm without a PIN / requirePin.
        store.armLock()
        assertFalse(store.isLockArmed)

        assertTrue(store.setPin("1357"))
        store.armLock()
        assertFalse("requirePin off => not armed", store.isLockArmed)
        store.setRequirePin(true)
        assertFalse("enabling requirePin does not lock immediately", store.isLockArmed)

        store.enterIncognito()
        store.armLock()
        assertTrue(store.lockArmed.value)
        // A new process (same prefs) starts locked; incognito itself stays in-memory only.
        val relaunched = PrivacyStore(prefs)
        assertFalse(relaunched.isIncognito)
        assertTrue(relaunched.lockArmed.value)
        relaunched.disarmLock()
        assertFalse(relaunched.isLockArmed)
        assertFalse(PrivacyStore(prefs).isLockArmed)

        // Disabling PIN-on-return disarms, and clearPin removes everything.
        relaunched.armLock()
        assertTrue(relaunched.isLockArmed)
        relaunched.setRequirePin(false)
        assertFalse(relaunched.isLockArmed)
        relaunched.setRequirePin(true)
        relaunched.armLock()
        assertTrue(relaunched.isLockArmed)
        relaunched.clearPin()
        assertFalse(relaunched.isLockArmed)
        assertFalse(PrivacyStore(prefs).isLockArmed)
    }

    @Test
    fun corruptHashNeverArmsTheLockEvenIfPrefsFlagIsStale() {
        val prefs = FakePrefs()
        prefs.edit()
            .putString("incognito_pin_hash", "corrupt")
            .putBoolean("incognito_require_pin", true)
            .putBoolean("incognito_lock_armed", true)
            .apply()
        val store = PrivacyStore(prefs)
        assertFalse(store.hasPin())
        assertFalse(store.isLockArmed)
    }
}
