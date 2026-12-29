package com.mangalume.reader.ai

import com.mangalume.reader.data.TagInfo
import com.mangalume.reader.data.buildAliasIndex
import com.mangalume.reader.data.buildTagLabelMap
import com.mangalume.reader.data.canonicalTagIds
import com.mangalume.reader.data.normalizeTag
import com.mangalume.reader.data.ratingValue
import com.mangalume.reader.sources.TitleDto
import java.util.Locale
import kotlin.math.ln
import kotlin.math.max
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

enum class AiOrigin(val label: String) {
    CATALOG("каталог"),
    LIVE("онлайн-источник"),
    WEB_RESOLVED("найден в сети"),
}

/** One playable/local search result shown as a TitleCard. */
data class AiResultItem(
    val title: TitleDto,
    val reason: String,
    val matchedTags: List<String> = emptyList(),
    val origin: AiOrigin = AiOrigin.CATALOG,
    val score: Float = 0f,
    val webInformed: Boolean = false,
)

/** A web-discovered title that could not be resolved to any enabled source (never a fake playable card). */
data class AiWebTitle(
    val id: String,
    val title: String,
    val altTitle: String? = null,
    val site: String,
    val description: String? = null,
    val url: String? = null,
    val reason: String = "",
)

data class AiPick(val id: String, val reason: String)

data class AiRankingResult(
    val picks: List<AiPick> = emptyList(),
    val extraQueries: List<String> = emptyList(),
    val webSummary: String? = null,
)

data class LocalCandidate(
    val title: TitleDto,
    val origin: AiOrigin = AiOrigin.CATALOG,
)

data class RankedLocal(
    val title: TitleDto,
    val canonicalTags: Set<String>,
    val origin: AiOrigin,
    val score: Float,
    val matchedTags: List<String>,
    val reason: String,
)

data class RankedWeb(
    val mention: WebMention,
    val canonicalTags: Set<String>,
    val score: Float,
    val matchedLabels: List<String>,
    val matchedTitles: Boolean,
    val reason: String,
)

data class LlmCandidate(
    val id: String,
    val title: String,
    val alt: String = "",
    val tags: List<String> = emptyList(),
    val rating: Float? = null,
    val origin: String = "catalog",
    val desc: String = "",
    val web: String = "",
)

/** Deterministic local ranking + LLM pick validation + final result assembly (all pure JVM). */
object AiRanking {
    const val MAX_LOCAL_RESULTS = 24
    const val MAX_WEB_ONLY = 6
    const val MAX_LLM_LOCAL = 26
    const val MAX_LLM_WEB = 12

    // ------------------------------------------------------------------ local ranking

