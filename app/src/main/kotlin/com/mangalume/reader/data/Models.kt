package com.mangalume.reader.data

import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import com.mangalume.reader.sources.ChapterDto
import com.mangalume.reader.sources.RawTagDto
import com.mangalume.reader.sources.TitleDto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.util.Calendar
import java.util.Locale

// ---------------------------------------------------------------------------
// Core DTOs (mirror docs/CONTRACTS.md, camelCase keys)
// ---------------------------------------------------------------------------

@Serializable
data class FilterDto(
    val includeTags: List<String> = emptyList(),
    val excludeTags: List<String> = emptyList(),
    val tagMode: String = "all",
    val states: List<String> = emptyList(),
    val types: List<String> = emptyList(),
    val contentRatings: List<String> = emptyList(),
    val yearFrom: Int? = null,
    val yearTo: Int? = null,
    val sort: String = "relevance",
) {
    fun isConstrained(): Boolean =
        includeTags.isNotEmpty() || excludeTags.isNotEmpty() || states.isNotEmpty() ||
            types.isNotEmpty() || contentRatings.isNotEmpty() || yearFrom != null || yearTo != null

    fun activeCount(): Int =
        includeTags.size + excludeTags.size + states.size + types.size + contentRatings.size +
            (if (yearFrom != null || yearTo != null) 1 else 0) +
            (if (sort != "relevance") 1 else 0)

    val isDiscover: Boolean get() = !isConstrained()
}

@Serializable
data class TagInfo(
    val id: String,
    val label: String,
    val aliases: List<String> = emptyList(),
)

@Serializable
data class SavedSearchDto(
    val id: String = "",
    val name: String = "",
    val query: String = "",
    val filter: FilterDto = FilterDto(),
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
)

@Serializable
data class HistoryEntryDto(
    val title: TitleDto,
    val chapter: ChapterDto,
    val page: Int = 0,
    val totalPages: Int = 0,
    val finished: Boolean = false,
    val readAt: Long = 0L,
    val updatedAt: Long = 0L,
)

@Serializable
data class EvaluatedItem(
    val title: TitleDto,
    val status: String = "rejected",
    val failed: List<String> = emptyList(),
    val unknown: List<String> = emptyList(),
)

// ---------------------------------------------------------------------------
// Core request / response payloads
// ---------------------------------------------------------------------------

@Serializable
internal data class InitParams(val dbPath: String)

@Serializable
internal data class InitResponse(val version: String = "", val dbPath: String = "")

@Serializable
internal data class KeyParams(val key: String)

@Serializable
internal data class IdParams(val id: String)

@Serializable
internal data class TitleParams(val title: TitleDto)

@Serializable
internal data class TitlesParams(
    val titles: List<TitleDto>,
    val preserveEnriched: Boolean = false,
)

@Serializable
internal data class LimitParams(val limit: Int)

@Serializable
internal data class HistoryUpdateParams(
    val title: TitleDto,
    val chapter: ChapterDto,
    val page: Int,
    val totalPages: Int,
    val finished: Boolean,
    val readAt: Long,
)

@Serializable
internal data class CatalogSearchParams(
    val query: String,
    val filter: FilterDto,
    val limit: Int,
)

@Serializable
internal data class FilterEvaluateParams(
    val items: List<TitleDto>,
    val filter: FilterDto,
)

@Serializable
internal data class SavedSaveParams(
    val id: String? = null,
    val name: String,
    val query: String,
    val filter: FilterDto,
)

@Serializable
internal data class TagsResponse(val tags: List<TagInfo> = emptyList())

@Serializable
internal data class LibraryListResponse(val items: List<TitleDto> = emptyList())

@Serializable
internal data class AddedResponse(val added: Boolean = true)

@Serializable
internal data class RemovedResponse(val removed: Boolean = false)

@Serializable
internal data class ContainsResponse(val contains: Boolean = false)

@Serializable
internal data class HistoryListResponse(val items: List<HistoryEntryDto> = emptyList())

@Serializable
internal data class IndexResponse(val indexed: Int = 0)

@Serializable
data class CatalogSearchResponse(
    val items: List<TitleDto> = emptyList(),
    val total: Int = 0,
    val indexSize: Int = 0,
)

