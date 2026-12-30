package com.mangalume.reader.ai

import android.content.SharedPreferences
import com.mangalume.reader.data.ADULT_FILTER_TAG_IDS
import com.mangalume.reader.data.FilterDto
import com.mangalume.reader.data.TagInfo
import com.mangalume.reader.data.normalizeTag
import com.mangalume.reader.data.resolveTagInfo
import com.mangalume.reader.data.sanitized
import java.util.Locale
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

/**
 * A concrete existing manga/anime title the LLM recalled as matching the user's plot description
 * (v0.6.0 semantic AI search). [title] is the primary (preferably Russian official) name, [altTitles]
 * holds English / romaji / other known names used to resolve the work in sources and web catalogs.
 */
@Serializable
data class AiTitleCandidate(
    val title: String = "",
    val altTitles: List<String> = emptyList(),
    val why: String = "",
    val confidence: Float = 0f,
)

/** Structured search intent produced by the LLM (or by the deterministic fallback). */
@Serializable
data class AiSearchPlan(
    val queries: List<String> = emptyList(),
    val includeTags: List<String> = emptyList(),
    val excludeTags: List<String> = emptyList(),
    val tagMode: String = "all",
    val sort: String = "relevance",
    val explanation: String = "",
    val titleHints: List<String> = emptyList(),
    /** Concrete works recalled by the LLM for the described plot, most relevant first (semantic primary signal). */
    val titleCandidates: List<AiTitleCandidate> = emptyList(),
    /** Short plot/premise phrases extracted from the user's description (for FTS/web semantic queries). */
    val plotKeywords: List<String> = emptyList(),
)

/** Pure parsing, validation and canonicalization of the LLM search plan. */
object AiIntentParser {
    const val MAX_QUERIES = 5
    const val MAX_INCLUDE_TAGS = 5
    const val MAX_EXCLUDE_TAGS = 4
    const val MAX_TITLE_HINTS = 5
    const val MAX_QUERY_LENGTH = 80
    const val MAX_TITLE_HINT_LENGTH = 90
    const val MAX_EXPLANATION = 200
    const val MAX_RAW_QUERY_LENGTH = 600
    const val MAX_TITLE_CANDIDATES = 12
    const val MAX_TITLE_ALT = 5
    const val MAX_TITLE_CANDIDATE_CHARS = 140
    const val MAX_ALT_CHARS = 120
    const val MAX_WHY_CHARS = 160
    const val MAX_PLOT_KEYWORDS = 8
    const val MAX_PLOT_KEYWORD_CHARS = 80
    const val DEFAULT_TITLE_CONFIDENCE = 0.5f
    private const val MAX_FALLBACK_PLOT_KEYWORDS = MAX_PLOT_KEYWORDS
    /** Max terms returned by [catalogSearchTerms] / max single tokens mined there. */
    const val MAX_CATALOG_TERMS = 14
    const val MAX_CATALOG_TOKENS = 6
    /** Max terms returned by [stemmedSearchTerms] / max stems per term. */
    const val MAX_STEM_TERMS = 6
    const val MAX_STEM_TOKENS_PER_TERM = 6

    /**
     * Russian case/adjective/noun endings stripped by [russianStemToken], longest match first.
     * Includes -ием/-ией/-ия/-ию/-ии/-ого/-его/-ому/-ему/-ыми/-ими so that -ие/-ия stems line up
     * («оружие»/«оружием» -> «оруж», «армия»/«армией» -> «арм», «военный»/«военного» -> «военн»).
     */
    private val RU_WORD_ENDINGS: List<String> = listOf(
        "иями",
        "ием", "ией", "иях", "ого", "его", "ому", "ему", "ыми", "ими", "ями", "ами",
        "ия", "ию", "ии", "ах", "ях", "ов", "ев", "ей", "ой", "ий", "ый", "ом", "ем", "ам", "ям",
        "ую", "юю", "ая", "яя", "ое", "ее", "ые", "ие", "ых", "их", "им", "ым",
        "у", "ю", "а", "я", "о", "е", "ы", "и", "ь", "й",
    )

    val SORTS: Set<String> = setOf("relevance", "rating", "popularity")

    private val PLAN_KEYS = setOf(
        "queries", "query", "includeTags", "excludeTags", "tagMode", "sort", "explanation", "titleHints",
        "titleCandidates", "plotKeywords",
    )

    private val TITLE_ALT_KEYS = listOf("altTitles", "alt", "alternativeTitles")

