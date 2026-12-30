package com.mangalume.reader

import android.content.SharedPreferences
import com.mangalume.reader.data.friendlyMessage
import com.mangalume.reader.sources.SourceDto
import com.mangalume.reader.sources.SourcesFacade
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Locale

data class SourcesUiState(
    val loaded: Boolean = false,
    val loading: Boolean = false,
    val sources: List<SourceDto> = emptyList(), // non-broken only, adult included
    val brokenCount: Int = 0,
    val enabledIds: Set<String> = emptySet(),
    val pinnedIds: Set<String> = emptySet(),
    val error: String? = null,
)

fun SourcesUiState.visibleSources(adultEnabled: Boolean): List<SourceDto> =
    if (adultEnabled) sources else sources.filter { !it.isAdult }

fun SourcesUiState.enabledVisible(adultEnabled: Boolean): List<SourceDto> =
    visibleSources(adultEnabled).filter { it.id in enabledIds }

fun SourcesUiState.pinnedVisible(adultEnabled: Boolean): List<SourceDto> =
    enabledVisible(adultEnabled).filter { it.id in pinnedIds }

fun SourcesUiState.isAdultSource(sourceId: String): Boolean =
    sources.firstOrNull { it.id == sourceId }?.isAdult == true

// -------------------------------------------------------------------------------------------------
// Language model (pure helpers; no Android dependencies, covered by SourceLanguageTest)
// -------------------------------------------------------------------------------------------------

/** Bucket for parser locales that are empty or not one of the selectable language codes. */
const val LANGUAGE_OTHER: String = "other"

/** Ordered language filter codes offered by the UI. "other" covers empty/unknown locales (and mixed catalogs). */
val SELECTABLE_LANGUAGES: List<String> = listOf(
    "ru", "en", "ja", "ko", "zh", "es", "pt", "fr", "id", "tr", "ar", LANGUAGE_OTHER,
)

private val LANGUAGE_LABELS: Map<String, String> = mapOf(
    "ru" to "Русский",
    "en" to "English",
    "ja" to "日本語",
    "ko" to "한국어",
    "zh" to "中文",
    "es" to "Español",
    "pt" to "Português",
    "fr" to "Français",
    "id" to "Indonesia",
    "tr" to "Türkçe",
    "ar" to "العربية",
    LANGUAGE_OTHER to "Другие",
)

/**
 * Base language bucket of a raw parser locale: "ru-RU" -> "ru", "pt-BR" -> "pt", "zh-Hans" -> "zh".
 * Empty/blank locales and bases outside [SELECTABLE_LANGUAGES] (e.g. "uk", "vi", "und") become [LANGUAGE_OTHER],
 * so the result is always one of [SELECTABLE_LANGUAGES] and compares directly with the language filter.
 */
fun languageCodeOf(rawLocale: String?): String {
    val raw = rawLocale?.trim()?.lowercase(Locale.ROOT).orEmpty()
    if (raw.isEmpty()) return LANGUAGE_OTHER
    val base = raw.substringBefore('-').substringBefore('_').trim()
    if (base.isEmpty()) return LANGUAGE_OTHER
    return if (base in SELECTABLE_LANGUAGES && base != LANGUAGE_OTHER) base else LANGUAGE_OTHER
}

/** Language bucket of this source, always one of [SELECTABLE_LANGUAGES]. */
fun SourceDto.languageCode(): String = languageCodeOf(locale)

/** Human-readable label for a language code; raw locales like "ru-RU" are normalized first, unknown -> "Другие". */
fun languageLabel(code: String): String = LANGUAGE_LABELS[languageCodeOf(code)] ?: LANGUAGE_LABELS.getValue(LANGUAGE_OTHER)

/** Normalizes a persisted/UI language filter: null, blank or "all" -> null (all languages), otherwise a selectable code. */
fun normalizeLanguageFilter(raw: String?): String? {
    val trimmed = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
    if (trimmed.isEmpty() || trimmed == "all") return null
    return languageCodeOf(trimmed)
}

