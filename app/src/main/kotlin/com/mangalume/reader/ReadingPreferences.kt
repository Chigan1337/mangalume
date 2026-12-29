package com.mangalume.reader

import com.mangalume.reader.data.ReaderPrefKeys

/**
 * Global default reading layout chosen in «Настройки → Чтение» for every title that has no explicit
 * per-title override. [PAGED_LTR] is the built-in default: the content type (MANGA / ONE_SHOT /
 * MANHWA / WEBTOON) never changes the layout automatically.
 *
 * Persisted under [ReaderPrefKeys.DEFAULT_LAYOUT] as [prefKey].
 */
enum class ReadingLayout(
    val prefKey: String,
    val mode: ReaderMode,
    val direction: ReadingDirection,
    val title: String,
    val subtitle: String,
) {
    PAGED_LTR(
        prefKey = "paged_ltr",
        mode = ReaderMode.PAGED,
        direction = ReadingDirection.LTR,
        title = "Обычный (свайп влево)",
        subtitle = "Страницы листаются влево, как в обычной книге или ленте. По умолчанию.",
    ),
    PAGED_RTL(
        prefKey = "paged_rtl",
        mode = ReaderMode.PAGED,
        direction = ReadingDirection.RTL,
        title = "Манга (свайп вправо, RTL)",
        subtitle = "Страницы идут справа налево, следующая страница — свайпом вправо.",
    ),
    VERTICAL(
        prefKey = "vertical",
        mode = ReaderMode.VERTICAL,
        direction = ReadingDirection.LTR,
        title = "Вертикально",
        subtitle = "Сплошная лента страниц: листается прокруткой вниз, без прилипания к страницам.",
    ),
    WEBTOON(
        prefKey = "webtoon",
        mode = ReaderMode.WEBTOON,
        direction = ReadingDirection.LTR,
        title = "Вебтун",
        subtitle = "Длинные страницы без полей, листаются вниз.",
    );

    companion object {
        /** Built-in fallback when nothing (or nothing valid) is stored. */
        val DEFAULT: ReadingLayout = PAGED_LTR

        /** Parses a stored layout key; missing, blank or unknown values fall back to [DEFAULT]. */
        fun fromKey(key: String?): ReadingLayout {
            val clean = key?.trim().orEmpty()
            if (clean.isEmpty()) return DEFAULT
            return entries.firstOrNull { it.prefKey.equals(clean, ignoreCase = true) } ?: DEFAULT
        }

        /** Maps a reader mode + direction pair to the matching option (vertical/webtoon ignore direction). */
        fun of(mode: ReaderMode, direction: ReadingDirection): ReadingLayout = when (mode) {
            ReaderMode.PAGED -> if (direction == ReadingDirection.RTL) PAGED_RTL else PAGED_LTR
            ReaderMode.VERTICAL -> VERTICAL
            ReaderMode.WEBTOON -> WEBTOON
        }
    }
}

/** Layout resolved for one title, plus whether a per-title override took part in the result. */
data class ResolvedReadingLayout(
    val mode: ReaderMode,
    val direction: ReadingDirection,
    val fromTitleOverride: Boolean,
) {
    val layout: ReadingLayout get() = ReadingLayout.of(mode, direction)
}

// Per-title override keys (written only by ReaderController.setReadingMode).
fun titleModeKey(titleKey: String): String = "reader_mode_$titleKey"
fun titleDirectionKey(titleKey: String): String = "reader_dir_$titleKey"

/**
 * Global default layout from Settings → «Чтение». [getString] is a plain key → value getter
 * (SharedPreferences in production, a map in unit tests), so nothing here touches the Android framework.
 */
fun readDefaultLayout(getString: (String) -> String?): ReadingLayout =
    ReadingLayout.fromKey(getString(ReaderPrefKeys.DEFAULT_LAYOUT))

/**
 * Resolves the effective layout for [titleKey]:
 * 1. a readable per-title override (`reader_mode_<key>` / `reader_dir_<key>`) wins — this is what
 *    v0.2.0/v0.3.0 saved when the user explicitly picked a mode in the reader sheet;
 * 2. otherwise the global default from Settings → «Чтение»;
 * 3. missing, blank or unknown values fall back to `PAGED + LTR`.
 *
 * The title's content type is intentionally not an input: MANGA / ONE_SHOT / MANHWA / WEBTOON all
 * follow the same rule. Direction only matters for PAGED; vertical and webtoon always report LTR.
 */
fun resolveReadingLayout(titleKey: String, getString: (String) -> String?): ResolvedReadingLayout {
    val global = readDefaultLayout(getString)
    val overrideMode = ReaderMode.fromKey(getString(titleModeKey(titleKey)))
    val overrideDirection = ReadingDirection.fromKey(getString(titleDirectionKey(titleKey)))
    val mode = overrideMode ?: global.mode
    val direction = when (mode) {
        ReaderMode.PAGED ->
            overrideDirection ?: if (global.mode == ReaderMode.PAGED) global.direction else ReadingDirection.LTR
        ReaderMode.VERTICAL, ReaderMode.WEBTOON -> ReadingDirection.LTR
    }
    return ResolvedReadingLayout(
        mode = mode,
        direction = direction,
        fromTitleOverride = overrideMode != null || overrideDirection != null,
    )
}