    private val PLOT_EXCLUSION_SPLIT =
        Regex("\\s+(?:без|безо|кроме|исключая|without|excluding)\\s+", RegexOption.IGNORE_CASE)

    private val STOP_WORDS: Set<String> = setOf(
        // Russian
        "манга", "мангу", "манги", "манхой", "манхва", "манхву", "манхвы", "про", "для", "как", "что", "чтобы",
        "хочу", "хочется", "почитать", "поиск", "найти", "ищу", "нужна", "нужен", "нужно", "какая", "какие",
        "какой", "где", "или", "если", "есть", "без", "кроме", "не", "ни", "но", "на", "по", "из", "от", "до",
        "со", "во", "об", "обо", "при", "над", "под", "это", "эта", "этот", "эти", "мне", "меня", "мой", "моя",
        "мои", "все", "всё", "ещё", "еще", "уже", "только", "очень", "более", "самый", "самые", "лучшие",
        "лучших", "похожее", "похожий", "типа", "вроде", "история", "истории", "историю", "читал", "читала",
        "посоветуйте", "подбери", "подобрать", "дай", "пожалуйста", "что-нибудь", "чтото", "что-то", "какую",
        "какую-нибудь", "каких", "нибудь", "них", "его", "её", "ее", "они", "она", "оно", "бы", "же", "ли",
        // English
        "the", "and", "for", "with", "without", "about", "manga", "manhwa", "manhua", "comic", "comics", "read",
        "want", "looking", "search", "find", "some", "any", "from", "into", "that", "this", "like", "best", "good",
        "where", "what", "not", "but", "are", "has", "have", "his", "her", "its", "our", "your", "you", "who",
    )

    // ------------------------------------------------------------------ public API

    /**
     * Parses the LLM JSON (tolerating fences/prose), canonicalizes tags and falls back to a
     * deterministic plan built from the raw user text if the response is not usable JSON.
     * Never throws.
     */
    fun parsePlan(content: String, rawQuery: String, tags: List<TagInfo>, adultAllowed: Boolean): AiSearchPlan {
        val dict = AiTagCatalog.effective(tags)
        val obj = AiJson.extractJsonObject(content)
        if (obj != null) {
            planFromJsonObject(obj, rawQuery, dict, adultAllowed)?.let { return it }
        }
        return fallbackPlan(rawQuery, dict, adultAllowed)
    }

    /** Builds a plan from an already parsed JSON object; null when it has no recognized plan fields. */
    fun planFromJsonObject(
        obj: JsonObject,
        rawQuery: String,
        tags: List<TagInfo>,
        adultAllowed: Boolean,
    ): AiSearchPlan? {
        if (obj.keys.none { it in PLAN_KEYS }) return null
        val dict = AiTagCatalog.effective(tags)
        val rawQueries = AiJson.stringListField(obj, "queries") +
            listOfNotNull(AiJson.stringField(obj, "query"))
        val rawInclude = AiJson.stringListField(obj, "includeTags")
        val rawExclude = AiJson.stringListField(obj, "excludeTags")
        val rawHints = AiJson.stringListField(obj, "titleHints")
        val rawExplanation = AiJson.stringField(obj, "explanation")

        val queries = sanitizeQueries(rawQueries, rawQuery)
        val include = canonicalizeIncludeTags(rawInclude, dict, adultAllowed)
        val exclude = canonicalizeExcludeTags(rawExclude, dict, include, adultAllowed)
        val titleCandidates = parseTitleCandidates(obj["titleCandidates"])
        var hints = sanitizeTitleHints(rawHints)
        if (hints.isEmpty() && titleCandidates.isNotEmpty()) {
            // Legacy field: mirror the top recalled works' primary titles for old web/catalog consumers.
            hints = sanitizeTitleHints(titleCandidates.map { it.title })
        }
        val rawPlot = flexibleStringList(obj["plotKeywords"]).ifEmpty { flexibleStringList(obj["keywords"]) }
        var plotKeywords = sanitizePlotKeywords(rawPlot)
        if (plotKeywords.isEmpty()) plotKeywords = derivePlotKeywords(rawQuery, MAX_FALLBACK_PLOT_KEYWORDS)
        val mode = if (include.isEmpty()) "all" else normalizeTagMode(AiJson.stringField(obj, "tagMode"))
        val sort = normalizeSort(AiJson.stringField(obj, "sort"))
        val explanation = sanitizeExplanation(rawExplanation, include, exclude, dict, rawQuery)
        return AiSearchPlan(
            queries = queries,
            includeTags = include,
            excludeTags = exclude,
            tagMode = mode,
            sort = sort,
            explanation = explanation,
            titleHints = hints,
            titleCandidates = titleCandidates,
            plotKeywords = plotKeywords,
        )
    }

