package com.mangalume.reader

import com.mangalume.reader.data.ReaderPrefKeys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM tests for reading-layout defaults (Settings → «Чтение») and per-title overrides (reader sheet).
 * No Android framework, Robolectric or SharedPreferences: the resolver only takes a key → value getter.
 */
class ReadingPreferencesTest {

    private fun resolve(
        prefs: Map<String, String>,
        titleKey: String = "SRC:1",
    ): ResolvedReadingLayout = resolveReadingLayout(titleKey) { prefs[it] }

    private fun global(layout: ReadingLayout): MutableMap<String, String> =
        mutableMapOf(ReaderPrefKeys.DEFAULT_LAYOUT to layout.prefKey)

    // ------------------------------------------------------------------ defaults

    @Test
    fun emptyPrefsOpenPagedLtrForEveryContentType() {
        // The resolver deliberately has no content-type input: MANGA, ONE_SHOT, MANHWA, WEBTOON and
        // unknown/null types all follow the same built-in default. Each title key simulates one type.
        val titleKeys = listOf(
            "SRC:manga" to "MANGA",
            "SRC:one_shot" to "ONE_SHOT",
            "SRC:manhwa" to "MANHWA",
            "SRC:webtoon" to "WEBTOON",
            "SRC:unknown" to "null",
            "SRC:manhua" to "MANHUA",
            "SRC:comics" to "COMICS",
        )
        val empty = emptyMap<String, String>()
        for ((key, type) in titleKeys) {
            val resolved = resolve(empty, key)
            assertEquals("mode for $type", ReaderMode.PAGED, resolved.mode)
            assertEquals("direction for $type", ReadingDirection.LTR, resolved.direction)
            assertFalse("$type must not count as a title override", resolved.fromTitleOverride)
            assertEquals(ReadingLayout.PAGED_LTR, resolved.layout)
        }
        assertEquals(ReadingLayout.PAGED_LTR, readDefaultLayout { null })
    }

    @Test
    fun globalPagedRtlWinsForEveryContentTypeWithoutOverride() {
        val prefs = global(ReadingLayout.PAGED_RTL)
        for (key in listOf("SRC:manga", "SRC:one_shot", "SRC:manhwa", "SRC:webtoon", "SRC:null")) {
            val resolved = resolve(prefs, key)
            assertEquals(ReaderMode.PAGED, resolved.mode)
            assertEquals(ReadingDirection.RTL, resolved.direction)
            assertFalse(resolved.fromTitleOverride)
        }
        assertEquals(ReadingLayout.PAGED_RTL, readDefaultLayout { prefs[it] })
    }

    @Test
    fun globalPagedLtrStaysLtrEvenForMangaTitles() {
        val prefs = global(ReadingLayout.PAGED_LTR)
        // Explicit PAGED_LTR keeps normal swipe-left order for a MANGA title key (no RTL auto-detection).
        for (key in listOf("SRC:manga", "SRC:one_shot", "SRC:manhwa", "SRC:webtoon")) {
            val resolved = resolve(prefs, key)
            assertEquals(ReaderMode.PAGED, resolved.mode)
            assertEquals(ReadingDirection.LTR, resolved.direction)
            assertFalse(resolved.fromTitleOverride)
        }
    }

    @Test
    fun globalVerticalAndWebtoonModesResolveWithLtrDirection() {
        val vertical = resolve(global(ReadingLayout.VERTICAL))
        assertEquals(ReaderMode.VERTICAL, vertical.mode)
        assertEquals(ReadingDirection.LTR, vertical.direction)
        assertFalse(vertical.fromTitleOverride)
        assertEquals(ReadingLayout.VERTICAL, vertical.layout)

        val webtoon = resolve(global(ReadingLayout.WEBTOON))
        assertEquals(ReaderMode.WEBTOON, webtoon.mode)
        assertEquals(ReadingDirection.LTR, webtoon.direction)
        assertFalse(webtoon.fromTitleOverride)
        assertEquals(ReadingLayout.WEBTOON, webtoon.layout)
    }

    // -------------------------------------------------------- per-title overrides

    @Test
    fun perTitleOverrideBeatsGlobalDefault() {
        val prefs = global(ReadingLayout.PAGED_RTL)
        prefs[titleModeKey("SRC:1")] = ReaderMode.PAGED.name
        prefs[titleDirectionKey("SRC:1")] = ReadingDirection.LTR.name

        val overridden = resolve(prefs, "SRC:1")
        assertEquals(ReaderMode.PAGED, overridden.mode)
        assertEquals(ReadingDirection.LTR, overridden.direction)
        assertTrue(overridden.fromTitleOverride)

        // Another title on the same device still follows the global default.
        val other = resolve(prefs, "SRC:2")
        assertEquals(ReaderMode.PAGED, other.mode)
        assertEquals(ReadingDirection.RTL, other.direction)
        assertFalse(other.fromTitleOverride)

        // A vertical override beats a paged global default and reports LTR direction.
        prefs[titleModeKey("SRC:2")] = ReaderMode.VERTICAL.name
        prefs[titleDirectionKey("SRC:2")] = ReadingDirection.LTR.name
        val vertical = resolve(prefs, "SRC:2")
        assertEquals(ReaderMode.VERTICAL, vertical.mode)
        assertEquals(ReadingDirection.LTR, vertical.direction)
        assertTrue(vertical.fromTitleOverride)

        // A paged RTL override beats a vertical global default.
        val verticalGlobal = global(ReadingLayout.VERTICAL)
        verticalGlobal[titleModeKey("SRC:3")] = ReaderMode.PAGED.name
        verticalGlobal[titleDirectionKey("SRC:3")] = ReadingDirection.RTL.name
        val pagedRtl = resolve(verticalGlobal, "SRC:3")
        assertEquals(ReaderMode.PAGED, pagedRtl.mode)
        assertEquals(ReadingDirection.RTL, pagedRtl.direction)
        assertTrue(pagedRtl.fromTitleOverride)
    }

