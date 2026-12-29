package com.mangalume.reader.sources

import okhttp3.Cookie
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Plain JVM unit tests for the WebView <-> OkHttp cookie sync
 * ([WebViewCookieSync], wired into [PersistentCookieJar] and [WebViewJsExecutor]).
 * No Android framework calls: pure helpers plus a fake [WebViewCookieSync.CookieStore] / jar.
 */
class WebViewCookieSyncTest {

    private val now = 1_800_000_000_000L
    private val url: HttpUrl = "https://example.com/manga/1".toHttpUrl()

    @After
    fun tearDown() {
        WebViewCookieSync.resetForTests()
    }

    private fun hostCookie(
        name: String,
        value: String,
        host: String = "example.com",
        path: String = "/",
    ): Cookie = Cookie.Builder()
        .name(name)
        .value(value)
        .hostOnlyDomain(host)
        .path(path)
        .build()

    // -----------------------------------------------------------------------
    // Pure helpers
    // -----------------------------------------------------------------------

    @Test
    fun toCookieSyncUrlAcceptsOnlyHttpAndHttps() {
        assertEquals("example.com", toCookieSyncUrl("  https://example.com/manga/1  ")?.host)
        assertEquals("http", toCookieSyncUrl("http://example.com/")?.scheme)
        assertNull(toCookieSyncUrl(null))
        assertNull(toCookieSyncUrl(""))
        assertNull(toCookieSyncUrl("   "))
        assertNull(toCookieSyncUrl("about:blank"))
        assertNull(toCookieSyncUrl("ftp://example.com/file"))
        assertNull(toCookieSyncUrl("not a url"))
    }

    @Test
    fun cookiesForWebViewKeepsOnlyLiveMatchingCookies() {
        val live = hostCookie("sid", "abc")
        val secure = Cookie.Builder()
            .name("sec").value("1").hostOnlyDomain("example.com").path("/")
            .secure().httpOnly().build()
        val otherHost = hostCookie("other", "x", host = "other.com")
        val otherPath = hostCookie("path", "x", path = "/admin")
        val expired = Cookie.Builder()
            .name("old").value("x").hostOnlyDomain("example.com").path("/")
            .expiresAt(now - 1_000L).build()

        val headers = cookiesForWebView(url, listOf(live, secure, otherHost, otherPath, expired), now)
        assertEquals(
            listOf("sid=abc; Path=/", "sec=1; Path=/; Secure; HttpOnly"),
            headers,
        )
    }

    @Test
    fun encodeSetCookieHeaderIncludesDomainExpiryAndFlags() {
        val cookie = Cookie.Builder()
            .name("token").value("v=1==").domain("example.com").path("/app")
            .expiresAt(now + 3_600_000L).secure().httpOnly().build()
        val header = encodeSetCookieHeader(cookie, now)
        assertTrue(
            "unexpected header: $header",
            header.startsWith("token=v=1==; Domain=example.com; Path=/app; Max-Age=3600; Expires="),
        )
        assertTrue(header.endsWith(" GMT; Secure; HttpOnly"))

        // Chromium caps cookie lifetime at 400 days (34_560_000 seconds).
        val farFuture = Cookie.Builder()
            .name("long").value("1").hostOnlyDomain("example.com").path("/")
            .expiresAt(now + 3650L * 24 * 60 * 60 * 1000L).build()
        val capped = encodeSetCookieHeader(farFuture, now)
        assertTrue("unexpected header: $capped", capped.startsWith("long=1; Path=/; Max-Age=34560000; Expires="))
        assertFalse(capped.contains("Domain="))
    }

