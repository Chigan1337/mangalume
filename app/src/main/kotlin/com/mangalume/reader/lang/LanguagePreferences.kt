package com.mangalume.reader.lang

import android.content.SharedPreferences
import com.mangalume.reader.languageCodeOf
import com.mangalume.reader.sources.SourceDto
import com.mangalume.reader.sources.TitleDto
import java.util.Locale

/*
 * Single source of truth for content-language separation (v0.3.0, see docs/LANGUAGE_SEPARATION.md).
 *
 * Two different things are kept apart:
 *  - "search language": what the user wants to read (ru | en | all) + strict flag. Stored in SharedPreferences
 *    ("mangalume_prefs") and consumed by Settings / Onboarding UI and (via [LanguagePreferences]) by
 *    SearchCoordinator, CatalogIndexer and updates.
 *  - "content language" of a concrete source/title: [baseLanguage] of SourceDto.locale when the source declares a
 *    specific language, otherwise best-effort script detection of the title text ([detectScriptLanguage]).
 *
 * Pure helpers are top-level functions with no Android runtime dependencies, so they run in plain JUnit tests.
 * [LanguagePreferences] only holds the SharedPreferences helpers (and top-level wrappers delegate to it).
 */

/** SharedPreferences file shared by the whole app (AppContainer.prefs). */
const val PREFS_NAME: String = "mangalume_prefs"

/** Search language: "ru" | "en" | "all". Default "ru" (Russian-first). */
const val KEY_SEARCH_LANGUAGE: String = "search_language"

/** Strict separation flag (Boolean, default true). Ignored while the search language is "all". */
const val KEY_STRICT_LANGUAGE_SEARCH: String = "strict_language_search"

/** Library/History language chip filter (String, default "all"; otherwise a base language code or "other"). */
const val KEY_LIBRARY_LANGUAGE: String = "library_language_filter"

const val LANGUAGE_ALL: String = "all"
const val LANGUAGE_RU: String = "ru"
const val LANGUAGE_EN: String = "en"

/** Bucket for ambiguous/unknown source locales and undetected title scripts (same value as SourceRepository). */
const val LANGUAGE_OTHER: String = "other"

/** Persisted search-language settings. Defaults: Russian, strict separation on. */
data class SearchLanguageSettings(
    val language: String = LANGUAGE_RU,
    val strict: Boolean = true,
)

// -------------------------------------------------------------------------------------------------
// Search-language value helpers (pure)
// -------------------------------------------------------------------------------------------------

/**
 * Parses a raw search-language value. Accepts "ru"/"ru-RU", "en"/"en-US", "all" (case-insensitive);
 * returns null for anything else, so callers can decide between "default" and "ignore".
 */
fun parseSearchLanguage(raw: String?): String? {
    val base = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
        .substringBefore('-')
        .substringBefore('_')
    return when (base) {
        LANGUAGE_RU, LANGUAGE_EN, LANGUAGE_ALL -> base
        else -> null
    }
}

/** Defensive normalization for stored values: unknown/blank becomes [LANGUAGE_RU] (Russian-first default). */
fun normalizeSearchLanguage(raw: String?): String = parseSearchLanguage(raw) ?: LANGUAGE_RU

/** Human-readable label of a search language: "Русский", "English" or "Все языки". */
fun searchLanguageLabel(language: String?): String = when (normalizeSearchLanguage(language)) {
    LANGUAGE_EN -> "English"
    LANGUAGE_ALL -> "Все языки"
    else -> "Русский"
}

/** Normalizes a library filter value: blank/"all" -> "all"; otherwise a base language bucket. */
fun normalizeLibraryLanguage(raw: String?): String {
    val value = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
    if (value.isEmpty() || value == LANGUAGE_ALL) return LANGUAGE_ALL
    return baseLanguage(value)
}

// -------------------------------------------------------------------------------------------------
// Pure language model (no Android dependencies)
// -------------------------------------------------------------------------------------------------