    @Test
    fun legacyPerTitleOverridesSavedBySetReadingModeStillWin() {
        // Values exactly as v0.3.0 stored them: enum names, no global default key present.
        val mangaRtl = mapOf(
            titleModeKey("SRC:1") to "PAGED",
            titleDirectionKey("SRC:1") to "RTL",
        )
        val resolved = resolve(mangaRtl, "SRC:1")
        assertEquals(ReaderMode.PAGED, resolved.mode)
        assertEquals(ReadingDirection.RTL, resolved.direction)
        assertTrue(resolved.fromTitleOverride)

        // Old VERTICAL/WEBTOON overrides may carry a stale RTL direction; non-paged modes ignore it.
        val vertical = resolve(
            mapOf(titleModeKey("SRC:2") to "VERTICAL", titleDirectionKey("SRC:2") to "RTL"),
            "SRC:2",
        )
        assertEquals(ReaderMode.VERTICAL, vertical.mode)
        assertEquals(ReadingDirection.LTR, vertical.direction)
        assertTrue(vertical.fromTitleOverride)

        val webtoon = resolve(
            mapOf(titleModeKey("SRC:3") to "WEBTOON", titleDirectionKey("SRC:3") to "RTL"),
            "SRC:3",
        )
        assertEquals(ReaderMode.WEBTOON, webtoon.mode)
        assertEquals(ReadingDirection.LTR, webtoon.direction)
        assertTrue(webtoon.fromTitleOverride)
    }

    @Test
    fun clearingPerTitleOverrideReturnsToGlobalDefault() {
        val prefs = global(ReadingLayout.PAGED_RTL)
        prefs[titleModeKey("SRC:1")] = ReaderMode.PAGED.name
        prefs[titleDirectionKey("SRC:1")] = ReadingDirection.LTR.name
        assertEquals(ReadingDirection.LTR, resolve(prefs, "SRC:1").direction)

        // ReaderController.clearReadingModeOverride() removes both per-title keys.
        prefs.remove(titleModeKey("SRC:1"))
        prefs.remove(titleDirectionKey("SRC:1"))
        val backToDefault = resolve(prefs, "SRC:1")
        assertEquals(ReaderMode.PAGED, backToDefault.mode)
        assertEquals(ReadingDirection.RTL, backToDefault.direction)
        assertFalse(backToDefault.fromTitleOverride)

        // With no global key either, clearing returns to the built-in PAGED + LTR.
        prefs.remove(ReaderPrefKeys.DEFAULT_LAYOUT)
        val builtIn = resolve(prefs, "SRC:1")
        assertEquals(ReaderMode.PAGED, builtIn.mode)
        assertEquals(ReadingDirection.LTR, builtIn.direction)
        assertFalse(builtIn.fromTitleOverride)
    }

    // ------------------------------------------------------------------ invalid / legacy values

    @Test
    fun invalidOrLegacyGlobalValuesFallBackToPagedLtr() {
        val bogusValues = listOf("", "   ", "bogus", "PAGED", "RTL", "paged", "paged-rtl", "paged_ltr_v2", "rtl")
        for (raw in bogusValues) {
            val prefs = mapOf(ReaderPrefKeys.DEFAULT_LAYOUT to raw)
            assertEquals("raw='$raw'", ReadingLayout.PAGED_LTR, readDefaultLayout { prefs[it] })
            val resolved = resolve(prefs, "SRC:manga")
            assertEquals("mode for raw='$raw'", ReaderMode.PAGED, resolved.mode)
            assertEquals("direction for raw='$raw'", ReadingDirection.LTR, resolved.direction)
            assertFalse(resolved.fromTitleOverride)
        }
    }

    @Test
    fun invalidPerTitleValuesAreIgnoredAndFallBackToGlobalDefault() {
        val prefs = global(ReadingLayout.PAGED_RTL)
        prefs[titleModeKey("SRC:1")] = "NOT_A_MODE"
        prefs[titleDirectionKey("SRC:1")] = "SIDEWAYS"

        val resolved = resolve(prefs, "SRC:1")
        assertEquals(ReaderMode.PAGED, resolved.mode)
        assertEquals(ReadingDirection.RTL, resolved.direction)
        assertFalse(resolved.fromTitleOverride)

        val vertical = global(ReadingLayout.VERTICAL)
        vertical[titleModeKey("SRC:1")] = "  "
        vertical[titleDirectionKey("SRC:1")] = "RTL"
        // A stale direction-only key cannot force RTL on a vertical layout.
        val verticalResolved = resolve(vertical, "SRC:1")
        assertEquals(ReaderMode.VERTICAL, verticalResolved.mode)
        assertEquals(ReadingDirection.LTR, verticalResolved.direction)
    }