    fun rankLocalTitles(
        candidates: List<LocalCandidate>,
        plan: AiSearchPlan,
        rawQuery: String,
        tags: List<TagInfo>,
    ): List<RankedLocal> {
        if (candidates.isEmpty()) return emptyList()
        val dict = AiTagCatalog.effective(tags)
        val aliasIndex = buildAliasIndex(dict)
        val labelMap = buildTagLabelMap(dict)
        val include = plan.includeTags.distinct()
        val exclude = plan.excludeTags.map { it.lowercase(Locale.ROOT) }.toSet()
        val tagWeights = include.mapIndexed { index, id -> id to (3.2f - 0.25f * index).coerceAtLeast(1.8f) }.toMap()
        val queryPhrases = plan.queries.map { normalizeText(it) }.filter { it.isNotEmpty() }
        val queryTokens = (plan.queries + rawQuery).flatMap { AiIntentParser.extractKeywords(it) }.distinct().take(14)
        val hintNorms = plan.titleHints.map { normalizeText(it) }.filter { it.isNotEmpty() }
        val ratingWeight = when (AiIntentParser.normalizeSort(plan.sort)) {
            "rating" -> 0.8f
            "popularity" -> 0.5f
            else -> 0.35f
        }
        val seen = HashSet<String>()
        val out = ArrayList<RankedLocal>(candidates.size)
        for (candidate in candidates) {
            val title = candidate.title
            if (title.key.isBlank() || !seen.add(title.key)) continue
            val canonical = canonicalTagIds(title, aliasIndex)
            if (exclude.isNotEmpty() && canonical.any { it in exclude }) continue
            val matchedIds = include.filter { it in canonical }
            val matchedLabels = matchedIds.map { labelMap[it] ?: it }

            val titleNorms = (listOf(title.title) + title.altTitles).map { normalizeText(it) }.filter { it.isNotEmpty() }
            val descNorm = normalizeText(title.description.orEmpty())
            val titleTokens = titleNorms.flatMap { it.split(' ') }.filter { it.isNotEmpty() }.toSet()
            val descTokens = descNorm.split(' ').filter { it.isNotEmpty() }.toSet()
            val tagLabelNorms = canonical.map { normalizeText(labelMap[it] ?: it) }.filter { it.isNotEmpty() }

            // 1) Tag overlap with canonical include tags.
            var tagScore = 0f
            for (id in matchedIds) tagScore += tagWeights[id] ?: 2f
            if (include.isNotEmpty()) {
                val coverage = matchedIds.size.toFloat() / include.size.toFloat()
                tagScore += coverage * (if (AiIntentParser.normalizeTagMode(plan.tagMode) == "any") 1.2f else 2.2f)
                if (matchedIds.isEmpty()) tagScore -= 1.0f
            }

            // 2) Query phrases + tokens against title / alt titles / description / canonical tag labels.
            var queryScore = 0f
            var titleMatched = false
            for (phrase in queryPhrases) {
                when {
                    titleNorms.any { it == phrase } -> {
                        queryScore += 5.5f
                        titleMatched = true
                    }
                    titleNorms.any { it.contains(phrase) } -> {
                        queryScore += 4.0f
                        titleMatched = true
                    }
                    descNorm.contains(phrase) -> queryScore += 1.5f
                }
            }
            for (token in queryTokens) {
                when {
                    token in titleTokens -> {
                        queryScore += 2.0f
                        titleMatched = true
                    }
                    tagLabelNorms.any { it.contains(token) } -> queryScore += 0.7f
                    token in descTokens -> queryScore += 0.45f
                }
            }
            queryScore = queryScore.coerceAtMost(9.0f)

            // 3) Explicit title hints («как Solo Leveling»).
            var hintScore = 0f
            for (hint in hintNorms) {
                if (titleNorms.any { it == hint || it.contains(hint) || (hint.length >= 7 && it.length >= 5 && hint.contains(it)) }) {
                    hintScore = max(hintScore, 6.5f)
                    titleMatched = true
                } else {
                    val hintTokens = AiIntentParser.extractKeywords(hint).distinct()
                    if (hintTokens.isNotEmpty()) {
                        val overlap = hintTokens.count { it in titleTokens }.toFloat() / hintTokens.size.toFloat()
                        if (overlap >= 0.75f) {
                            hintScore = max(hintScore, 4.5f * overlap)
                            titleMatched = true
                        }
                    }
                }
            }

            // 4) Rating (0..10; accepts 0..1 too) scaled by requested sort.
            val rating = ratingValue(title.rating) ?: 0f
            val score = (tagScore + queryScore + hintScore + rating * ratingWeight).coerceAtLeast(0f)
            val reason = localReason(matchedLabels, titleMatched, rating)
            out.add(RankedLocal(title, canonical, candidate.origin, score, matchedLabels, reason))
        }
        return out.sortedWith(
            compareByDescending<RankedLocal> { it.score }
                .thenByDescending { ratingValue(it.title.rating) ?: 0f }
                .thenBy { it.title.title.lowercase(Locale.ROOT) }
                .thenBy { it.title.key }
        )
    }

