package com.mangalume.reader.ai

import android.content.SharedPreferences
import com.mangalume.reader.core.CoreRepository
import com.mangalume.reader.data.ADULT_FILTER_TAG_IDS
import com.mangalume.reader.data.FilterDto
import com.mangalume.reader.data.isAdultContent
import com.mangalume.reader.data.normalizeTag
import com.mangalume.reader.data.ratingValue
import com.mangalume.reader.sources.TitleDto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Taste profile built locally by AppViewModel from the user's own library (never leaves the device
 * unless [AiCurator.refresh] is called, which sends only the compact prompt text to the configured LLM).
 */
data class CuratorProfileInput(
    /** Titles currently in the library (excluded from recommendations). */
    val libraryTitles: List<String> = emptyList(),
    /** Recently read / continued titles (strongest taste signal). */
    val recentTitles: List<String> = emptyList(),
    /** Top canonical genre labels/ids from library/history. */
    val topTags: List<String> = emptyList(),
    /** Titles with the highest aggregated rating or most read (we have no personal ratings). */
    val topRatedTitles: List<String> = emptyList(),
    /** Names of the user's shelves (categories). */
    val shelfNames: List<String> = emptyList(),
    val adultAllowed: Boolean = false,
    /** Base language code like `ru` / `en` / `all` (LanguagePreferences). */
    val language: String = "ru",
)

/** One validated curator recommendation resolved to a local catalog title. */
@Serializable
data class CuratorPick(
    /** [TitleDto.key] in the local catalog. */
    val key: String,
    /** Resolved catalog title (serializable, playable/openable by the integration layer). */
    val title: TitleDto,
    /** Short Russian explanation «почему вам». */
    val why: String,
)

/** Persisted curator result (prefs key [AiCurator.KEY_CURATOR_CACHE]). */
@Serializable
data class CuratorCache(
    val profileHash: String = "",
    val createdAt: Long = 0L,
    val adult: Boolean = false,
    val language: String = "ru",
    val picks: List<CuratorPick> = emptyList(),
)

/** One raw recommendation as returned by the LLM (before catalog validation). */
internal data class RawCuratorPick(
    val title: String,
    val altTitles: List<String> = emptyList(),
    val why: String = "",
    val query: String = "",
)

internal const val CURATOR_DEFAULT_WHY = "Подходит под ваш вкус"
internal const val CURATOR_TEMPERATURE = 0.4
internal const val CURATOR_MAX_TOKENS = 4000
internal const val CURATOR_TIMEOUT_MS = 30_000L
internal const val CURATOR_MAX_RAW_PICKS = 8
internal const val CURATOR_TITLE_MAX_CHARS = 140
internal const val CURATOR_WHY_MAX_CHARS = 160
internal const val CURATOR_ALT_MAX = 4
internal const val CURATOR_ALT_MAX_CHARS = 120
internal const val CURATOR_QUERY_MAX_CHARS = 80
internal const val CURATOR_SEARCH_NAME_MAX_CHARS = 120
internal const val CURATOR_MAX_SEARCH_TERMS = 4
internal const val CURATOR_CATALOG_LIMIT = 10

private val CURATOR_ALT_KEYS = listOf("altTitles", "alt", "alternativeTitles")
private val CURATOR_QUOTE_CHARS = charArrayOf('"', '\'', '«', '»', '`', '“', '”', '„')
private val CURATOR_QUERY_PREFIX =
    Regex("^(?:поиск|search|найти|запрос|query)\\s*[:\\-—]\\s*", RegexOption.IGNORE_CASE)

/** Adult-only tag keys/labels (normalized with [normalizeTag]) hidden from curator picks while 18+ is off. */
private val CURATOR_ADULT_TAG_KEYS: Set<String> =
    ADULT_FILTER_TAG_IDS + setOf("хентай", "эротика", "erotica", "18")