@Serializable
internal data class FilterEvaluateResponse(val items: List<EvaluatedItem> = emptyList())

@Serializable
internal data class SavedListResponse(val items: List<SavedSearchDto> = emptyList())

@Serializable
internal data class SavedItemResponse(val item: SavedSearchDto)

@Serializable
internal data class OkResponse(val ok: Boolean = true)

// ---------------------------------------------------------------------------
// Download payloads
// ---------------------------------------------------------------------------

@Serializable
data class DownloadManifest(
    val version: Int = 1,
    val titleKey: String,
    val titleName: String,
    val sourceId: String,
    val sourceName: String = "",
    val chapterKey: String,
    val chapterTitle: String,
    val chapterNumber: Float = -1f,
    val chapterIndex: Int = 0,
    val title: TitleDto? = null,
    val chapter: ChapterDto? = null,
    val files: List<String> = emptyList(),
    val total: Int = 0,
    val bytes: Long = 0L,
    val createdAt: Long = 0L,
)

// ---------------------------------------------------------------------------
// Filter option metadata
// ---------------------------------------------------------------------------

data class Option(val value: String, val label: String)

val STATUS_OPTIONS = listOf(
    Option("ONGOING", "Онгоинг"),
    Option("FINISHED", "Завершён"),
    Option("ABANDONED", "Заброшен"),
    Option("PAUSED", "Приостановлен"),
    Option("UPCOMING", "Анонс"),
)

val TYPE_OPTIONS = listOf(
    Option("MANGA", "Манга"),
    Option("MANHWA", "Манхва"),
    Option("MANHUA", "Маньхуа"),
    Option("HENTAI", "Хентай"),
    Option("DOUJINSHI", "Додзинси"),
    Option("ONE_SHOT", "Ваншот"),
    Option("COMICS", "Комиксы"),
    Option("OTHER", "Другое"),
)

/** Types that are considered adult-only and are hidden while 18+ is off. */
val ADULT_TYPE_VALUES = setOf("HENTAI", "DOUJINSHI", "GAME_CG", "ARTIST_CG")

/**
 * Adult-only genre tags hidden in the filter sheet (and stripped from filters) while 18+ mode is off.
 * Suggestive genres such as `ecchi` and `erotica` («Эротика») are NOT gated here: they are ordinary
 * source genres, and actual 18+ titles are blocked item-by-item by [isAdultContent] (ADULT rating or
 * HENTAI/DOUJINSHI/GAME_CG/ARTIST_CG content type) in both catalog and live search.
 */
val ADULT_FILTER_TAG_IDS = setOf("adult", "hentai", "mature")

val RATING_OPTIONS = listOf(
    Option("SAFE", "Безопасно"),
    Option("SUGGESTIVE", "16+"),
    Option("ADULT", "18+"),
)

val SORT_OPTIONS = listOf(
    Option("relevance", "По релевантности"),
    Option("popularity", "По популярности"),
    Option("rating", "По рейтингу"),
    Option("updated", "По обновлению"),
    Option("newest", "По новинкам"),
    Option("alphabetical", "А–Я"),
)

val ADULT_CONTENT_TYPES = setOf("HENTAI", "DOUJINSHI", "GAME_CG", "ARTIST_CG")

data class QuickFilter(
    val label: String,
    val tagId: String? = null,
    val state: String? = null,
    val rating: String? = null,
    val adultOnly: Boolean = false,
)

val QUICK_FILTERS = listOf(
    QuickFilter("Исекай", tagId = "isekai"),
    QuickFilter("Фэнтези", tagId = "fantasy"),
    QuickFilter("Романтика", tagId = "romance"),
    QuickFilter("Экшен", tagId = "action"),
    QuickFilter("Комедия", tagId = "comedy"),
    QuickFilter("Онгоинг", state = "ONGOING"),
    QuickFilter("Завершён", state = "FINISHED"),
    QuickFilter("18+", rating = "ADULT", adultOnly = true),
)

/** Canonical tags shown as quick chips on the search landing. */
val QUICK_TAG_IDS = listOf("isekai", "fantasy", "romance", "action", "comedy", "drama")

// ---------------------------------------------------------------------------
// General helpers
// ---------------------------------------------------------------------------

