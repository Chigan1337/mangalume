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
    /** Resolved by an exact/near title recalled by the LLM for the user's plot description (primary signal). */
    AI_TITLE("подбор ИИ"),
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
    /** Concrete work recalled by the LLM in `plan.titleCandidates` that this title matched (best one). */
    val semanticTitleMatch: AiTitleCandidate? = null,
    /** True when the title matched a plan title candidate or an explicit title hint («как Solo Leveling»). */
    val titleMatch: Boolean = false,
    /** True when the candidate has a semantic signal (title candidate, hint, plot phrase or plot-token text match). */
    val hasSemanticMatch: Boolean = false,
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
    const val MAX_LOCAL_RESULTS = 48
    const val MAX_WEB_ONLY = 8
    const val MAX_LLM_LOCAL = 48
    const val MAX_LLM_WEB = 16

    /** Lazy description enrichment before ranking: up to 20 AI_TITLE matches + top-ranked titles, 40 total. */
    const val ENRICH_MAX_AI_TITLES = 20
    const val ENRICH_MAX_TARGETS = 40
    const val ENRICH_MIN_DESCRIPTION_CHARS = 20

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
        val tagMode = AiIntentParser.normalizeTagMode(plan.tagMode)
        val sort = AiIntentParser.normalizeSort(plan.sort)
        // Plan-derived structures are prepared once per ranking call (the pool can hold thousands of titles
        // and rankLocalTitles runs many times per search): normalized candidate names / token sets and
        // hint token sets must not be rebuilt for every pooled title.
        val preparedHints = prepareTitleHints(plan.titleHints)
        val preparedCandidates = prepareTitleCandidates(plan.titleCandidates)
        val plotPhrases = buildPlotPhrases(plan, rawQuery)
        val plotTokens = buildPlotTokens(plan, rawQuery)
        val seen = HashSet<String>()
        val out = ArrayList<RankedLocal>(candidates.size)
        for (candidate in candidates) {
            val title = candidate.title
            if (title.key.isBlank() || !seen.add(title.key)) continue
            val canonical = canonicalTagIds(title, aliasIndex)
            if (exclude.isNotEmpty() && canonical.any { it in exclude }) continue
            val matchedIds = include.filter { it in canonical }
            val matchedLabels = matchedIds.map { labelMap[it] ?: it }

            // 1) Concrete title candidate recalled by the LLM for the described plot (dominant signal).
            val rawTitles = ArrayList<String>(1 + title.altTitles.size)
            rawTitles.add(title.title)
            rawTitles.addAll(title.altTitles)
            val titleNorms = rawTitles.map { normalizeText(it) }.filter { it.isNotEmpty() }
            val titleCompacts = rawTitles.map { normalizeWebTitle(it) }.filter { it.isNotEmpty() }
            val titleTokenSets = titleNorms.map { meaningfulTitleTokens(it) }.filter { it.isNotEmpty() }
            val titleCandidateMatch = matchTitleCandidates(titleNorms, titleCompacts, titleTokenSets, preparedCandidates)

            // 2) Explicit title hints («как Solo Leveling»).
            val hintMatch = matchHints(titleNorms, titleTokenSets, preparedHints)

            // 3) Supporting tag overlap (capped, never dominates semantics).
            val tagScore = scoreTagOverlap(include, canonical, tagMode)

            // 4) Plot / semantic text match against title, alt titles, description and canonical tag labels.
            val descNorm = normalizeText(title.description.orEmpty())
            val titleTokens = titleNorms.flatMap { it.split(' ') }.filter { it.isNotEmpty() }.toSet()
            val descTokens = descNorm.split(' ').filter { it.isNotEmpty() }.toSet()
            val tagLabelTokens = canonical
                .flatMap { id -> normalizeText(labelMap[id] ?: id).split(' ') }
                .filter { it.isNotEmpty() }
                .toSet()
            val plotMatch = scorePlotMatch(
                titleNorms = titleNorms,
                titleTokens = titleTokens,
                descNorm = descNorm,
                descTokens = descTokens,
                tagLabelTokens = tagLabelTokens,
                plotPhrases = plotPhrases,
                plotTokens = plotTokens,
            )

            // 5) Origin, rating tiebreaker and semantic presence floor.
            val originScore = when (candidate.origin) {
                AiOrigin.AI_TITLE -> 8f
                AiOrigin.WEB_RESOLVED -> 4f
                AiOrigin.LIVE -> 1f
                AiOrigin.CATALOG -> 0f
            }
            val rating = ratingValue(title.rating) ?: 0f
            val ratingScore = rating * 0.2f + when (sort) {
                "rating" -> rating * 0.4f
                "popularity" -> rating * 0.3f
                else -> 0f
            }
            val semanticTitleMatch = titleCandidateMatch?.candidate
            val titleMatch = semanticTitleMatch != null || hintMatch != null
            val hasSemanticMatch = titleMatch || plotMatch.hasTextMatch
            val semanticBonus = if (hasSemanticMatch) SEMANTIC_PRESENCE_BONUS else 0f

            val rawScore = (titleCandidateMatch?.score ?: 0f) +
                (hintMatch?.score ?: 0f) +
                tagScore +
                plotMatch.score +
                originScore +
                ratingScore +
                semanticBonus
            val score = if (rawScore.isFinite()) rawScore.coerceAtLeast(0f) else 0f
            val reason = buildLocalReason(
                semanticTitleMatch = semanticTitleMatch,
                matchedHint = hintMatch?.hint,
                plotMatch = plotMatch,
                matchedLabels = matchedLabels,
                rating = ratingValue(title.rating),
            )
            out.add(
                RankedLocal(
                    title = title,
                    canonicalTags = canonical,
                    origin = candidate.origin,
                    score = score,
                    matchedTags = matchedLabels,
                    reason = reason,
                    semanticTitleMatch = semanticTitleMatch,
                    titleMatch = titleMatch,
                    hasSemanticMatch = hasSemanticMatch,
                )
            )
        }
        return out.sortedWith(
            compareByDescending<RankedLocal> { it.score }
                .thenByDescending { ratingValue(it.title.rating) ?: 0f }
                .thenBy { it.title.title.lowercase(Locale.ROOT) }
                .thenBy { it.title.key }
        )
    }

    /** True when a catalog/source title has no usable plot description yet (empty or shorter than 20 chars). */
    fun needsDescription(title: TitleDto): Boolean {
        val desc = title.description?.trim().orEmpty()
        return desc.length < ENRICH_MIN_DESCRIPTION_CHARS
    }

    /**
     * Picks titles for the lazy details-fetch stage: all [AiOrigin.AI_TITLE] matches first (up to
     * [maxAiTitles]), then the remaining ranked candidates in rank order until [maxTotal]. Only titles
     * matching [predicate] (by default: missing/short description) with non-blank key and sourceId are
     * selected; keys are deduped. Pure and deterministic.
     */
    fun selectDescriptionEnrichmentTargets(
        ranked: List<RankedLocal>,
        maxAiTitles: Int = ENRICH_MAX_AI_TITLES,
        maxTotal: Int = ENRICH_MAX_TARGETS,
        predicate: (TitleDto) -> Boolean = { needsDescription(it) },
    ): List<TitleDto> {
        if (ranked.isEmpty() || maxTotal <= 0) return emptyList()
        val out = ArrayList<TitleDto>()
        val seen = HashSet<String>()
        fun addIfEligible(title: TitleDto) {
            if (title.key.isBlank() || title.sourceId.isBlank()) return
            if (!seen.add(title.key)) return
            if (!predicate(title)) return
            out.add(title)
        }
        val aiCap = maxAiTitles.coerceIn(0, maxTotal)
        for (item in ranked) {
            if (out.size >= aiCap) break
            if (item.origin != AiOrigin.AI_TITLE) continue
            addIfEligible(item.title)
        }
        for (item in ranked) {
            if (out.size >= maxTotal) break
            addIfEligible(item.title)
        }
        return out
    }

    fun localReason(matchedLabels: List<String>, titleMatched: Boolean, rating: Float?): String = when {
        matchedLabels.isNotEmpty() && titleMatched ->
            "Совпадает с жанрами: ${matchedLabels.take(2).joinToString(", ")} · есть совпадение с запросом"
        matchedLabels.isNotEmpty() -> "Жанры: ${matchedLabels.take(2).joinToString(", ")}"
        titleMatched -> "Совпадает с запросом по названию или описанию"
        rating != null && rating >= 7.5f -> "Популярный тайтл с высоким рейтингом"
        else -> "Подходит по тематике запроса"
    }

    // ------------------------------------------------------------------ local ranking helpers

    private const val SEMANTIC_PRESENCE_BONUS = 28f
    private const val REASON_MAX = 150
    private const val TAG_SCORE_MAX = 8f
    private const val PLOT_TOKEN_SCORE_MAX = 22f
    private const val TAG_LABEL_TOKEN_SCORE_MAX = 3f
    private const val MAX_PLOT_TOKENS = 14
    private const val JACCARD_MIN = 0.7f
    private const val CYRILLIC_ENDINGS_1 = "аяоеуыиьюй"

    /** Light Russian suffix list applied longest-first (only when the remaining stem is >= 3 chars). */
    private val RU_ENDINGS: List<String> = listOf(
        "ться", "ются", "ется", "ится", "атся", "ятся",
        "ями", "ами", "ого", "его", "ому", "ему", "ыми", "ими",
        "ать", "ять", "ить", "еть", "уть",
        "ая", "яя", "ое", "ее", "ые", "ие", "ой", "ей", "ый", "ий", "ую", "юю",
        "ах", "ях", "ов", "ев", "ам", "ям", "ом",
        "ся", "сь", "ют", "ут", "ат", "ят", "ет", "ит",
        "а", "я", "о", "е", "у", "ю", "ы", "и", "ь", "й",
    )

    /** Function words / generic filler that never count as plot evidence. */
    private val PLOT_STOP_WORDS: Set<String> = """
        манга мангу манги манхой манхва манхву манхвы манхве маньхуа комикс комиксы комикса
        про для как что чтобы чтоб хочу хочется почитать поиск найти ищу нужна нужен нужно какая какие какой какое каким каких
        где или если есть без кроме не ни но на по из от до со во об обо при над под это эта этот эти этого этой этом этому этих этим этими
        мне меня мной мой моя моё мое мои моего моей моих всем все всё всех ещё еще уже только очень более самый самые лучшие лучших
        похожее похожий похожая похожие похожих похоже наподобие аналог типа вроде история истории историю историй читал читала читать
        посоветуйте подбери подобрать подберите дай дайте пожалуйста нибудь них него нее неё ней ним ними нему
        его её ее они она оно он бы же ли мы вы ты я себя себе собой
        который которая которое которые которых которого которой которым которыми которую
        когда тогда потом после перед через между среди около вокруг вместо также тоже даже именно просто вдруг снова опять теперь сейчас здесь там тут туда сюда откуда куда почему зачем потому поэтому хотя будто словно точно
        был была было были быть будет будут стал стала стало стали становится становятся начинает начинают начинается начинаются
        главный главная главное главные главного главной герой героиня герои героя героиню героем персонаж персонажи персонажей сюжет сюжета сюжете
        тайтл тайтла тайтлы произведение произведения произведений почти можно нельзя надо обязательно вообще обычно однажды некоторый некоторая некоторые
        один одна одно одни одного одной двух три четыре пять
        the and for with without about manga manhwa manhua comic comics read reading want wanna looking search find some any from into that this these those
        like similar best good great where what when who whom whose which why how not but are is was were be been being has have had do does did will would could should can may might must
        his her hers its our your you they them their there here then than also just really very more most much many only even still almost story stories plot main character characters guy girl boy people someone something anyone anything everyone everything please recommend recommendation suggestions suggest title titles series one two first second
    """.trimIndent().split(Regex("\\s+")).filter { it.isNotEmpty() }.toSet()

    private val TITLE_STOP_WORDS: Set<String> = setOf(
        "the", "a", "an", "of", "and", "or", "to", "in", "on", "at", "by", "for", "with", "from", "no", "wa", "ga",
        "de", "la", "le", "les", "des", "du", "un", "une", "s",
        "в", "во", "на", "с", "со", "и", "а", "но", "о", "об", "обо", "про", "для", "по", "из", "от", "до", "у", "к",
        "ко", "при", "над", "под", "без", "не", "ни", "же", "ли", "бы", "или",
    )

    private data class TitleCandidateMatch(val candidate: AiTitleCandidate, val score: Float)

    private data class HintMatch(val hint: String, val score: Float)

    /** One plan title candidate with its normalized names / compact names / token sets precomputed once. */
    internal data class PreparedTitleCandidate(
        val candidate: AiTitleCandidate,
        val norms: List<String>,
        val compacts: List<String>,
        val tokenSets: List<Set<String>>,
        val confidence: Float,
    )

    /** One plan title hint with its normalized text and meaningful token set precomputed once. */
    internal data class PreparedHint(
        val norm: String,
        val raw: String,
        val tokens: Set<String>,
    )

    /** Precomputes candidate names/token sets once per [rankLocalTitles] call (identical to per-title work). */
    internal fun prepareTitleCandidates(candidates: List<AiTitleCandidate>): List<PreparedTitleCandidate> {
        if (candidates.isEmpty()) return emptyList()
        val out = ArrayList<PreparedTitleCandidate>(candidates.size)
        for (candidate in candidates) {
            val rawTitles = buildList {
                add(candidate.title)
                addAll(candidate.altTitles)
            }
            val norms = rawTitles.map { normalizeText(it) }.filter { it.isNotEmpty() }.distinct()
            if (norms.isEmpty()) continue
            val compacts = rawTitles.map { normalizeWebTitle(it) }.filter { it.isNotEmpty() }.distinct()
            val tokenSets = norms.map { meaningfulTitleTokens(it) }.filter { it.isNotEmpty() }
            val confidence = if (candidate.confidence.isFinite()) candidate.confidence.coerceIn(0f, 1f) else 0f
            out.add(PreparedTitleCandidate(candidate, norms, compacts, tokenSets, confidence))
        }
        return out
    }

    /** Precomputes plan title hints (normalized text + meaningful token set) once per ranking call. */
    internal fun prepareTitleHints(hints: List<String>): List<PreparedHint> {
        if (hints.isEmpty()) return emptyList()
        val out = ArrayList<PreparedHint>(hints.size)
        for (raw in hints) {
            val norm = normalizeText(raw)
            if (norm.isNotEmpty()) out.add(PreparedHint(norm, raw.trim(), meaningfulTitleTokens(norm)))
        }
        return out
    }

    private data class PlotMatch(
        val score: Float,
        val hasTextMatch: Boolean,
        val phrases: List<String>,
        val textTokens: List<String>,
    )

    /**
     * Title-candidate match tiers (best matching candidate only, never summed):
     * exact = 90..100, containment/token containment = 62..78, Jaccard >= 0.7 = 42..54.
     */
    private fun matchTitleCandidates(
        titleNorms: List<String>,
        titleCompacts: List<String>,
        titleTokenSets: List<Set<String>>,
        candidates: List<PreparedTitleCandidate>,
    ): TitleCandidateMatch? {
        if (candidates.isEmpty() || titleNorms.isEmpty()) return null
        var best: TitleCandidateMatch? = null
        for (prepared in candidates) {
            val candNorms = prepared.norms
            val candCompacts = prepared.compacts
            val candTokenSets = prepared.tokenSets
            val confidence = prepared.confidence

            var score = 0f
            val exact = titleCompacts.any { tc -> candCompacts.any { it == tc } } ||
                titleNorms.any { tn -> candNorms.any { it == tn } }
            if (exact) {
                score = 90f + 10f * confidence
            } else {
                val stringContainment = titleNorms.any { tn ->
                    candNorms.any { cn -> minOf(tn.length, cn.length) >= 6 && (tn.contains(cn) || cn.contains(tn)) }
                } || titleCompacts.any { tc ->
                    candCompacts.any { cc -> minOf(tc.length, cc.length) >= 6 && (tc.contains(cc) || cc.contains(tc)) }
                }
                val prefixContainment = titleNorms.any { tn ->
                    candNorms.any { cn -> singleTokenPrefixMatch(tn, cn) }
                }
                val tokenContainment = titleTokenSets.any { a ->
                    candTokenSets.any { b -> isTokenContained(a, b) }
                }
                if (stringContainment || prefixContainment || tokenContainment) {
                    score = 62f + 16f * confidence
                } else {
                    var bestJaccard = 0f
                    for (a in titleTokenSets) {
                        for (b in candTokenSets) {
                            if (a.isEmpty() || b.isEmpty()) continue
                            val inter = a.count { it in b }
                            val union = a.size + b.size - inter
                            if (union >= 2 && inter >= 2) {
                                val jaccard = inter.toFloat() / union.toFloat()
                                if (jaccard >= JACCARD_MIN && jaccard > bestJaccard) bestJaccard = jaccard
                            }
                        }
                    }
                    if (bestJaccard >= JACCARD_MIN) score = 42f + 12f * confidence
                }
            }
            if (score > 0f && (best == null || score > best.score)) {
                best = TitleCandidateMatch(prepared.candidate, score)
            }
        }
        return best
    }

    private fun isTokenContained(a: Set<String>, b: Set<String>): Boolean {
        if (a.isEmpty() || b.isEmpty()) return false
        val small = if (a.size <= b.size) a else b
        val large = if (a.size <= b.size) b else a
        if (small.size >= 2) return small.all { it in large }
        val only = small.first()
        return only.length >= 6 && only in large
    }

    /**
     * Short single-word work names («GATE», «Врата») match titles that START with that exact word and have
     * at least two more words («GATE: Where the JSDF Fought», «Врата: Там бьются наши воины»), but never
     * titles where the word only appears later («Steins;Gate 0», «The New Gate», «Врата Штейна»).
     */
    private fun singleTokenPrefixMatch(aNorm: String, bNorm: String): Boolean {
        val aTokens = aNorm.split(' ')
        val bTokens = bNorm.split(' ')
        return singleTokenPrefixes(aTokens, bTokens) || singleTokenPrefixes(bTokens, aTokens)
    }

    private fun singleTokenPrefixes(single: List<String>, other: List<String>): Boolean {
        if (single.size != 1) return false
        val word = single[0]
        if (word.length < 4 || other.size < 3) return false
        return other[0] == word
    }

    private fun matchHints(
        titleNorms: List<String>,
        titleTokenSets: List<Set<String>>,
        hints: List<PreparedHint>,
    ): HintMatch? {
        if (hints.isEmpty() || titleNorms.isEmpty()) return null
        var best: HintMatch? = null
        for (hint in hints) {
            val hintNorm = hint.norm
            var score = 0f
            for (tn in titleNorms) {
                when {
                    tn == hintNorm -> score = max(score, 40f)
                    minOf(tn.length, hintNorm.length) >= 6 && (tn.contains(hintNorm) || hintNorm.contains(tn)) ->
                        score = max(score, 30f)
                }
            }
            val hintTokens = hint.tokens
            if (hintTokens.isNotEmpty()) {
                for (tokens in titleTokenSets) {
                    if (tokens.isEmpty()) continue
                    val common = hintTokens.count { ht -> tokens.any { tt -> stemsMatch(ht, tt) } }
                    val overlap = common.toFloat() / hintTokens.size.toFloat()
                    if (overlap >= 0.75f) score = max(score, 24f * overlap)
                }
            }
            if (score > 0f && (best == null || score > best.score)) {
                best = HintMatch(hint.raw, score.coerceAtMost(40f))
            }
        }
        return best
    }

    private fun scoreTagOverlap(include: List<String>, canonical: Set<String>, tagMode: String): Float {
        if (include.isEmpty()) return 0f
        var score = 0f
        var matched = 0
        for ((index, id) in include.withIndex()) {
            if (id in canonical) {
                score += (2.0f - 0.3f * index).coerceAtLeast(0.7f)
                matched++
            }
        }
        if (matched == 0) return 0f
        val coverage = matched.toFloat() / include.size.toFloat()
        score += coverage * (if (tagMode == "any") 0.6f else 1.0f)
        return score.coerceAtMost(TAG_SCORE_MAX)
    }

    private fun scorePlotMatch(
        titleNorms: List<String>,
        titleTokens: Set<String>,
        descNorm: String,
        descTokens: Set<String>,
        tagLabelTokens: Set<String>,
        plotPhrases: List<String>,
        plotTokens: List<String>,
    ): PlotMatch {
        var bestPhraseScore = 0f
        val hitPhrases = ArrayList<Pair<String, Float>>()
        for (phrase in plotPhrases) {
            var s = 0f
            for (tn in titleNorms) {
                when {
                    tn == phrase -> s = max(s, 44f)
                    containsPhrase(tn, phrase) -> s = max(s, 38f)
                }
            }
            if (descNorm.isNotEmpty() && containsPhrase(descNorm, phrase)) s = max(s, 24f)
            if (s > 0f) {
                hitPhrases.add(phrase to s)
                if (s > bestPhraseScore) bestPhraseScore = s
            }
        }
        val phraseScore = if (bestPhraseScore <= 0f) {
            0f
        } else {
            (bestPhraseScore + 3f * minOf(2, hitPhrases.size - 1)).coerceAtMost(48f)
        }

        var textWeight = 0f
        var tagOnlyHits = 0
        val matchedTextTokens = ArrayList<String>()
        if (plotTokens.isNotEmpty()) {
            // Precompute stems once per token instead of re-stemming inside every (plotToken x titleToken) pair.
            val preparedPlotTokens = plotTokens.map { it to stemToken(it) }
            val preparedTitleTokens = stemPairs(titleTokens)
            val preparedDescTokens = stemPairs(descTokens)
            val preparedTagTokens = stemPairs(tagLabelTokens)
            for ((token, tokenStem) in preparedPlotTokens) {
                if (preparedTitleTokens.any { (other, otherStem) -> stemsMatchWith(token, tokenStem, other, otherStem) }) {
                    textWeight += 1.0f
                    matchedTextTokens.add(token)
                    continue
                }
                if (preparedDescTokens.any { (other, otherStem) -> stemsMatchWith(token, tokenStem, other, otherStem) }) {
                    textWeight += 0.75f
                    matchedTextTokens.add(token)
                    continue
                }
                if (preparedTagTokens.any { (other, otherStem) -> stemsMatchWith(token, tokenStem, other, otherStem) }) tagOnlyHits++
            }
        }
        val n = plotTokens.size
        val textTokenScore = if (n > 0) PLOT_TOKEN_SCORE_MAX * textWeight / n else 0f
        val tagTokenScore = if (n > 0 && tagOnlyHits > 0) {
            minOf(TAG_LABEL_TOKEN_SCORE_MAX, PLOT_TOKEN_SCORE_MAX * 0.25f * tagOnlyHits / n)
        } else {
            0f
        }
        val orderedPhrases = hitPhrases.sortedByDescending { it.second }.map { it.first }.distinct()
        return PlotMatch(
            score = phraseScore + textTokenScore + tagTokenScore,
            hasTextMatch = phraseScore > 0f || matchedTextTokens.isNotEmpty(),
            phrases = orderedPhrases,
            textTokens = matchedTextTokens.distinct(),
        )
    }

    private fun buildPlotPhrases(plan: AiSearchPlan, rawQuery: String): List<String> {
        val out = ArrayList<String>()
        fun add(raw: String) {
            val norm = normalizeText(raw)
            if (norm.length >= 3 && norm !in out) out.add(norm)
        }
        plan.plotKeywords.forEach(::add)
        plan.queries.forEach(::add)
        rawQuery.split(Regex("[.!?;\\n]+")).forEach { clause ->
            val norm = normalizeText(clause)
            if (norm.length in 3..160 && norm !in out) out.add(norm)
        }
        return out.take(10)
    }

    private fun buildPlotTokens(plan: AiSearchPlan, rawQuery: String): List<String> {
        val out = ArrayList<String>(MAX_PLOT_TOKENS)
        fun addFrom(text: String) {
            for (token in tokenizePlotText(text)) {
                if (out.size >= MAX_PLOT_TOKENS) return
                if (out.none { stemsMatch(token, it) }) out.add(token)
            }
        }
        plan.plotKeywords.forEach(::addFrom)
        plan.queries.forEach(::addFrom)
        addFrom(rawQuery)
        return out
    }

    private fun tokenizePlotText(text: String): List<String> =
        text.lowercase(Locale.ROOT)
            .replace('ё', 'е')
            .split(Regex("[^\\p{L}\\p{N}]+"))
            .map { it.trim() }
            .filter { it.length >= 3 && it.any { ch -> ch.isLetter() } && it !in PLOT_STOP_WORDS }

    private fun meaningfulTitleTokens(normalized: String): Set<String> =
        normalized.split(' ')
            .asSequence()
            .map { it.trim() }
            .filter { it.length >= 2 && it.any { ch -> ch.isLetter() } && it !in TITLE_STOP_WORDS }
            .map { stemToken(it) }
            .filter { it.length >= 2 && it !in TITLE_STOP_WORDS }
            .toSet()

    private fun containsPhrase(haystackNormalized: String, phraseNormalized: String): Boolean =
        haystackNormalized == phraseNormalized ||
            " $haystackNormalized ".contains(" $phraseNormalized ")

    private fun stemsMatch(a: String, b: String): Boolean {
        if (a == b) return true
        val sa = stemToken(a)
        val sb = stemToken(b)
        if (sa == sb) return true
        val minLen = minOf(sa.length, sb.length)
        return minLen >= 4 && (sa.startsWith(sb) || sb.startsWith(sa))
    }

    /** [stemsMatch] with both stems already computed (identical verdict, no repeated suffix stripping). */
    private fun stemsMatchWith(a: String, aStem: String, b: String, bStem: String): Boolean {
        if (a == b) return true
        if (aStem == bStem) return true
        val minLen = minOf(aStem.length, bStem.length)
        return minLen >= 4 && (aStem.startsWith(bStem) || bStem.startsWith(aStem))
    }

    private fun stemPairs(tokens: Set<String>): List<Pair<String, String>> {
        if (tokens.isEmpty()) return emptyList()
        val out = ArrayList<Pair<String, String>>(tokens.size)
        for (token in tokens) out.add(token to stemToken(token))
        return out
    }

    /** Light Russian suffix stripper so «мужчин/мужчины», «система/системой», «мир/мире» compare equal. */
    private fun stemToken(token: String): String {
        if (token.length <= 3) return token
        if (token.length == 4) {
            return if (token.last() in CYRILLIC_ENDINGS_1) token.dropLast(1) else token
        }
        for (ending in RU_ENDINGS) {
            if (token.endsWith(ending)) {
                val remaining = token.length - ending.length
                if (remaining >= 4 || (token.length <= 5 && remaining >= 3)) {
                    return token.dropLast(ending.length)
                }
            }
        }
        return token
    }

    private fun buildLocalReason(
        semanticTitleMatch: AiTitleCandidate?,
        matchedHint: String?,
        plotMatch: PlotMatch,
        matchedLabels: List<String>,
        rating: Float?,
    ): String {
        if (semanticTitleMatch != null) {
            val work = semanticTitleMatch.title.trim().ifEmpty {
                semanticTitleMatch.altTitles.firstOrNull { it.isNotBlank() }?.trim().orEmpty()
            }
            val why = AiJson.collapseWhitespace(semanticTitleMatch.why)
                .trim('"', '\'', '«', '»', '`', '“', '”')
            val text = when {
                work.isNotEmpty() && why.isNotEmpty() -> "Совпадает с «$work» — $why"
                work.isNotEmpty() -> "Совпадает с «$work» из описания"
                why.isNotEmpty() -> "Совпадает с описанием: $why"
                else -> "Совпадает с произведением из описания"
            }
            return AiJson.truncate(text, REASON_MAX)
        }
        if (matchedHint != null) {
            val cleanHint = AiJson.collapseWhitespace(matchedHint).trim('"', '\'', '«', '»', '`', '“', '”')
            val tagsPart = if (matchedLabels.isNotEmpty()) " · Жанры: ${matchedLabels.take(2).joinToString(", ")}" else ""
            val base = if (cleanHint.isNotEmpty()) {
                "Совпадает с названием из запроса: «$cleanHint»"
            } else {
                "Совпадает с названием из запроса"
            }
            return AiJson.truncate(base + tagsPart, REASON_MAX)
        }
        if (plotMatch.hasTextMatch) {
            val detail = when {
                plotMatch.phrases.isNotEmpty() -> plotMatch.phrases.take(2).joinToString(", ") { "«$it»" }
                plotMatch.textTokens.isNotEmpty() -> plotMatch.textTokens.take(3).joinToString(", ")
                else -> ""
            }
            val tagsPart = if (matchedLabels.isNotEmpty()) " · Жанры: ${matchedLabels.take(2).joinToString(", ")}" else ""
            val base = if (detail.isNotEmpty()) "Совпадает с описанием: $detail" else "Совпадает с описанием"
            return AiJson.truncate(base + tagsPart, REASON_MAX)
        }
        if (matchedLabels.isNotEmpty()) return AiJson.truncate("Жанры: ${matchedLabels.take(2).joinToString(", ")}", REASON_MAX)
        return AiJson.truncate(localReason(matchedLabels, titleMatched = false, rating = rating), REASON_MAX)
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
     * presence merged in) + top unresolved structured web titles. Total <= [MAX_LLM_LOCAL] + [MAX_LLM_WEB].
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
            val baseOrigin = when (candidate.origin) {
                AiOrigin.AI_TITLE -> "ai-title"
                AiOrigin.WEB_RESOLVED -> "web-resolved"
                AiOrigin.LIVE -> "live"
                AiOrigin.CATALOG -> "catalog"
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
     * Applies validated LLM picks to order/reason the results. When the LLM returned at least one valid
     * pick, picks come first (local up to [maxLocal], web up to [maxWeb]); then the list is completed
     * with the remaining local candidates that have a semantic signal ([RankedLocal.hasSemanticMatch] or
     * [AiOrigin.AI_TITLE], never tag-only filler) and the top remaining TITLE web mentions, up to the
     * same caps. When the LLM returned no valid picks (failed/timeout/empty output), falls back to the
     * deterministic local ranking.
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
        // Semantic tail: complete the LLM selection with the remaining semantic local matches ranked
        // locally (the LLM may have picked fewer than available). Tag-only titles stay out.
        if (items.size < maxLocal) {
            for (local in rankedLocal) {
                if (items.size >= maxLocal) break
                if (!local.hasSemanticMatch && local.origin != AiOrigin.AI_TITLE) continue
                if (!seenLocal.add(local.title.key)) continue
                items.add(
                    AiResultItem(
                        title = local.title,
                        reason = local.reason,
                        matchedTags = local.matchedTags,
                        origin = local.origin,
                        score = local.score,
                        webInformed = local.origin == AiOrigin.WEB_RESOLVED,
                    )
                )
            }
        }
        // Web tail: remaining structured TITLE mentions after the picked web titles (dedupe by id/title).
        if (webOnly.size < maxWeb) {
            val seenWebTitles = HashSet<String>()
            for (w in webOnly) normalizeWebTitle(w.title).takeIf { it.isNotEmpty() }?.let { seenWebTitles.add(it) }
            for (ranked in rankedWeb) {
                if (webOnly.size >= maxWeb) break
                val mention = ranked.mention
                if (mention.kind != WebMentionKind.TITLE) continue
                if (mention.id in seenWeb || mention.id in localByKey) continue
                val titleKey = normalizeWebTitle(mention.title)
                if (titleKey.isEmpty() || !seenWebTitles.add(titleKey)) continue
                seenWeb.add(mention.id)
                webOnly.add(
                    AiWebTitle(
                        id = mention.id,
                        title = mention.title,
                        altTitle = mention.altTitle,
                        site = mention.siteLabel,
                        description = mention.description,
                        url = mention.url,
                        reason = ranked.reason,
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
                if (singleTokenPrefixMatch(x, y)) return true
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