/**
 * «ИИ-куратор „Что почитать дальше“»: asks the configured OpenAI-compatible LLM for 5–6 real works
 * matching the user's taste profile, validates every pick against the local catalog (local FTS
 * lookups + fuzzy title matching), filters out adult/in-library/duplicate titles and caches the
 * resolved picks for up to [CACHE_TTL_MS] (7 days).
 *
 * Integration contract with AppViewModel:
 * - build [CuratorProfileInput] from `library`, `history`, tags and `categories` (shelves);
 * - show [cached] only when `cache.profileHash == curatorProfileHash(profile)` (otherwise the taste
 *   profile changed → offer/run [refresh]);
 * - call [onAdultDisabled] when 18+ mode is switched off and [clearCache] on «сбросить»/reset;
 * - empty `cache.picks` is a valid result → show [EMPTY_HINT].
 */
class AiCurator private constructor(
    private val core: CoreRepository?,
    private val prefs: SharedPreferences,
    private val configProvider: () -> AiConfig,
    private val client: AiClient,
    private val clock: () -> Long,
    private val catalogOverride: (suspend (query: String, includeAdult: Boolean) -> List<TitleDto>)?,
) {
    constructor(
        core: CoreRepository,
        prefs: SharedPreferences,
        configProvider: () -> AiConfig,
        client: AiClient = AiClient(),
        clock: () -> Long = { System.currentTimeMillis() },
    ) : this(core, prefs, configProvider, client, clock, null)

    /** Test seam: catalog lookup without a real [CoreRepository] (never used in production). */
    internal constructor(
        prefs: SharedPreferences,
        configProvider: () -> AiConfig,
        client: AiClient = AiClient(),
        clock: () -> Long = { System.currentTimeMillis() },
        catalogSearch: suspend (query: String, includeAdult: Boolean) -> List<TitleDto>,
    ) : this(null, prefs, configProvider, client, clock, catalogSearch)

    /**
     * Returns the persisted cache when it is usable in the current mode: age ≤ [CACHE_TTL_MS],
     * [CuratorCache.adult] equals [adultAllowed] (an adult cache is never returned while 18+ is off,
     * and a non-adult cache is not reused in 18+ mode) and [CuratorCache.language] matches [language]
     * (base code, case/region-insensitive). Absent, corrupt or expired values return null.
     *
     * The taste profile hash is intentionally NOT checked here: the caller compares
     * `cache.profileHash == curatorProfileHash(profile)` and calls [refresh] when it differs.
     */
    fun cached(
        adultAllowed: Boolean,
        language: String,
        adultSourceIds: Set<String> = emptySet(),
    ): CuratorCache? {
        val cache = readCache() ?: return null
        return cache.takeIf { isCuratorCacheUsable(it, adultAllowed, language, clock(), adultSourceIds) }
    }

    /**
     * Calls the LLM (temperature 0.4, maxTokens 4000, JSON mode, low reasoning effort, 30 s timeout),
     * parses the picks tolerantly, resolves each one in the local catalog (title + up to 2 alt titles +
     * query → `core.catalogSearch` with relevance sort and `includeAdult = profile.adultAllowed`),
     * drops unresolved/adult/in-library/duplicate picks, caps at [MAX_PICKS], saves the cache and
     * returns it. Empty picks are a successful result (the model had no confident ideas or nothing
     * resolved). Missing AI config, timeouts, network/HTTP errors and total catalog failure return
     * `Result.failure` with a readable Russian message; coroutine cancellation is rethrown.
     */
    suspend fun refresh(
        profile: CuratorProfileInput,
        config: AiConfig = configProvider(),
        adultSourceIds: Set<String> = emptySet(),
    ): Result<CuratorCache> {
        if (!config.isConfigured) {
            return Result.failure(IllegalStateException("ИИ не настроен: укажите API-ключ в настройках ИИ."))
        }
        val messages = buildCuratorMessages(profile)
        val result: AiChatResult = try {
            withTimeoutOrNull(CURATOR_TIMEOUT_MS) {
                // AiClient only puts `reasoning_effort` on the wire when includeReasoning=true
                // (see buildChatRequestBody); AiChatResult.reasoning is simply ignored below.
                client.chat(
                    config = config,
                    messages = messages,
                    temperature = CURATOR_TEMPERATURE,
                    maxTokens = CURATOR_MAX_TOKENS,
                    jsonMode = true,
                    reasoningEffort = "low",
                    includeReasoning = true,
                )
            } ?: return Result.failure(
                AiException(AiErrorKind.TIMEOUT, "ИИ-куратор не ответил вовремя. Попробуйте обновить подборку ещё раз."),
            )
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            return Result.failure(curatorFailure(t))
        }
        val content = result.content.trim()
        if (content.isEmpty()) {
            val truncated = result.finishReason.equals("length", ignoreCase = true)
            return Result.failure(
                if (truncated) {
                    AiException(AiErrorKind.TRUNCATED, "Ответ ИИ обрезан по лимиту токенов. Попробуйте обновить подборку ещё раз.")
                } else {
                    AiException(AiErrorKind.EMPTY_RESPONSE, "ИИ вернул пустой ответ. Попробуйте ещё раз.")
                },
            )
        }
        val rawPicks = parseCuratorResponse(content)
        val picks = try {
            resolveCuratorPicks(rawPicks, profile, adultSourceIds)
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            return Result.failure(curatorFailure(t))
        }
        val cache = CuratorCache(
            profileHash = curatorProfileHash(profile),
            createdAt = clock(),
            adult = profile.adultAllowed,
            language = normalizeCuratorLanguage(profile.language),
            picks = picks,
        )
        saveCache(cache)
        return Result.success(cache)
    }

    /** Removes the persisted curator cache. */
    fun clearCache() {
        runCatching { prefs.edit().remove(KEY_CURATOR_CACHE).apply() }
    }

    /** Privacy gate: removes the cache when it was created with adult=true (or is unreadable/corrupt). */
    fun onAdultDisabled() {
        val cache = readCache()
        if (cache == null || cache.adult) clearCache()
    }

    // ------------------------------------------------------------------ catalog resolution

    /**
     * Resolves raw LLM picks to validated local catalog titles in the LLM's order. For each pick:
     * picks already in [CuratorProfileInput.libraryTitles] are skipped before any catalog call; the
     * search terms are primary title + up to 2 alt titles (cross-script preferred) + catalog query;
     * every `catalogSearch` result is scored against the pick's title + altTitles (exact normalized
     * match > fuzzy [titleMatchesAnyName] > no match), highest score wins (ties: higher rating, then
     * earlier term). Unresolved picks are dropped. Throws only when every catalog call failed (core
     * unavailable) so [refresh] can report a failure instead of caching an empty result.
     *
     * Language is not filtered here: `profile.language` shapes the prompt and cache validity only
     * (adult and in-library titles are the hard filters).
     */
    internal suspend fun resolveCuratorPicks(
        picks: List<RawCuratorPick>,
        profile: CuratorProfileInput,
        adultSourceIds: Set<String> = emptySet(),
    ): List<CuratorPick> {
        if (picks.isEmpty()) return emptyList()
        val library = profile.libraryTitles.map { it.trim() }.filter { it.isNotEmpty() }
        val resolved = ArrayList<Pair<TitleDto, String>>(picks.size)
        var searchCalls = 0
        var searchFailures = 0
        var lastFailure: Throwable? = null
        for (raw in picks) {
            val rawTitle = raw.title.trim()
            if (rawTitle.isEmpty()) continue
            val names = listOf(rawTitle) + raw.altTitles
            if (curatorNamesMatchLibrary(names, library)) continue
            val terms = curatorSearchTerms(raw)
            if (terms.isEmpty()) continue
            var bestTitle: TitleDto? = null
            var bestScore = 0
            var bestRating = -1f
            for (term in terms) {
                searchCalls++
                val items = try {
                    searchCatalog(term, profile.adultAllowed)
                } catch (c: CancellationException) {
                    throw c
                } catch (t: Throwable) {
                    searchFailures++
                    lastFailure = t
                    continue
                }
                for (item in items) {
                    if (item.key.isBlank()) continue
                    val score = curatorTitleMatchScore(item, names)
                    if (score <= 0) continue
                    val rating = ratingValue(item.rating) ?: 0f
                    if (score > bestScore || (score == bestScore && rating > bestRating)) {
                        bestTitle = item
                        bestScore = score
                        bestRating = rating
                    }
                }
                if (bestScore >= 2) break
            }
            val chosen = bestTitle ?: continue
            resolved.add(chosen to raw.why)
        }
        if (searchCalls > 0 && searchFailures == searchCalls) {
            throw lastFailure ?: IllegalStateException("Каталог недоступен")
        }
        return filterResolvedCuratorCandidates(resolved, profile, adultSourceIds = adultSourceIds)
    }

    private suspend fun searchCatalog(query: String, includeAdult: Boolean): List<TitleDto> {
        catalogOverride?.let { return it(query, includeAdult) }
        val repository = core ?: return emptyList()
        val response = withContext(Dispatchers.IO) {
            repository.catalogSearch(
                query = query,
                filter = FilterDto(excludeTags = emptyList(), sort = "relevance"),
                limit = CURATOR_CATALOG_LIMIT,
                offset = 0,
                includeAdult = includeAdult,
            )
        }
        return response.items
    }

    // ------------------------------------------------------------------ cache persistence

    private fun readCache(): CuratorCache? {
        val raw = runCatching { prefs.getString(KEY_CURATOR_CACHE, null) }.getOrNull() ?: return null
        return runCatching { cacheJson.decodeFromString(CuratorCache.serializer(), raw) }.getOrNull()
    }

    private fun saveCache(cache: CuratorCache) {
        runCatching {
            val raw = cacheJson.encodeToString(CuratorCache.serializer(), cache)
            prefs.edit().putString(KEY_CURATOR_CACHE, raw).apply()
        }
    }

    private fun curatorFailure(t: Throwable): Throwable = if (t is AiException) t else mapAiNetworkError(t)

    companion object {
        const val KEY_CURATOR_CACHE = "ai_curator_v1"
        const val CACHE_TTL_MS = 7L * 24 * 60 * 60 * 1000
        const val MAX_PICKS = 5

        /** Suggested UI text when a refresh succeeded with an empty [CuratorCache.picks]. */
        const val EMPTY_HINT = "Куратор пока не нашёл новых идей — попробуйте обновить"

        private val cacheJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    }
}