    @Test
    fun expiredCookiesAreMirroredAsDeletions() {
        val live = hostCookie("sid", "new")
        val dead = Cookie.Builder()
            .name("sid").value("old").domain("example.com").path("/")
            .expiresAt(now - 1L).build()

        assertEquals(
            "sid=; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Path=/; Domain=example.com",
            encodeExpiredCookieHeader(dead),
        )

        val headers = responseCookiesForWebView(listOf(live, dead), now)
        assertEquals(2, headers.size)
        assertEquals("sid=new; Path=/", headers[0])
        assertEquals(
            "sid=; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Path=/; Domain=example.com",
            headers[1],
        )
    }

    @Test
    fun parsesCookieManagerHeaderTolerantly() {
        val header = "sid=abc; token=xyz==;  ; broken; =novalue; a=1=2; \$Version=1"
        val cookies = parseCookieManagerCookies(url, header, now)
        assertEquals(listOf("sid", "token", "a"), cookies.map { it.name })
        assertEquals(listOf("abc", "xyz==", "1=2"), cookies.map { it.value })
        for (cookie in cookies) {
            assertEquals("example.com", cookie.domain)
            assertTrue(cookie.hostOnly)
            assertEquals("/", cookie.path)
            assertFalse(cookie.secure)
            assertTrue(cookie.expiresAt > now)
            assertTrue(cookie.matches(url))
            assertTrue(cookie.matches("https://example.com/other/path".toHttpUrl()))
        }

        assertTrue(parseCookieManagerCookies(url, null, now).isEmpty())
        assertTrue(parseCookieManagerCookies(url, "", now).isEmpty())
        assertTrue(parseCookieManagerCookies(url, "   ; ;  ", now).isEmpty())
        assertTrue(parseCookieManagerCookies(url, "noequals; =; =x", now).isEmpty())
    }

    // -----------------------------------------------------------------------
    // Orchestration with fake CookieManager store + fake jar
    // -----------------------------------------------------------------------

    private class FakeStore : WebViewCookieSync.CookieStore {
        val setCalls = mutableListOf<Pair<String, String>>()
        val headers = mutableMapOf<String, String>()
        var flushCount = 0
        var failOnGet = false

        override fun setCookie(url: String, value: String) {
            setCalls += url to value
        }

        override fun getCookie(url: String): String? {
            if (failOnGet) throw IllegalStateException("boom")
            return headers[url]
        }

        override fun flush() {
            flushCount++
        }
    }

    private class FakeJar(private val cookies: List<Cookie> = emptyList()) : WebViewCookieJar {
        val accepted = mutableListOf<Pair<HttpUrl, List<Cookie>>>()

        override fun cookiesForWebView(url: HttpUrl): List<Cookie> = cookies.filter { it.matches(url) }

        override fun acceptWebViewCookies(url: HttpUrl, cookies: List<Cookie>) {
            accepted += url to cookies
        }
    }

    @Test
    fun pushJarToWebViewWritesMatchingCookiesIntoTheStore() {
        val store = FakeStore()
        val jar = FakeJar(listOf(hostCookie("sid", "abc"), hostCookie("other", "x", host = "other.com")))
        WebViewCookieSync.installForTests(store, jar) { now }

        assertEquals(1, WebViewCookieSync.pushJarToWebView("https://example.com/manga/1"))
        assertEquals(listOf("https://example.com/manga/1" to "sid=abc; Path=/"), store.setCalls)
        assertEquals(0, store.flushCount) // flush is deferred to IO after the WebView pass

        // Non-http(s) URLs and a missing jar are harmless no-ops.
        assertEquals(0, WebViewCookieSync.pushJarToWebView("about:blank"))
        assertEquals(0, WebViewCookieSync.pushJarToWebView(""))
        WebViewCookieSync.installForTests(store, null) { now }
        assertEquals(0, WebViewCookieSync.pushJarToWebView("https://example.com/manga/1"))
        assertEquals(1, store.setCalls.size)
    }