suspend fun <T> ioResult(block: suspend () -> T): Result<T> = try {
    Result.success(withContext(Dispatchers.IO) { block() })
} catch (c: CancellationException) {
    throw c
} catch (t: Throwable) {
    Result.failure(t)
}

fun Throwable.friendlyMessage(): String =
    message?.takeIf { it.isNotBlank() } ?: this::class.simpleName?.let { "Ошибка: $it" } ?: "Неизвестная ошибка"

/** Normalization identical to the Rust core: lowercase, ё -> е, keep Unicode letters/digits only. */
fun normalizeTag(value: String): String {
    val lower = value.lowercase(Locale.ROOT).replace('ё', 'е')
    val sb = StringBuilder(lower.length)
    var i = 0
    while (i < lower.length) {
        val cp = lower.codePointAt(i)
        if (Character.isLetterOrDigit(cp)) sb.appendCodePoint(cp)
        i += Character.charCount(cp)
    }
    return sb.toString()
}

fun buildAliasIndex(tags: List<TagInfo>): Map<String, TagInfo> {
    if (tags.isEmpty()) return emptyMap()
    val map = HashMap<String, TagInfo>(tags.size * 6)
    for (tag in tags) {
        val keys = LinkedHashSet<String>()
        keys.add(tag.id)
        keys.add(tag.label)
        keys.addAll(tag.aliases)
        for (k in keys) {
            val norm = normalizeTag(k)
            if (norm.isNotEmpty()) map.putIfAbsent(norm, tag)
        }
    }
    return map
}

fun buildTagLabelMap(tags: List<TagInfo>): Map<String, String> =
    tags.associate { it.id to it.label }

fun resolveTag(raw: RawTagDto, aliasIndex: Map<String, TagInfo>): TagInfo? {
    if (aliasIndex.isEmpty()) return null
    val byTitle = normalizeTag(raw.title).takeIf { it.isNotEmpty() }?.let { aliasIndex[it] }
    if (byTitle != null) return byTitle
    val byKey = normalizeTag(raw.key).takeIf { it.isNotEmpty() }?.let { aliasIndex[it] }
    return byKey
}

fun canonicalTagIds(title: TitleDto, aliasIndex: Map<String, TagInfo>): Set<String> {
    if (title.tags.isEmpty() || aliasIndex.isEmpty()) return emptySet()
    // LinkedHashSet keeps the source tag order, so AI ranking / reasons / rollups are deterministic.
    val result = LinkedHashSet<String>()
    for (raw in title.tags) {
        resolveTag(raw, aliasIndex)?.let { result.add(it.id) }
    }
    return result
}

fun TitleDto.displayTags(aliasIndex: Map<String, TagInfo>, max: Int = 2): List<String> {
    if (tags.isEmpty() || max <= 0) return emptyList()
    val out = ArrayList<String>(max)
    val seen = HashSet<String>()
    for (raw in tags) {
        val canonical = resolveTag(raw, aliasIndex)
        val label = canonical?.label ?: raw.title.ifBlank { raw.key }
        if (label.isBlank()) continue
        val dedupeKey = canonical?.id ?: label.lowercase(Locale.ROOT)
        if (seen.add(dedupeKey)) {
            out.add(label)
            if (out.size >= max) break
        }
    }
    return out
}

fun TitleDto.resolvedTagLabels(aliasIndex: Map<String, TagInfo>): List<String> {
    if (tags.isEmpty()) return emptyList()
    val out = ArrayList<String>(tags.size)
    val seen = HashSet<String>()
    for (raw in tags) {
        val canonical = resolveTag(raw, aliasIndex)
        val label = canonical?.label ?: raw.title.ifBlank { raw.key }
        if (label.isBlank()) continue
        val key = canonical?.id ?: label.lowercase(Locale.ROOT)
        if (seen.add(key)) out.add(label)
    }
    return out
}

// ---------------------------------------------------------------------------
// Title / chapter display helpers
// ---------------------------------------------------------------------------

fun TitleDto.bestCoverUrl(): String? =
    largeCoverUrl?.takeIf { it.isNotBlank() } ?: coverUrl?.takeIf { it.isNotBlank() }

fun TitleDto.thumbCoverUrl(): String? =
    coverUrl?.takeIf { it.isNotBlank() } ?: largeCoverUrl?.takeIf { it.isNotBlank() }

