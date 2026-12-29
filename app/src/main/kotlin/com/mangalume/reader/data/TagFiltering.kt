package com.mangalume.reader.data

import com.mangalume.reader.sources.NativeFilterRequest
import java.util.Locale

/**
 * Pure filter/tag helpers shared by [com.mangalume.reader.ui.screens.FilterSheet],
 * [com.mangalume.reader.SearchCoordinator] and [com.mangalume.reader.catalog.CatalogIndexer].
 * No Android framework code lives here, so everything is covered by plain JVM unit tests.
 */

/**
 * Maximum number of native include-tag queries sent for an OR ("Любой из (ИЛИ)") filter.
 * Each selected tag becomes one native query (so every source that knows the tag can return its
 * filtered list instead of an unfiltered popular page). Above this limit the coordinator falls back
 * to a single unfiltered candidate query + strict local OR evaluation.
 */
const val MAX_OR_NATIVE_VARIANTS = 6

/** Genres visible in the filter sheet: adult-gated tags are hidden while 18+ mode is off. */
fun visibleFilterTags(tags: List<TagInfo>, adultEnabled: Boolean): List<TagInfo> =
    if (adultEnabled) tags else tags.filter { it.id.lowercase(Locale.ROOT) !in ADULT_FILTER_TAG_IDS }

/**
 * Genre picker search: matches the Russian label, canonical id and every alias.
 * Case-insensitive and `ё` == `е` (via [normalizeTag]); an empty/blank query matches everything.
 */
fun matchesTagQuery(tag: TagInfo, rawQuery: String): Boolean {
    val q = rawQuery.trim().lowercase(Locale.ROOT)
    if (q.isEmpty()) return true
    if (tag.id.lowercase(Locale.ROOT).contains(q)) return true
    if (tag.label.lowercase(Locale.ROOT).contains(q)) return true
    val nq = normalizeTag(rawQuery)
    if (nq.isNotEmpty()) {
        if (normalizeTag(tag.id).contains(nq)) return true
        if (normalizeTag(tag.label).contains(nq)) return true
    }
    return tag.aliases.any { alias ->
        alias.lowercase(Locale.ROOT).contains(q) || (nq.isNotEmpty() && normalizeTag(alias).contains(nq))
    }
}

/**
 * Resolve a raw filter value (canonical id, Russian label or any alias, in any case) to its
 * dictionary entry. Saved searches written by older versions may contain labels or aliases instead
 * of canonical ids; resolving here keeps chips, native filter compilation and labels consistent.
 */
fun resolveTagInfo(raw: String, tags: List<TagInfo>): TagInfo? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    val needle = normalizeTag(trimmed)
    if (needle.isEmpty()) return null
    tags.firstOrNull { it.id == trimmed }?.let { return it }
    for (tag in tags) {
        if (normalizeTag(tag.id) == needle || normalizeTag(tag.label) == needle) return tag
        if (tag.aliases.any { normalizeTag(it) == needle }) return tag
    }
    return null
}

/** Canonical id for a raw filter value, falling back to the trimmed raw value when unknown. */
fun canonicalFilterTagId(raw: String, tags: List<TagInfo>): String =
    resolveTagInfo(raw, tags)?.id ?: raw.trim()

/**
 * Rewrites include/exclude tags to canonical dictionary ids (legacy saved searches may contain
 * labels or aliases such as «Эротика» or "Smut" instead of `erotica`), deduping while preserving order.
 */
fun FilterDto.canonicalized(tags: List<TagInfo>): FilterDto {
    if (tags.isEmpty()) return this
    val include = includeTags.filter { it.isNotBlank() }.map { canonicalFilterTagId(it, tags) }.distinct()
    val exclude = excludeTags.filter { it.isNotBlank() }.map { canonicalFilterTagId(it, tags) }.distinct()
    val cleanExclude = exclude.filter { it !in include }
    // Compare the cleaned excludes too: an already-canonical filter that still lists the same tag in
    // both includeTags and excludeTags must be rewritten (include wins), not returned as-is.
    if (include == includeTags && cleanExclude == excludeTags) return this
    return copy(
        includeTags = include,
        excludeTags = cleanExclude,
    )
}

/**
 * Genre picker tap: toggles the tag in [FilterDto.includeTags] only.
 *
 * - not included (normal or excluded) -> added to includeTags (and removed from excludeTags);
 * - already included -> removed from includeTags.
 *
 * [FilterDto.excludeTags] is otherwise left untouched, and the two lists never share a tag id.
 * Blank ids are ignored; blank/duplicate/overlapping entries already present are cleaned up.
 */