    /** Deterministic fallback: keyword queries + simple on-device tag mentions + generic explanation. */
    fun fallbackPlan(rawQuery: String, tags: List<TagInfo>, adultAllowed: Boolean): AiSearchPlan {
        val dict = AiTagCatalog.effective(tags)
        val clean = AiJson.collapseWhitespace(rawQuery).take(MAX_RAW_QUERY_LENGTH)
        val (detectedInclude, detectedExclude) = detectTagMentions(clean, dict, adultAllowed)
        val queries = fallbackQueries(clean)
        val explanation = if (clean.isNotEmpty()) {
            "Подбираю по запросу: «${AiJson.truncate(clean, 120)}»"
        } else {
            "Подбираю тайтлы по вашему описанию."
        }
        return AiSearchPlan(
            queries = queries,
            includeTags = detectedInclude,
            excludeTags = detectedExclude,
            tagMode = "all",
            sort = "relevance",
            explanation = AiJson.truncate(explanation, MAX_EXPLANATION),
            titleHints = emptyList(),
            titleCandidates = emptyList(),
            plotKeywords = derivePlotKeywords(clean, MAX_FALLBACK_PLOT_KEYWORDS),
        )
    }

    /** Concise keyword queries for the local fallback: keywords first, then the raw sentence. */
    fun fallbackQueries(rawQuery: String): List<String> {
        val clean = sanitizeSearchQuery(rawQuery, 240)
        if (clean.isEmpty()) return emptyList()
        val out = ArrayList<String>(2)
        val seen = HashSet<String>()
        // Keywords come from the positive part of the request («... без гарема» -> drop «гарема»).
        val positive = clean.split(Regex("\\s+(?:без|безо|не|кроме|исключая|without|excluding)\\s+", RegexOption.IGNORE_CASE))
            .firstOrNull().orEmpty().trim().ifEmpty { clean }
        val keywords = extractKeywords(positive).take(5).joinToString(" ")
        if (keywords.isNotEmpty()) {
            val q = AiJson.truncate(keywords, MAX_QUERY_LENGTH)
            if (seen.add(normalizeTag(q))) out.add(q)
        }
        val full = AiJson.truncate(clean, MAX_QUERY_LENGTH)
        if (seen.add(normalizeTag(full))) out.add(full)
        return out.take(MAX_QUERIES)
    }

    fun sanitizeQueries(rawQueries: List<String>, rawQuery: String): List<String> {
        val out = ArrayList<String>(MAX_QUERIES)
        val seen = HashSet<String>()
        for (raw in rawQueries) {
            val clean = sanitizeSearchQuery(raw, 160)
            if (clean.isEmpty()) continue
            val short = AiJson.truncate(clean, MAX_QUERY_LENGTH)
            if (seen.add(normalizeTag(short))) out.add(short)
            if (out.size >= MAX_QUERIES) break
        }
        if (out.isEmpty()) {
            for (q in fallbackQueries(rawQuery)) {
                if (seen.add(normalizeTag(q))) out.add(q)
                if (out.size >= MAX_QUERIES) break
            }
        }
        return out
    }

    fun sanitizeSearchQuery(raw: String, maxLen: Int = MAX_QUERY_LENGTH): String {
        var text = AiJson.collapseWhitespace(raw)
        text = text.trim('"', '\'', '«', '»', '`', '“', '”', '„')
        text = text.replace(Regex("^(?:поиск|search|найти|запрос)\\s*[:\\-—]\\s*", RegexOption.IGNORE_CASE), "")
        return AiJson.truncate(text.trim(), maxLen.coerceAtLeast(1))
    }

    fun normalizeTagMode(raw: String?): String {
        val value = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return if (value in setOf("any", "or", "или", "anyof")) "any" else "all"
    }

    fun normalizeSort(raw: String?): String {
        val value = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return if (value in SORTS) value else "relevance"
    }

    /**
     * Resolves raw tags (ids, Russian labels, aliases, even comma-joined strings) to canonical ids.
     * Unknown tags are dropped; adult-gated tags are dropped while 18+ mode is off; deduped and capped.
     */
    fun canonicalizeIncludeTags(
        raw: List<String>,
        tags: List<TagInfo>,
        adultAllowed: Boolean,
        limit: Int = MAX_INCLUDE_TAGS,
    ): List<String> {
        val dict = AiTagCatalog.effective(tags)
        val out = ArrayList<String>()
        for (item in expandRawTags(raw)) {
            val info = resolveTagInfo(item, dict) ?: continue
            if (!adultAllowed && info.id in ADULT_FILTER_TAG_IDS) continue
            if (info.id !in out) out.add(info.id)
            if (out.size >= limit) break
        }
        return out
    }