fun TitleDto.sourceLabel(): String = sourceName.ifBlank { sourceId }

fun TitleDto.isAdultContent(): Boolean =
    contentRating.equals("ADULT", ignoreCase = true) ||
        contentType?.uppercase(Locale.ROOT) in ADULT_CONTENT_TYPES

fun contentTypeLabel(value: String?): String? = value?.takeIf { it.isNotBlank() }?.let { v ->
    TYPE_OPTIONS.firstOrNull { it.value.equals(v, ignoreCase = true) }?.label ?: v
}

fun stateLabel(value: String?): String? = value?.takeIf { it.isNotBlank() }?.let { v ->
    STATUS_OPTIONS.firstOrNull { it.value.equals(v, ignoreCase = true) }?.label ?: v
}

fun contentRatingLabel(value: String?): String? = value?.takeIf { it.isNotBlank() }?.let { v ->
    RATING_OPTIONS.firstOrNull { it.value.equals(v, ignoreCase = true) }?.label ?: v
}

/**
 * Rating may arrive on a 0..10 scale (Kotatsu parsers) or 0..1; normalize to a 0..10 display value.
 */
fun ratingValue(rating: Float): Float? {
    if (!rating.isFinite() || rating <= 0f) return null
    val value = if (rating <= 1.0f) rating * 10f else rating
    return value.coerceIn(0f, 10f)
}

fun ratingText(rating: Float): String? {
    val value = ratingValue(rating) ?: return null
    return String.format(Locale.US, "%.1f", value)
}

fun formatChapterNumber(number: Float): String {
    if (!number.isFinite() || number <= 0f) return ""
    val rounded = Math.round(number).toFloat()
    return if (Math.abs(number - rounded) < 0.05f) rounded.toInt().toString()
    else String.format(Locale.US, "%.1f", number)
}

fun chapterDisplayTitle(chapter: ChapterDto): String {
    val t = chapter.title.trim()
    if (t.isNotEmpty()) return t
    val num = formatChapterNumber(chapter.number)
    return if (num.isNotEmpty()) "Глава $num" else "Глава"
}

/**
 * Normalizes a parser-returned chapter list into reading order (first chapter first).
 * Numbered chapters are sorted ascending; unnumbered lists are reversed because parsers
 * conventionally return newest first.
 */
fun readingOrderChapters(chapters: List<ChapterDto>): List<ChapterDto> {
    val unique = chapters.distinctBy { it.key }
    if (unique.size <= 1) return unique
    val numbered = unique.count { it.number > 0f }
    // If at least one chapter has a number, unnumbered entries (prologues, extras) sort as 0:
    // this keeps "Prologue" first in reading order and last in the newest-first UI.
    if (numbered >= 1) {
        return unique.sortedWith(
            compareBy<ChapterDto>(
                { if (it.number > 0f) it.number else 0f },
                { it.volume },
                { it.uploadDate },
            )
        )
    }
    // No numbers at all: dates give reading order when most chapters carry them.
    val dated = unique.count { it.uploadDate > 0L }
    if (dated >= 2 && dated * 2 >= unique.size) {
        return unique.sortedWith(
            compareBy<ChapterDto>(
                { if (it.uploadDate > 0L) 0 else 1 },
                { it.uploadDate },
            )
        )
    }
    return unique.reversed()
}

fun historyProgress(entry: HistoryEntryDto): Float {
    if (entry.finished) return 1f
    if (entry.totalPages <= 0) return 0f
    return ((entry.page + 1).toFloat() / entry.totalPages.toFloat()).coerceIn(0f, 1f)
}

private val MONTHS_RU = arrayOf(
    "января", "февраля", "марта", "апреля", "мая", "июня",
    "июля", "августа", "сентября", "октября", "ноября", "декабря",
)

fun relativeDate(ts: Long): String {
    if (ts <= 0L) return ""
    val now = Calendar.getInstance()
    val then = Calendar.getInstance().apply { timeInMillis = ts }
    val sameYear = now.get(Calendar.YEAR) == then.get(Calendar.YEAR)
    val dayNow = now.get(Calendar.DAY_OF_YEAR)
    val dayThen = then.get(Calendar.DAY_OF_YEAR)
    return when {
        sameYear && dayNow == dayThen -> "сегодня"
        sameYear && dayNow - dayThen == 1 -> "вчера"
        sameYear -> "${then.get(Calendar.DAY_OF_MONTH)} ${MONTHS_RU[then.get(Calendar.MONTH)]}"
        else -> "${then.get(Calendar.DAY_OF_MONTH)} ${MONTHS_RU[then.get(Calendar.MONTH)]} ${then.get(Calendar.YEAR)}"
    }
}

