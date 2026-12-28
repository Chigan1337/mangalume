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

/**
 * Local source preferences + the catalog of available parsers from the bridge.
 * Broken parsers are hidden. Adult sources are hidden until the user opts in.
 */
class SourceRepository(
    private val facade: SourcesFacade,
    private val prefs: SharedPreferences,
) {
    private val loadMutex = Mutex()

    private val _state = MutableStateFlow(SourcesUiState())
    val state: StateFlow<SourcesUiState> = _state.asStateFlow()

    val onboardingDone = MutableStateFlow(prefs.getBoolean(KEY_ONBOARDING, false))
    val adultEnabled = MutableStateFlow(prefs.getBoolean(KEY_ADULT, false))
    val amoled = MutableStateFlow(prefs.getBoolean(KEY_AMOLED, false))
    val defaultScopeAll = MutableStateFlow(prefs.getBoolean(KEY_DEFAULT_SCOPE, false))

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
                if (!defaultsDone) {
                    if (enabled.isEmpty()) {
                        val curated = curatedDefaults(nonBroken)
                        enabled = curated.map { it.id }.toSet()
                        pinned = curated.take(MAX_DEFAULT_PINNED).map { it.id }.toSet()
                        persistIds(enabled, pinned)
                    }
                    prefs.edit().putBoolean(KEY_DEFAULTS_DONE, true).apply()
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

    fun setAdultEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_ADULT, enabled).apply()
        adultEnabled.value = enabled
        if (enabled) ensureAdultDefaults()
    }

    /** Adds a verified set of 18+ sources once, the first time adult mode becomes active. */
    private fun ensureAdultDefaults() {
        if (!adultEnabled.value) return
        val s = _state.value
        if (!s.loaded) return
        val hasAdultEnabled = s.enabledIds.any { id -> s.sources.firstOrNull { it.id == id }?.isAdult == true }
        if (hasAdultEnabled) return
        val defaults = DEFAULT_ADULT_IDS.mapNotNull { id ->
            s.sources.firstOrNull { it.id == id && it.isAdult && !it.isBroken }
        }
        if (defaults.isEmpty()) return
        val newEnabled = s.enabledIds + defaults.map { it.id }
        val newPinned = s.pinnedIds + defaults.take(4).map { it.id }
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

    /** Enables all non-broken non-adult sources, plus adult ones only when 18+ is enabled. */
    fun enableAll() {
        val s = _state.value
        val targets = s.sources
            .filter { adultEnabled.value || !it.isAdult }
            .map { it.id }
            .toSet()
        val newEnabled = if (adultEnabled.value) targets else s.enabledIds + targets
        val newPinned = s.pinnedIds.intersect(newEnabled)
        persistIds(newEnabled, newPinned)
        _state.update { it.copy(enabledIds = newEnabled, pinnedIds = newPinned) }
    }

    fun disableAll() {
        persistIds(emptySet(), emptySet())
        _state.update { it.copy(enabledIds = emptySet(), pinnedIds = emptySet()) }
    }

    // --------------------------------------------------------------- helpers

    fun enabledCount(): Int = _state.value.enabledVisible(adultEnabled.value).size

    fun pinnedCount(): Int = _state.value.pinnedVisible(adultEnabled.value).size

    fun isAdultSource(id: String): Boolean = _state.value.isAdultSource(id)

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

    private fun curatedDefaults(sources: List<SourceDto>): List<SourceDto> {
        val nonAdult = sources.filter { !it.isAdult }
        if (nonAdult.isEmpty()) return emptyList()
        // First choice: sources verified live against the bundled parser revision (fast, large catalogs).
        val byId = nonAdult.associateBy { it.id }
        val verified = DEFAULT_SOURCE_IDS.mapNotNull { byId[it] }
        if (verified.size >= 4) return verified.take(MAX_DEFAULT_ENABLED)
        val preferred = nonAdult.filter { isPreferredLocale(it.locale) }
        val pool = if (preferred.isNotEmpty()) preferred else nonAdult
        return pool.sortedWith(
            compareBy<SourceDto>(
                { priorityScore(it) },
                { if (it.locale.lowercase(Locale.ROOT).startsWith("ru")) 0 else 1 },
                { it.name.lowercase(Locale.ROOT) },
            )
        ).take(MAX_DEFAULT_ENABLED)
    }

    companion object {
        const val KEY_ONBOARDING = "onboarding_done"
        const val KEY_ADULT = "adult_enabled"
        const val KEY_AMOLED = "amoled"
        const val KEY_ENABLED = "enabled_source_ids"
        const val KEY_PINNED = "pinned_source_ids"
        const val KEY_DEFAULTS_DONE = "default_sources_done"
        const val KEY_DEFAULT_SCOPE = "default_scope_all"

        private const val MAX_DEFAULT_ENABLED = 12
        private const val MAX_DEFAULT_PINNED = 6

        /** Verified live on the bundled parser revision; order is also the pin order. */
        private val DEFAULT_SOURCE_IDS = listOf(
            "MANGADEX", "COMICK_FUN", "MANGAPILL", "FLAMECOMICS", "MANGABUFF", "MANGACHAN",
            "TOONILY", "SELFMANGA", "XBATCAT", "HMANGABAT",
        )

        /** 18+ defaults, enabled and pinned only after the user turns adult mode on. */
        private val DEFAULT_ADULT_IDS = listOf(
            "NHENTAI", "HENTAIFOX", "HENTAI3", "MANGA18", "MANGA_DISTRICT", "EXHENTAI",
        )

        private val PRIORITY_KEYWORDS = listOf(
            "mangadex", "comick", "mangapill", "mangafire", "mangalib", "remanga",
            "readmanga", "mangabuff", "mangareader", "mangakakalot", "mangahere",
            "mangahub", "mangatown", "acomics", "mintmanga", "selfmanga", "usagi",
            "mangachan", "mangapoisk", "mangalover",
        )
    }
}

/** True when the title must stay hidden while 18+ mode is off. */
fun isAdultTitleFields(contentRating: String?, contentType: String?): Boolean {
    val type = contentType?.uppercase(Locale.ROOT)
    return contentRating.equals("ADULT", ignoreCase = true) ||
        type == "HENTAI" || type == "DOUJINSHI" || type == "GAME_CG" || type == "ARTIST_CG"
}