    fun canonicalizeExcludeTags(
        raw: List<String>,
        tags: List<TagInfo>,
        includeTags: List<String>,
        adultAllowed: Boolean,
        limit: Int = MAX_EXCLUDE_TAGS,
    ): List<String> {
        val dict = AiTagCatalog.effective(tags)
        val out = ArrayList<String>()
        for (item in expandRawTags(raw)) {
            val info = resolveTagInfo(item, dict) ?: continue
            if (!adultAllowed && info.id in ADULT_FILTER_TAG_IDS) continue
            if (info.id in includeTags) continue
            if (info.id !in out) out.add(info.id)
            if (out.size >= limit) break
        }
        return out
    }

    /**
     * Tolerant parser for `titleCandidates`: accepts objects `{title, altTitles|alt|alternativeTitles,
     * why|reason, confidence}` and plain strings. Sanitizes, dedupes by normalized title/alt names,
     * keeps the LLM's relevance order and caps at [MAX_TITLE_CANDIDATES].
     */
    fun parseTitleCandidates(element: JsonElement?): List<AiTitleCandidate> {
        val array = element as? JsonArray ?: return emptyList()
        val out = ArrayList<AiTitleCandidate>(MAX_TITLE_CANDIDATES)
        val seen = HashSet<String>()
        for (item in array) {
            if (out.size >= MAX_TITLE_CANDIDATES) break
            val candidate = when (item) {
                is JsonObject -> candidateFromObject(item)
                is JsonPrimitive -> candidateFromPlainTitle(item.contentOrNull)
                else -> null
            } ?: continue
            val key = normalizeTag(candidate.title)
            if (key.isEmpty() || !seen.add(key)) continue
            // A work already listed under another candidate's alternative name is a duplicate.
            if (candidate.altTitles.any { normalizeTag(it) in seen }) continue
            candidate.altTitles.forEach { alt ->
                val altKey = normalizeTag(alt)
                if (altKey.isNotEmpty()) seen.add(altKey)
            }
            out.add(candidate)
        }
        return out
    }

    /** Sanitizes free-form plot keywords/phrases: collapses whitespace, trims, dedupes, caps. */
    fun sanitizePlotKeywords(raw: List<String>): List<String> {
        val out = ArrayList<String>(MAX_PLOT_KEYWORDS)
        val seen = HashSet<String>()
        for (item in raw) {
            if (out.size >= MAX_PLOT_KEYWORDS) break
            val clean = sanitizeSearchQuery(item, 140)
            if (clean.isEmpty()) continue
            val short = AiJson.truncate(clean, MAX_PLOT_KEYWORD_CHARS)
            val key = normalizeTag(short)
            if (key.isNotEmpty() && seen.add(key)) out.add(short)
        }
        return out
    }

    /**
     * Conservative fallback for plot keywords when the LLM did not return any: significant words of
     * the positive part of the request (the clause after «без/кроме/without …» is dropped), up to
     * [MAX_PLOT_KEYWORDS].
     */
    fun derivePlotKeywords(rawQuery: String, limit: Int = MAX_FALLBACK_PLOT_KEYWORDS): List<String> {
        if (limit <= 0) return emptyList()
        val clean = sanitizeSearchQuery(rawQuery, 240)
        if (clean.isEmpty()) return emptyList()
        val positive = clean.split(PLOT_EXCLUSION_SPLIT).firstOrNull().orEmpty().trim().ifEmpty { clean }
        return extractKeywords(positive).distinct().take(limit.coerceAtMost(MAX_PLOT_KEYWORDS))
    }

    fun sanitizeTitleHints(raw: List<String>): List<String> {
        val out = ArrayList<String>(MAX_TITLE_HINTS)
        val seen = HashSet<String>()
        for (item in raw) {
            val clean = sanitizeSearchQuery(item, 140)
            if (clean.isEmpty()) continue
            val short = AiJson.truncate(clean, MAX_TITLE_HINT_LENGTH)
            val key = normalizeTag(short)
            if (key.isNotEmpty() && seen.add(key)) out.add(short)
            if (out.size >= MAX_TITLE_HINTS) break
        }
        return out
    }

