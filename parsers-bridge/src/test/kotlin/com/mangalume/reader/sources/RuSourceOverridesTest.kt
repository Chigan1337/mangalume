package com.mangalume.reader.sources

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Fast unit tests for the api.cdnlibs.org (MangaLib / SlashLib / HentaiLib) compatibility helpers. */
class RuSourceOverridesTest {

    @Test
    fun cdnlibsSiteIdsMatchLibSocialSources() {
        assertEquals(1, RuSourceOverrides.cdnlibsSiteId("MANGALIB"))
        assertEquals(2, RuSourceOverrides.cdnlibsSiteId("YAOILIB"))
        assertEquals(4, RuSourceOverrides.cdnlibsSiteId("HENTAILIB"))
        assertNull(RuSourceOverrides.cdnlibsSiteId("SEIMANGA"))
        assertNull(RuSourceOverrides.cdnlibsSiteId("MAHGALIB"))
    }

    @Test
    fun detailsShimFlattensSummaryObjectToContentString() {
        val raw = """
            {"data":{"id":206,"name":"One Piece","summary":{"type":"html","content":"Ван Пис — манга."},
            "genres":[{"id":34,"name":"Боевик"}],"close_view":0}}
        """.trimIndent()
        val rewritten = RuSourceOverrides.normalizeMangaDetailsJson(raw)
        val data = JSONObject(rewritten).getJSONObject("data")
        assertEquals("Ван Пис — манга.", data.getString("summary"))
        assertEquals(206, data.getInt("id"))
        assertEquals("One Piece", data.getString("name"))
        assertEquals("Боевик", data.getJSONArray("genres").getJSONObject(0).getString("name"))
    }

    @Test
    fun detailsShimLeavesStringSummaryListPayloadsAndGarbageUntouched() {
        val withStringSummary = """{"data":{"id":1,"summary":"Уже строка"}}"""
        assertEquals(withStringSummary, RuSourceOverrides.normalizeMangaDetailsJson(withStringSummary))

        val listPayload = """{"data":[{"id":1,"name":"X"}]}"""
        assertEquals(listPayload, RuSourceOverrides.normalizeMangaDetailsJson(listPayload))

        val emptyContent = """{"data":{"id":1,"summary":{"type":"html","content":""}}}"""
        assertEquals(emptyContent, RuSourceOverrides.normalizeMangaDetailsJson(emptyContent))

        val garbage = "not json at all"
        assertSame(garbage, RuSourceOverrides.normalizeMangaDetailsJson(garbage))
        assertTrue(RuSourceOverrides.normalizeMangaDetailsJson("{}").let { it == "{}" })
    }
}
