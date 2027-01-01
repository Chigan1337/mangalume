package com.mangalume.reader.privacy

import android.content.SharedPreferences
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/*
 * «Инкогнито 18+» — temporary private mode.
 *
 * Incognito is strictly a privacy mode: it never changes the 18+ setting or the visible content rules
 * (when 18+ mode is OFF adult content stays hidden exactly as before).
 *
 * Everything user-activity related is gated by [PrivacyPolicy] while incognito is active:
 *  - reading progress + read marks (core.historyUpdate / core.readSet / core.readMarkAll) are skipped;
 *  - library + shelf mutations are rejected (UI stays unchanged);
 *  - saved searches, recent searches (SharedPreferences "recent_searches") are not written;
 *  - new downloads are not started;
 *  - AI search does not record history / adult marks / plan cache entries.
 *
 * The incognito flag itself is in-memory only ([PrivacyStore.incognito]): it ends when the app process dies.
 * The three persisted preferences below configure the mode (cover blur, PIN request, PIN hash).
 */

/** SharedPreferences keys owned by privacy mode (file "mangalume_prefs"). */
const val KEY_INCOGNITO_BLUR_COVERS = "incognito_blur_covers"
const val KEY_INCOGNITO_REQUIRE_PIN = "incognito_require_pin"
const val KEY_INCOGNITO_PIN_HASH = "incognito_pin_hash"
const val KEY_INCOGNITO_LOCK_ARMED = "incognito_lock_armed"

/**
 * Pure privacy rules + JVM-testable PIN hashing. No Android runtime dependencies are touched here,
 * so every helper runs in plain JUnit tests.
 */
object PrivacyPolicy {
    const val PIN_LENGTH: Int = 4
    const val PIN_HASH_VERSION: String = "v1"
    const val PIN_HASH_ITERATIONS: Int = 100_000
    const val PIN_SALT_BYTES: Int = 16
    const val PIN_HASH_BITS: Int = 256
    const val COVER_BLUR_RADIUS_DP: Int = 14

    // ------------------------------------------------------------ persistence gates

    /** Reading progress / history rows (`historyUpdate`, `history` list). */
    fun shouldPersistProgress(incognito: Boolean): Boolean = !incognito

    /** Chapter read marks (`readSet`, `readMarkAll`). */
    fun shouldPersistReadMarks(incognito: Boolean): Boolean = !incognito

    /** Library rows + shelves (`libraryAdd`, `libraryRemove`, `category*`, `libraryMigrate`). */
    fun shouldPersistLibrary(incognito: Boolean): Boolean = !incognito

    /** Recent searches (prefs `recent_searches`). */
    fun shouldPersistSearch(incognito: Boolean): Boolean = !incognito

    /** Saved searches (`savedSave`, `savedDelete`). */
    fun shouldPersistSavedSearches(incognito: Boolean): Boolean = !incognito

    /** AI search history + adult history marks (`recordHistory`, `AiAdultHistory.markAdult`). */
    fun shouldPersistAiHistory(incognito: Boolean): Boolean = !incognito

    /** AI plan cache (in-memory planMemory + prefs `AiPlanCache.put`). */
    fun shouldPersistAiPlanCache(incognito: Boolean): Boolean = !incognito

    /** New download starts (`enqueue`, `retry`). */
    fun shouldPersistDownloads(incognito: Boolean): Boolean = !incognito

    // ------------------------------------------------------------ UI / window rules

    /** Covers are blurred only while incognito is active AND the user enabled cover blur. */
    fun shouldBlurCovers(incognito: Boolean, blurCoversEnabled: Boolean): Boolean = incognito && blurCoversEnabled

    /** FLAG_SECURE is applied while incognito is active or the PIN lock overlay is shown. */
    fun shouldBlockScreenshots(incognito: Boolean, lockActive: Boolean): Boolean = incognito || lockActive

    /** PIN lock engages on ON_STOP only when the request is enabled and a PIN hash is actually stored. */
    fun shouldLockOnBackground(requirePin: Boolean, hasPin: Boolean): Boolean = requirePin && hasPin