    fun sanitizeExplanation(
        raw: String?,
        includeTags: List<String>,
        excludeTags: List<String>,
        tags: List<TagInfo>,
        rawQuery: String,
    ): String {
        var text = AiJson.collapseWhitespace(raw)
        text = text.trim('"', '\'', '«', '»', '`', '“', '”')
        if (text.isEmpty()) {
            text = when {
                includeTags.isNotEmpty() -> {
                    val dict = AiTagCatalog.effective(tags)
                    val labels = includeTags.mapNotNull { id -> resolveTagInfo(id, dict)?.label }
                    "Подбираю: ${labels.joinToString(", ")}"
                }
                else -> if (rawQuery.isBlank()) "Подбираю тайтлы по вашему описанию."
                else "Подбираю тайтлы по запросу «${AiJson.truncate(AiJson.collapseWhitespace(rawQuery), 100)}»"
            }
        }
        return AiJson.truncate(text, MAX_EXPLANATION)
    }

    /** Filter passed to the local catalog (adult gating is applied separately via includeAdult + item checks). */
    fun filterForPlan(plan: AiSearchPlan, adultAllowed: Boolean): FilterDto = FilterDto(
        includeTags = plan.includeTags,
        excludeTags = plan.excludeTags,
        tagMode = if (plan.includeTags.size >= 2) normalizeTagMode(plan.tagMode) else "all",
        sort = normalizeSort(plan.sort),
    ).sanitized(adultAllowed)

    /** Cache key: normalized query + 18+ mode + content language (+ cache schema version). */
    fun planCacheKey(query: String, adultAllowed: Boolean, language: String): String {
        val q = AiJson.collapseWhitespace(query).lowercase(Locale.ROOT).replace('ё', 'е').take(MAX_RAW_QUERY_LENGTH)
        val lang = language.trim().lowercase(Locale.ROOT).ifEmpty { "ru" }
        return "v3|$q|a=${if (adultAllowed) 1 else 0}|l=$lang"
    }

    /**
     * Search terms for local catalog FTS: plan queries (up to [MAX_QUERIES]), plot keywords, title hints
     * (up to 2) + significant single tokens from queries/plotKeywords/rawQuery (so «исекай оружие» also
     * tries «исекай» and «оружие» separately). Deduped, capped at [MAX_CATALOG_TERMS] (14).
     */
    fun catalogSearchTerms(plan: AiSearchPlan, rawQuery: String): List<String> {
        val out = ArrayList<String>()
        val seen = HashSet<String>()
        fun add(raw: String) {
            if (out.size >= MAX_CATALOG_TERMS) return
            val clean = sanitizeSearchQuery(raw, 120)
            if (clean.isEmpty()) return
            val key = normalizeTag(clean)
            if (key.isNotEmpty() && seen.add(key)) out.add(clean)
        }
        plan.queries.take(MAX_QUERIES).forEach(::add)
        plan.plotKeywords.take(MAX_PLOT_KEYWORDS).forEach(::add)
        plan.titleHints.take(2).forEach(::add)
        val tokenSource = (plan.queries + plan.plotKeywords + rawQuery).joinToString(" ")
        val tokens = extractKeywords(tokenSource).distinct().take(MAX_CATALOG_TOKENS)
        tokens.forEach(::add)
        if (out.isEmpty()) fallbackQueries(rawQuery).forEach(::add)
        return out.take(MAX_CATALOG_TERMS)
    }

    /** Splits significant words (length >= 3, stop words removed, lowercased, ё -> е). */
    fun extractKeywords(text: String): List<String> = text.lowercase(Locale.ROOT)
        .replace('ё', 'е')
        .split(Regex("[^\\p{L}\\p{N}]+"))
        .map { it.trim() }
        .filter { it.length >= 3 && it !in STOP_WORDS }

    /**
     * Pure Russian inflection tolerance for a single token: lowercases, normalizes ё -> е and, for
     * purely Cyrillic words of 4+ chars, strips common case/adjective/noun endings (longest match first,
     * stem kept >= 3 chars). Latin/digit/mixed tokens are returned lowercased/ё-normalized unchanged;
     * words shorter than 4 chars are left as is. Words ending in -ай keep the -й so nominatives like
     * «исекай» stay intact; oblique forms still collapse to a prefix of it («исекая» -> «исека»).
     * The result is always a prefix of the normalized token, so prefix matching (FTS `stem*` / Rust
     * prefix fallback) matches the original inflected form.
     * Examples: «огнестрельным» -> «огнестрельн», «огнестрельное» -> «огнестрельн», «оружием» -> «оруж»,
     * «оружие» -> «оруж», «мужчины» -> «мужчин», «мире» -> «мир», «исекай» -> «исекай», "guns" -> "guns".
     */
    fun russianStemToken(token: String): String {
        val raw = token.trim().lowercase(Locale.ROOT).replace('ё', 'е')
        if (raw.length < 4) return raw
        if (!raw.all { it in 'а'..'я' }) return raw
        for (ending in RU_WORD_ENDINGS) {
            if (!raw.endsWith(ending)) continue
            // Keep the nominative -ай ending intact («исекай», «самурай», «случай»).
            if (ending == "й" && raw.endsWith("ай")) continue
            val stem = raw.substring(0, raw.length - ending.length)
            if (stem.length >= 3) return stem
        }
        return raw
    }

