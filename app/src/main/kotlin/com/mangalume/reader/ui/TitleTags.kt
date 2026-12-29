package com.mangalume.reader.ui

import java.util.Locale

/**
 * Display-only tag helpers shared by the title screen, title cards and the filter sheet.
 *
 * Raw parser data occasionally contains placeholder "genres" such as `Unknown`, `null`, `n/a` or
 * punctuation-only values. They may exist as raw tags for filtering, but they must never be
 * rendered as genre chips. The data layer keeps them untouched; the UI hides them here.
 */

private val JUNK_TAG_VALUES: Set<String> = setOf(
    "unknown",
    "неизвестно",
    "неизвестный",
    "неизвестная",
    "неизвестное",
    "null",
    "none",
    "nil",
    "undefined",
    "n/a",
    "na",
    "nan",
    "-",
    "--",
    "—",
    "–",
    "#",
    "?",
    "??",
    "???",
    "...",
    "…",
    "без жанра",
    "без тегов",
)

private val EDGE_PUNCTUATION = charArrayOf('#', '?', '.', ':', ';', ',', '!', '·', '-', '–', '—', '_', '*')
private val WHITESPACE_RUN = Regex("\\s+")

/**
 * True when [raw] is blank or a placeholder that should not be shown as a genre/tag chip:
 * "Unknown", "неизвестно", "null", "n/a", "none", "undefined", "#", "???", bare dashes, etc.
 * Real tags that merely contain such punctuation or words ("18+", "Sci-Fi", "C#", "Slow Life")
 * are kept.
 */
fun isJunkTagLabel(raw: String): Boolean {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return true
    val core = trimmed.trim(*EDGE_PUNCTUATION).trim()
    if (core.isEmpty()) return true
    val lower = core.lowercase(Locale.ROOT).replace('ё', 'е')
    if (lower in JUNK_TAG_VALUES) return true
    // Parser placeholders with a suffix: "Unknown genre", "unknown / n/a", "Неизвестный жанр".
    if (lower.startsWith("unknown ") || lower.startsWith("unknown/") || lower.startsWith("unknown-")) return true
    if (lower.startsWith("неизвестн")) return true
    if (lower.startsWith("без жанра") || lower.startsWith("без тегов")) return true
    return false
}

/**
 * Returns [labels] ready to be shown as genre/tag chips: junk placeholders removed, surrounding
 * whitespace trimmed, internal whitespace runs collapsed, case-insensitive duplicates dropped
 * (the first spelling wins) and the result capped to [max] entries (values <= 0 return an empty list).
 * Junk entries never consume slots of [max].
 */
fun visibleTitleTags(labels: List<String>, max: Int = Int.MAX_VALUE): List<String> {
    if (labels.isEmpty() || max <= 0) return emptyList()
    val out = ArrayList<String>(minOf(labels.size, max))
    val seen = HashSet<String>()
    for (raw in labels) {
        if (isJunkTagLabel(raw)) continue
        val label = raw.trim().replace(WHITESPACE_RUN, " ")
        val key = label.lowercase(Locale.ROOT).replace('ё', 'е')
        if (seen.add(key)) {
            out.add(label)
            if (out.size >= max) break
        }
    }
    return out
}