/**
 * Base language bucket of a parser locale ("ru-RU" -> "ru", "en_US" -> "en").
 *
 * Delegates to [languageCodeOf] so the buckets are exactly the ones used by the Sources screen:
 * selectable bases (ru, en, ja, ko, zh, es, pt, fr, id, tr, ar) are kept, while empty/blank locales,
 * "und"/"unknown"/"multi" and bases outside the selectable set (uk, vi, de, it, ...) become "other".
 */
fun baseLanguage(locale: String?): String = languageCodeOf(locale)

private val LANGUAGE_DISPLAY_NAMES: Map<String, String> = mapOf(
    "ru" to "Русский",
    "en" to "English",
    "ja" to "日本語",
    "ko" to "한국어",
    "zh" to "中文",
    "es" to "Español",
    "pt" to "Português",
    "fr" to "Français",
    "de" to "Deutsch",
    "it" to "Italiano",
    "id" to "Indonesia",
    "tr" to "Türkçe",
    "ar" to "العربية",
    LANGUAGE_OTHER to "Другие",
)

/** Native display name of a language code; raw locales are normalized first, unknown -> "Другие". */
fun displayLanguage(code: String?): String {
    val base = code?.trim()?.lowercase(Locale.ROOT).orEmpty()
        .substringBefore('-')
        .substringBefore('_')
    return LANGUAGE_DISPLAY_NAMES[base] ?: LANGUAGE_DISPLAY_NAMES.getValue(LANGUAGE_OTHER)
}

// Script ranges (explicit code-point ranges keep this independent of UnicodeBlock constants on old runtimes).
private fun isCyrillicCodePoint(cp: Int): Boolean =
    cp in 0x0400..0x052F || cp in 0x2DE0..0x2DFF || cp in 0xA640..0xA69F || cp in 0x1C80..0x1C8F

private fun isKanaCodePoint(cp: Int): Boolean =
    cp in 0x3040..0x309F || // Hiragana
        cp in 0x30A0..0x30FF || // Katakana
        cp in 0x31F0..0x31FF || // Katakana Phonetic Extensions
        cp in 0xFF66..0xFF9F // Halfwidth Katakana

private fun isHangulCodePoint(cp: Int): Boolean =
    cp in 0x1100..0x11FF || // Hangul Jamo
        cp in 0x3130..0x318F || // Hangul Compatibility Jamo
        cp in 0xA960..0xA97F || // Hangul Jamo Extended-A
        cp in 0xAC00..0xD7AF || // Hangul Syllables
        cp in 0xD7B0..0xD7FF // Hangul Jamo Extended-B

private fun isHanCodePoint(cp: Int): Boolean =
    cp in 0x3400..0x4DBF || // CJK Unified Ideographs Extension A
        cp in 0x4E00..0x9FFF || // CJK Unified Ideographs
        cp in 0xF900..0xFAFF || // CJK Compatibility Ideographs
        cp in 0x20000..0x2FA1F || // Extensions B-F + Compatibility Supplement
        cp in 0x30000..0x323AF // Extensions G-H

/**
 * Best-effort language detection from the writing system of [text] (digits, punctuation and whitespace ignored).
 *
 * Rules, in order:
 *  - Cyrillic: "ru" when there are at least 2 Cyrillic letters and they are a strict majority (> 50%) of all letters;
 *  - Japanese kana (Hiragana or Katakana) present: "ja";
 *  - Hangul present: "ko";
 *  - Han (CJK ideographs) without kana: "zh";
 *  - Latin/other letters only: null. Latin script is ambiguous (English vs romaji vs transliterated titles), so
 *    this function never guesses "en".
 */
fun detectScriptLanguage(text: String): String? {
    var letters = 0
    var cyrillic = 0
    var kana = 0
    var hangul = 0
    var han = 0
    var i = 0
    while (i < text.length) {
        val cp = text.codePointAt(i)
        i += Character.charCount(cp)
        if (!Character.isLetter(cp)) continue
        letters++
        when {
            isCyrillicCodePoint(cp) -> cyrillic++
            isKanaCodePoint(cp) -> kana++
            isHangulCodePoint(cp) -> hangul++
            isHanCodePoint(cp) -> han++
        }
    }
    if (cyrillic >= 2 && cyrillic * 2 > letters) return LANGUAGE_RU
    if (kana > 0) return "ja"
    if (hangul > 0) return "ko"
    if (han > 0) return "zh"
    return null
}

