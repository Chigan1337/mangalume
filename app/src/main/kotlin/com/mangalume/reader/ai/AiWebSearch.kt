package com.mangalume.reader.ai

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

enum class AiWebProvider(val label: String) {
    ANILIST("AniList"),
    SHIKIMORI("Shikimori"),
    JIKAN("Jikan"),
    WIKIPEDIA("Википедия"),
    BING("Bing"),
    DUCKDUCKGO("DuckDuckGo"),
}

enum class WebMentionKind { TITLE, MENTION }

/**
 * One web finding. [WebMentionKind.TITLE] marks a structured database entry (AniList / Shikimori / Jikan)
 * that may be shown in the «Из сети» section; [WebMentionKind.MENTION] is search/wiki context for the LLM.
 */
data class WebMention(
    val id: String,
    val title: String,
    val altTitle: String? = null,
    val provider: AiWebProvider,
    val alsoOn: List<String> = emptyList(),
    val kind: WebMentionKind = WebMentionKind.MENTION,
    val description: String? = null,
    val url: String? = null,
    val tags: List<String> = emptyList(),
    val score: Float? = null,
    val popularity: Int? = null,
) {
    val siteLabel: String get() = (listOf(provider.label) + alsoOn).distinct().joinToString(" · ")
    val allTitles: List<String> get() = listOfNotNull(title, altTitle?.takeIf { it.isNotBlank() })
}

data class WebSearchOutcome(
    val mentions: List<WebMention> = emptyList(),
    val providersOk: List<String> = emptyList(),
    val providersTried: List<String> = emptyList(),
) {
    /** True when web search was requested but every provider failed or timed out. */
    val unavailable: Boolean get() = providersOk.isEmpty()
}

/** Pure parsers for keyless web endpoints (covered by plain JVM tests with fixtures). */
object AiWebParsers {