    fun localReason(matchedLabels: List<String>, titleMatched: Boolean, rating: Float?): String = when {
        matchedLabels.isNotEmpty() && titleMatched ->
            "Совпадает с жанрами: ${matchedLabels.take(2).joinToString(", ")} · есть совпадение с запросом"
        matchedLabels.isNotEmpty() ->
            "Совпадает с жанрами: ${matchedLabels.take(2).joinToString(", ")}"
        titleMatched -> "Совпадает с запросом по названию или описанию"
        rating != null && rating >= 7.5f -> "Популярный тайтл с высоким рейтингом"
        else -> "Подходит по тематике запроса"
    }

    // ------------------------------------------------------------------ web ranking

    fun rankWebMentions(
        mentions: List<WebMention>,
        plan: AiSearchPlan,
        rawQuery: String,
        tags: List<TagInfo>,
    ): List<RankedWeb> {
        if (mentions.isEmpty()) return emptyList()
        val dict = AiTagCatalog.effective(tags)
        val labelMap = buildTagLabelMap(dict)
        val include = plan.includeTags.distinct()
        val exclude = plan.excludeTags.map { it.lowercase(Locale.ROOT) }.toSet()
        val tagWeights = include.mapIndexed { index, id -> id to (3.0f - 0.25f * index).coerceAtLeast(1.6f) }.toMap()
        val queryPhrases = plan.queries.map { normalizeText(it) }.filter { it.isNotEmpty() }
        val queryTokens = (plan.queries + rawQuery).flatMap { AiIntentParser.extractKeywords(it) }.distinct().take(14)
        val hintNorms = plan.titleHints.map { normalizeText(it) }.filter { it.isNotEmpty() }
        val seen = HashSet<String>()
        val out = ArrayList<RankedWeb>(mentions.size)
        for (mention in mentions) {
            if (mention.title.isBlank()) continue
            val dedupe = normalizeWebTitle(mention.title)
            if (dedupe.isEmpty() || !seen.add(dedupe)) continue
            val canonical = AiWebMappings.canonicalIdsForWebLabels(mention.tags, dict)
            if (exclude.isNotEmpty() && canonical.any { it in exclude }) continue
            val matchedIds = include.filter { it in canonical }
            val matchedLabels = matchedIds.map { labelMap[it] ?: it }

            val titleNorms = mention.allTitles.map { normalizeText(it) }.filter { it.isNotEmpty() }
            val descNorm = normalizeText(mention.description.orEmpty())
            val titleTokens = titleNorms.flatMap { it.split(' ') }.filter { it.isNotEmpty() }.toSet()
            val descTokens = descNorm.split(' ').filter { it.isNotEmpty() }.toSet()
            val tagLabelNorms = canonical.map { normalizeText(labelMap[it] ?: it) }.filter { it.isNotEmpty() }

            var tagScore = 0f
            for (id in matchedIds) tagScore += (tagWeights[id] ?: 2f) * 0.9f
            if (include.isNotEmpty()) {
                val coverage = matchedIds.size.toFloat() / include.size.toFloat()
                tagScore += coverage * (if (AiIntentParser.normalizeTagMode(plan.tagMode) == "any") 0.8f else 1.6f)
                if (matchedIds.isEmpty()) tagScore -= 0.5f
            }
            var queryScore = 0f
            var titleMatched = false
            for (phrase in queryPhrases) {
                when {
                    titleNorms.any { it == phrase } -> {
                        queryScore += 5.0f
                        titleMatched = true
                    }
                    titleNorms.any { it.contains(phrase) } -> {
                        queryScore += 3.5f
                        titleMatched = true
                    }
                    descNorm.contains(phrase) -> queryScore += 1.0f
                }
            }
            for (token in queryTokens) {
                when {
                    token in titleTokens -> {
                        queryScore += 1.8f
                        titleMatched = true
                    }
                    tagLabelNorms.any { it.contains(token) } -> queryScore += 0.5f
                    token in descTokens -> queryScore += 0.35f
                }
            }
            queryScore = queryScore.coerceAtMost(8.0f)
            var hintScore = 0f
            for (hint in hintNorms) {
                if (titleNorms.any { it == hint || it.contains(hint) || (hint.length >= 7 && it.length >= 5 && hint.contains(it)) }) {
                    hintScore = max(hintScore, 6.0f)
                    titleMatched = true
                }
            }
            val providerBonus = when (mention.provider) {
                AiWebProvider.ANILIST -> 0.6f
                AiWebProvider.SHIKIMORI -> 0.45f
                AiWebProvider.JIKAN -> 0.35f
                AiWebProvider.WIKIPEDIA -> 0.1f
                AiWebProvider.BING -> -0.15f
                AiWebProvider.DUCKDUCKGO -> -0.3f
            }
            val structureBonus = if (mention.kind == WebMentionKind.TITLE) 0.9f else 0f
            val scorePart = (mention.score ?: 0f) * 0.3f
            val popularityPart = mention.popularity?.takeIf { it > 0 }?.let {
                (ln(1.0 + it.toDouble()) / ln(1.0 + 100_000.0)).toFloat().coerceIn(0f, 1f) * 0.6f
            } ?: 0f
            val score = (tagScore + queryScore + hintScore + providerBonus + structureBonus + scorePart + popularityPart).coerceAtLeast(0f)
            val reason = webReason(matchedLabels, titleMatched, mention.siteLabel, mention.kind)
            out.add(RankedWeb(mention, canonical, score, matchedLabels, titleMatched, reason))
        }
        return out.sortedWith(
            compareByDescending<RankedWeb> { it.score }
                .thenByDescending { if (it.mention.kind == WebMentionKind.TITLE) 1 else 0 }
                .thenByDescending { it.mention.score ?: 0f }
                .thenBy { it.mention.title.lowercase(Locale.ROOT) }
                .thenBy { it.mention.id }
        )
    }