    /**
     * Stemmed search terms for FTS/catalog retrieval: takes up to the first 4 plotKeywords, first 3
     * queries and the raw query, tokenizes each phrase with [extractKeywords], stems every token with
     * [russianStemToken], joins unique stems with spaces (at most [MAX_STEM_TOKENS_PER_TERM] per term),
     * drops empty terms, dedupes and caps at [MAX_STEM_TERMS] (6).
     * Examples: «огнестрельным оружием» -> «огнестрельн оруж»; «исекай с огнестрельным оружием» ->
     * «исекай огнестрельн оруж»; «мир без мужчин» -> «мир мужчин»; «guns military isekai» unchanged.
     */
    fun stemmedSearchTerms(plan: AiSearchPlan, rawQuery: String): List<String> {
        val out = ArrayList<String>(MAX_STEM_TERMS)
        val seen = HashSet<String>()
        fun addPhrase(phrase: String) {
            if (out.size >= MAX_STEM_TERMS) return
            val stems = extractKeywords(phrase)
                .map { russianStemToken(it) }
                .filter { it.isNotEmpty() }
                .distinct()
                .take(MAX_STEM_TOKENS_PER_TERM)
            if (stems.isEmpty()) return
            val term = stems.joinToString(" ")
            if (seen.add(normalizeTag(term))) out.add(term)
        }
        plan.plotKeywords.take(4).forEach(::addPhrase)
        plan.queries.take(3).forEach(::addPhrase)
        addPhrase(rawQuery)
        return out.take(MAX_STEM_TERMS)
    }

    // ------------------------------------------------------------------ internals

    private fun candidateFromObject(obj: JsonObject): AiTitleCandidate? {
        val rawTitle = AiJson.stringField(obj, "title") ?: AiJson.stringField(obj, "name") ?: return null
        val title = sanitizeSearchQuery(rawTitle, MAX_TITLE_CANDIDATE_CHARS)
        if (title.isEmpty()) return null
        val titleKey = normalizeTag(title)
        val rawAlts = ArrayList<String>()
        for (key in TITLE_ALT_KEYS) rawAlts.addAll(flexibleStringList(obj[key]))
        val alts = ArrayList<String>(MAX_TITLE_ALT)
        val seenAlts = HashSet<String>()
        for (raw in rawAlts) {
            if (alts.size >= MAX_TITLE_ALT) break
            val alt = sanitizeSearchQuery(raw, MAX_ALT_CHARS)
            if (alt.isEmpty()) continue
            val altKey = normalizeTag(alt)
            if (altKey.isEmpty() || altKey == titleKey || !seenAlts.add(altKey)) continue
            alts.add(alt)
        }
        val rawWhy = AiJson.stringField(obj, "why") ?: AiJson.stringField(obj, "reason")
        val why = AiJson.truncate(
            AiJson.collapseWhitespace(rawWhy).trim('"', '\'', '«', '»', '`', '“', '”'),
            MAX_WHY_CHARS,
        )
        return AiTitleCandidate(
            title = title,
            altTitles = alts,
            why = why,
            confidence = parseConfidence(obj["confidence"]),
        )
    }

    private fun candidateFromPlainTitle(raw: String?): AiTitleCandidate? {
        val title = sanitizeSearchQuery(raw.orEmpty(), MAX_TITLE_CANDIDATE_CHARS)
        if (title.isEmpty()) return null
        return AiTitleCandidate(title = title, confidence = DEFAULT_TITLE_CONFIDENCE)
    }

    private fun parseConfidence(element: JsonElement?): Float {
        val value = (element as? JsonPrimitive)?.doubleOrNull ?: return DEFAULT_TITLE_CONFIDENCE
        if (value.isNaN()) return DEFAULT_TITLE_CONFIDENCE
        return value.coerceIn(0.0, 1.0).toFloat()
    }