    @Test
    fun partialDirectionOnlyOverrideAppliesToPagedTitlesOnly() {
        val prefs = global(ReadingLayout.PAGED_LTR)
        prefs[titleDirectionKey("SRC:1")] = "RTL"
        val rtl = resolve(prefs, "SRC:1")
        assertEquals(ReaderMode.PAGED, rtl.mode)
        assertEquals(ReadingDirection.RTL, rtl.direction)
        assertTrue(rtl.fromTitleOverride)

        // Direction missing on a PAGED override falls back to the global paged direction.
        val rtlGlobal = global(ReadingLayout.PAGED_RTL)
        rtlGlobal[titleModeKey("SRC:2")] = "PAGED"
        val fallback = resolve(rtlGlobal, "SRC:2")
        assertEquals(ReaderMode.PAGED, fallback.mode)
        assertEquals(ReadingDirection.RTL, fallback.direction)
        assertTrue(fallback.fromTitleOverride)
    }

    // ------------------------------------------------------------------ keys & parsing

    @Test
    fun layoutKeysRoundTripAndAreUnique() {
        val keys = ReadingLayout.entries.map { it.prefKey }
        assertEquals(keys.size, keys.toSet().size)
        assertEquals(4, keys.size)
        for (layout in ReadingLayout.entries) {
            assertEquals(layout, ReadingLayout.fromKey(layout.prefKey))
            assertEquals("case/whitespace for ${layout.prefKey}", layout, ReadingLayout.fromKey("  ${layout.prefKey.uppercase()} "))
            assertTrue(layout.title.isNotBlank())
            assertTrue(layout.subtitle.isNotBlank())
        }
        assertEquals(ReadingLayout.PAGED_LTR, ReadingLayout.DEFAULT)
        assertEquals(ReadingLayout.PAGED_LTR, ReadingLayout.fromKey(null))
        assertEquals(ReadingLayout.PAGED_RTL, ReadingLayout.fromKey("paged_rtl"))
        assertEquals(ReadingLayout.VERTICAL, ReadingLayout.fromKey("vertical"))
        assertEquals(ReadingLayout.WEBTOON, ReadingLayout.fromKey("webtoon"))
    }

    @Test
    fun layoutMapsFromModeAndDirection() {
        assertEquals(ReadingLayout.PAGED_LTR, ReadingLayout.of(ReaderMode.PAGED, ReadingDirection.LTR))
        assertEquals(ReadingLayout.PAGED_RTL, ReadingLayout.of(ReaderMode.PAGED, ReadingDirection.RTL))
        assertEquals(ReadingLayout.VERTICAL, ReadingLayout.of(ReaderMode.VERTICAL, ReadingDirection.LTR))
        assertEquals(ReadingLayout.VERTICAL, ReadingLayout.of(ReaderMode.VERTICAL, ReadingDirection.RTL))
        assertEquals(ReadingLayout.WEBTOON, ReadingLayout.of(ReaderMode.WEBTOON, ReadingDirection.LTR))
        assertEquals(ReadingLayout.WEBTOON, ReadingLayout.of(ReaderMode.WEBTOON, ReadingDirection.RTL))
    }

    @Test
    fun storedModeAndDirectionParsingIsLenient() {
        assertEquals(ReaderMode.PAGED, ReaderMode.fromKey("PAGED"))
        assertEquals(ReaderMode.PAGED, ReaderMode.fromKey(" paged "))
        assertEquals(ReaderMode.VERTICAL, ReaderMode.fromKey("vertical"))
        assertEquals(ReaderMode.WEBTOON, ReaderMode.fromKey("Webtoon"))
        assertNull(ReaderMode.fromKey(null))
        assertNull(ReaderMode.fromKey(""))
        assertNull(ReaderMode.fromKey("   "))
        assertNull(ReaderMode.fromKey("PAGED_LTR"))

        assertEquals(ReadingDirection.LTR, ReadingDirection.fromKey("LTR"))
        assertEquals(ReadingDirection.RTL, ReadingDirection.fromKey(" rtl "))
        assertNull(ReadingDirection.fromKey(null))
        assertNull(ReadingDirection.fromKey(""))
        assertNull(ReadingDirection.fromKey("RIGHT"))
    }

    @Test
    fun preferenceKeysMatchTheV030StorageContract() {
        // Existing per-title keys written by v0.2.0/v0.3.0 must stay readable.
        assertEquals("reader_mode_SRC:1", titleModeKey("SRC:1"))
        assertEquals("reader_dir_SRC:1", titleDirectionKey("SRC:1"))
        assertEquals("reader_default_layout", ReaderPrefKeys.DEFAULT_LAYOUT)
    }
}