    fun webReason(matchedLabels: List<String>, titleMatched: Boolean, site: String, kind: WebMentionKind): String {
        val base = if (kind == WebMentionKind.TITLE) "Найдено в сети: $site" else "Упоминается в сети: $site"
        return when {
            matchedLabels.isNotEmpty() && titleMatched -> "$base · ${matchedLabels.take(2).joinToString(", ")}"
            matchedLabels.isNotEmpty() -> "$base · ${matchedLabels.take(2).joinToString(", ")}"
            titleMatched -> "$base · совпадает с запросом"
            else -> base
        }
    }

    // ------------------------------------------------------------------ LLM candidate list

    /**
     * Builds the compact candidate list for the synthesis LLM call: top local candidates (with web
     * presence merged in) + top unresolved structured web titles. Total <= 38.
     */
    fun buildLlmCandidates(
        local: List<RankedLocal>,
        webStructured: List<RankedWeb>,
        matchedWebByLocalKey: Map<String, List<WebMention>>,
        tags: List<TagInfo>,
        maxLocal: Int = MAX_LLM_LOCAL,
        maxWeb: Int = MAX_LLM_WEB,
    ): List<LlmCandidate> {
        val dict = AiTagCatalog.effective(tags)
        val out = ArrayList<LlmCandidate>()
        val knownIds = HashSet<String>()
        val knownTitles = HashSet<String>()
        val localTitleKeys = HashSet<String>()
        for (candidate in local) {
            for (t in listOf(candidate.title.title) + candidate.title.altTitles) {
                val key = normalizeWebTitle(t)
                if (key.length >= 3) localTitleKeys.add(key)
            }
        }
        for (candidate in local.take(maxLocal)) {
            val title = candidate.title
            if (title.key.isBlank() || !knownIds.add(title.key)) continue
            val extraWeb = matchedWebByLocalKey[title.key].orEmpty()
            val canonical = LinkedHashSet<String>(candidate.canonicalTags)
            extraWeb.forEach { mention -> canonical.addAll(AiWebMappings.canonicalIdsForWebLabels(mention.tags, dict)) }
            val tagList = if (canonical.isNotEmpty()) canonical.toList() else title.tags.map { it.title }.filter { it.isNotBlank() }.take(4)
            val webLabels = extraWeb.map { it.siteLabel }.distinct()
            val baseOrigin = when {
                candidate.origin == AiOrigin.WEB_RESOLVED -> "web-resolved"
                candidate.origin == AiOrigin.LIVE -> "live"
                else -> "catalog"
            }
            val origin = baseOrigin + if (webLabels.isNotEmpty()) "+web" else ""
            for (t in listOf(title.title) + title.altTitles) {
                normalizeWebTitle(t).takeIf { it.isNotEmpty() }?.let { knownTitles.add(it) }
            }
            out.add(
                LlmCandidate(
                    id = title.key,
                    title = title.title,
                    alt = title.altTitles.take(2).joinToString(" / "),
                    tags = tagList.take(7),
                    rating = ratingValue(title.rating),
                    origin = origin,
                    desc = AiJson.truncate(AiJson.collapseWhitespace(title.description), 150),
                    web = webLabels.joinToString(", "),
                )
            )
        }
        var webAdded = 0
        for (ranked in webStructured) {
            if (webAdded >= maxWeb) break
            val mention = ranked.mention
            if (mention.kind != WebMentionKind.TITLE) continue
            val titleKey = normalizeWebTitle(mention.title)
            if (titleKey.isEmpty() || titleKey in localTitleKeys || titleKey in knownTitles) continue
            if (!knownIds.add(mention.id)) continue
            val tagList = if (ranked.canonicalTags.isNotEmpty()) ranked.canonicalTags.toList()
            else mention.tags.map { it.lowercase(Locale.ROOT).replace(' ', '-') }.take(5)
            knownTitles.add(titleKey)
            mention.altTitle?.let { normalizeWebTitle(it).takeIf { k -> k.isNotEmpty() }?.let { k -> knownTitles.add(k) } }
            out.add(
                LlmCandidate(
                    id = mention.id,
                    title = mention.title,
                    alt = mention.altTitle.orEmpty(),
                    tags = tagList.take(7),
                    rating = mention.score,
                    origin = "web",
                    desc = AiJson.truncate(mention.description.orEmpty(), 150),
                    web = mention.siteLabel,
                )
            )
            webAdded++
        }
        return out
    }

