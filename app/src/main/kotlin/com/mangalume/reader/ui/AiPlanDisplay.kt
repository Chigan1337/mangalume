package com.mangalume.reader.ui

/**
 * Pure JVM display helpers for the «ИИ понял запрос» plan chips in AiSearchScreen.
 * No Compose/Android imports: exercised directly by AiPlanDisplayTest.
 */

/** How many search-query chips the plan card shows before collapsing the rest behind «+ ещё N». */
internal const val AI_PLAN_QUERY_MAX = 3

/** Longest query chip label in characters; longer model queries are clipped with an ellipsis. */
internal const val AI_PLAN_QUERY_LABEL_MAX = 36

private val AI_CHIP_WS = Regex("\\s+")

/**
 * Cleaned search-query chips for the plan card: whitespace collapsed, blanks dropped, duplicates
 * (case-insensitive) removed, every label clipped to [labelMax] characters, and at most [max]
 * chips visible while collapsed (the remaining count is exposed via [AiQueryChipSet.hiddenCount]).
 */
internal fun aiQueryChipDisplays(
    queries: List<String>,
    max: Int = AI_PLAN_QUERY_MAX,
    labelMax: Int = AI_PLAN_QUERY_LABEL_MAX,
): AiQueryChipSet {
    val labels = queries
        .map { clipAiChipLabel(it, labelMax) }
        .filter { it.isNotEmpty() }
        .distinctBy { it.lowercase() }
    val visible = if (max <= 0) 0 else minOf(max, labels.size)
    return AiQueryChipSet(labels = labels, visibleCount = visible)
}

/** All cleaned query labels in order plus how many of them stay visible while collapsed. */
internal data class AiQueryChipSet(
    val labels: List<String>,
    val visibleCount: Int,
) {
    val visible: List<String> get() = labels.take(visibleCount)
    val hiddenCount: Int get() = (labels.size - visibleCount).coerceAtLeast(0)
}

/** Collapses whitespace and clips an overly long chip label to [maxChars], ending with «…». */
internal fun clipAiChipLabel(raw: String, maxChars: Int = AI_PLAN_QUERY_LABEL_MAX): String {
    if (maxChars <= 0) return ""
    val clean = raw.trim().replace(AI_CHIP_WS, " ")
    if (clean.length <= maxChars) return clean
    if (maxChars == 1) return "…"
    return clean.take(maxChars - 1).trimEnd() + "…"
}