/** Parsers sometimes return seconds since epoch; normalize anything suspiciously small to millis. */
fun toEpochMillis(ts: Long): Long = if (ts in 1L..99_999_999_999L) ts * 1000L else ts

fun formatDate(ts: Long): String {
    if (ts <= 0L) return ""
    val c = Calendar.getInstance().apply { timeInMillis = toEpochMillis(ts) }
    return "${c.get(Calendar.DAY_OF_MONTH)} ${MONTHS_RU[c.get(Calendar.MONTH)]} ${c.get(Calendar.YEAR)}"
}

private fun ruPlural(n: Int, one: String, few: String, many: String): String {
    val abs = kotlin.math.abs(n)
    val mod100 = abs % 100
    val mod10 = abs % 10
    return when {
        mod100 in 11..14 -> many
        mod10 == 1 -> one
        mod10 in 2..4 -> few
        else -> many
    }
}

fun pluralTitles(n: Int): String = ruPlural(n, "тайтл", "тайтла", "тайтлов")
fun pluralChapters(n: Int): String = ruPlural(n, "глава", "главы", "глав")
fun pluralRecords(n: Int): String = ruPlural(n, "запись", "записи", "записей")
fun pluralSources(n: Int): String = ruPlural(n, "источник", "источника", "источников")
fun pluralPages(n: Int): String = ruPlural(n, "страница", "страницы", "страниц")

fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 МБ"
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb >= 100.0) String.format(Locale.US, "%.0f МБ", mb)
    else if (mb >= 10.0) String.format(Locale.US, "%.1f МБ", mb)
    else String.format(Locale.US, "%.2f МБ", mb)
}

// ---------------------------------------------------------------------------
// Filter expression, relaxations, sanitizing
// ---------------------------------------------------------------------------

fun FilterDto.expression(tagLabels: Map<String, String>, query: String = ""): String {
    val parts = ArrayList<String>()
    if (query.isNotBlank()) parts.add("«${query.trim()}»")
    if (includeTags.isNotEmpty()) {
        val labels = includeTags.map { tagLabels[it] ?: it }
        val joiner = if (tagMode == "any") " ИЛИ " else " И "
        val joined = labels.joinToString(joiner)
        parts.add(if (tagMode == "any" && labels.size > 1) "($joined)" else joined)
    }
    excludeTags.forEach { parts.add("НЕ ${tagLabels[it] ?: it}") }

    fun addGroup(values: List<String>, options: List<Option>) {
        if (values.isEmpty()) return
        val labels = values.map { v -> options.firstOrNull { it.value == v }?.label ?: v }
        val joined = labels.joinToString(" ИЛИ ")
        parts.add(if (labels.size > 1) "($joined)" else joined)
    }
    addGroup(states, STATUS_OPTIONS)
    addGroup(types, TYPE_OPTIONS)
    addGroup(contentRatings, RATING_OPTIONS)
    when {
        yearFrom != null && yearTo != null -> parts.add("Год $yearFrom–$yearTo")
        yearFrom != null -> parts.add("Год от $yearFrom")
        yearTo != null -> parts.add("Год до $yearTo")
    }
    if (parts.isEmpty()) return "Без фильтров — все тайтлы выбранных источников"
    var result = parts.joinToString(" И ")
    if (sort != "relevance") {
        SORT_OPTIONS.firstOrNull { it.value == sort }?.let { result += " · ${it.label}" }
    }
    return result
}

fun FilterDto.summary(tagLabels: Map<String, String>): String =
    expression(tagLabels, query = "").let { if (it.startsWith("Без фильтров")) "Все тайтлы" else it }

enum class RelaxKind { REMOVE_EXCLUDE, ANY_TAG, CLEAR_STATES, CLEAR_TYPES, CLEAR_RATINGS, CLEAR_YEARS, CLEAR_SORT, CLEAR_ALL }

