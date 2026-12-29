package com.mangalume.reader

import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.util.Locale
import kotlin.math.roundToLong

/** SharedPreferences key holding the persisted runtime health map (JSON). */
const val SOURCE_HEALTH_KEY: String = "source_health_v1"

/**
 * Upgrades a health entry persisted by v0.3.0/0.3.1, where timeouts were recorded as hard failures with the
 * error text "timeout" (coordinator) or the bridge's "источник не ответил вовремя" message. Those entries could
 * leave most of the RU sources hidden for 10 minutes (or until a manual reset) after one flaky ALL-scope search.
 * A timeout-only hard failure is converted into the equivalent soft timeout streak ([SourceHealthInfo.timeouts],
 * capped below [SourceHealthStore.TIMEOUT_THRESHOLD]) and its cooldown is cleared; real hard errors (403, DNS,
 * HTTP 5xx, parse errors) are left untouched. Idempotent: new-format entries (timeouts/lastTimeoutAt set) and
 * entries already migrated are returned unchanged.
 */
internal fun migrateLegacyTimeoutFailure(info: SourceHealthInfo): SourceHealthInfo {
    if (info.failures <= 0 || info.timeouts != 0 || info.lastTimeoutAt != 0L) return info
    val error = info.lastError?.lowercase(Locale.ROOT) ?: return info
    val isTimeout = error == "timeout" || "timeout" in error || "timed out" in error ||
        "не ответил вовремя" in error || "таймаут" in error
    if (!isTimeout) return info
    return info.copy(
        failures = 0,
        timeouts = info.failures.coerceAtMost(SourceHealthStore.TIMEOUT_THRESHOLD - 1),
        lastError = SourceHealthStore.DEFAULT_TIMEOUT_ERROR,
        lastTimeoutAt = info.lastFailAt,
        cooldownUntil = 0L,
    )
}

/**
 * Runtime health of one source.
 *
 * [verified] comes from the bundled audit ([VerifiedSources]) or from runtime evidence; [failures] counts
 * consecutive hard failures (reset to 0 by a success); a second consecutive failure puts the source into a
 * [cooldownUntil] cooldown so background searches stop hammering it.
 *
 * [timeouts] counts consecutive *soft* timeouts (per-source search timeout / HTTP timeout) separately from hard
 * failures: a single search under load must not hide healthy sources. [SourceHealthStore.TIMEOUT_THRESHOLD]
 * consecutive timeouts arm a shorter [SourceHealthStore.TIMEOUT_COOLDOWN_MS] cooldown via [cooldownUntil] (so the
 * UI and `isHealthy` agree) and reset the streak; [failures] stays untouched and a success clears everything.
 * Both fields and [lastTimeoutAt] have defaults, so `source_health_v1` JSON written by older versions still loads.
 */
@Serializable
data class SourceHealthInfo(
    val verified: Boolean = false,
    val failures: Int = 0,
    val successes: Int = 0,
    val lastError: String? = null,
    val lastOkAt: Long = 0L,
    val lastFailAt: Long = 0L,
    val avgLatencyMs: Long = 0L,
    val cooldownUntil: Long = 0L,
    val timeouts: Int = 0,
    val lastTimeoutAt: Long = 0L,
)

/**
 * Persisted per-source health tracker used by search and by source selection.
 *
 * Audit-verified sources ([VerifiedSources.OK_SOURCE_IDS]) start healthy; unverified sources are excluded
 * from bulk enabling / "all" searches until they prove themselves with a successful live search.
 * All mutations are thread-safe and persisted asynchronously via [SharedPreferences.apply].
 */
