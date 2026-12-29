package com.mangalume.reader.sources

import okhttp3.HttpUrl.Companion.toHttpUrl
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
    fun refererOverrideCoversCdnlibsAndGroupleHosts() {
        // LibSocial (MangaLib / SlashLib / HentaiLib) keeps the shared allowlisted referer.
        assertEquals(RuSourceOverrides.CDNLIBS_REFERER, RuSourceOverrides.refererForHost("api.cdnlibs.org"))
        assertEquals(RuSourceOverrides.CDNLIBS_REFERER, RuSourceOverrides.refererForHost("API.CDNLIBS.ORG"))
        // Grouple sites (v0.7.0) need their own origin as Referer, otherwise they answer 404.
        for (host in listOf(
            "20.allhen.online", "2.mintmanga.one", "mintmanga.live", "mintmanga.com",
            "web.usagi.one", "3.readmanga.ru",
        )) {
            assertEquals("https://$host/", RuSourceOverrides.refererForHost(host))
        }
        // No header is invented for unrelated hosts or lookalike suffixes.
        assertNull(RuSourceOverrides.refererForHost("mangalib.org"))
        assertNull(RuSourceOverrides.refererForHost("evil-allhen.online"))
        assertNull(RuSourceOverrides.refererForHost("allhen.online.example.com"))
        assertNull(RuSourceOverrides.refererForHost("a.zazaza.me"))
    }

    @Test
    fun cleanGroupleUrlDropsLegacyMtrParamOnGroupleHostsOnly() {
        fun clean(raw: String): String = RuSourceOverrides.cleanGroupleUrl(raw.toHttpUrl()).toString()
        // Grouple chapter URL: legacy ?mtr=1 removed, other params kept, no trailing '?'.
        assertEquals(
            "https://2.mintmanga.one/mir_bojii/vol1/2",
            clean("https://2.mintmanga.one/mir_bojii/vol1/2?mtr=1"),
        )
        assertEquals(
            "https://20.allhen.online/title/vol1/2?foo=bar",
            clean("https://20.allhen.online/title/vol1/2?foo=bar&mtr=1"),
        )
        // No mtr -> unchanged; non-Grouple hosts keep mtr untouched.
        assertEquals(
            "https://web.usagi.one/title/vol1/2",
            clean("https://web.usagi.one/title/vol1/2"),
        )
        assertEquals(
            "https://example.com/read?mtr=1",
            clean("https://example.com/read?mtr=1"),
        )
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