data class FilterRelaxation(
    val label: String,
    val kind: RelaxKind,
    val transform: (FilterDto) -> FilterDto,
)

fun FilterDto.relaxations(tagLabels: Map<String, String>): List<FilterRelaxation> {
    val out = ArrayList<FilterRelaxation>()
    excludeTags.forEach { tag ->
        out.add(
            FilterRelaxation(
                label = "Убрать «НЕ ${tagLabels[tag] ?: tag}»",
                kind = RelaxKind.REMOVE_EXCLUDE,
                transform = { it.copy(excludeTags = it.excludeTags - tag) },
            )
        )
    }
    if (includeTags.size >= 2 && tagMode != "any") {
        out.add(
            FilterRelaxation(
                label = "Любой из жанров (ИЛИ)",
                kind = RelaxKind.ANY_TAG,
                transform = { it.copy(tagMode = "any") },
            )
        )
    }
    if (includeTags.isNotEmpty()) {
        out.add(
            FilterRelaxation(
                label = "Убрать все жанры",
                kind = RelaxKind.CLEAR_ALL,
                transform = { it.copy(includeTags = emptyList(), tagMode = "all") },
            )
        )
    }
    if (states.isNotEmpty()) {
        out.add(FilterRelaxation("Любой статус", RelaxKind.CLEAR_STATES, { it.copy(states = emptyList()) }))
    }
    if (types.isNotEmpty()) {
        out.add(FilterRelaxation("Любой тип", RelaxKind.CLEAR_TYPES, { it.copy(types = emptyList()) }))
    }
    if (contentRatings.isNotEmpty()) {
        out.add(FilterRelaxation("Любой рейтинг", RelaxKind.CLEAR_RATINGS, { it.copy(contentRatings = emptyList()) }))
    }
    if (yearFrom != null || yearTo != null) {
        out.add(FilterRelaxation("Любой год", RelaxKind.CLEAR_YEARS, { it.copy(yearFrom = null, yearTo = null) }))
    }
    if (sort != "relevance") {
        out.add(FilterRelaxation("По релевантности", RelaxKind.CLEAR_SORT, { it.copy(sort = "relevance") }))
    }
    if (out.isNotEmpty()) {
        out.add(
            FilterRelaxation(
                "Сбросить все фильтры",
                RelaxKind.CLEAR_ALL,
                { FilterDto() },
            )
        )
    }
    return out
}

/**
 * Removes adult content selections when 18+ mode is off, deduplicates every list (a duplicate tag id used to
 * crash Lazy grid keys in SearchScreen for saved/imported filters) and keeps include/exclude disjoint.
 *
 * Excluded tags are NOT stripped when 18+ is off: excluding "adult"/"mature" only hides titles and must keep
 * working (dropping the exclusion would actually show more content).
 */
fun FilterDto.sanitized(adultEnabled: Boolean): FilterDto {
    val include = includeTags.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        .let { list -> if (adultEnabled) list else list.filter { it.lowercase(Locale.ROOT) !in ADULT_FILTER_TAG_IDS } }
    val exclude = excludeTags.map { it.trim() }.filter { it.isNotEmpty() }.distinct().filter { it !in include }
    val cleanStates = states.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    val cleanTypes = types.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        .let { list -> if (adultEnabled) list else list.filter { it.uppercase(Locale.ROOT) !in ADULT_TYPE_VALUES } }
    val ratings = contentRatings.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        .let { list -> if (adultEnabled) list else list.filter { !it.equals("ADULT", ignoreCase = true) } }
    if (include == includeTags && exclude == excludeTags && cleanStates == states &&
        cleanTypes == types && ratings == contentRatings
    ) return this
    return copy(
        includeTags = include,
        excludeTags = exclude,
        states = cleanStates,
        types = cleanTypes,
        contentRatings = ratings,
    )
}

/** Applies a quick filter chip as a toggle. */
fun FilterDto.toggleQuick(quick: QuickFilter): FilterDto = when {
    quick.tagId != null -> copy(
        includeTags = if (quick.tagId in includeTags) includeTags - quick.tagId else includeTags + quick.tagId,
        excludeTags = excludeTags - quick.tagId,
    )
    quick.state != null -> copy(
        states = if (quick.state in states) states - quick.state else states + quick.state,
    )
    quick.rating != null -> copy(
        contentRatings = if (quick.rating in contentRatings) contentRatings - quick.rating else contentRatings + quick.rating,
    )
    else -> this
}

