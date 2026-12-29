package com.mangalume.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Fast invariants for the Russian source lists (v0.4.0):
 * - every curated default Russian id is a verified OK source;
 * - live-probed LibSocial sources fixed in v0.4.0 (MANGALIB, YAOILIB) are verified and Russian;
 * - the advertised counts match the actual sets.
 */
class VerifiedSourcesRuTest {

    @Test
    fun curatedRussianDefaultsAreVerifiedAndUnique() {
        val defaults = SourceRepository.DEFAULT_RU_SOURCE_IDS
        assertEquals("duplicate ids in DEFAULT_RU_SOURCE_IDS", defaults.size, defaults.distinct().size)
        for (id in defaults) {
            assertTrue("$id must be in OK_SOURCE_IDS", id in VerifiedSources.OK_SOURCE_IDS)
            assertTrue("$id must be in OK_RU_SOURCE_IDS", id in VerifiedSources.OK_RU_SOURCE_IDS)
            assertFalse("$id must not be an adult source", id in VerifiedSources.OK_ADULT_SOURCE_IDS)
        }
        assertTrue("MANGALIB must be a curated default", "MANGALIB" in defaults)
    }

    @Test
    fun libSocialAdditionsAreVerifiedRussianSources() {
        for (id in listOf("MANGALIB", "YAOILIB")) {
            assertTrue("$id in OK_SOURCE_IDS", id in VerifiedSources.OK_SOURCE_IDS)
            assertTrue("$id in OK_RU_SOURCE_IDS", id in VerifiedSources.OK_RU_SOURCE_IDS)
            assertFalse("$id is non-adult", id in VerifiedSources.OK_ADULT_SOURCE_IDS)
        }
        assertTrue(VerifiedSources.OK_RU_SOURCE_IDS.containsAll(SourceRepository.DEFAULT_RU_SOURCE_IDS))
    }

    @Test
    fun advertisedCountsMatchSets() {
        assertEquals(VerifiedSources.OK_COUNT, VerifiedSources.OK_SOURCE_IDS.size)
        assertEquals(VerifiedSources.OK_ADULT_COUNT, VerifiedSources.OK_ADULT_SOURCE_IDS.size)
        assertEquals(VerifiedSources.OK_NON_ADULT_COUNT, VerifiedSources.OK_SOURCE_IDS.size - VerifiedSources.OK_ADULT_SOURCE_IDS.size)
        assertEquals(VerifiedSources.OK_RU_COUNT, VerifiedSources.OK_RU_SOURCE_IDS.size)
        assertTrue(VerifiedSources.OK_RU_SOURCE_IDS.all { it in VerifiedSources.OK_SOURCE_IDS })
        assertTrue(VerifiedSources.OK_ADULT_SOURCE_IDS.all { it in VerifiedSources.OK_SOURCE_IDS })
        assertTrue(VerifiedSources.OK_RU_SOURCE_IDS.none { it in VerifiedSources.OK_ADULT_SOURCE_IDS })
        assertEquals(
            VerifiedSources.OK_COUNT,
            VerifiedSources.AUDIT_OK + VerifiedSources.DEEP_WORKS_ADDED + VerifiedSources.V04_LIBSOCIAL_ADDED +
                VerifiedSources.V07_RU_ADDED,
        )
    }

    @Test
    fun v07RussianAdditionsAreVerifiedForTheirAudience() {
        // YAOICHAN (Яой-тян) — non-adult Russian source, all operations pass.
        assertTrue("YAOICHAN" in VerifiedSources.OK_SOURCE_IDS)
        assertTrue("YAOICHAN" in VerifiedSources.OK_RU_SOURCE_IDS)
        assertFalse("YAOICHAN" in VerifiedSources.OK_ADULT_SOURCE_IDS)
        // HENCHAN (Хентай-тян) — 18+ Russian source: search/details/pages work, list endpoints are down.
        assertTrue("HENCHAN" in VerifiedSources.OK_SOURCE_IDS)
        assertTrue("HENCHAN" in VerifiedSources.OK_ADULT_SOURCE_IDS)
        assertFalse("HENCHAN" in VerifiedSources.OK_RU_SOURCE_IDS)
        // HENTAILIB still fails its pages endpoint and must stay unverified.
        assertFalse("HENTAILIB" in VerifiedSources.OK_SOURCE_IDS)
    }
}