// ------------------------------------------------------------------ pure parsing (tolerant)

/**
 * Tolerantly parses the curator LLM output into raw picks: strips ``` fences ```/prose, extracts the
 * JSON object via [AiJson.extractJsonObject] (or a top-level JSON array when the model skipped the
 * wrapper), reads the `picks` array (`recommendations`/`items` accepted as fallbacks), accepts
 * objects or plain title strings, reads `altTitles`/`alt`/`alternativeTitles` as an array or a
 * string (`"A / B"` and `";"` are split), sanitizes/truncates every field (title 140, why 160,
 * alt 120, query 80, altTitles ≤ 4, picks ≤ 8), drops blank titles, dedupes by normalized title
 * (and against previously seen alt titles) and keeps the LLM's order. Garbage returns emptyList().
 * Never throws.
 */
internal fun parseCuratorResponse(raw: String): List<RawCuratorPick> {
    if (raw.isBlank()) return emptyList()
    val obj = AiJson.extractJsonObject(raw)
    val wrapped: JsonArray? = obj?.let {
        AiJson.arrayField(it, "picks")
            ?: AiJson.arrayField(it, "recommendations")
            ?: AiJson.arrayField(it, "items")
    }
    // A top-level JSON array (with or without prose) makes extractJsonObject return its first element,
    // so fall back to array extraction whenever no wrapped picks array was found.
    val array: JsonArray = wrapped ?: extractCuratorArray(raw) ?: return emptyList()
    val out = ArrayList<RawCuratorPick>(CURATOR_MAX_RAW_PICKS)
    val seen = HashSet<String>()
    for (element in array) {
        if (out.size >= CURATOR_MAX_RAW_PICKS) break
        val pick = rawCuratorPickFromElement(element) ?: continue
        val titleKey = normalizeWebTitle(pick.title)
        if (titleKey.isEmpty() || titleKey in seen) continue
        val altKeys = pick.altTitles.map { normalizeWebTitle(it) }.filter { it.isNotEmpty() }
        if (altKeys.any { it in seen }) continue
        seen.add(titleKey)
        seen.addAll(altKeys)
        out.add(pick)
    }
    return out
}

