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
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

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
)

/** Pure parsing, validation and canonicalization of the LLM search plan. */
object AiIntentParser {
    const val MAX_QUERIES = 3
    const val MAX_INCLUDE_TAGS = 5
    const val MAX_EXCLUDE_TAGS = 4
    const val MAX_TITLE_HINTS = 5
    const val MAX_QUERY_LENGTH = 80
    const val MAX_TITLE_HINT_LENGTH = 90
    const val MAX_EXPLANATION = 200
    const val MAX_RAW_QUERY_LENGTH = 600

    val SORTS: Set<String> = setOf("relevance", "rating", "popularity")

    private val PLAN_KEYS = setOf(
        "queries", "query", "includeTags", "excludeTags", "tagMode", "sort", "explanation", "titleHints",
    )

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
        val hints = sanitizeTitleHints(rawHints)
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
        return "v1|$q|a=${if (adultAllowed) 1 else 0}|l=$lang"
    }

    /**
     * Search terms for local catalog FTS: plan queries + title hints + significant single tokens
     * (so «исекай оружие» also tries «исекай» and «оружие» separately). Deduped, capped at 9.
     */
    fun catalogSearchTerms(plan: AiSearchPlan, rawQuery: String): List<String> {
        val out = ArrayList<String>()
        val seen = HashSet<String>()
        fun add(raw: String) {
            val clean = sanitizeSearchQuery(raw, 120)
            if (clean.isEmpty()) return
            val key = normalizeTag(clean)
            if (key.isNotEmpty() && seen.add(key)) out.add(clean)
        }
        plan.queries.take(MAX_QUERIES).forEach(::add)
        plan.titleHints.take(2).forEach(::add)
        val tokenSource = (plan.queries + rawQuery).joinToString(" ")
        val tokens = extractKeywords(tokenSource).distinct().take(4)
        tokens.forEach(::add)
        if (out.isEmpty()) fallbackQueries(rawQuery).forEach(::add)
        return out.take(9)
    }

    /** Splits significant words (length >= 3, stop words removed, lowercased, ё -> е). */
    fun extractKeywords(text: String): List<String> = text.lowercase(Locale.ROOT)
        .replace('ё', 'е')
        .split(Regex("[^\\p{L}\\p{N}]+"))
        .map { it.trim() }
        .filter { it.length >= 3 && it !in STOP_WORDS }

    // ------------------------------------------------------------------ internals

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

    private fun read(prefs: SharedPreferences): LinkedHashMap<String, AiSearchPlan> {
        val raw = runCatching { prefs.getString(AiConfigStore.KEY_PLAN_CACHE, null) }.getOrNull() ?: return LinkedHashMap()
        val decoded = runCatching { json.decodeFromString(serializer, raw) }.getOrNull() ?: return LinkedHashMap()
        return LinkedHashMap(decoded)
    }
}