    /** Accepts a JSON array of primitives or a single string/number primitive. */
    private fun flexibleStringList(element: JsonElement?): List<String> = when (element) {
        is JsonArray -> element.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        is JsonPrimitive -> listOfNotNull(element.contentOrNull)
        else -> emptyList()
    }

    private fun expandRawTags(raw: List<String>): List<String> {
        val out = ArrayList<String>()
        for (entry in raw) {
            val clean = AiJson.collapseWhitespace(entry)
            if (clean.isEmpty()) continue
            out.add(clean)
            if (clean.any { it == ',' || it == ';' || it == '|' || it == '/' }) {
                clean.split(',', ';', '|', '/').forEach { part ->
                    val piece = part.trim()
                    if (piece.isNotEmpty()) out.add(piece)
                }
            }
        }
        return out
    }

    private fun detectTagMentions(
        query: String,
        dict: List<TagInfo>,
        adultAllowed: Boolean,
    ): Pair<List<String>, List<String>> {
        if (query.isBlank()) return emptyList<String>() to emptyList()
        val normText = normalizeTag(query)
        if (normText.isEmpty()) return emptyList<String>() to emptyList()
        val include = ArrayList<String>()
        val exclude = ArrayList<String>()
        for (tag in dict) {
            if (!adultAllowed && tag.id in ADULT_FILTER_TAG_IDS) continue
            val baseNames = buildList {
                add(tag.label)
                addAll(tag.aliases)
            }.map { normalizeTag(it) }.filter { it.length >= 4 || it == normalizeTag(tag.label) && it.length >= 3 }
                .distinct()
            // Russian inflections of names ending in -й/-ь: «без хентая» must match the tag «Хентай».
            val names = baseNames.flatMap { name ->
                if (name.length >= 5 && (name.endsWith("й") || name.endsWith("ь"))) {
                    listOf(name, name.dropLast(1))
                } else {
                    listOf(name)
                }
            }.distinct().sortedByDescending { it.length }
            var classification: Int = 0 // 0 none, 1 include, 2 exclude
            for (name in names) {
                var from = 0
                while (true) {
                    val idx = normText.indexOf(name, from)
                    if (idx < 0) break
                    val prefix = normText.substring(0, idx)
                    val excluded = listOf("без", "безо", "не", "кроме", "исключая", "excluding", "without").any { prefix.endsWith(it) }
                    if (excluded) {
                        classification = 2
                        break
                    } else {
                        classification = 1
                    }
                    from = idx + name.length
                }
                if (classification == 2) break
            }
            when (classification) {
                1 -> if (tag.id !in include && tag.id !in exclude && include.size < 3) include.add(tag.id)
                2 -> if (tag.id !in exclude && exclude.size < 2) {
                    exclude.add(tag.id)
                    include.remove(tag.id)
                }
            }
        }
        return include to exclude
    }
}

/** Persistent plan cache in SharedPreferences (last 40 plans). */
object AiPlanCache {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    private val serializer = MapSerializer(String.serializer(), AiSearchPlan.serializer())

    fun get(prefs: SharedPreferences, key: String): AiSearchPlan? = read(prefs)[key]?.takeIf { it.queries.isNotEmpty() }

    fun put(prefs: SharedPreferences, key: String, plan: AiSearchPlan) {
        val map = read(prefs)
        map.remove(key)
        map[key] = plan
        while (map.size > AiConfigStore.PLAN_CACHE_LIMIT) {
            val first = map.keys.firstOrNull() ?: break
            map.remove(first)
        }
        runCatching {
            prefs.edit().putString(AiConfigStore.KEY_PLAN_CACHE, json.encodeToString(serializer, map)).apply()
        }
    }

    fun clear(prefs: SharedPreferences) {
        runCatching { prefs.edit().remove(AiConfigStore.KEY_PLAN_CACHE).apply() }
    }

    /**
     * True when [key] was produced by [AiIntentParser.planCacheKey] with 18+ mode allowed. The key layout
     * is `v3|<query>|a=<0|1>|l=<lang>`, so the flag is read from the second-to-last segment (a `|a=1|`
     * substring inside the user's query never produces a false positive).
     */
    fun isAdultKey(key: String): Boolean {
        val parts = key.split('|')
        return parts.size >= 4 && parts[parts.size - 2] == "a=1"
    }