private fun extractCuratorArray(raw: String): JsonArray? {
    val text = raw.trim()
        .replace(Regex("^```[a-zA-Z]*\\s*"), "")
        .replace(Regex("\\s*```\\s*$"), "")
        .trim()
    (AiJson.parseJsonElement(text) as? JsonArray)?.let { return it }
    val start = text.indexOf('[')
    val end = text.lastIndexOf(']')
    if (start < 0 || end <= start) return null
    return AiJson.parseJsonElement(text.substring(start, end + 1)) as? JsonArray
}

private fun rawCuratorPickFromElement(element: JsonElement): RawCuratorPick? = when (element) {
    is JsonObject -> rawCuratorPickFromObject(element)
    is JsonPrimitive -> {
        if (!element.isString) {
            null
        } else {
            val title = sanitizeCuratorTitle(element.contentOrNull.orEmpty())
            if (title.isEmpty()) null else RawCuratorPick(title = title)
        }
    }
    else -> null
}

private fun rawCuratorPickFromObject(obj: JsonObject): RawCuratorPick? {
    val rawTitle = AiJson.stringField(obj, "title") ?: AiJson.stringField(obj, "name") ?: return null
    val title = sanitizeCuratorTitle(rawTitle)
    if (title.isEmpty()) return null
    val titleKey = normalizeWebTitle(title)
    val alts = ArrayList<String>(CURATOR_ALT_MAX)
    val seenAlts = HashSet<String>()
    for (key in CURATOR_ALT_KEYS) {
        for (rawAlt in flexibleCuratorStrings(obj[key])) {
            if (alts.size >= CURATOR_ALT_MAX) break
            val alt = sanitizeCuratorTitle(rawAlt, CURATOR_ALT_MAX_CHARS)
            if (alt.isEmpty()) continue
            val altKey = normalizeWebTitle(alt)
            if (altKey.isEmpty() || altKey == titleKey || !seenAlts.add(altKey)) continue
            alts.add(alt)
        }
    }
    val why = sanitizeCuratorWhyOptional(AiJson.stringField(obj, "why") ?: AiJson.stringField(obj, "reason"))
    val query = sanitizeCuratorQuery(AiJson.stringField(obj, "query") ?: AiJson.stringField(obj, "searchQuery"))
    return RawCuratorPick(title = title, altTitles = alts, why = why, query = query)
}