    private val HTML_ANCHOR = Regex("<a\\b([^>]*)>(.*?)</a>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val HREF_ATTR = Regex("href\\s*=\\s*[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
    private val DDG_SNIPPET = Regex(
        "<(?:a|div|td|span)\\b[^>]*class\\s*=\\s*[\"'][^\"']*(?:result__snippet|result-snippet)[^\"']*[\"'][^>]*>(.*?)</(?:a|div|td|span)>",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )
    private val BING_BLOCK = Regex(
        "<li\\b[^>]*class\\s*=\\s*[\"'][^\"']*\\bb_algo\\b[^\"']*[\"'][^>]*>(.*?)</li>",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )
    private val BING_H2 = Regex("<h2\\b[^>]*>(.*?)</h2>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val BING_P = Regex("<p\\b[^>]*>(.*?)</p>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val ENTITY = Regex("&(#x[0-9a-fA-F]+|#\\d+|[a-zA-Z][a-zA-Z0-9]+);")

    // ------------------------------------------------------------------ AniList

    fun parseAniList(body: String, adultAllowed: Boolean): List<WebMention> {
        val root = AiJson.extractJsonObject(body) ?: return emptyList()
        val data = AiJson.objField(root, "data") ?: return emptyList()
        val page = AiJson.objField(data, "Page") ?: return emptyList()
        val media = page["media"] as? JsonArray ?: return emptyList()
        val out = ArrayList<WebMention>()
        for (element in media) {
            val obj = element as? JsonObject ?: continue
            if (AiJson.bool(obj, "isAdult") == true) continue
            val id = AiJson.int(obj, "id")?.toString()
                ?: AiJson.stringField(obj, "id")?.trim()?.takeIf { it.isNotEmpty() }
                ?: continue
            val titleObj = AiJson.objField(obj, "title")
            val romaji = titleObj?.let { AiJson.stringField(it, "romaji") }?.trim().orEmpty()
            val english = titleObj?.let { AiJson.stringField(it, "english") }?.trim().orEmpty()
            val native = titleObj?.let { AiJson.stringField(it, "native") }?.trim().orEmpty()
            val display = romaji.ifEmpty { english }.ifEmpty { native }
            if (display.isBlank()) continue
            val alt = when {
                english.isNotBlank() && !english.equals(display, ignoreCase = true) -> english
                native.isNotBlank() && !native.equals(display, ignoreCase = true) -> native
                else -> null
            }
            val genres = AiJson.stringListField(obj, "genres").map { it.trim() }.filter { it.isNotEmpty() }
            val tagNames = ArrayList<String>()
            val tagsArray = obj["tags"] as? JsonArray
            if (tagsArray != null) {
                for (tagEl in tagsArray) {
                    val tagObj = tagEl as? JsonObject ?: continue
                    if (AiJson.bool(tagObj, "isMediaSpoiler") == true) continue
                    val name = AiJson.stringField(tagObj, "name")?.trim().orEmpty()
                    if (name.isNotEmpty()) tagNames.add(name)
                }
            }
            val allTags = (genres + tagNames).distinct()
            if (!adultAllowed && (genres.any { it.equals("Hentai", true) || it.equals("Erotica", true) } ||
                    tagNames.any { it.equals("Hentai", true) || it.equals("Explicit", true) })
            ) continue
            val description = cleanHtml(AiJson.stringField(obj, "description")).takeIf { it.isNotEmpty() }
            val score = AiJson.double(obj, "averageScore")?.takeIf { it > 0.0 }?.let { (it / 10.0).toFloat().coerceIn(0f, 10f) }
            out.add(
                WebMention(
                    id = "web:anilist:$id",
                    title = display,
                    altTitle = alt,
                    provider = AiWebProvider.ANILIST,
                    kind = WebMentionKind.TITLE,
                    description = description?.let { AiJson.truncate(it, 260) },
                    url = AiJson.stringField(obj, "siteUrl")?.trim()?.takeIf { it.isNotEmpty() },
                    tags = allTags,
                    score = score,
                    popularity = AiJson.int(obj, "popularity"),
                )
            )
        }
        return out
    }

    // ------------------------------------------------------------------ Jikan (MAL)

    fun parseJikan(body: String, adultAllowed: Boolean): List<WebMention> {
        val root = AiJson.extractJsonObject(body) ?: return emptyList()
        val data = root["data"] as? JsonArray ?: return emptyList()
        val out = ArrayList<WebMention>()
        for (element in data) {
            val obj = element as? JsonObject ?: continue
            val id = AiJson.int(obj, "mal_id")?.toString()
                ?: AiJson.stringField(obj, "mal_id")?.trim()?.takeIf { it.isNotEmpty() }
                ?: continue
            val title = AiJson.stringField(obj, "title")?.trim().orEmpty()
            val english = AiJson.stringField(obj, "title_english")?.trim().orEmpty()
            val display = title.ifEmpty { english }
            if (display.isBlank()) continue
            val alt = english.takeIf { it.isNotBlank() && !it.equals(display, ignoreCase = true) }
            val genres = namedObjects(obj["genres"])
            val themes = namedObjects(obj["themes"])
            val demographics = namedObjects(obj["demographics"])
            val allTags = (genres + themes + demographics).distinct()
            if (!adultAllowed && (genres.any { it.equals("Hentai", true) || it.equals("Erotica", true) } ||
                    themes.any { it.equals("Hentai", true) })
            ) continue
            val description = cleanHtml(AiJson.stringField(obj, "synopsis")).takeIf { it.isNotEmpty() }
            out.add(
                WebMention(
                    id = "web:jikan:$id",
                    title = display,
                    altTitle = alt,
                    provider = AiWebProvider.JIKAN,
                    kind = WebMentionKind.TITLE,
                    description = description?.let { AiJson.truncate(it, 260) },
                    url = AiJson.stringField(obj, "url")?.trim()?.takeIf { it.isNotEmpty() },
                    tags = allTags,
                    score = AiJson.double(obj, "score")?.toFloat()?.takeIf { it > 0f }?.coerceIn(0f, 10f),
                    popularity = AiJson.int(obj, "members"),
                )
            )
        }
        return out
    }

    // ------------------------------------------------------------------ Shikimori

    fun parseShikimori(body: String, adultAllowed: Boolean): List<WebMention> {
        val root = AiJson.parseJsonElement(body) as? JsonArray ?: return emptyList()
        val out = ArrayList<WebMention>()
        for (element in root) {
            val obj = element as? JsonObject ?: continue
            val id = AiJson.int(obj, "id")?.toString()
                ?: AiJson.stringField(obj, "id")?.trim()?.takeIf { it.isNotEmpty() }
                ?: continue
            val name = AiJson.stringField(obj, "name")?.trim().orEmpty()
            val russian = AiJson.stringField(obj, "russian")?.trim().orEmpty()
            val display = russian.ifEmpty { name }
            if (display.isBlank()) continue
            val alt = name.takeIf { it.isNotBlank() && !it.equals(display, ignoreCase = true) }
            val genres = ArrayList<String>()
            (obj["genres"] as? JsonArray)?.forEach { g ->
                val gObj = g as? JsonObject ?: return@forEach
                (AiJson.stringField(gObj, "russian") ?: AiJson.stringField(gObj, "name"))?.trim()?.takeIf { it.isNotEmpty() }?.let { genres.add(it) }
            }
            if (!adultAllowed && genres.any { it.equals("Хентай", true) || it.equals("Hentai", true) }) continue
            val description = cleanHtml(AiJson.stringField(obj, "description")).takeIf { it.isNotEmpty() }
            val rawUrl = AiJson.stringField(obj, "url")?.trim().orEmpty()
            val url = when {
                rawUrl.startsWith("http://", true) || rawUrl.startsWith("https://", true) -> rawUrl
                rawUrl.startsWith("/") -> "https://shikimori.one$rawUrl"
                else -> null
            }
            out.add(
                WebMention(
                    id = "web:shikimori:$id",
                    title = display,
                    altTitle = alt,
                    provider = AiWebProvider.SHIKIMORI,
                    kind = WebMentionKind.TITLE,
                    description = description?.let { AiJson.truncate(it, 260) },
                    url = url,
                    tags = genres.distinct(),
                    score = AiJson.double(obj, "score")?.toFloat()?.takeIf { it > 0f }?.coerceIn(0f, 10f),
                    popularity = null,
                )
            )
        }
        return out
    }

    // ------------------------------------------------------------------ Wikipedia

    fun parseWikipedia(body: String): List<WebMention> {
        val root = AiJson.extractJsonObject(body) ?: return emptyList()
        val query = AiJson.objField(root, "query") ?: return emptyList()
        val search = query["search"] as? JsonArray ?: return emptyList()
        val out = ArrayList<WebMention>()
        for (element in search) {
            val obj = element as? JsonObject ?: continue
            val title = cleanHtml(AiJson.stringField(obj, "title"))
            if (title.isBlank()) continue
            val pageId = AiJson.int(obj, "pageid")?.toString()
            val snippet = cleanHtml(AiJson.stringField(obj, "snippet")).takeIf { it.isNotEmpty() }
            val url = if (pageId != null) "https://ru.wikipedia.org/?curid=$pageId"
            else "https://ru.wikipedia.org/wiki/" + URLEncoder.encode(title.replace(' ', '_'), "UTF-8")
            out.add(
                WebMention(
                    id = "web:wiki:${pageId ?: title.lowercase(Locale.ROOT)}",
                    title = title,
                    provider = AiWebProvider.WIKIPEDIA,
                    kind = WebMentionKind.MENTION,
                    description = snippet?.let { AiJson.truncate(it, 220) },
                    url = url,
                )
            )
        }
        return out
    }

    // ------------------------------------------------------------------ DuckDuckGo (HTML + Lite)

    fun isDuckDuckGoChallenge(html: String): Boolean {
        val lower = html.lowercase(Locale.ROOT)
        if (lower.contains("result__a") || lower.contains("result-link")) return false
        return lower.contains("anomaly") || lower.contains("captcha") || lower.contains("challenge")
    }

    fun parseDuckDuckGo(html: String): List<WebMention> {
        if (html.isBlank() || isDuckDuckGoChallenge(html)) return emptyList()
        val hrefs = ArrayList<Pair<String, String>>() // url to title
        for (match in HTML_ANCHOR.findAll(html)) {
            val attrs = match.groupValues[1]
            val inner = match.groupValues[2]
            val isResult = attrs.contains("result__a", ignoreCase = true) || attrs.contains("result-link", ignoreCase = true)
            if (!isResult) continue
            val rawHref = HREF_ATTR.find(attrs)?.groupValues?.getOrNull(1) ?: continue
            val url = decodeDuckDuckGoUrl(rawHref)
            val title = cleanHtml(inner)
            if (url.isBlank() || title.isBlank()) continue
            hrefs.add(url to title)
            if (hrefs.size >= 6) break
        }
        if (hrefs.isEmpty()) return emptyList()
        val snippets = DDG_SNIPPET.findAll(html).map { cleanHtml(it.groupValues[1]) }.toList()
        val out = ArrayList<WebMention>()
        hrefs.forEachIndexed { index, (url, title) ->
            val snippet = snippets.getOrNull(index)?.takeIf { it.isNotEmpty() }
            val host = hostLabel(url)
            out.add(
                WebMention(
                    id = "web:ddg:${Integer.toHexString(url.hashCode())}",
                    title = title,
                    altTitle = host,
                    provider = AiWebProvider.DUCKDUCKGO,
                    kind = WebMentionKind.MENTION,
                    description = snippet?.let { AiJson.truncate(it, 220) },
                    url = url,
                )
            )
        }
        return out
    }

    fun decodeDuckDuckGoUrl(rawHref: String): String {
        val href = decodeHtmlEntities(rawHref).trim()
        if (href.contains("uddg=")) {
            val encoded = href.substringAfter("uddg=").substringBefore("&")
            val decoded = runCatching { URLDecoder.decode(encoded, "UTF-8") }.getOrNull()
            if (!decoded.isNullOrBlank()) {
                return if (decoded.startsWith("//")) "https:$decoded" else decoded
            }
        }
        if (href.startsWith("//")) return "https:$href"
        if (href.startsWith("http://", true) || href.startsWith("https://", true)) return href
        return ""
    }

    // ------------------------------------------------------------------ Bing HTML

    fun parseBing(html: String): List<WebMention> {
        if (html.isBlank() || html.contains("captcha", ignoreCase = true) && !html.contains("b_algo")) return emptyList()
        val out = ArrayList<WebMention>()
        for (block in BING_BLOCK.findAll(html)) {
            val inner = block.groupValues[1]
            val h2Match = BING_H2.find(inner) ?: continue
            val title = cleanHtml(h2Match.groupValues[1])
            if (title.isBlank()) continue
            // Real Bing markup wraps <h2> in <a href="...">; take the href of the anchor that owns the heading.
            val prefix = inner.substring(0, h2Match.range.first)
            val anchorStart = prefix.lastIndexOf("<a ", ignoreCase = true).let { if (it >= 0) it else prefix.lastIndexOf("<a", ignoreCase = true) }
            val anchorAttrs = if (anchorStart >= 0) prefix.substring(anchorStart) else ""
            val href = HREF_ATTR.find(anchorAttrs)?.groupValues?.getOrNull(1)
                ?: HREF_ATTR.find(h2Match.value)?.groupValues?.getOrNull(1)
            val url = href?.let(::decodeHtmlEntities)
                ?.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }
                .orEmpty()
            val snippet = BING_P.find(inner)?.groupValues?.getOrNull(1)?.let { cleanHtml(it) }?.takeIf { it.isNotEmpty() }
            val host = hostLabel(url)
            out.add(
                WebMention(
                    id = "web:bing:${Integer.toHexString((url.ifEmpty { title }).hashCode())}",
                    title = title,
                    altTitle = host.takeIf { it.isNotBlank() },
                    provider = AiWebProvider.BING,
                    kind = WebMentionKind.MENTION,
                    description = snippet?.let { AiJson.truncate(it, 220) },
                    url = url.takeIf { it.isNotBlank() },
                )
            )
            if (out.size >= 5) break
        }
        return out
    }

    // ------------------------------------------------------------------ text helpers

    fun cleanHtml(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val withBreaks = raw.replace(Regex("(?i)<br\\s*/?>"), " ")
            .replace(Regex("(?i)</(p|div|li|h[1-6])>"), " ")
        val noTags = withBreaks.replace(Regex("<[^>]*>"), " ")
        // Inline tags like <b>isekai</b>. leave a space before punctuation: collapse it cleanly.
        return AiJson.collapseWhitespace(decodeHtmlEntities(noTags))
            .replace(Regex("\\s+([.,!?;:])"), "$1")
    }

    fun decodeHtmlEntities(raw: String): String {
        if (!raw.contains('&')) return raw
        return ENTITY.replace(raw) { match ->
            val entity = match.groupValues[1]
            when {
                entity.startsWith("#x", ignoreCase = true) || entity.startsWith("#X") -> {
                    val code = entity.drop(2).toIntOrNull(16)
                    if (code != null && Character.isValidCodePoint(code)) String(Character.toChars(code)) else match.value
                }
                entity.startsWith("#") -> {
                    val code = entity.drop(1).toIntOrNull()
                    if (code != null && Character.isValidCodePoint(code)) String(Character.toChars(code)) else match.value
                }
                else -> when (entity.lowercase(Locale.ROOT)) {
                    "amp" -> "&"
                    "lt" -> "<"
                    "gt" -> ">"
                    "quot" -> "\""
                    "apos" -> "'"
                    "nbsp" -> " "
                    "laquo" -> "«"
                    "raquo" -> "»"
                    "mdash" -> "—"
                    "ndash" -> "–"
                    "hellip" -> "…"
                    "rsquo" -> "’"
                    "lsquo" -> "‘"
                    "ldquo" -> "“"
                    "rdquo" -> "”"
                    "middot" -> "·"
                    "bull" -> "•"
                    "copy" -> "©"
                    "reg" -> "®"
                    "trade" -> "™"
                    "times" -> "×"
                    "deg" -> "°"
                    else -> match.value
                }
            }
        }
    }

    private fun namedObjects(element: JsonElement?): List<String> {
        val array = element as? JsonArray ?: return emptyList()
        return array.mapNotNull { item ->
            (item as? JsonObject)?.let { AiJson.stringField(it, "name") }?.trim()?.takeIf { it.isNotEmpty() }
        }
    }

    private fun hostLabel(url: String): String {
        if (url.isBlank()) return ""
        return runCatching { URI(url).host.orEmpty() }.getOrDefault("")
            .removePrefix("www.")
            .removePrefix("m.")
    }
}

// ---------------------------------------------------------------------------
// Provider mappings: canonical ids -> AniList / Shikimori query parameters
// ---------------------------------------------------------------------------

data class AniListFilter(
    val tags: List<String> = emptyList(),
    val genres: List<String> = emptyList(),
    val tagsNot: List<String> = emptyList(),
    val genresNot: List<String> = emptyList(),
) {
    val isEmpty: Boolean get() = tags.isEmpty() && genres.isEmpty()
}

object AiWebMappings {
    /** verified AniList tag names (MediaTagCollection) for canonical MangaLume ids. */
    val aniListTag: Map<String, String> = mapOf(
        "isekai" to "Isekai",
        "reincarnation" to "Reincarnation",
        "school" to "School",
        "magic" to "Magic",
        "military" to "Military",
        "survival" to "Survival",
        "vampire" to "Vampire",
        "demons" to "Demons",
        "space" to "Space",
        "post-apocalyptic" to "Post-Apocalyptic",
        "cyberpunk" to "Cyberpunk",
        "detective" to "Detective",
        "martial-arts" to "Martial Arts",
        "samurai" to "Samurai",
        "ninja" to "Ninja",
        "pirate" to "Pirates",
        "zombies" to "Zombie",
        "ghosts" to "Ghost",
        "yandere" to "Yandere",
        "tsundere" to "Tsundere",
        "villainess" to "Villainess",
        "mafia" to "Mafia",
        "revenge" to "Revenge",
        "game" to "Video Games",
        "virtual-reality" to "Virtual World",
        "super-power" to "Super Power",
        "historical" to "Historical",
        "medical" to "Medicine",
        "police" to "Police",
        "steampunk" to "Steampunk",
        "dystopia" to "Dystopian",
        "harem" to "Female Harem",
    )

    /** AniList tags that should all be avoided when canonical `harem` is excluded. */
    private val ANI_HAREM_TAGS = listOf("Female Harem", "Male Harem", "Mixed Gender Harem")

    /** verified AniList genre names (GenreCollection) for canonical ids. */
    val aniListGenre: Map<String, String> = mapOf(
        "action" to "Action",
        "adventure" to "Adventure",
        "comedy" to "Comedy",
        "drama" to "Drama",
        "ecchi" to "Ecchi",
        "fantasy" to "Fantasy",
        "horror" to "Horror",
        "magical-girls" to "Mahou Shoujo",
        "mecha" to "Mecha",
        "music" to "Music",
        "mystery" to "Mystery",
        "psychological" to "Psychological",
        "romance" to "Romance",
        "sci-fi" to "Sci-Fi",
        "slice-of-life" to "Slice of Life",
        "sports" to "Sports",
        "supernatural" to "Supernatural",
        "thriller" to "Thriller",
    )

    /** Shikimori Russian genre ids (verified against /api/genres?kind=manga). */
    val shikimoriGenreId: Map<String, Int> = mapOf(
        "action" to 1,
        "adventure" to 2,
        "comedy" to 4,
        "demons" to 6,
        "detective" to 7,
        "drama" to 8,
        "ecchi" to 9,
        "fantasy" to 10,
        "game" to 11,
        "historical" to 13,
        "horror" to 14,
        "magic" to 16,
        "martial-arts" to 17,
        "mecha" to 18,
        "music" to 19,
        "romance" to 22,
        "school" to 23,
        "sci-fi" to 24,
        "space" to 29,
        "sports" to 30,
        "super-power" to 31,
        "vampire" to 32,
        "harem" to 35,
        "slice-of-life" to 36,
        "supernatural" to 37,
        "military" to 38,
        "police" to 39,
        "psychological" to 40,
        "thriller" to 41,
        "gender-bender" to 74,
        "yaoi" to 33,
        "yuri" to 34,
    )

    fun aniListFilter(includeIds: List<String>, excludeIds: List<String>): AniListFilter {
        val excluded = excludeIds.toSet()
        val tags = includeIds.filter { it !in excluded }.mapNotNull { aniListTag[it] }.distinct().take(2)
        val genres = includeIds.filter { it !in excluded }.mapNotNull { aniListGenre[it] }.distinct().take(2)
        val tagsNot = ArrayList<String>()
        val genresNot = ArrayList<String>()
        for (id in excludeIds) {
            if (id == "harem") tagsNot.addAll(ANI_HAREM_TAGS)
            else aniListTag[id]?.let { tagsNot.add(it) }
            aniListGenre[id]?.let { genresNot.add(it) }
        }
        return AniListFilter(
            tags = tags,
            genres = genres,
            tagsNot = tagsNot.distinct().take(6),
            genresNot = genresNot.distinct().take(4),
        )
    }

    fun shikimoriGenreIds(includeIds: List<String>, excludeIds: List<String>, limit: Int = 3): List<Int> {
        val excluded = excludeIds.toSet()
        return includeIds.filter { it !in excluded }.mapNotNull { shikimoriGenreId[it] }.distinct().take(limit.coerceAtLeast(1))
    }

    /**
     * Maps provider genre/tag labels (AniList English, Jikan English, Shikimori Russian) to canonical ids
     * used by [AiRanking] for tag overlap scoring.
     */
    fun canonicalIdsForWebLabels(labels: List<String>, canonicalTags: List<com.mangalume.reader.data.TagInfo>): Set<String> {
        if (labels.isEmpty()) return emptySet()
        val extra = mapOf(
            "female harem" to "harem",
            "male harem" to "harem",
            "mixed gender harem" to "harem",
            "reverse harem" to "harem",
            "swordplay" to "action",
            "guns" to "action",
            "video games" to "game",
            "virtual world" to "virtual-reality",
            "super power" to "super-power",
            "superpower" to "super-power",
            "mahou shoujo" to "magical-girls",
            "magical girls" to "magical-girls",
            "boys love" to "yaoi",
            "girls love" to "yuri",
            "sci-fi" to "sci-fi",
            "scifi" to "sci-fi",
            "slice of life" to "slice-of-life",
            "post-apocalyptic" to "post-apocalyptic",
            "martial arts" to "martial-arts",
            "gender bender" to "gender-bender",
            "gender swap" to "gender-bender",
            "royal affairs" to "royalty",
            "dystopian" to "dystopia",
            "female protagonist" to "strong-female-lead",
            "science fiction" to "sci-fi",
            "боевые искусства" to "martial-arts",
            "повседневность" to "slice-of-life",
            "фантастика" to "sci-fi",
            "супер сила" to "super-power",
            "махо-сёдзё" to "magical-girls",
            "смена пола" to "gender-bender",
            "постапокалипсис" to "post-apocalyptic",
            "виртуальная реальность" to "virtual-reality",
            "киберпанк" to "cyberpunk",
            "антиутопия" to "dystopia",
        )
        val dict = AiTagCatalog.effective(canonicalTags)
        val out = LinkedHashSet<String>()
        for (raw in labels) {
            val key = AiJson.collapseWhitespace(raw).lowercase(Locale.ROOT).replace('ё', 'е')
            if (key.isEmpty()) continue
            extra[key]?.let { out.add(it) }
            com.mangalume.reader.data.resolveTagInfo(raw, dict)?.let { out.add(it.id) }
        }
        return out
    }
}

// ---------------------------------------------------------------------------
// Concurrent web research (agent-style tool calls with per-call + overall budgets)
// ---------------------------------------------------------------------------

class AiWebResearcher(
    private val client: OkHttpClient = AiHttpClients.web(),
) {
    private data class WebTask(
        val provider: AiWebProvider,
        val request: Request,
        val accepts: (AiHttpResponse) -> Boolean = { it.code in 200..299 },
        val parse: (String) -> List<WebMention>,
    )

    /**
     * Runs AniList, Shikimori, Jikan, Wikipedia, Bing and DuckDuckGo probes concurrently, each with
     * a short timeout and an overall budget. Failed providers are skipped silently.
     */
    suspend fun research(
        rawQuery: String,
        plan: AiSearchPlan,
        adultAllowed: Boolean,
        language: String,
    ): WebSearchOutcome = coroutineScope {
        val tasks = buildTasks(rawQuery, plan, adultAllowed, language)
        if (tasks.isEmpty()) return@coroutineScope WebSearchOutcome()
        val tried = tasks.map { it.provider }.distinct()
        val okProviders = LinkedHashSet<String>()
        val mentions = ArrayList<WebMention>()
        val lock = Any()
        val jobs = tasks.map { task ->
            task.provider to launch {
                val response = try {
                    withTimeoutOrNull(PER_CALL_TIMEOUT_MS) { client.awaitHttp(task.request) }
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Throwable) {
                    null
                }
                if (response == null || !task.accepts(response)) return@launch
                val parsed = runCatching { task.parse(response.body) }.getOrNull() ?: return@launch
                synchronized(lock) {
                    okProviders.add(task.provider.label)
                    mentions.addAll(parsed)
                }
            }
        }
        withTimeoutOrNull(TOTAL_BUDGET_MS) { jobs.map { it.second }.joinAll() }
        jobs.forEach { (_, job) ->
            if (job.isActive) runCatching { job.cancel() }
        }
        // Snapshot under the lock (cancelled jobs can no longer publish after cancellation).
        val (merged, okLabels) = synchronized(lock) { mergeWebMentions(mentions) to okProviders.toList() }
        val ok = tried.filter { it.label in okLabels }.map { it.label }
        WebSearchOutcome(
            mentions = merged,
            providersOk = ok,
            providersTried = tried.map { it.label },
        )
    }

    private fun buildTasks(
        rawQuery: String,
        plan: AiSearchPlan,
        adultAllowed: Boolean,
        language: String,
    ): List<WebTask> {
        val tasks = ArrayList<WebTask>()
        val cleanQuery = AiJson.collapseWhitespace(rawQuery).take(AiIntentParser.MAX_RAW_QUERY_LENGTH)
        val lang = language.trim().lowercase(Locale.ROOT)

        // --- AniList: thematic query + optional title-hint query (max 2 calls).
        val aniFilter = AiWebMappings.aniListFilter(plan.includeTags, plan.excludeTags)
        var aniHasThematic = false
        if (!aniFilter.isEmpty) {
            aniHasThematic = true
            tasks.add(aniListTask(aniFilter, search = null, adultAllowed = adultAllowed))
        }
        val hint = plan.titleHints.firstOrNull()
        if (!hint.isNullOrBlank()) {
            tasks.add(aniListTask(AniListFilter(), search = hint, adultAllowed = adultAllowed))
        } else if (!aniHasThematic) {
            val searchTerm = plan.queries.firstOrNull { containsLatin(it) } ?: plan.queries.firstOrNull() ?: cleanQuery
            if (searchTerm.isNotBlank()) {
                tasks.add(aniListTask(AniListFilter(), search = searchTerm.take(80), adultAllowed = adultAllowed))
            }
        }

        // --- Shikimori: genre-filtered thematic list + text search (max 2 calls).
        val shikiIds = AiWebMappings.shikimoriGenreIds(plan.includeTags, plan.excludeTags)
        if (shikiIds.isNotEmpty()) {
            val qs = buildString {
                shikiIds.forEach { append("genre%5B%5D=").append(it).append('&') }
                append("order=popularity&limit=8")
                if (!adultAllowed) append("&censored=true")
            }
            tasks.add(
                WebTask(
                    provider = AiWebProvider.SHIKIMORI,
                    request = get("https://shikimori.one/api/mangas?$qs", BROWSER_UA, "application/json"),
                    parse = { AiWebParsers.parseShikimori(it, adultAllowed) },
                )
            )
        }
        val shikiSearch = plan.titleHints.firstOrNull()?.takeIf { containsCyrillic(it) }
            ?: plan.queries.firstOrNull { containsCyrillic(it) }
        if (!shikiSearch.isNullOrBlank()) {
            val qs = "search=${enc(shikiSearch.take(80))}&limit=6" + if (!adultAllowed) "&censored=true" else ""
            tasks.add(
                WebTask(
                    provider = AiWebProvider.SHIKIMORI,
                    request = get("https://shikimori.one/api/mangas?$qs", BROWSER_UA, "application/json"),
                    parse = { AiWebParsers.parseShikimori(it, adultAllowed) },
                )
            )
        }

        // --- Jikan (MyAnimeList): public, rate-limited; failures are ignored.
        val jikanQuery = plan.titleHints.firstOrNull()
            ?: plan.queries.firstOrNull { containsLatin(it) }
            ?: plan.queries.firstOrNull()
            ?: cleanQuery
        if (jikanQuery.isNotBlank()) {
            val qs = "q=${enc(jikanQuery.take(80))}&sfw=true&order_by=members&sort=desc&limit=8"
            tasks.add(
                WebTask(
                    provider = AiWebProvider.JIKAN,
                    request = get("https://api.jikan.moe/v4/manga?$qs", BROWSER_UA, "application/json"),
                    parse = { AiWebParsers.parseJikan(it, adultAllowed) },
                )
            )
        }

        // --- Wikipedia: wiki context about the request (needs a descriptive User-Agent; browser UA gets 429).
        val wikiLang = if (lang == "en") "en" else "ru"
        val wikiBase = plan.titleHints.firstOrNull() ?: plan.queries.firstOrNull() ?: cleanQuery
        if (wikiBase.isNotBlank()) {
            val search = "${wikiBase.take(120)} ${if (wikiLang == "ru") "манга" else "manga"}"
            val url = "https://$wikiLang.wikipedia.org/w/api.php?action=query&list=search&srsearch=${enc(search)}&srlimit=4&format=json&utf8=1"
            tasks.add(
                WebTask(
                    provider = AiWebProvider.WIKIPEDIA,
                    request = get(url, WIKI_UA, "application/json"),
                    parse = { AiWebParsers.parseWikipedia(it) },
                )
            )
        }

        // --- Bing HTML: works from this host without keys (5 organic results).
        val htmlQuery = buildString {
            append(cleanQuery.ifBlank { plan.queries.firstOrNull().orEmpty() })
            if (isNotEmpty() && !contains("манг", ignoreCase = true) && !contains("manga", ignoreCase = true)) append(" манга")
        }.trim()
        if (htmlQuery.isNotBlank()) {
            val url = "https://www.bing.com/search?q=${enc(htmlQuery.take(180))}&setlang=ru&cc=RU&count=8"
            tasks.add(
                WebTask(
                    provider = AiWebProvider.BING,
                    request = get(url, BROWSER_UA, "text/html,application/xhtml+xml", "ru-RU,ru;q=0.9,en;q=0.8"),
                    accepts = { it.code in 200..299 && !(it.body.contains("captcha", ignoreCase = true) && !it.body.contains("b_algo")) },
                    parse = { AiWebParsers.parseBing(it) },
                )
            )
            // --- DuckDuckGo HTML/Lite: kept for networks where Bing is blocked; 202 anomaly pages fail gracefully.
            val ddgUrl = "https://html.duckduckgo.com/html/?q=${enc(htmlQuery.take(180))}&kl=ru-ru"
            tasks.add(
                WebTask(
                    provider = AiWebProvider.DUCKDUCKGO,
                    request = get(ddgUrl, BROWSER_UA, "text/html,application/xhtml+xml", "ru-RU,ru;q=0.9,en;q=0.8"),
                    accepts = { it.code == 200 && !AiWebParsers.isDuckDuckGoChallenge(it.body) },
                    parse = { AiWebParsers.parseDuckDuckGo(it) },
                )
            )
        }
        return tasks
    }

    private fun aniListTask(
        filter: AniListFilter,
        search: String?,
        adultAllowed: Boolean,
    ): WebTask {
        val query = """
            query (${'$'}page: Int, ${'$'}perPage: Int, ${'$'}search: String, ${'$'}tags: [String], ${'$'}genres: [String], ${'$'}tagNot: [String], ${'$'}genreNot: [String]) {
              Page(page: ${'$'}page, perPage: ${'$'}perPage) {
                media(type: MANGA, format_in: [MANGA, ONE_SHOT], isAdult: false, sort: POPULARITY_DESC, search: ${'$'}search, tag_in: ${'$'}tags, genre_in: ${'$'}genres, tag_not_in: ${'$'}tagNot, genre_not_in: ${'$'}genreNot) {
                  id
                  title { romaji english native }
                  description(asHtml: false)
                  genres
                  tags { name rank isMediaSpoiler }
                  siteUrl
                  averageScore
                  popularity
                }
              }
            }
        """.trimIndent()
        val variables = buildJsonObject {
            put("page", 1)
            put("perPage", if (search != null) 4 else 10)
            if (!search.isNullOrBlank()) put("search", search)
            if (filter.tags.isNotEmpty()) put("tags", buildJsonArray { filter.tags.forEach { add(JsonPrimitive(it)) } })
            if (filter.genres.isNotEmpty()) put("genres", buildJsonArray { filter.genres.forEach { add(JsonPrimitive(it)) } })
            if (filter.tagsNot.isNotEmpty()) put("tagNot", buildJsonArray { filter.tagsNot.forEach { add(JsonPrimitive(it)) } })
            if (filter.genresNot.isNotEmpty()) put("genreNot", buildJsonArray { filter.genresNot.forEach { add(JsonPrimitive(it)) } })
        }
        val body = buildJsonObject {
            put("query", query)
            put("variables", variables)
        }
        val request = Request.Builder()
            .url("https://graphql.anilist.co")
            .header("Accept", "application/json")
            .header("User-Agent", BROWSER_UA)
            .post(body.toString().toRequestBody(JSON_MEDIA))
            .build()
        return WebTask(
            provider = AiWebProvider.ANILIST,
            request = request,
            parse = { AiWebParsers.parseAniList(it, adultAllowed) },
        )
    }

    private fun get(
        url: String,
        userAgent: String,
        accept: String,
        acceptLanguage: String = "ru-RU,ru;q=0.9,en;q=0.8",
    ): Request = Request.Builder()
        .url(url)
        .header("User-Agent", userAgent)
        .header("Accept", accept)
        .header("Accept-Language", acceptLanguage)
        .get()
        .build()

    companion object {
        const val PER_CALL_TIMEOUT_MS: Long = 5_500L
        const val TOTAL_BUDGET_MS: Long = 8_000L
        const val MAX_MERGED_MENTIONS: Int = 24

        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        private const val BROWSER_UA =
            "Mozilla/5.0 (Linux; Android 16; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36"
        private const val WIKI_UA = "MangaLume/0.4 (Android 16; AI search reader)"
    }
}

// ---------------------------------------------------------------------------
// Merging / dedupe of web findings (pure)
// ---------------------------------------------------------------------------

private val WEB_PRIORITY: Map<AiWebProvider, Int> = mapOf(
    AiWebProvider.ANILIST to 0,
    AiWebProvider.SHIKIMORI to 1,
    AiWebProvider.JIKAN to 2,
    AiWebProvider.WIKIPEDIA to 3,
    AiWebProvider.BING to 4,
    AiWebProvider.DUCKDUCKGO to 5,
)

/** Normalized title key for cross-provider dedupe: lowercase, ё -> е, letters/digits only. */
fun normalizeWebTitle(title: String): String {
    val lower = title.lowercase(Locale.ROOT).replace('ё', 'е')
    val sb = StringBuilder(lower.length)
    for (ch in lower) {
        if (ch.isLetterOrDigit()) sb.append(ch)
    }
    return sb.toString()
}

/**
 * Dedupes web mentions by normalized title, prefers structured TITLE entries, merges provider labels,
 * keeps the richest description/tags/score and sorts structured titles first (provider priority).
 */
fun mergeWebMentions(mentions: List<WebMention>, limit: Int = AiWebResearcher.MAX_MERGED_MENTIONS): List<WebMention> {
    if (mentions.isEmpty() || limit <= 0) return emptyList()
    val merged = LinkedHashMap<String, WebMention>()
    for (mention in mentions) {
        if (mention.title.isBlank()) continue
        val key = normalizeWebTitle(mention.title)
        if (key.isEmpty()) continue
        val existing = merged[key]
        if (existing == null) {
            merged[key] = mention.copy(alsoOn = mention.alsoOn.distinct())
            continue
        }
        val primary = when {
            existing.kind == WebMentionKind.TITLE && mention.kind != WebMentionKind.TITLE -> existing
            existing.kind != WebMentionKind.TITLE && mention.kind == WebMentionKind.TITLE -> mention
            (WEB_PRIORITY[existing.provider] ?: 9) <= (WEB_PRIORITY[mention.provider] ?: 9) -> existing
            else -> mention
        }
        val secondary = if (primary === existing) mention else existing
        val alsoOn = (existing.alsoOn + mention.alsoOn + listOf(primary.provider.label, secondary.provider.label))
            .distinct()
            .filter { it != primary.provider.label }
            .sortedBy { label -> WEB_PRIORITY.entries.firstOrNull { it.key.label == label }?.value ?: 9 }
        val descA = existing.description.orEmpty()
        val descB = mention.description.orEmpty()
        val bestDesc = if (descB.length > descA.length) mention.description else existing.description
        val bestUrl = primary.url?.takeIf { it.isNotBlank() }
            ?: secondary.url?.takeIf { it.isNotBlank() }
            ?: existing.url?.takeIf { it.isNotBlank() }
            ?: mention.url?.takeIf { it.isNotBlank() }
        merged[key] = primary.copy(
            altTitle = primary.altTitle?.takeIf { it.isNotBlank() } ?: secondary.altTitle?.takeIf { it.isNotBlank() },
            alsoOn = alsoOn,
            description = bestDesc,
            url = bestUrl,
            tags = (existing.tags + mention.tags).distinct(),
            score = listOfNotNull(existing.score, mention.score).maxOrNull(),
            popularity = listOfNotNull(existing.popularity, mention.popularity).maxOrNull(),
        )
    }
    return merged.values.sortedWith(
        compareBy<WebMention>(
            { if (it.kind == WebMentionKind.TITLE) 0 else 1 },
            { WEB_PRIORITY[it.provider] ?: 9 },
            { -(it.popularity ?: 0) },
            { -(it.score ?: 0f) },
            { it.title.lowercase(Locale.ROOT) },
        )
    ).take(limit)
}

private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")

private fun containsCyrillic(text: String): Boolean = text.any { it in '\u0400'..'\u04FF' }

private fun containsLatin(text: String): Boolean = text.any { it in 'a'..'z' || it in 'A'..'Z' }