    /** Removes every cached plan created while 18+ mode was allowed (keys ending in `|a=1|l=...`). */
    fun removeAdult(prefs: SharedPreferences) {
        val map = read(prefs)
        var removed = false
        val iterator = map.keys.iterator()
        while (iterator.hasNext()) {
            if (isAdultKey(iterator.next())) {
                iterator.remove()
                removed = true
            }
        }
        if (!removed) return
        runCatching {
            if (map.isEmpty()) prefs.edit().remove(AiConfigStore.KEY_PLAN_CACHE).apply()
            else prefs.edit().putString(AiConfigStore.KEY_PLAN_CACHE, json.encodeToString(serializer, map)).apply()
        }
    }

    private fun read(prefs: SharedPreferences): LinkedHashMap<String, AiSearchPlan> {
        val raw = runCatching { prefs.getString(AiConfigStore.KEY_PLAN_CACHE, null) }.getOrNull() ?: return LinkedHashMap()
        val decoded = runCatching { json.decodeFromString(serializer, raw) }.getOrNull() ?: return LinkedHashMap()
        return LinkedHashMap(decoded)
    }
}

/**
 * Privacy side-channel for the AI search history: remembers which queries were recorded while 18+ mode
 * was allowed, so switching 18+ off can hide/remove those entries. The history itself is persisted as a
 * plain `List<String>` by [AiConfigStore] (a file outside this feature's ownership), so this keeps its own
 * prefs key and stays fully backward-compatible: an absent/corrupt key means "no adult-marked queries".
 */
object AiAdultHistory {
    const val KEY_ADULT_HISTORY = "ai_history_adult_v1"
    private const val LIMIT = 100
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(String.serializer())
    private val lock = Any()

    /** Case-insensitive normalized key matching how [AiConfigStore] dedupes history entries. */
    fun queryKey(raw: String): String = AiConfigStore.cleanHistoryQuery(raw).lowercase(Locale.ROOT)

    fun load(prefs: SharedPreferences): Set<String> = synchronized(lock) { loadLocked(prefs) }

    fun markAdult(prefs: SharedPreferences, rawQuery: String) {
        val key = queryKey(rawQuery)
        if (key.isEmpty()) return
        synchronized(lock) {
            val current = loadLocked(prefs)
            if (key in current) return
            val updated = LinkedHashSet(current)
            updated.add(key)
            while (updated.size > LIMIT) {
                val oldest = updated.firstOrNull() ?: break
                updated.remove(oldest)
            }
            writeLocked(prefs, updated)
        }
    }

    fun remove(prefs: SharedPreferences, rawQuery: String) {
        val key = queryKey(rawQuery)
        if (key.isEmpty()) return
        synchronized(lock) {
            val current = loadLocked(prefs)
            if (key !in current) return
            writeLocked(prefs, LinkedHashSet(current).apply { remove(key) })
        }
    }

    fun clear(prefs: SharedPreferences) {
        synchronized(lock) { runCatching { prefs.edit().remove(KEY_ADULT_HISTORY).apply() } }
    }

    /** History entries visible to the user: drops adult-marked queries unless [adultAllowed]. */
    fun visibleHistory(history: List<String>, adultKeys: Set<String>, adultAllowed: Boolean): List<String> {
        if (adultAllowed || adultKeys.isEmpty()) return history
        return history.filterNot { queryKey(it) in adultKeys }
    }

    private fun loadLocked(prefs: SharedPreferences): LinkedHashSet<String> {
        val raw = runCatching { prefs.getString(KEY_ADULT_HISTORY, null) }.getOrNull() ?: return LinkedHashSet()
        val decoded = runCatching { json.decodeFromString(serializer, raw) }.getOrNull() ?: return LinkedHashSet()
        return decoded.map { queryKey(it) }.filter { it.isNotEmpty() }.toCollection(LinkedHashSet())
    }

    private fun writeLocked(prefs: SharedPreferences, keys: Set<String>) {
        runCatching {
            if (keys.isEmpty()) {
                prefs.edit().remove(KEY_ADULT_HISTORY).apply()
            } else {
                prefs.edit().putString(KEY_ADULT_HISTORY, json.encodeToString(serializer, keys.toList())).apply()
            }
        }
    }
}

/**
 * Gate for coalescing high-frequency provisional result publishes (live per-source callbacks, enrichment).
 * Publishes when forced, on the first publish, when the minimum interval elapsed, or if the clock moved back.
 */
internal fun shouldPublishProvisional(
    force: Boolean,
    now: Long,
    lastPublishedAt: Long,
    minIntervalMs: Long,
): Boolean {
    if (force || lastPublishedAt <= 0L) return true
    if (now < lastPublishedAt) return true
    return now - lastPublishedAt >= minIntervalMs
}