fun FilterDto.onTagClick(rawTagId: String): FilterDto {
    val tagId = rawTagId.trim()
    if (tagId.isEmpty()) return this
    val include = includeTags.filter { it.isNotBlank() }.distinct()
    val exclude = excludeTags.filter { it.isNotBlank() }.distinct().filter { it !in include }
    return if (tagId in include) {
        copy(includeTags = include - tagId, excludeTags = exclude)
    } else {
        copy(includeTags = include + tagId, excludeTags = exclude - tagId)
    }
}

/**
 * Genre picker long-press: toggles the tag in [FilterDto.excludeTags] directly (red «⊖» chip).
 *
 * - not excluded (normal or included) -> added to excludeTags (and removed from includeTags);
 * - already excluded -> removed from excludeTags.
 *
 * [FilterDto.includeTags] is otherwise left untouched, and the two lists never share a tag id.
 * Blank ids are ignored; blank/duplicate/overlapping entries already present are cleaned up.
 */
fun FilterDto.onTagLongClick(rawTagId: String): FilterDto {
    val tagId = rawTagId.trim()
    if (tagId.isEmpty()) return this
    val include = includeTags.filter { it.isNotBlank() }.distinct()
    val exclude = excludeTags.filter { it.isNotBlank() }.distinct().filter { it !in include }
    return if (tagId in exclude) {
        copy(includeTags = include, excludeTags = exclude - tagId)
    } else {
        copy(includeTags = include - tagId, excludeTags = exclude + tagId)
    }
}

/**
 * Alias group sent to the parsers bridge for one canonical tag: `[id, label, ...aliases]`.
 * The bridge matches this list in order against the source's native tag titles/keys, so every
 * known spelling (Эротика / Erotica / Smut, Постапокалипсис / Постапокалиптика, ...) is tried.
 */
fun tagAliasesFor(tagId: String, tags: List<TagInfo>): List<String> {
    val info = resolveTagInfo(tagId, tags) ?: return listOf(tagId.trim()).filter { it.isNotEmpty() }
    return (listOf(info.id, info.label) + info.aliases)
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinct()
}

/**
 * Compile a [FilterDto] into native parser requests.
 *
 * - `tagMode = all` (default) / a single tag: one request with every include tag as its own alias group
 *   (parsers AND them natively when supported; the Rust evaluator verifies the rest strictly).
 * - `tagMode = any` with 2..[MAX_OR_NATIVE_VARIANTS] tags: one request per include tag, all carrying the
 *   same excludes/states/types/ratings/year/sort. Unsupported OR cannot be pushed as one native query, and
 *   sending no tag at all (the old behaviour) made live search scan an unfiltered popular page and reject
 *   almost everything. The caller merges candidates from all variants and lets the Rust evaluator apply OR.
 * - `tagMode = any` with more tags than the cap: one request without include tags; the evaluator still
 *   applies OR strictly to the candidates (catalog results remain complete).
 */
fun compileNativeFilters(query: String, filter: FilterDto, tags: List<TagInfo>): List<NativeFilterRequest> {
    val includeIds = filter.includeTags.filter { it.isNotBlank() }
    val excludeGroups = filter.excludeTags.filter { it.isNotBlank() }.map { tagAliasesFor(it, tags) }

    fun request(includeGroups: List<List<String>>) = NativeFilterRequest(
        query = query,
        includeTagAliases = includeGroups,
        excludeTagAliases = excludeGroups,
        includeStates = filter.states,
        includeTypes = filter.types,
        includeContentRatings = filter.contentRatings,
        yearFrom = filter.yearFrom,
        yearTo = filter.yearTo,
        sort = filter.sort,
    )

    val anyMode = filter.tagMode.equals("any", ignoreCase = true)
    return when {
        includeIds.isEmpty() -> listOf(request(emptyList()))
        anyMode && includeIds.size in 2..MAX_OR_NATIVE_VARIANTS ->
            includeIds.map { id -> request(listOf(tagAliasesFor(id, tags))) }
        anyMode -> listOf(request(emptyList()))
        else -> listOf(request(includeIds.map { id -> tagAliasesFor(id, tags) }))
    }
}

/** Pages fetched per native request variant so an OR query with K variants stays within [maxPages] per source. */
fun pagesPerNativeVariant(maxPages: Int, variants: Int): Int {
    if (maxPages <= 0 || variants <= 0) return 0
    if (variants <= 1) return maxPages
    return maxOf(1, maxPages / variants)
}