class SourceHealthStore(
    private val prefs: SharedPreferences,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val lock = Any()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val serializer = MapSerializer(String.serializer(), SourceHealthInfo.serializer())

    private val _health = MutableStateFlow(loadInitial())
    val health: StateFlow<Map<String, SourceHealthInfo>> = _health.asStateFlow()

    /** Current info for [sourceId], or null when the source was never tracked (unverified and untouched). */
    fun info(sourceId: String): SourceHealthInfo? = _health.value[sourceId]

    /**
     * Records a successful search/response: resets consecutive failures and cooldown, updates latency with a
     * 0.7/0.3 moving average and marks the source as having live evidence.
     */
    fun recordSuccess(sourceId: String, latencyMs: Long) {
        if (sourceId.isBlank()) return
        val now = clock()
        synchronized(lock) {
            val current = _health.value
            val knownVerified = sourceId in VerifiedSources.OK_SOURCE_IDS
            val old = current[sourceId] ?: SourceHealthInfo(verified = knownVerified)
            val sample = latencyMs.coerceAtLeast(0L)
            val avg = if (old.avgLatencyMs <= 0L) sample
            else (old.avgLatencyMs * 0.7 + sample * 0.3).roundToLong().coerceAtLeast(0L)
            val updated = old.copy(
                verified = old.verified || knownVerified,
                failures = 0,
                successes = old.successes + 1,
                lastError = null,
                lastOkAt = now,
                avgLatencyMs = avg,
                cooldownUntil = 0L,
                timeouts = 0,
            )
            commit(current + (sourceId to updated))
        }
    }

    /**
     * Records a failed search/response (hard failure: DNS, connection, HTTP error, parse error). Two consecutive
     * failures start a [COOLDOWN_MS] cooldown; the error text is trimmed and capped at 160 characters.
     * Soft timeouts use [recordTimeout] instead.
     */
    fun recordFailure(sourceId: String, error: String?, latencyMs: Long) {
        if (sourceId.isBlank()) return
        val now = clock()
        synchronized(lock) {
            val current = _health.value
            val knownVerified = sourceId in VerifiedSources.OK_SOURCE_IDS
            val old = current[sourceId] ?: SourceHealthInfo(verified = knownVerified)
            val failures = old.failures + 1
            val sample = latencyMs.coerceAtLeast(0L)
            val cleanError = error?.trim()?.takeIf { it.isNotEmpty() }?.take(ERROR_MAX_CHARS)
            val updated = old.copy(
                verified = old.verified || knownVerified,
                failures = failures,
                lastError = cleanError,
                lastFailAt = now,
                avgLatencyMs = if (old.avgLatencyMs <= 0L) sample else old.avgLatencyMs,
                // Keep an active cooldown (e.g. a timeout cooldown); one hard failure does not clear it.
                cooldownUntil = if (failures >= FAILURE_THRESHOLD) now + COOLDOWN_MS else old.cooldownUntil,
            )
            commit(current + (sourceId to updated))
        }
    }

    /**
     * Records a soft per-source timeout (coordinator's per-source timeout or an HTTP timeout reported as
     * "источник не ответил вовремя").
     *
     * Timeouts under load are NOT counted as hard [SourceHealthInfo.failures]: one flaky search on a loaded
     * emulator/network must not hide a dozen healthy sources for [COOLDOWN_MS]. Instead [TIMEOUT_THRESHOLD]
     * consecutive timeouts arm a shorter [TIMEOUT_COOLDOWN_MS] cooldown (expressed through [cooldownUntil] so
     * the UI and [isHealthy] stay consistent) and reset the streak. `failures` stays untouched, so once the
     * timeout cooldown expires the source is searchable again without a manual reset. A success clears the
     * streak. [latencyMs] is accepted for call-site symmetry but not folded into the latency estimate.
     */
    @Suppress("UNUSED_PARAMETER")
    fun recordTimeout(sourceId: String, latencyMs: Long = 0L, error: String? = DEFAULT_TIMEOUT_ERROR) {
        if (sourceId.isBlank()) return
        val now = clock()
        synchronized(lock) {
            val current = _health.value
            val knownVerified = sourceId in VerifiedSources.OK_SOURCE_IDS
            val old = current[sourceId] ?: SourceHealthInfo(verified = knownVerified)
            val streak = old.timeouts + 1
            val reached = streak >= TIMEOUT_THRESHOLD
            val cleanError = (error?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_TIMEOUT_ERROR).take(ERROR_MAX_CHARS)
            val updated = old.copy(
                verified = old.verified || knownVerified,
                timeouts = if (reached) 0 else streak,
                lastError = cleanError,
                lastTimeoutAt = now,
                cooldownUntil = if (reached) now + TIMEOUT_COOLDOWN_MS else old.cooldownUntil,
            )
            commit(current + (sourceId to updated))
        }
    }

    /**
     * A source is healthy when it is audit-verified (or has live successes), is not currently in cooldown
     * (hard or timeout) and is not permanently disqualified. Two consecutive hard failures arm a
     * [COOLDOWN_MS] cooldown; once that cooldown expires the source becomes eligible again automatically
     * (the next failure re-arms the cooldown, a success clears the streak). Unverified sources without live
     * successes are never healthy. Soft timeouts below [TIMEOUT_THRESHOLD] do not affect health.
     */
    fun isHealthy(sourceId: String, now: Long = clock()): Boolean {
        val info = _health.value[sourceId] ?: return false
        if (info.cooldownUntil > now) return false
        // failures >= 2 with no cooldown timestamp at all (corrupt/legacy record) stays blocked.
        if (info.failures >= FAILURE_THRESHOLD && info.cooldownUntil <= 0L) return false
        return info.verified || info.successes > 0
    }

    /** Same rule as [isHealthy]; used by search fan-out to decide whether a source may be searched. */
    fun isSearchable(sourceId: String, now: Long = clock()): Boolean = isHealthy(sourceId, now)

    /** Clears runtime stats for one source: verified ids return to the clean audit seed, others are removed. */
    fun resetSource(sourceId: String) {
        if (sourceId.isBlank()) return
        synchronized(lock) {
            val current = _health.value
            val updated = if (sourceId in VerifiedSources.OK_SOURCE_IDS) {
                current + (sourceId to SEED_VERIFIED)
            } else {
                current - sourceId
            }
            commit(updated)
        }
    }

    /** Restores the clean audit seed (verified sources healthy, no runtime stats). */
    fun resetAll() {
        synchronized(lock) {
            _health.value = seedMap()
            try {
                prefs.edit().remove(SOURCE_HEALTH_KEY).apply()
            } catch (_: Throwable) {
            }
        }
    }

    // --------------------------------------------------------------- internals

    private fun seedMap(): Map<String, SourceHealthInfo> =
        VerifiedSources.OK_SOURCE_IDS.associateWith { SEED_VERIFIED }

    private fun loadInitial(): Map<String, SourceHealthInfo> {
        val seed = seedMap()
        val stored = loadStored()
        if (stored.isEmpty()) return seed
        val merged = HashMap<String, SourceHealthInfo>(seed.size + stored.size)
        merged.putAll(seed)
        for ((id, storedInfo) in stored) {
            // Legacy timeout-only hard failures become soft timeouts; stored runtime stats win; audit
            // verification is never lost for verified ids.
            val info = migrateLegacyTimeoutFailure(storedInfo)
            merged[id] = if (id in VerifiedSources.OK_SOURCE_IDS) info.copy(verified = true) else info
        }
        return merged
    }

    private fun loadStored(): Map<String, SourceHealthInfo> {
        val raw = try {
            prefs.getString(SOURCE_HEALTH_KEY, null)
        } catch (_: Throwable) {
            null
        }
        if (raw.isNullOrBlank()) return emptyMap()
        return try {
            json.decodeFromString(serializer, raw)
        } catch (_: Throwable) {
            emptyMap()
        }
    }

    private fun commit(updated: Map<String, SourceHealthInfo>) {
        _health.value = updated
        val runtime = toPersisted(updated)
        try {
            if (runtime.isEmpty()) {
                prefs.edit().remove(SOURCE_HEALTH_KEY).apply()
            } else {
                prefs.edit().putString(SOURCE_HEALTH_KEY, json.encodeToString(serializer, runtime)).apply()
            }
        } catch (_: Throwable) {
        }
    }

    /** Only sources with runtime deviations are written; the verified seed is deterministic. */
    private fun toPersisted(map: Map<String, SourceHealthInfo>): Map<String, SourceHealthInfo> {
        val out = HashMap<String, SourceHealthInfo>()
        for ((id, info) in map) {
            if (id in VerifiedSources.OK_SOURCE_IDS) {
                if (info != SEED_VERIFIED) out[id] = info
            } else if (info != UNVERIFIED_EMPTY) {
                out[id] = info
            }
        }
        return out
    }

    companion object {
        const val SOURCE_HEALTH_KEY: String = "source_health_v1"
        const val FAILURE_THRESHOLD: Int = 2
        const val COOLDOWN_MS: Long = 10 * 60_000L

        /** Consecutive soft timeouts needed to arm a [TIMEOUT_COOLDOWN_MS] cooldown. */
        const val TIMEOUT_THRESHOLD: Int = 3

        /** Shorter cooldown for repeated timeouts; expires on its own because `failures` stays below threshold. */
        const val TIMEOUT_COOLDOWN_MS: Long = 5 * 60_000L
        const val ERROR_MAX_CHARS: Int = 160
        const val DEFAULT_TIMEOUT_ERROR: String = "timeout"

        private val SEED_VERIFIED = SourceHealthInfo(verified = true)
        private val UNVERIFIED_EMPTY = SourceHealthInfo()
    }
}