/** Result of comparing one title with the wanted content language. */
enum class LanguageVerdict {
    /** Title belongs to the wanted language (or wanted == "all"). */
    MATCH,

    /** Title clearly belongs to another language. */
    MISMATCH,

    /** Source locale is ambiguous and the title script could not identify a language (e.g. Latin-only text). */
    UNKNOWN,
}

/** Normalizes a wanted language for the verdict helpers: blank/"all" -> "all", otherwise a base bucket. */
private fun normalizeWantedLanguage(wanted: String?): String {
    val raw = wanted?.trim()?.lowercase(Locale.ROOT).orEmpty()
    if (raw.isEmpty() || raw == LANGUAGE_ALL) return LANGUAGE_ALL
    return baseLanguage(raw)
}

/**
 * Language hint of a title: the source's base language when the source declares a specific single language
 * (locale ru/en/ja/...), otherwise the script detected in [TitleDto.title] ([detectScriptLanguage]).
 * Returns null when the source is ambiguous ("other") and the title is Latin-only / script-ambiguous.
 *
 * Only the primary title is inspected: altTitles frequently carry the original Japanese/Chinese/Korean name of an
 * English release and would misclassify it.
 */
fun titleLanguageHint(title: TitleDto, sourceLocale: String?): String? {
    val source = baseLanguage(sourceLocale)
    if (source != LANGUAGE_OTHER) return source
    return detectScriptLanguage(title.title)
}

/**
 * Library/History bucket of a title: [titleLanguageHint], or [LANGUAGE_OTHER] when unknown.
 * Always returns a concrete bucket so the library language chips can group every visible title.
 */
fun titleLanguageBucket(title: TitleDto, sourceLocale: String?): String =
    titleLanguageHint(title, sourceLocale) ?: LANGUAGE_OTHER

/**
 * Compares a title with [wanted] (normalized; "all" always matches).
 *
 *  - If the source locale names a specific language (base != "other"), that language decides:
 *    MATCH when it equals wanted, MISMATCH otherwise. No script guessing for single-language sources.
 *  - If the source locale is ambiguous ("other": empty, und, multi, unsupported base), the title script decides:
 *    ru/ja/ko/zh detected -> MATCH when it equals wanted, MISMATCH otherwise;
 *    Latin/other script (detection returns null) -> UNKNOWN. Callers choose how strict to treat UNKNOWN
 *    (see [titlesMatchingLanguage]).
 */
fun languageVerdict(title: TitleDto, sourceLocale: String?, wanted: String): LanguageVerdict {
    val target = normalizeWantedLanguage(wanted)
    if (target == LANGUAGE_ALL) return LanguageVerdict.MATCH
    val source = baseLanguage(sourceLocale)
    if (source != LANGUAGE_OTHER) {
        return if (source == target) LanguageVerdict.MATCH else LanguageVerdict.MISMATCH
    }
    val detected = detectScriptLanguage(title.title) ?: return LanguageVerdict.UNKNOWN
    return if (detected == target) LanguageVerdict.MATCH else LanguageVerdict.MISMATCH
}

/**
 * Does a source with locale [sourceLocale] participate in a [wanted] language search?
 *
 *  - wanted "all" -> always true (strict flag is ignored in mixed mode);
 *  - source base language == wanted -> true (strict and non-strict);
 *  - source is clearly another single language (e.g. "en" when wanted "ru") -> false always;
 *  - source is ambiguous ("other": multi/undefined/unsupported) -> true only when `strict == false`.
 *
 * So strict mode keeps exactly the single-language sources of the wanted language, while non-strict keeps
 * the wanted language plus ambiguous aggregators (callers still put the wanted language first in ordering).
 */