    // ------------------------------------------------------------ PIN validation / hashing

    /** Valid PIN = exactly 4 ASCII digits. */
    fun isValidPin(pin: String): Boolean = pin.length == PIN_LENGTH && pin.all { it in '0'..'9' }

    fun generateSalt(random: SecureRandom = SecureRandom()): ByteArray {
        val salt = ByteArray(PIN_SALT_BYTES)
        random.nextBytes(salt)
        return salt
    }

    /**
     * Hashes [pin] with PBKDF2-HMAC-SHA256 (100 000 iterations, 256-bit key) and [salt].
     * Returns the stored format `v1$<saltB64>$<hashB64>` (standard Base64 without padding).
     */
    fun hashPin(pin: String, salt: ByteArray, iterations: Int = PIN_HASH_ITERATIONS): String {
        val hash = deriveKey(pin, salt, iterations)
        return buildString {
            append(PIN_HASH_VERSION)
            append('$')
            append(encode(salt))
            append('$')
            append(encode(hash))
        }
    }

    /**
     * Verifies [pin] against a stored `v1$<saltB64>$<hashB64>` value. Any malformed stored value,
     * wrong version, wrong PIN or non-4-digit PIN returns false (never throws).
     */
    fun verifyPin(pin: String, stored: String?): Boolean {
        if (!isValidPin(pin)) return false
        val (salt, expected) = parseStoredPin(stored) ?: return false
        val actual = deriveKey(pin, salt, PIN_HASH_ITERATIONS)
        return MessageDigest.isEqual(expected, actual)
    }

    /**
     * True only for a well-formed stored hash of our exact format (`v1$<salt>$<hash>` with a
     * [PIN_SALT_BYTES]-byte salt and a [PIN_HASH_BITS]/8-byte derived key). A corrupt or future-version
     * value is treated as "no PIN", so it can never enable a lock that no PIN can open.
     */
    fun isValidStoredPin(stored: String?): Boolean = parseStoredPin(stored) != null

    private fun parseStoredPin(stored: String?): Pair<ByteArray, ByteArray>? {
        if (stored.isNullOrBlank()) return null
        val parts = stored.split('$')
        if (parts.size != 3 || parts[0] != PIN_HASH_VERSION) return null
        val salt = decodeOrNull(parts[1]) ?: return null
        val expected = decodeOrNull(parts[2]) ?: return null
        if (salt.size != PIN_SALT_BYTES || expected.size != PIN_HASH_BITS / 8) return null
        return salt to expected
    }

    private fun deriveKey(pin: String, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, iterations, PIN_HASH_BITS)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    private fun encode(bytes: ByteArray): String =
        Base64.getEncoder().withoutPadding().encodeToString(bytes)

    private fun decodeOrNull(text: String): ByteArray? = try {
        if (text.isEmpty()) null else Base64.getDecoder().decode(text)
    } catch (_: IllegalArgumentException) {
        null
    }
}

/**
 * Session + persisted preferences for privacy mode.
 *
 * - [incognito] is in-memory only: it is NOT persisted and ends with the app process.
 * - Persisted prefs (`mangalume_prefs`): [KEY_INCOGNITO_BLUR_COVERS] (default true),
 *   [KEY_INCOGNITO_REQUIRE_PIN] (default false), [KEY_INCOGNITO_PIN_HASH] (default absent).
 */
class PrivacyStore(private val prefs: SharedPreferences) {
    private val _incognito = MutableStateFlow(false)
    val incognito: StateFlow<Boolean> = _incognito.asStateFlow()
    val isIncognito: Boolean get() = _incognito.value

    private val _blurCovers = MutableStateFlow(readBoolean(KEY_INCOGNITO_BLUR_COVERS, true))
    val blurCovers: StateFlow<Boolean> = _blurCovers.asStateFlow()

    private val _requirePin = MutableStateFlow(readBoolean(KEY_INCOGNITO_REQUIRE_PIN, false))
    val requirePin: StateFlow<Boolean> = _requirePin.asStateFlow()