    /** Compact JSON array consumed by the ranking prompt (pure, unit-tested). */
    fun encodeLlmCandidates(candidates: List<LlmCandidate>): String = buildJsonArray {
        candidates.forEach { c ->
            add(
                buildJsonObject {
                    put("id", c.id)
                    put("title", c.title)
                    if (c.alt.isNotBlank()) put("alt", c.alt)
                    if (c.tags.isNotEmpty()) put("tags", buildJsonArray { c.tags.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } })
                    c.rating?.let { put("rating", it) }
                    put("origin", c.origin)
                    if (c.desc.isNotBlank()) put("desc", c.desc)
                    if (c.web.isNotBlank()) put("web", c.web)
                }
            )
        }
    }.toString()

    /** Web context lines (Wikipedia/Bing/DDG + extra context) that are not pick candidates. */
    fun buildWebContext(mentions: List<WebMention>, max: Int = 10): String {
        if (mentions.isEmpty() || max <= 0) return ""
        val lines = ArrayList<String>()
        for (m in mentions) {
            if (m.kind == WebMentionKind.TITLE) continue
            val title = AiJson.truncate(AiJson.collapseWhitespace(m.title), 100)
            val desc = AiJson.truncate(AiJson.collapseWhitespace(m.description.orEmpty()), 150)
            lines.add("- [${m.siteLabel}] $title" + if (desc.isNotEmpty()) ": $desc" else "")
            if (lines.size >= max) break
        }
        return lines.joinToString("\n")
    }

    // ------------------------------------------------------------------ LLM pick validation

    /** Validates the LLM picks against candidate ids; tolerates fences/prose; null when JSON is unusable. */
    fun parseRankingResult(rawContent: String, validIds: Set<String>): AiRankingResult? {
        val obj = AiJson.extractJsonObject(rawContent) ?: return null
        val picksArray = obj["picks"] as? JsonArray ?: return null
        val picks = ArrayList<AiPick>()
        val seen = HashSet<String>()
        for (element in picksArray) {
            val pickObj = element as? JsonObject ?: continue
            val id = AiJson.stringField(pickObj, "id")?.trim().orEmpty()
            if (id.isEmpty() || id !in validIds || !seen.add(id)) continue
            var reason = AiJson.collapseWhitespace(AiJson.stringField(pickObj, "reason"))
            reason = reason.trim('"', '\'', '«', '»', '`', '“', '”')
            if (reason.isEmpty()) reason = "Подходит под запрос"
            picks.add(AiPick(id, AiJson.truncate(reason, 140)))
            if (picks.size >= AiPrompt.MAX_PICKS) break
        }
        val extraQueries = ArrayList<String>()
        val seenQueries = HashSet<String>()
        for (raw in AiJson.stringListField(obj, "extraQueries")) {
            val clean = AiIntentParser.sanitizeSearchQuery(raw, 60)
            if (clean.isEmpty()) continue
            val key = normalizeTag(clean)
            if (key.isNotEmpty() && seenQueries.add(key)) extraQueries.add(clean)
            if (extraQueries.size >= AiPrompt.MAX_EXTRA_QUERIES) break
        }
        var summary = AiJson.collapseWhitespace(AiJson.stringField(obj, "webSummary"))
        summary = summary.trim('"', '\'', '«', '»', '`', '“', '”')
        val cleanSummary = summary.takeIf { it.isNotEmpty() }?.let { AiJson.truncate(it, AiPrompt.MAX_WEB_SUMMARY_CHARS) }
        return AiRankingResult(picks = picks, extraQueries = extraQueries, webSummary = cleanSummary)
    }

    // ------------------------------------------------------------------ final assembly

    data class FinalSelection(
        val items: List<AiResultItem>,
        val webOnly: List<AiWebTitle>,
        val usedLlmOrder: Boolean,
        val extraQueries: List<String>,
    )

    /**
     * Applies validated LLM picks to order/reason the results. When the LLM returned no valid picks
     * (failed/timeout/empty output), falls back to the deterministic local ranking.
     */
    fun assembleFinalResults(
        rankedLocal: List<RankedLocal>,
        rankedWeb: List<RankedWeb>,
        ranking: AiRankingResult?,
        maxLocal: Int = MAX_LOCAL_RESULTS,
        maxWeb: Int = MAX_WEB_ONLY,
    ): FinalSelection {
        val localByKey = LinkedHashMap<String, RankedLocal>()
        for (item in rankedLocal) localByKey.putIfAbsent(item.title.key, item)
        val webById = LinkedHashMap<String, RankedWeb>()
        for (item in rankedWeb) {
            if (item.mention.kind == WebMentionKind.TITLE) webById.putIfAbsent(item.mention.id, item)
        }
        val validPicks = ranking?.picks.orEmpty().filter { it.id in localByKey || it.id in webById }
        val extraQueries = ranking?.extraQueries.orEmpty()
        if (validPicks.isEmpty()) {
            val local = rankedLocal.take(maxLocal).map { r ->
                AiResultItem(
                    title = r.title,
                    reason = r.reason,
                    matchedTags = r.matchedTags,
                    origin = r.origin,
                    score = r.score,
                    webInformed = r.origin == AiOrigin.WEB_RESOLVED,
                )
            }
            val web = rankedWeb.filter { it.mention.kind == WebMentionKind.TITLE }
                .filter { it.mention.id !in localByKey }
                .take(maxWeb)
                .map { r ->
                    AiWebTitle(
                        id = r.mention.id,
                        title = r.mention.title,
                        altTitle = r.mention.altTitle,
                        site = r.mention.siteLabel,
                        description = r.mention.description,
                        url = r.mention.url,
                        reason = r.reason,
                    )
                }
            return FinalSelection(local, web, usedLlmOrder = false, extraQueries = emptyList())
        }
        val items = ArrayList<AiResultItem>()
        val seenLocal = HashSet<String>()
        val webOnly = ArrayList<AiWebTitle>()
        val seenWeb = HashSet<String>()
        for (pick in validPicks) {
            val local = localByKey[pick.id]
            if (local != null) {
                if (!seenLocal.add(pick.id)) continue
                if (items.size >= maxLocal) continue
                items.add(
                    AiResultItem(
                        title = local.title,
                        reason = pick.reason,
                        matchedTags = local.matchedTags,
                        origin = local.origin,
                        score = local.score,
                        webInformed = local.origin == AiOrigin.WEB_RESOLVED,
                    )
                )
                continue
            }
            val web = webById[pick.id]
            if (web != null) {
                if (!seenWeb.add(pick.id)) continue
                if (webOnly.size >= maxWeb) continue
                webOnly.add(
                    AiWebTitle(
                        id = web.mention.id,
                        title = web.mention.title,
                        altTitle = web.mention.altTitle,
                        site = web.mention.siteLabel,
                        description = web.mention.description,
                        url = web.mention.url,
                        reason = pick.reason,
                    )
                )
            }
        }
        return FinalSelection(items, webOnly, usedLlmOrder = true, extraQueries = extraQueries)
    }

    // ------------------------------------------------------------------ matching helpers

    /** Loose same-title check used to resolve a web mention against local titles / source search hits. */
    fun titlesLikelySame(titlesA: List<String>, titlesB: List<String>): Boolean {
        val a = titlesA.map { normalizeText(it) }.filter { it.isNotEmpty() }
        val b = titlesB.map { normalizeText(it) }.filter { it.isNotEmpty() }
        if (a.isEmpty() || b.isEmpty()) return false
        for (x in a) {
            for (y in b) {
                if (x == y) return true
                if (minOf(x.length, y.length) >= 6 && (x.contains(y) || y.contains(x))) return true
            }
        }
        val stop = setOf("the", "and", "of", "no", "wa", "ga", "no", "в", "и", "на", "с", "про")
        val tokensA = a.flatMap { it.split(' ') }.filter { it.length >= 3 && it !in stop }.toSet()
        val tokensB = b.flatMap { it.split(' ') }.filter { it.length >= 3 && it !in stop }.toSet()
        if (tokensA.isEmpty() || tokensB.isEmpty()) return false
        val common = tokensA.count { it in tokensB }
        if (common == 0) return false
        val minSize = minOf(tokensA.size, tokensB.size)
        return common >= 2 && common.toFloat() / minSize.toFloat() >= 0.75f
    }

    fun normalizedTitleSet(titles: Collection<String>): Set<String> =
        titles.map { normalizeWebTitle(it) }.filter { it.length >= 3 }.toSet()

    private fun normalizeText(raw: String): String {
        val lower = raw.lowercase(Locale.ROOT).replace('ё', 'е')
        val sb = StringBuilder(lower.length)
        var lastSpace = true
        for (ch in lower) {
            if (ch.isLetterOrDigit()) {
                sb.append(ch)
                lastSpace = false
            } else if (!lastSpace) {
                sb.append(' ')
                lastSpace = true
            }
        }
        return sb.toString().trim()
    }
}