    @Test
    fun mirrorResponseToWebViewWritesLiveDeletionAndFlushes() {
        val store = FakeStore()
        WebViewCookieSync.installForTests(store, FakeJar()) { now }
        val live = hostCookie("sid", "new")
        val dead = Cookie.Builder()
            .name("old").value("x").hostOnlyDomain("example.com").path("/")
            .expiresAt(now - 5L).build()

        WebViewCookieSync.mirrorResponseToWebView(url, listOf(live, dead))
        assertEquals(2, store.setCalls.size)
        assertEquals("https://example.com/manga/1" to "sid=new; Path=/", store.setCalls[0])
        assertTrue(
            store.setCalls[1].second
                .startsWith("old=; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Path=/"),
        )
        assertEquals(1, store.flushCount)

        // Empty cookie lists never touch CookieManager.
        WebViewCookieSync.mirrorResponseToWebView(url, emptyList())
        assertEquals(2, store.setCalls.size)
    }

    @Test
    fun pullWebViewToJarParsesCookiesAndHandlesFailures() {
        val store = FakeStore()
        val jar = FakeJar()
        store.headers["https://example.com/manga/1"] = "sid=web; theme=dark"
        WebViewCookieSync.installForTests(store, jar) { now }

        assertEquals(2, WebViewCookieSync.pullWebViewToJar("https://example.com/manga/1"))
        assertEquals(1, jar.accepted.size)
        val (acceptedUrl, acceptedCookies) = jar.accepted[0]
        assertEquals(url, acceptedUrl)
        assertEquals(listOf("sid", "theme"), acceptedCookies.map { it.name })
        assertEquals(listOf("web", "dark"), acceptedCookies.map { it.value })

        // Multi-URL pull (initial + redirected URL) dedupes and ignores non-http(s) URLs.
        store.headers["https://m.example.com/"] = "m=1"
        assertEquals(
            1,
            WebViewCookieSync.pullWebViewToJar(
                listOf("https://m.example.com/", "https://m.example.com/", "about:blank", null),
            ),
        )
        assertEquals(2, jar.accepted.size)

        // Nothing stored / malformed header -> no cookies accepted.
        assertEquals(0, WebViewCookieSync.pullWebViewToJar("https://example.com/missing"))
        store.headers["https://example.com/broken"] = " ; ; "
        assertEquals(0, WebViewCookieSync.pullWebViewToJar("https://example.com/broken"))
        assertEquals(2, jar.accepted.size)

        // Store failures are swallowed: cookie sync must never break JS evaluation.
        store.failOnGet = true
        assertEquals(0, WebViewCookieSync.pullWebViewToJar("https://example.com/manga/1"))
    }

    @Test
    fun flushAndStoreFailuresAreIsolated() {
        val store = FakeStore()
        WebViewCookieSync.installForTests(store, FakeJar()) { now }
        WebViewCookieSync.flushWebViewStore()
        assertEquals(1, store.flushCount)

        // No registered jar -> flush skipped entirely.
        WebViewCookieSync.installForTests(store, null) { now }
        WebViewCookieSync.flushWebViewStore()
        assertEquals(1, store.flushCount)

        val throwingStore = object : WebViewCookieSync.CookieStore {
            override fun setCookie(url: String, value: String) {
                throw IllegalStateException("boom")
            }

            override fun getCookie(url: String): String? {
                throw IllegalStateException("boom")
            }

            override fun flush() {
                throw IllegalStateException("boom")
            }
        }
        WebViewCookieSync.installForTests(throwingStore, FakeJar(listOf(hostCookie("sid", "abc")))) { now }
        WebViewCookieSync.mirrorResponseToWebView(url, listOf(hostCookie("sid", "abc")))
        assertEquals(0, WebViewCookieSync.pushJarToWebView("https://example.com/"))
        assertEquals(0, WebViewCookieSync.pullWebViewToJar("https://example.com/"))
        WebViewCookieSync.flushWebViewStore()
        // Reaching here without an exception is the assertion.
        assertNotNull(WebViewCookieSync.activeJarOrNull())
    }
}