fun sourceMatchesLanguage(sourceLocale: String?, wanted: String, strict: Boolean): Boolean {
    val target = normalizeWantedLanguage(wanted)
    if (target == LANGUAGE_ALL) return true
    val source = baseLanguage(sourceLocale)
    if (source == target) return true
    if (source != LANGUAGE_OTHER) return false
    return !strict
}

/** Outcome of applying the search-language filter to the currently selectable sources of one search. */
data class LanguageSourceSelection(
    /** Sources to use for this search: the language-matched subset, or every candidate on [fallback]. */
    val selected: List<SourceDto>,
    /** Language to apply to source selection and title filtering; [LANGUAGE_ALL] when [fallback] is active. */
    val effectiveLanguage: String,
    /** Candidates excluded because they belong to another language (always 0 when [fallback] is active). */
    val skippedByLanguage: Int,
    /**
     * True when candidates were available but none matched the wanted language (for example the user enabled
     * only 18+ English/other gallery sources while the search language is strict Russian). In that case the
     * search gracefully uses all candidates and relaxes the title-language filter to [LANGUAGE_ALL].
     */
    val fallback: Boolean,
)

/**
 * Selects the sources that participate in a search for [wantedLanguage] with [strict], with a graceful fallback.
 *
 *  - wanted "all" -> every candidate, effective language "all".
 *  - at least one candidate matches (see [sourceMatchesLanguage]) -> only matching candidates, effective language
 *    is the wanted one, so the strict language separation for normal users is completely unchanged.
 *  - candidates exist but none matches -> all candidates are kept and the effective language becomes "all" for
 *    both source selection and title filtering of this run (callers show an explanatory notice).
 *  - no candidates at all -> no fallback (the caller reports "no sources" instead).
 */
fun selectLanguageSources(
    sources: List<SourceDto>,
    wantedLanguage: String,
    strict: Boolean,
): LanguageSourceSelection {
    val wanted = normalizeWantedLanguage(wantedLanguage)
    if (wanted == LANGUAGE_ALL) {
        return LanguageSourceSelection(
            selected = sources,
            effectiveLanguage = LANGUAGE_ALL,
            skippedByLanguage = 0,
            fallback = false,
        )
    }
    val matched = sources.filter { sourceMatchesLanguage(it.locale, wanted, strict) }
    if (matched.isEmpty() && sources.isNotEmpty()) {
        return LanguageSourceSelection(
            selected = sources,
            effectiveLanguage = LANGUAGE_ALL,
            skippedByLanguage = 0,
            fallback = true,
        )
    }
    return LanguageSourceSelection(
        selected = matched,
        effectiveLanguage = wanted,
        skippedByLanguage = sources.size - matched.size,
        fallback = false,
    )
}

/**
 * Effective title-filter language for a run over [visibleSources] (already filtered by 18+ mode/enabled/scope):
 * the normalized [wantedLanguage] when at least one visible source matches it, otherwise [LANGUAGE_ALL] when
 * visible sources exist but none matches (same graceful fallback as [selectLanguageSources]). With no visible
 * sources the wanted language is kept unchanged.
 */
fun effectiveSearchLanguageForSources(
    visibleSources: List<SourceDto>,
    wantedLanguage: String,
    strict: Boolean,
): String = selectLanguageSources(visibleSources, wantedLanguage, strict).effectiveLanguage

/**
 * Filters [titles] by the wanted language.
 *
 * Semantics:
 *  - wanted "all" (or blank) -> [titles] unchanged;
 *  - MATCH -> always kept, MISMATCH -> always dropped;
 *  - UNKNOWN (ambiguous source + no script signal, i.e. Latin-only title):
 *      * non-strict -> kept (caller keeps Russian-first ordering, other languages are visible as extra results);
 *      * strict -> dropped, EXCEPT when wanted == "en": English has no script of its own, so Latin-only titles
 *        from ambiguous/multi sources are kept in strict English mode as a best-effort match. For wanted "ru"
 *        (and ja/ko/zh/...) strict mode excludes UNKNOWN, which is what keeps English/other-language results
 *        out of Russian search: EN sources are already MISMATCH, ambiguous-source Latin titles are UNKNOWN.
 *
 * @param sourceLocaleLookup maps a TitleDto.sourceId to SourceDto.locale (null when the source is unknown).
 */