/** Accepts a JSON array of strings, a single string (split on `" / "` or `;`), or nothing. */
private fun flexibleCuratorStrings(element: JsonElement?): List<String> = when (element) {
    is JsonArray -> element.mapNotNull { item ->
        (item as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
    }
    is JsonPrimitive -> {
        val text = element.contentOrNull.orEmpty()
        if (text.contains(';') || text.contains(" / ")) {
            text.split(Regex("\\s+/\\s+|;")).map { it.trim() }.filter { it.isNotEmpty() }
        } else {
            listOfNotNull(element.contentOrNull)
        }
    }
    else -> emptyList()
}

// ------------------------------------------------------------------ pure sanitizers / matching / filtering

internal fun stripCuratorControlChars(raw: String): String {
    var needs = false
    for (ch in raw) {
        if (ch.code < 32 || ch.code == 127) {
            needs = true
            break
        }
    }
    if (!needs) return raw
    return buildString(raw.length) {
        raw.forEach { ch -> append(if (ch.code < 32 || ch.code == 127) ' ' else ch) }
    }
}

/** Trims whitespace and wrapping quotes/guillemets/backticks around a field value. */
internal fun stripCuratorWrapping(text: String): String = text.trim().trim(*CURATOR_QUOTE_CHARS).trim()

internal fun sanitizeCuratorTitle(raw: String, maxChars: Int = CURATOR_TITLE_MAX_CHARS): String {
    val clean = AiJson.collapseWhitespace(stripCuratorControlChars(raw))
    return AiJson.truncate(stripCuratorWrapping(clean), maxChars.coerceAtLeast(1))
}

/** Sanitized `why` or "" when the LLM omitted it. */
internal fun sanitizeCuratorWhyOptional(raw: String?): String {
    if (raw.isNullOrBlank()) return ""
    val clean = AiJson.collapseWhitespace(stripCuratorControlChars(raw))
    return AiJson.truncate(stripCuratorWrapping(clean), CURATOR_WHY_MAX_CHARS)
}

/** Sanitized `why` with the Russian fallback «Подходит под ваш вкус» when blank. */
internal fun sanitizeCuratorWhy(raw: String?): String =
    sanitizeCuratorWhyOptional(raw).ifEmpty { CURATOR_DEFAULT_WHY }

internal fun sanitizeCuratorQuery(raw: String?): String {
    if (raw.isNullOrBlank()) return ""
    val clean = stripCuratorWrapping(AiJson.collapseWhitespace(stripCuratorControlChars(raw)))
    val withoutPrefix = stripCuratorWrapping(clean.replace(CURATOR_QUERY_PREFIX, ""))
    return AiJson.truncate(withoutPrefix, CURATOR_QUERY_MAX_CHARS)
}

/**
 * Catalog search terms for one raw pick: primary title + up to 2 alternative names (cross-script
 * alternatives preferred by [candidateSearchNames], so a Russian title is also searched by its
 * English/romaji name), then the LLM `query` if non-blank. Normalized-dedupe, capped at [maxTerms].
 */
internal fun curatorSearchTerms(raw: RawCuratorPick, maxTerms: Int = CURATOR_MAX_SEARCH_TERMS): List<String> {
    if (maxTerms <= 0) return emptyList()
    val out = ArrayList<String>(minOf(maxTerms, CURATOR_MAX_SEARCH_TERMS))
    val seen = HashSet<String>()
    fun add(rawTerm: String) {
        if (out.size >= maxTerms) return
        val clean = AiJson.truncate(
            stripCuratorWrapping(AiJson.collapseWhitespace(stripCuratorControlChars(rawTerm))),
            CURATOR_SEARCH_NAME_MAX_CHARS,
        )
        if (clean.isEmpty()) return
        val key = normalizeWebTitle(clean)
        if (key.isNotEmpty() && seen.add(key)) out.add(clean)
    }
    candidateSearchNames(
        candidates = listOf(AiTitleCandidate(title = raw.title, altTitles = raw.altTitles)),
        maxCandidates = 1,
        maxNames = 3,
    ).forEach(::add)
    add(raw.query)
    return out
}

/**
 * How well a catalog [title] matches the pick's names: 2 = exact match after normalization
 * (case/punctuation/ё/spacing-insensitive) on the title or any alt title, 1 = fuzzy match via
 * [titleMatchesAnyName]/[titleStringsMatch], 0 = unrelated.
 */
internal fun curatorTitleMatchScore(title: TitleDto, names: List<String>): Int {
    val wanted = names.map { it.trim() }.filter { it.isNotEmpty() }
    if (wanted.isEmpty()) return 0
    val own = ArrayList<String>(1 + title.altTitles.size)
    if (title.title.isNotBlank()) own.add(title.title)
    title.altTitles.forEach { if (it.isNotBlank()) own.add(it) }
    if (own.isEmpty()) return 0
    val wantedCompact = wanted.map { normalizeWebTitle(it) }.filter { it.isNotEmpty() }.toSet()
    if (wantedCompact.isNotEmpty() && own.any { normalizeWebTitle(it) in wantedCompact }) return 2
    return if (titleMatchesAnyName(title, wanted)) 1 else 0
}

/** True when any of the pick's [names] fuzzy-matches any of the user's library titles. */
internal fun curatorNamesMatchLibrary(names: List<String>, libraryTitles: List<String>): Boolean {
    val wanted = names.map { it.trim() }.filter { it.isNotEmpty() }
    val library = libraryTitles.map { it.trim() }.filter { it.isNotEmpty() }
    if (wanted.isEmpty() || library.isEmpty()) return false
    for (name in wanted) {
        for (lib in library) {
            if (titleStringsMatch(name, lib)) return true
        }
    }
    return false
}

/**
 * Adult check for curator picks: [isAdultContent] (ADULT content rating or HENTAI/DOUJINSHI/GAME_CG/
 * ARTIST_CG content type) plus defense-in-depth on adult-only tag keys/labels (`adult`, `hentai`,
 * `mature`, «хентай», «эротика», `erotica`, «18+»).
 */
internal fun isCuratorAdultTitle(title: TitleDto): Boolean {
    if (title.isAdultContent()) return true
    return title.tags.any { tag ->
        normalizeTag(tag.key) in CURATOR_ADULT_TAG_KEYS || normalizeTag(tag.title) in CURATOR_ADULT_TAG_KEYS
    }
}

/**
 * Visibility gate for curator data while 18+ mode is off: adult content/tags OR a title coming from an
 * adult-marked source (source flags loaded from the parser catalogue). When [adultAllowed] is true nothing
 * is hidden.
 */
internal fun isCuratorTitleVisible(
    title: TitleDto,
    adultAllowed: Boolean,
    adultSourceIds: Set<String> = emptySet(),
): Boolean = adultAllowed || (!isCuratorAdultTitle(title) && title.sourceId !in adultSourceIds)

/**
 * Pure final filter applied to catalog-resolved `(title, why)` pairs in the LLM's order:
 * drops blank keys, duplicates by [TitleDto.key], adult titles while `!profile.adultAllowed`,
 * titles already in [CuratorProfileInput.libraryTitles] (fuzzy match on title + altTitles via
 * [titleMatchesAnyName]) and caps at [maxPicks]. `why` falls back to «Подходит под ваш вкус».
 */
internal fun filterResolvedCuratorCandidates(
    candidates: List<Pair<TitleDto, String>>,
    profile: CuratorProfileInput,
    maxPicks: Int = AiCurator.MAX_PICKS,
    adultSourceIds: Set<String> = emptySet(),
): List<CuratorPick> {
    if (candidates.isEmpty() || maxPicks <= 0) return emptyList()
    val library = profile.libraryTitles.map { it.trim() }.filter { it.isNotEmpty() }
    val out = ArrayList<CuratorPick>(minOf(maxPicks, candidates.size))
    val seenKeys = HashSet<String>()
    for ((title, rawWhy) in candidates) {
        if (out.size >= maxPicks) break
        val key = title.key.trim()
        if (key.isEmpty() || !seenKeys.add(key)) continue
        if (!isCuratorTitleVisible(title, profile.adultAllowed, adultSourceIds)) continue
        if (library.isNotEmpty() && titleMatchesAnyName(title, library)) continue
        out.add(CuratorPick(key = title.key, title = title, why = sanitizeCuratorWhy(rawWhy)))
    }
    return out
}

/**
 * Pure cache validity check: non-null, adult flag equals the current 18+ mode (so an adult cache is
 * never valid while 18+ is off, and a non-adult cache is not reused in 18+ mode), language matches
 * after [normalizeCuratorLanguage], `createdAt` is set and `now - createdAt <= CACHE_TTL_MS`
 * (a clock moved backwards keeps the cache valid). Defense-in-depth: a non-adult view never accepts
 * a cache containing an adult pick.
 */
internal fun isCuratorCacheUsable(
    cache: CuratorCache?,
    adultAllowed: Boolean,
    language: String,
    now: Long,
    adultSourceIds: Set<String> = emptySet(),
): Boolean {
    if (cache == null) return false
    if (cache.adult != adultAllowed) return false
    if (normalizeCuratorLanguage(cache.language) != normalizeCuratorLanguage(language)) return false
    if (cache.createdAt <= 0L) return false
    if (!adultAllowed && cache.picks.any { !isCuratorTitleVisible(it.title, false, adultSourceIds) }) return false
    return now - cache.createdAt <= AiCurator.CACHE_TTL_MS
}