fun FilterDto.isQuickActive(quick: QuickFilter): Boolean = when {
    quick.tagId != null -> quick.tagId in includeTags
    quick.state != null -> quick.state in states
    quick.rating != null -> quick.rating in contentRatings
    else -> false
}

fun mergeTitle(base: TitleDto, fresh: TitleDto): TitleDto = base.copy(
    title = fresh.title.ifBlank { base.title },
    altTitles = fresh.altTitles.ifEmpty { base.altTitles },
    url = fresh.url.ifBlank { base.url },
    publicUrl = fresh.publicUrl.ifBlank { base.publicUrl },
    rating = if (fresh.rating > 0f) fresh.rating else base.rating,
    contentRating = fresh.contentRating ?: base.contentRating,
    contentType = fresh.contentType ?: base.contentType,
    coverUrl = fresh.coverUrl?.takeIf { it.isNotBlank() } ?: base.coverUrl,
    largeCoverUrl = fresh.largeCoverUrl?.takeIf { it.isNotBlank() } ?: base.largeCoverUrl,
    tags = fresh.tags.ifEmpty { base.tags },
    state = fresh.state ?: base.state,
    authors = fresh.authors.ifEmpty { base.authors },
    description = fresh.description?.takeIf { it.isNotBlank() } ?: base.description,
    chapterCount = if (fresh.chapterCount > 0) fresh.chapterCount else base.chapterCount,
    updatedAt = maxOf(fresh.updatedAt, base.updatedAt),
    sourceName = fresh.sourceName.ifBlank { base.sourceName },
    key = base.key,
    sourceId = base.sourceId,
)

// ---------------------------------------------------------------------------
// v0.2.0 reader preferences & page color filters
// ---------------------------------------------------------------------------

/** SharedPreferences keys (file "mangalume_prefs") shared between Reader and Settings. */
object ReaderPrefKeys {
    const val COLOR_MODE = "reader_color_mode"
    const val BRIGHTNESS = "reader_brightness"
    const val VOLUME_KEYS = "reader_volume_keys"
    const val AUTO_HIDE_CHROME = "reader_auto_hide_chrome"
    const val KEEP_CHROME = "reader_keep_chrome"

    /** Global default reading layout (Settings → «Чтение»); value is ReadingLayout.prefKey. */
    const val DEFAULT_LAYOUT = "reader_default_layout"

    const val BRIGHTNESS_MIN = 0.35f
    const val BRIGHTNESS_DEFAULT = 1f
}

enum class ReaderColorMode(val prefKey: String, val label: String) {
    NORMAL("normal", "Обычный"),
    GRAY("gray", "Ч/Б"),
    SEPIA("sepia", "Сепия"),
    NIGHT("night", "Ночь");

    companion object {
        fun fromKey(key: String?): ReaderColorMode {
            val clean = key?.trim().orEmpty()
            return entries.firstOrNull { it.prefKey.equals(clean, ignoreCase = true) } ?: NORMAL
        }
    }
}

/** Compose color filter for page images; `null` keeps the original colors. */
fun colorFilterFor(mode: ReaderColorMode): ColorFilter? {
    val matrix = when (mode) {
        ReaderColorMode.NORMAL -> return null
        ReaderColorMode.GRAY -> ColorMatrix().apply { setToSaturation(0f) }
        ReaderColorMode.SEPIA -> ColorMatrix(
            floatArrayOf(
                0.393f, 0.769f, 0.189f, 0f, 0f,
                0.349f, 0.686f, 0.168f, 0f, 0f,
                0.272f, 0.534f, 0.131f, 0f, 0f,
                0f, 0f, 0f, 1f, 0f,
            )
        )
        ReaderColorMode.NIGHT -> ColorMatrix(
            floatArrayOf(
                1.02f, 0.02f, 0.00f, 0f, 8f,
                0.00f, 0.84f, 0.02f, 0f, 0f,
                0.00f, 0.02f, 0.58f, 0f, -6f,
                0f, 0f, 0f, 1f, 0f,
            )
        )
    }
    return ColorFilter.colorMatrix(matrix)
}
