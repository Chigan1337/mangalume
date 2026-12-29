package com.mangalume.reader

// Pure, framework-free helpers behind the reader's mode-dependent scrolling. ReaderScreen uses them
// directly and JVM unit tests (ReaderContinuousScrollTest) lock the behaviour down without Compose.

/**
 * True when [mode] is rendered as one continuous vertical strip (a LazyColumn that the reader drags
 * and flings freely, stopping anywhere between pages). Only [ReaderMode.PAGED] uses the snapping pager.
 */
fun readerUsesContinuousScroll(mode: ReaderMode): Boolean = when (mode) {
    ReaderMode.PAGED -> false
    ReaderMode.VERTICAL, ReaderMode.WEBTOON -> true
}

/**
 * Height (dp) of the separator drawn below every page in continuous modes.
 * [ReaderMode.WEBTOON] stays full-bleed with no gaps so long strips join seamlessly;
 * [ReaderMode.VERTICAL] adds a subtle divider between pages (2..4 dp) so pages read as separate sheets.
 */
fun readerPageGapDp(mode: ReaderMode): Int = when (mode) {
    ReaderMode.VERTICAL -> 3
    ReaderMode.PAGED, ReaderMode.WEBTOON -> 0
}

/** Horizontal thirds of the reader surface used by single taps. */
enum class ReaderTapZone { LEFT, CENTER, RIGHT }

/** Maps a tap at [x] on a surface of [width] px to its third. Degenerate widths fall back to CENTER. */
fun readerTapZone(x: Float, width: Float): ReaderTapZone {
    if (width <= 0f) return ReaderTapZone.CENTER
    val third = width / 3f
    return when {
        x < third -> ReaderTapZone.LEFT
        x > third * 2f -> ReaderTapZone.RIGHT
        else -> ReaderTapZone.CENTER
    }
}

/** Fraction of the viewport moved by one volume-key press or a side-zone tap in continuous mode. */
const val READER_SCROLL_FRACTION = 0.85f

/** Viewport height (px) assumed before the first layout pass reports a real size. */
const val READER_FALLBACK_VIEWPORT_PX = 1600f

/**
 * Signed scroll distance (px) for one step through a continuous strip: [forward] scrolls down the
 * strip (volume down / right-third tap), otherwise up (volume up / left-third tap). A non-positive
 * [viewportHeightPx] falls back to [READER_FALLBACK_VIEWPORT_PX].
 */
fun readerScrollDistancePx(
    viewportHeightPx: Int,
    forward: Boolean,
    fraction: Float = READER_SCROLL_FRACTION,
): Float {
    val base = if (viewportHeightPx > 0) viewportHeightPx.toFloat() else READER_FALLBACK_VIEWPORT_PX
    val distance = base * fraction
    return if (forward) distance else -distance
}