fun titlesMatchingLanguage(
    titles: List<TitleDto>,
    sourceLocaleLookup: (String) -> String?,
    wanted: String,
    strict: Boolean,
): List<TitleDto> {
    val target = normalizeWantedLanguage(wanted)
    if (target == LANGUAGE_ALL) return titles
    return titles.filter { title ->
        when (languageVerdict(title, sourceLocaleLookup(title.sourceId), target)) {
            LanguageVerdict.MATCH -> true
            LanguageVerdict.MISMATCH -> false
            LanguageVerdict.UNKNOWN -> !strict || target == LANGUAGE_EN
        }
    }
}

// -------------------------------------------------------------------------------------------------
// SharedPreferences helpers ("mangalume_prefs")
// -------------------------------------------------------------------------------------------------

/**
 * Persisted language preferences. Use [LanguagePreferences.searchSettings] in SearchCoordinator / AppViewModel
 * to read the effective search language + strict flag (safe defaults: "ru", strict = true, including for
 * existing installs where the keys are absent).
 */
object LanguagePreferences {
    /** Reads search language + strict flag defensively (missing or corrupt values fall back to ru / strict). */
    fun searchSettings(prefs: SharedPreferences): SearchLanguageSettings {
        val language = normalizeSearchLanguage(readString(prefs, KEY_SEARCH_LANGUAGE))
        val strict = readBoolean(prefs, KEY_STRICT_LANGUAGE_SEARCH, true)
        return SearchLanguageSettings(language = language, strict = strict)
    }

    /** Persists "ru" | "en" | "all" (raw locales like "ru-RU" are normalized); unknown values are ignored. */
    fun setSearchLanguage(prefs: SharedPreferences, language: String) {
        val code = parseSearchLanguage(language) ?: return
        prefs.edit().putString(KEY_SEARCH_LANGUAGE, code).apply()
    }

    /** Persists the strict separation flag. Ignored by the language predicates while the language is "all". */
    fun setStrictLanguageSearch(prefs: SharedPreferences, strict: Boolean) {
        prefs.edit().putBoolean(KEY_STRICT_LANGUAGE_SEARCH, strict).apply()
    }

    /** Library/History language chip filter: "all" or a base language bucket (default "all"). */
    fun libraryLanguageFilter(prefs: SharedPreferences): String =
        normalizeLibraryLanguage(readString(prefs, KEY_LIBRARY_LANGUAGE))

    /** Persists the Library/History language chip filter (normalized to "all" or a base bucket). */
    fun setLibraryLanguageFilter(prefs: SharedPreferences, language: String) {
        prefs.edit().putString(KEY_LIBRARY_LANGUAGE, normalizeLibraryLanguage(language)).apply()
    }

    private fun readString(prefs: SharedPreferences, key: String): String? =
        runCatching { prefs.getString(key, null) }.getOrNull()

    private fun readBoolean(prefs: SharedPreferences, key: String, default: Boolean): Boolean =
        runCatching { prefs.getBoolean(key, default) }.getOrDefault(default)
}

// Top-level aliases so callers can use either `LanguagePreferences.searchSettings(prefs)` or a direct import.
fun searchSettings(prefs: SharedPreferences): SearchLanguageSettings = LanguagePreferences.searchSettings(prefs)
fun setSearchLanguage(prefs: SharedPreferences, language: String) = LanguagePreferences.setSearchLanguage(prefs, language)
fun setStrictLanguageSearch(prefs: SharedPreferences, strict: Boolean) = LanguagePreferences.setStrictLanguageSearch(prefs, strict)
fun libraryLanguageFilter(prefs: SharedPreferences): String = LanguagePreferences.libraryLanguageFilter(prefs)
fun setLibraryLanguageFilter(prefs: SharedPreferences, language: String) = LanguagePreferences.setLibraryLanguageFilter(prefs, language)