/**
 * Local source preferences + the catalog of available parsers from the bridge.
 * Broken parsers are hidden. Adult sources are hidden until the user opts in.
 */
class SourceRepository(
    private val facade: SourcesFacade,
    val prefs: SharedPreferences,
    /** Shared health tracker; defaults to a store backed by the same preferences. */
    val healthStore: SourceHealthStore = SourceHealthStore(prefs),
) {
    private val loadMutex = Mutex()

    private val _state = MutableStateFlow(SourcesUiState())
    val state: StateFlow<SourcesUiState> = _state.asStateFlow()

    val onboardingDone = MutableStateFlow(prefs.getBoolean(KEY_ONBOARDING, false))
    val adultEnabled = MutableStateFlow(prefs.getBoolean(KEY_ADULT, false))
    val amoled = MutableStateFlow(prefs.getBoolean(KEY_AMOLED, false))
    val defaultScopeAll = MutableStateFlow(prefs.getBoolean(KEY_DEFAULT_SCOPE, false))

    /**
     * Selected language scope: null = all languages, otherwise one of [SELECTABLE_LANGUAGES]
     * ("ru" = Russian only, "en" = English only, ..., "other" = sources with empty/unknown locale).
     * Persisted under [KEY_LANGUAGE_FILTER]; "Включить все" ([enableAll]) and [enableLanguage] respect it.
     */
    val languageFilter = MutableStateFlow(normalizeLanguageFilter(prefs.getString(KEY_LANGUAGE_FILTER, null)))

    suspend fun load() {
        loadMutex.withLock {
            val current = _state.value
            if (current.loaded || current.loading) return
            _state.update { it.copy(loading = true, error = null) }
            try {
                val all = withContext(Dispatchers.IO) { facade.listSources() }
                val nonBroken = all.filter { !it.isBroken }.distinctBy { it.id }
                val brokenCount = all.count { it.isBroken }
                val validIds = nonBroken.map { it.id }.toSet()

                var enabled = prefs.getStringSet(KEY_ENABLED, emptySet()).orEmpty().filter { it in validIds }.toSet()
                var pinned = prefs.getStringSet(KEY_PINNED, emptySet()).orEmpty().filter { it in enabled }.toSet()
                val defaultsDone = prefs.getBoolean(KEY_DEFAULTS_DONE, false)
                val defaultsVersion = prefs.getInt(KEY_DEFAULTS_VERSION, 0)
                if (!defaultsDone) {
                    if (enabled.isEmpty()) {
                        val curated = curatedDefaults(nonBroken)
                        enabled = curated.map { it.id }.toSet()
                        pinned = pinnedDefaults(curated).map { it.id }.toSet()
                        persistIds(enabled, pinned)
                    }
                    prefs.edit()
                        .putBoolean(KEY_DEFAULTS_DONE, true)
                        .putInt(KEY_DEFAULTS_VERSION, DEFAULTS_VERSION)
                        .apply()
                } else if (defaultsVersion < DEFAULTS_VERSION) {
                    // One-time migration to the current curated defaults: re-seed only when the stored selection is
                    // still untouched earlier default state (empty, the old English-first ids, or any earlier
                    // curated set: v0.2.0 12 sources, v0.3.x 18 RU+global sources, v0.4.0-v0.6.0 20 sources
                    // including YAOILIB). Manual choices are untouched.
                    val legacyIds = OLD_DEFAULT_SOURCE_IDS.toSet()
                    val v2CuratedIds = (
                        DEFAULT_RU_SOURCE_IDS + V3_CURATED_EXTRA_RU_SOURCE_IDS +
                            DEFAULT_SOURCE_IDS.take(CURATED_GLOBAL_COUNT)
                        ).toSet()
                    // Untouched v0.4.0-v0.6.0 curated set = v2 ids + YAOILIB (v0.7.0 adds YAOICHAN on top).
                    val v4CuratedIds = v2CuratedIds + "YAOILIB"
                    val untouchedLegacy = enabled.isEmpty() ||
                        enabled.all { it in legacyIds || it in v2CuratedIds || it in v4CuratedIds }
                    if (untouchedLegacy) {
                        val curated = curatedDefaults(nonBroken)
                        if (curated.isNotEmpty()) {
                            enabled = curated.map { it.id }.toSet()
                            pinned = pinnedDefaults(curated).map { it.id }.toSet()
                            persistIds(enabled, pinned)
                        }
                    }
                    prefs.edit().putInt(KEY_DEFAULTS_VERSION, DEFAULTS_VERSION).apply()
                }
                _state.update {
                    it.copy(
                        loaded = true,
                        loading = false,
                        sources = nonBroken,
                        brokenCount = brokenCount,
                        enabledIds = enabled,
                        pinnedIds = pinned,
                        error = null,
                    )
                }
                ensureAdultDefaults()
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                _state.update { it.copy(loading = false, loaded = false, error = t.friendlyMessage()) }
            }
        }
    }

    suspend fun reload() {
        _state.update { it.copy(loaded = false) }
        load()
    }

    // ------------------------------------------------------------- mutations

    fun setOnboardingDone() {
        prefs.edit().putBoolean(KEY_ONBOARDING, true).apply()
        onboardingDone.value = true
    }

    fun setAmoled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AMOLED, enabled).apply()
        amoled.value = enabled
    }

    /**
     * Normalizes and persists the language filter: null, blank or "all" selects all languages; anything else is
     * mapped through [languageCodeOf] ("ru-RU" -> "ru", unknown -> "other"). Does not change the enabled set by itself;
     * combine with [enableAll] / [enableLanguage] to bulk-enable sources of the selected language.
     */
    fun setLanguageFilter(code: String?) {
        val normalized = normalizeLanguageFilter(code)
        prefs.edit().putString(KEY_LANGUAGE_FILTER, normalized).apply()
        languageFilter.value = normalized
    }

    fun setAdultEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_ADULT, enabled).apply()
        adultEnabled.value = enabled
        if (enabled) ensureAdultDefaults()
    }

    /**
     * One-time 18+ defaults seeding plus the versioned migration of legacy adult defaults.
     *
     * Persisted prefs:
     *  - [KEY_ADULT_DEFAULTS_SEEDED]: set to true once seeding was evaluated — whether defaults were added or
     *    deliberately skipped (an adult source was already enabled, or no default is available). After that,
     *    disabling all 18+ sources / «Отключить все» and restarting or reloading never re-adds them, even while
     *    18+ mode stays on or is toggled off and on again.
     *  - [KEY_ADULT_DEFAULTS_VERSION]: version of the adult-defaults set; current is [ADULT_DEFAULTS_VERSION]
     *    (2). Version < 2 (legacy v0.4.0–v0.6.0 installs, with or without the seeded flag) is migrated once:
     *    if the enabled adult ids are a non-empty subset of [OLD_ADULT_DEFAULT_IDS] and HENCHAN is not enabled,
     *    HENCHAN (the v0.7.0 verified Russian 18+ source) is added — and pinned when any old adult source was
     *    pinned, keeping existing pins. Manual adult selections (any enabled adult outside the old set) are left
     *    untouched. The version is always written afterwards so the migration runs only once.
     */
    private fun ensureAdultDefaults() {
        if (!adultEnabled.value) return
        val s = _state.value
        if (!s.loaded) return
        val seeded = prefs.getBoolean(KEY_ADULT_DEFAULTS_SEEDED, false)
        val version = prefs.getInt(KEY_ADULT_DEFAULTS_VERSION, 0)
        if (!seeded) {
            val hasAdultEnabled = s.enabledIds.any { id -> s.sources.firstOrNull { it.id == id }?.isAdult == true }
            if (!hasAdultEnabled) {
                seedAdultDefaults(s)
            } else if (version < ADULT_DEFAULTS_VERSION) {
                // Legacy v0.4.0–v0.6.0 install without the seeded flag: adult defaults are already enabled, so
                // only run the versioned HENCHAN migration (manual adult selections are untouched).
                migrateLegacyAdultDefaults(s)
            }
            prefs.edit()
                .putBoolean(KEY_ADULT_DEFAULTS_SEEDED, true)
                .putInt(KEY_ADULT_DEFAULTS_VERSION, ADULT_DEFAULTS_VERSION)
                .apply()
        } else if (version < ADULT_DEFAULTS_VERSION) {
            migrateLegacyAdultDefaults(s)
            prefs.edit().putInt(KEY_ADULT_DEFAULTS_VERSION, ADULT_DEFAULTS_VERSION).apply()
        }
    }

    /**
     * First-time 18+ seeding: adds verified 18+ defaults for the current language filter (no filter ->
     * [DEFAULT_ADULT_IDS], a filter -> [DEFAULT_ADULT_IDS_BY_LANGUAGE] or the matching subset of the global list)
     * and pins the first four of them.
     */
    private fun seedAdultDefaults(s: SourcesUiState) {
        val lang = languageFilter.value
        val candidateIds = if (lang == null) {
            DEFAULT_ADULT_IDS
        } else {
            DEFAULT_ADULT_IDS_BY_LANGUAGE[lang] ?: DEFAULT_ADULT_IDS.filter { id ->
                s.sources.firstOrNull { it.id == id }?.languageCode() == lang
            }
        }
        val defaults = candidateIds.mapNotNull { id ->
            s.sources.firstOrNull { it.id == id && it.isAdult && !it.isBroken }
        }
        if (defaults.isEmpty()) return
        val newEnabled = s.enabledIds + defaults.map { it.id }
        val newPinned = s.pinnedIds + defaults.take(4).map { it.id }
        persistIds(newEnabled, newPinned)
        _state.update { it.copy(enabledIds = newEnabled, pinnedIds = newPinned) }
    }

    /**
     * Adult-defaults migration to version 2 (v0.7.0 HENCHAN): adds HENCHAN only when the enabled adult ids are
     * still an untouched old-defaults subset ([OLD_ADULT_DEFAULT_IDS]) and HENCHAN is not enabled yet. HENCHAN is
     * pinned iff any old adult source was pinned, so it stays visible without dropping existing pins.
     */
    private fun migrateLegacyAdultDefaults(s: SourcesUiState) {
        val enabledAdultIds = s.enabledIds.filter { id -> s.sources.firstOrNull { it.id == id }?.isAdult == true }
        if (enabledAdultIds.isEmpty()) return
        if (enabledAdultIds.any { it !in OLD_ADULT_DEFAULT_IDS }) return
        if (HENCHAN_ID in s.enabledIds) return
        val henchan = s.sources.firstOrNull { it.id == HENCHAN_ID && it.isAdult && !it.isBroken } ?: return
        val newEnabled = s.enabledIds + henchan.id
        val newPinned = if (s.pinnedIds.any { it in OLD_ADULT_DEFAULT_IDS }) {
            s.pinnedIds + henchan.id
        } else {
            s.pinnedIds
        }
        persistIds(newEnabled, newPinned)
        _state.update { it.copy(enabledIds = newEnabled, pinnedIds = newPinned) }
    }

    fun setDefaultScopeAll(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_DEFAULT_SCOPE, enabled).apply()
        defaultScopeAll.value = enabled
    }

    fun setEnabled(id: String, enabled: Boolean) {
        val s = _state.value
        val newEnabled = if (enabled) s.enabledIds + id else s.enabledIds - id
        val newPinned = if (enabled) s.pinnedIds else s.pinnedIds - id
        persistIds(newEnabled, newPinned)
        _state.update { it.copy(enabledIds = newEnabled, pinnedIds = newPinned) }
    }

    fun togglePinned(id: String) {
        val s = _state.value
        if (id !in s.enabledIds) return
        val newPinned = if (id in s.pinnedIds) s.pinnedIds - id else s.pinnedIds + id
        persistIds(s.enabledIds, newPinned)
        _state.update { it.copy(pinnedIds = newPinned) }
    }

    /**
     * Enables every currently HEALTHY source (audit-verified or proven by live successes, fewer than 2
     * consecutive failures and not in cooldown) matching [languageFilter] (null = all languages) and 18+ mode.
     * Additive: previously enabled sources are kept, nothing is disabled. Unverified sources are excluded;
     * use [enableAllIncludingUnverified] for the legacy "enable everything" action.
     */
    fun enableAll() {
        val s = _state.value
        if (!s.loaded) return
        val lang = languageFilter.value
        val targets = s.sources
            .filter { (adultEnabled.value || !it.isAdult) && (lang == null || it.languageCode() == lang) }
            .filter { healthStore.isHealthy(it.id) }
            .map { it.id }
            .toSet()
        val newEnabled = s.enabledIds + targets
        val newPinned = s.pinnedIds.intersect(newEnabled)
        persistIds(newEnabled, newPinned)
        _state.update { it.copy(enabledIds = newEnabled, pinnedIds = newPinned) }
    }

    /**
     * Legacy "enable everything" behavior kept for advanced users: enables every non-broken source matching
     * [languageFilter] (adult ones only when 18+ is on), including sources without audit verification.
     * With 18+ off the targets are added to the current selection; with 18+ on the selection becomes exactly
     * the targets (the pre-v0.3.0 rule).
     */
    fun enableAllIncludingUnverified() {
        val s = _state.value
        if (!s.loaded) return
        val lang = languageFilter.value
        val targets = s.sources
            .filter { (adultEnabled.value || !it.isAdult) && (lang == null || it.languageCode() == lang) }
            .map { it.id }
            .toSet()
        // Always additive: enabling everything (even including unverified/problem sources) must never silently
        // disable sources of another language or sources the user enabled manually.
        val newEnabled = s.enabledIds + targets
        val newPinned = s.pinnedIds.intersect(newEnabled)
        persistIds(newEnabled, newPinned)
        _state.update { it.copy(enabledIds = newEnabled, pinnedIds = newPinned) }
    }

    /**
     * One-tap setup for a language: sets [languageFilter] to [code], enables the healthy sources of that
     * language (adult ones only when 18+ mode is on) and pins the verified defaults for that language when
     * there are any. Switching languages is additive, so sources enabled earlier are kept. Pass
     * [includeUnverified] = true to enable every matching non-broken source instead (legacy behavior).
     */
    fun enableLanguage(code: String, includeUnverified: Boolean = false) {
        val lang = normalizeLanguageFilter(code)
        setLanguageFilter(lang)
        val s = _state.value
        if (!s.loaded) return
        val targets = s.sources
            .filter { (lang == null || it.languageCode() == lang) && (adultEnabled.value || !it.isAdult) }
            .filter { includeUnverified || healthStore.isHealthy(it.id) }
            .map { it.id }
            .toSet()
        val newEnabled = s.enabledIds + targets
        val verifiedPins = if (lang == null) {
            emptyList()
        } else {
            verifiedDefaultsForLanguage(lang, s.sources).filter { it in newEnabled }
        }
        val newPinned = if (verifiedPins.isNotEmpty()) {
            verifiedPins.take(MAX_DEFAULT_PINNED).toSet()
        } else {
            s.pinnedIds.intersect(newEnabled)
        }
        persistIds(newEnabled, newPinned)
        _state.update { it.copy(enabledIds = newEnabled, pinnedIds = newPinned) }
    }

    fun disableAll() {
        persistIds(emptySet(), emptySet())
        _state.update { it.copy(enabledIds = emptySet(), pinnedIds = emptySet()) }
    }

    // --------------------------------------------------------------- helpers

    fun enabledCount(): Int = _state.value.enabledVisible(adultEnabled.value).size

    /** Enabled, visible sources that are currently healthy (the ones a "Все проверенные" search will target). */
    fun enabledHealthyCount(): Int =
        _state.value.enabledVisible(adultEnabled.value).count { healthStore.isHealthy(it.id) }

    fun pinnedCount(): Int = _state.value.pinnedVisible(adultEnabled.value).size

    fun isAdultSource(id: String): Boolean = _state.value.isAdultSource(id)

    /** Convenience wrapper around [SourceHealthStore.isHealthy]. */
    fun isHealthySource(id: String): Boolean = healthStore.isHealthy(id)

    private fun persistIds(enabled: Set<String>, pinned: Set<String>) {
        prefs.edit()
            .putStringSet(KEY_ENABLED, HashSet(enabled))
            .putStringSet(KEY_PINNED, HashSet(pinned))
            .apply()
    }

    private fun isPreferredLocale(locale: String): Boolean {
        val l = locale.lowercase(Locale.ROOT)
        return l.startsWith("ru") || l.startsWith("en")
    }

    private fun priorityScore(source: SourceDto): Int {
        val hay = (source.id + " " + source.name + " " + source.title).lowercase(Locale.ROOT)
        return if (PRIORITY_KEYWORDS.any { hay.contains(it) }) 0 else 1
    }

    /**
     * First-run selection, Russian-first: every audit-verified Russian source present in the catalogue
     * ([DEFAULT_RU_SOURCE_IDS] in priority order, then any other [VerifiedSources.OK_RU_SOURCE_IDS]),
     * followed by the two verified global catalogs MANGAPILL and FLAMECOMICS.
     */
    private fun curatedDefaults(sources: List<SourceDto>): List<SourceDto> {
        val nonAdult = sources.filter { !it.isAdult }
        if (nonAdult.isEmpty()) return emptyList()
        val byId = nonAdult.associateBy { it.id }
        // If a language was chosen before the first catalog load (onboarding / settings), seed that language.
        val requestedLang = languageFilter.value
        if (requestedLang != null && requestedLang != "ru") {
            val preferred = DEFAULT_SOURCE_IDS
                .filter { byId[it]?.languageCode() == requestedLang }
                .mapNotNull { byId[it] }
            val rest = nonAdult
                .filter { it.languageCode() == requestedLang && healthStore.isHealthy(it.id) }
                .sortedBy { it.id.lowercase(Locale.ROOT) }
            val langCurated = (preferred + rest).distinctBy { it.id }.take(MAX_DEFAULT_ENABLED)
            if (langCurated.isNotEmpty()) return langCurated
        }
        val ruVerified = DEFAULT_RU_SOURCE_IDS.mapNotNull { byId[it] }
        val extraRu = VerifiedSources.OK_RU_SOURCE_IDS
            .filter { it !in DEFAULT_RU_SOURCE_IDS }
            .mapNotNull { byId[it] }
            .sortedWith(compareBy<SourceDto>({ priorityScore(it) }, { it.id }))
        val globalVerified = DEFAULT_SOURCE_IDS.take(CURATED_GLOBAL_COUNT).mapNotNull { byId[it] }
        val verified = (ruVerified + extraRu + globalVerified).distinctBy { it.id }
        if (verified.size >= 4) return verified.take(MAX_DEFAULT_ENABLED)
        // Fallback for an unexpected parser revision: Russian-reading sources first, then priority keywords.
        val preferred = nonAdult.filter { it.languageCode() == "ru" || isPreferredLocale(it.locale) }
        val pool = if (preferred.isNotEmpty()) preferred else nonAdult
        val fallback = pool.sortedWith(
            compareBy<SourceDto>(
                { if (it.languageCode() == "ru") 0 else 1 },
                { priorityScore(it) },
                { it.name.lowercase(Locale.ROOT) },
            )
        ).take(MAX_DEFAULT_ENABLED)
        return (ruVerified + extraRu + globalVerified + fallback).distinctBy { it.id }.take(MAX_DEFAULT_ENABLED)
    }

    /** Curated pin mix ([DEFAULT_PINNED_IDS]), padded from the curated selection up to [MAX_DEFAULT_PINNED]. */
    private fun pinnedDefaults(curated: List<SourceDto>): List<SourceDto> {
        val byId = curated.associateBy { it.id }
        val explicit = DEFAULT_PINNED_IDS.mapNotNull { byId[it] }
        return (explicit + curated).distinctBy { it.id }.take(MAX_DEFAULT_PINNED)
    }

    /** Verified default ids for a language filter: the Russian list for "ru", the global list filtered by locale otherwise. */
    private fun verifiedDefaultsForLanguage(lang: String, sources: List<SourceDto>): List<String> = when (lang) {
        "ru" -> DEFAULT_RU_SOURCE_IDS
        else -> DEFAULT_SOURCE_IDS.filter { id ->
            val src = sources.firstOrNull { it.id == id }
            src != null && !src.isAdult && !src.isBroken && src.languageCode() == lang
        }
    }

    companion object {
        const val KEY_ONBOARDING = "onboarding_done"
        const val KEY_ADULT = "adult_enabled"
        const val KEY_AMOLED = "amoled"
        const val KEY_ENABLED = "enabled_source_ids"
        const val KEY_PINNED = "pinned_source_ids"
        const val KEY_DEFAULTS_DONE = "default_sources_done"
        const val KEY_DEFAULT_SCOPE = "default_scope_all"
        const val KEY_LANGUAGE_FILTER = "source_language_filter"
        const val KEY_DEFAULTS_VERSION = "defaults_version"

        /** True once 18+ defaults were seeded or deliberately skipped; blocks any later automatic re-seeding. */
        const val KEY_ADULT_DEFAULTS_SEEDED = "adult_defaults_seeded"

        /** Version of the adult-defaults migration; < 2 upgrades untouched legacy 18+ defaults with HENCHAN. */
        const val KEY_ADULT_DEFAULTS_VERSION = "adult_defaults_version"

        private const val DEFAULTS_VERSION = 5
        internal const val ADULT_DEFAULTS_VERSION = 2
        private const val HENCHAN_ID = "HENCHAN"
        private const val MAX_DEFAULT_ENABLED = 21
        private const val CURATED_GLOBAL_COUNT = 2
        private const val MAX_DEFAULT_PINNED = 6

        /**
         * Verified Russian-reading sources (host audit of the bundled parser revision, see docs/SOURCE_AUDIT.md).
         * Order = priority; all of them were OK in the catalogue probe and in the Russian deep check.
         *  - SEIMANGA: popular/latest/search "магия"/"любовь"/details/pages all OK.
         *  - MANGABUFF: all operations OK, fast (60 titles on the first page).
         *  - READMANGA_RU: lists/search/details OK; page image CDN returned 404 from the audit host (device check).
         *  - REMANGA: all operations OK.
         *  - SELFMANGA: lists/search/details OK; occasionally slow (timed out once when re-probed concurrently).
         *  - MANGACHAN: lists/search/details OK; the site returned transient 502 on some runs.
         *  - ZENMANGA (InkStory), XCOMIC_RU, TOMILOLIB, WAMANGA: all operations OK.
         *  - MANGALIB (v0.4.0): live probe WORKS — 60/page lists/search, details (1200+ chapters), 50 pages;
         *    enabled by the api.cdnlibs.org Referer + Site-Id + summary shim in RuSourceOverrides.
         *  - YAOILIB / SlashLib (v0.4.0): live probe WORKS (60/page, details/chapters/pages) — verified list only.
         */
        internal val DEFAULT_RU_SOURCE_IDS = listOf(
            "SEIMANGA", "MANGALIB", "MANGABUFF", "READMANGA_RU", "REMANGA", "SELFMANGA", "MANGACHAN",
            "ZENMANGA", "XCOMIC_RU", "TOMILOLIB", "WAMANGA",
        )

        /**
         * Verified non-adult global catalogs, ordered. The first entries fill the first-run selection after the
         * Russian ones (MANGAPILL + FLAMECOMICS make the 12-slot curated default) and are also the global pin pool.
         */
        internal val DEFAULT_SOURCE_IDS = listOf(
            "MANGAPILL", "FLAMECOMICS", "COMICK_FUN", "TOONILY", "XBATCAT", "HMANGABAT",
            "ASURASCANS", "MANGAPLUSPARSER_EN", "MANGAHERE", "MANGADOTNET",
        )

        /** First-run pin mix: 4 top Russian sources + 2 top global catalogs. */
        private val DEFAULT_PINNED_IDS = listOf(
            "SEIMANGA", "MANGABUFF", "READMANGA_RU", "REMANGA", "MANGAPILL", "FLAMECOMICS",
        )

        /**
         * English-first default set shipped before v0.2.0. Used only by the one-time re-seed migration, which
         * replaces it when the stored selection is empty or still consists solely of these ids.
         */
        internal val OLD_DEFAULT_SOURCE_IDS = listOf(
            "MANGADEX", "COMICK_FUN", "MANGAPILL", "FLAMECOMICS", "MANGABUFF", "MANGACHAN",
            "TOONILY", "SELFMANGA", "XBATCAT", "HMANGABAT",
        )

        /** Additional verified RU ids that were part of the untouched v0.3.x curated default set (18 sources). */
        private val V3_CURATED_EXTRA_RU_SOURCE_IDS = listOf(
            "COMX", "DESUME", "MANGABALL_RU", "MANGAPLUSPARSER_RU", "SENKURO", "TWOKINDS_RU",
        )

        /**
         * 18+ defaults used when no language filter is selected. HENCHAN (v0.7.0) is the Russian 18+ source
         * (live search/details/pages work; its list endpoints are under site maintenance so it is live-search
         * only and is placed first so it gets pinned); the rest are audit-verified OK English/global sources.
         */
        internal val DEFAULT_ADULT_IDS = listOf(
            "HENCHAN", "NHENTAI", "HENTAIFOX", "HENTAI3", "MANGA18", "MANGA_DISTRICT", "EXHENTAI",
        )

        /**
         * The 18+ default set shipped in v0.4.0–v0.6.0 (before HENCHAN). Used by the version-2 adult-defaults
         * migration to recognise an untouched legacy 18+ selection and add HENCHAN once.
         */
        internal val OLD_ADULT_DEFAULT_IDS: Set<String> = setOf(
            "NHENTAI", "HENTAIFOX", "HENTAI3", "MANGA18", "MANGA_DISTRICT", "EXHENTAI",
        )

        /**
         * Verified 18+ defaults per language filter. Languages not listed fall back to filtering [DEFAULT_ADULT_IDS]
         * by locale. "ru" now has HENCHAN (v0.7.0 live probe: search 27, details OK, pages 31 OK); HENTAILIB is
         * still partial (chapters/pages endpoint returns 404) and remains unverified.
         */
        internal val DEFAULT_ADULT_IDS_BY_LANGUAGE = mapOf(
            "en" to listOf("MANGA18", "MANGA_DISTRICT", "PORNCOMIC18", "HENTAI20", "HENTAINEXUS", "HENTAI3ZCC"),
            "other" to listOf("NHENTAI", "HENTAIFOX", "HENTAI3", "EXHENTAI"),
            "zh" to listOf("HANMAN18"),
            "id" to listOf("MIHENTAI", "LIANSCANS", "YURILAB", "KANZENIN"),
            "pt" to listOf("HENTAITOKYO"),
            "ru" to listOf("HENCHAN"),
        )

        private val PRIORITY_KEYWORDS = listOf(
            "mangadex", "comick", "mangapill", "mangafire", "mangalib", "remanga",
            "readmanga", "mangabuff", "mangareader", "mangakakalot", "mangahere",
            "mangahub", "mangatown", "acomics", "mintmanga", "selfmanga", "usagi",
            "mangachan", "mangapoisk", "mangalover", "seimanga",
        )
    }
}

/** True when the title must stay hidden while 18+ mode is off. */
fun isAdultTitleFields(contentRating: String?, contentType: String?): Boolean {
    val type = contentType?.uppercase(Locale.ROOT)
    return contentRating.equals("ADULT", ignoreCase = true) ||
        type == "HENTAI" || type == "DOUJINSHI" || type == "GAME_CG" || type == "ARTIST_CG"
}