    private val _hasPinFlow = MutableStateFlow(hasPin())
    /** Observable form of [hasPin] for Compose. */
    val hasPinFlow: StateFlow<Boolean> = _hasPinFlow.asStateFlow()

    /**
     * Persisted "lock armed" flag: set when the app goes to background with PIN-on-return active, cleared
     * on successful unlock / PIN removal. Survives process death and recents-swipe so a fresh launch after
     * backgrounding still asks for the PIN; it is never set on a normal foreground launch.
     */
    private val _lockArmed = MutableStateFlow(readLockArmed())
    val lockArmed: StateFlow<Boolean> = _lockArmed.asStateFlow()
    val isLockArmed: Boolean get() = _lockArmed.value

    // ------------------------------------------------------------ incognito session (in-memory)

    fun enterIncognito() {
        _incognito.value = true
    }

    fun exitIncognito() {
        _incognito.value = false
    }

    // ------------------------------------------------------------ persisted settings

    fun setBlurCovers(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_INCOGNITO_BLUR_COVERS, enabled).apply()
        _blurCovers.value = enabled
    }

    fun setRequirePin(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_INCOGNITO_REQUIRE_PIN, enabled).apply()
        _requirePin.value = enabled
        if (!enabled) disarmLock()
    }

    // ------------------------------------------------------------ lock armed (persisted)

    /** Arms the PIN gate (called on ON_STOP); no-op unless PIN-on-return is active with a valid PIN. */
    fun armLock() {
        if (!PrivacyPolicy.shouldLockOnBackground(_requirePin.value, hasPin())) return
        prefs.edit().putBoolean(KEY_INCOGNITO_LOCK_ARMED, true).apply()
        _lockArmed.value = true
    }

    /** Clears a pending lock (successful PIN entry, PIN removed, PIN requirement disabled). */
    fun disarmLock() {
        if (_lockArmed.value) {
            prefs.edit().putBoolean(KEY_INCOGNITO_LOCK_ARMED, false).apply()
            _lockArmed.value = false
        } else {
            runCatching { prefs.edit().putBoolean(KEY_INCOGNITO_LOCK_ARMED, false).apply() }
        }
    }

    private fun readLockArmed(): Boolean =
        readBoolean(KEY_INCOGNITO_LOCK_ARMED, false) &&
            PrivacyPolicy.shouldLockOnBackground(readBoolean(KEY_INCOGNITO_REQUIRE_PIN, false), hasPin())

    // ------------------------------------------------------------ PIN

    fun hasPin(): Boolean {
        val stored = runCatching { prefs.getString(KEY_INCOGNITO_PIN_HASH, null) }.getOrNull()
        return PrivacyPolicy.isValidStoredPin(stored)
    }

    /**
     * Validates and stores a new PIN (4 digits). Returns false without writing anything when [pin]
     * is not exactly 4 digits.
     */
    fun setPin(pin: String): Boolean {
        if (!PrivacyPolicy.isValidPin(pin)) return false
        val salt = PrivacyPolicy.generateSalt()
        val stored = PrivacyPolicy.hashPin(pin, salt)
        prefs.edit().putString(KEY_INCOGNITO_PIN_HASH, stored).apply()
        _hasPinFlow.value = true
        return true
    }

    fun verifyPin(pin: String): Boolean {
        val stored = runCatching { prefs.getString(KEY_INCOGNITO_PIN_HASH, null) }.getOrNull()
        return PrivacyPolicy.verifyPin(pin, stored)
    }

    /** Removes the PIN hash and turns off "require PIN on return" so no dangling setting remains. */
    fun clearPin() {
        prefs.edit()
            .remove(KEY_INCOGNITO_PIN_HASH)
            .putBoolean(KEY_INCOGNITO_REQUIRE_PIN, false)
            .putBoolean(KEY_INCOGNITO_LOCK_ARMED, false)
            .apply()
        _hasPinFlow.value = false
        _requirePin.value = false
        _lockArmed.value = false
    }

    private fun readBoolean(key: String, default: Boolean): Boolean =
        runCatching { prefs.getBoolean(key, default) }.getOrDefault(default)
}
