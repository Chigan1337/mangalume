package com.mangalume.reader.sources

import android.webkit.CookieManager
import okhttp3.Cookie
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.lang.ref.WeakReference
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Bidirectional cookie bridge between the OkHttp [PersistentCookieJar] and Android's WebView
 * [CookieManager].
 *
 * - **OkHttp → WebView:** cookies saved from OkHttp responses are mirrored to `CookieManager`
 *   ([mirrorResponseToWebView], called by [PersistentCookieJar.saveFromResponse]), and every live
 *   cookie the active jar would send to a URL is pushed to `CookieManager` right before
 *   [WebViewJsExecutor] loads that URL ([pushJarToWebView]).
 * - **WebView → OkHttp:** after a page/JS evaluation finishes (or fails, times out, is cancelled)
 *   the `name=value; …` strings returned by `CookieManager.getCookie(url)` are parsed and stored in
 *   the active jar ([pullWebViewToJar]); [PersistentCookieJar] is registered as the active jar on
 *   creation, so no constructor signature changes are needed.
 *
 * `CookieManager` does not expose cookie attributes through `getCookie()`, so pulled cookies are
 * stored as host-only cookies for the URL host with `Path=/`. Sync failures are always swallowed:
 * cookies must never break HTTP requests or JS evaluation.
 */
internal interface WebViewCookieJar {
    /** Live (non-expired) cookies this jar would send to [url]. */
    fun cookiesForWebView(url: HttpUrl): List<Cookie>

    /** Stores cookies obtained inside the WebView without mirroring them back to `CookieManager`. */
    fun acceptWebViewCookies(url: HttpUrl, cookies: List<Cookie>)
}

// ---------------------------------------------------------------------------
// Pure helpers (no Android framework calls -> plain JVM unit-testable)
// ---------------------------------------------------------------------------

/** Parses a WebView URL for cookie sync; only http/https URLs participate. */
internal fun toCookieSyncUrl(raw: String?): HttpUrl? {
    val trimmed = raw?.trim().orEmpty()
    if (trimmed.isEmpty()) return null
    val url = runCatching { trimmed.toHttpUrlOrNull() }.getOrNull() ?: return null
    return if (url.scheme == "http" || url.scheme == "https") url else null
}

/** Chromium caps cookie lifetimes at 400 days; longer OkHttp expiries are clamped the same way. */
private const val MAX_COOKIE_LIFETIME_SECONDS = 400L * 24 * 60 * 60
private const val MAX_COOKIE_LIFETIME_MS = MAX_COOKIE_LIFETIME_SECONDS * 1000L
private const val EXPIRED_COOKIE_DATE = "Thu, 01 Jan 1970 00:00:00 GMT"

/** RFC 1123 date in GMT, as expected by `Set-Cookie` / `CookieManager.setCookie`. */
internal fun formatCookieDate(epochMs: Long): String =
    DateTimeFormatter.RFC_1123_DATE_TIME.format(Instant.ofEpochMilli(epochMs).atZone(ZoneOffset.UTC))

/**
 * Encodes a live OkHttp [cookie] as a `Set-Cookie` style value for `CookieManager.setCookie`.
 * Host-only cookies omit `Domain` (the URL host is used); domain cookies keep `Domain=…`.
 */
internal fun encodeSetCookieHeader(cookie: Cookie, nowMs: Long): String = buildString {
    append(cookie.name).append('=').append(cookie.value)
    if (!cookie.hostOnly && cookie.domain.isNotBlank()) {
        append("; Domain=").append(cookie.domain)
    }
    append("; Path=").append(cookie.path.ifEmpty { "/" })
    if (cookie.persistent) {
        val expiresAt = cookie.expiresAt.coerceIn(nowMs, nowMs + MAX_COOKIE_LIFETIME_MS)
        val maxAgeSeconds = ((expiresAt - nowMs) / 1000L).coerceAtLeast(0L)
        append("; Max-Age=").append(maxAgeSeconds)
        append("; Expires=").append(formatCookieDate(expiresAt))
    }
    if (cookie.secure) append("; Secure")
    if (cookie.httpOnly) append("; HttpOnly")
}

/** Encodes an already-expired cookie as a deletion for `CookieManager.setCookie`. */
internal fun encodeExpiredCookieHeader(cookie: Cookie): String = buildString {
    append(cookie.name).append("=; Max-Age=0; Expires=").append(EXPIRED_COOKIE_DATE)
    append("; Path=").append(cookie.path.ifEmpty { "/" })
    if (!cookie.hostOnly && cookie.domain.isNotBlank()) {
        append("; Domain=").append(cookie.domain)
    }
}

/** Set-Cookie strings for the live cookies of [cookies] that match [url]. */
internal fun cookiesForWebView(url: HttpUrl, cookies: List<Cookie>, nowMs: Long): List<String> {
    val result = ArrayList<String>(cookies.size)
    for (cookie in cookies) {
        if (cookie.expiresAt > nowMs && cookie.matches(url)) {
            result += encodeSetCookieHeader(cookie, nowMs)
        }
    }
    return result
}

/**
 * Set-Cookie strings for raw response cookies: live cookies are encoded as-is, expired ones
 * (server-side deletion) as `Max-Age=0` deletions so the WebView drops them too.
 */
internal fun responseCookiesForWebView(cookies: List<Cookie>, nowMs: Long): List<String> {
    val result = ArrayList<String>(cookies.size)
    for (cookie in cookies) {
        result += if (cookie.expiresAt > nowMs) {
            encodeSetCookieHeader(cookie, nowMs)
        } else {
            encodeExpiredCookieHeader(cookie)
        }
    }
    return result
}

/**
 * Tolerant parser for the `"a=1; b=2"` string returned by `CookieManager.getCookie(url)`:
 * blank/malformed pairs (`broken`, `=value`, `$Version=…`) are skipped, values may contain `=`.
 * Each accepted pair becomes a host-only, `Path=/`, non-secure, session OkHttp cookie for [url].
 */
internal fun parseCookieManagerCookies(url: HttpUrl, header: String?, nowMs: Long): List<Cookie> {
    if (header.isNullOrBlank() || url.host.isBlank()) return emptyList()
    val result = ArrayList<Cookie>()
    for (part in header.split(';')) {
        val pair = part.trim()
        if (pair.isEmpty() || pair.first() == '$') continue
        val separator = pair.indexOf('=')
        if (separator <= 0) continue
        val name = pair.substring(0, separator).trim()
        val value = pair.substring(separator + 1).trim()
        if (name.isEmpty() || name.first() == '$') continue
        val parsed = runCatching { Cookie.parse(url, "$name=$value; Path=/") }.getOrNull() ?: continue
        if (parsed.expiresAt <= nowMs) continue
        if (!parsed.matches(url)) continue
        result += parsed
    }
    return result
}

// ---------------------------------------------------------------------------
// Sync orchestration (testable via CookieStore / WebViewCookieJar test doubles)
// ---------------------------------------------------------------------------

internal object WebViewCookieSync {

    /** Minimal [CookieManager] surface used by the sync, replaceable in plain JVM tests. */
    interface CookieStore {
        fun setCookie(url: String, value: String)
        fun getCookie(url: String): String?
        fun flush()
    }

    private class AndroidCookieStore : CookieStore {
        private val manager: CookieManager get() = CookieManager.getInstance()
        override fun setCookie(url: String, value: String) {
            manager.setCookie(url, value)
        }

        override fun getCookie(url: String): String? = manager.getCookie(url)
        override fun flush() {
            manager.flush()
        }
    }

    private val androidStore: CookieStore by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { AndroidCookieStore() }

    @Volatile
    private var activeJar: WeakReference<WebViewCookieJar>? = null

    /** Test hook: when set, replaces the Android [CookieManager] store. */
    @Volatile
    internal var storeOverride: CookieStore? = null

    @Volatile
    internal var clock: () -> Long = { System.currentTimeMillis() }

    private val store: CookieStore
        get() = storeOverride ?: androidStore

    /** [PersistentCookieJar] calls this from its `init`; the most recently created jar becomes active. */
    internal fun registerJar(jar: WebViewCookieJar) {
        activeJar = WeakReference(jar)
    }

    internal fun activeJarOrNull(): WebViewCookieJar? = activeJar?.get()

    /**
     * OkHttp → WebView: writes every live cookie [activeJarOrNull] would send to [rawUrl] into
     * `CookieManager`. Must be called before the WebView loads [rawUrl]. Returns the number of
     * cookies written; never throws.
     */
    fun pushJarToWebView(rawUrl: String?): Int {
        val url = toCookieSyncUrl(rawUrl) ?: return 0
        val jar = activeJarOrNull() ?: return 0
        return runCatching {
            val jarCookies = jar.cookiesForWebView(url)
            if (jarCookies.isEmpty()) return@runCatching 0
            val headers = cookiesForWebView(url, jarCookies, clock())
            if (headers.isEmpty()) return@runCatching 0
            val cookieStore = store
            for (header in headers) {
                cookieStore.setCookie(url.toString(), header)
            }
            headers.size
        }.getOrDefault(0)
    }

    /**
     * Called from [PersistentCookieJar.saveFromResponse] (OkHttp worker thread): mirrors response
     * cookies — including expired ones as deletions — into `CookieManager` and flushes them.
     */
    fun mirrorResponseToWebView(url: HttpUrl, cookies: List<Cookie>) {
        if (cookies.isEmpty()) return
        runCatching {
            val headers = responseCookiesForWebView(cookies, clock())
            if (headers.isEmpty()) return@runCatching
            val cookieStore = store
            for (header in headers) {
                cookieStore.setCookie(url.toString(), header)
            }
            cookieStore.flush()
        }
    }

    /**
     * WebView → OkHttp: reads `CookieManager.getCookie(rawUrl)` and stores the parsed cookies in
     * the active jar. Returns the number of cookies pulled; never throws.
     */
    fun pullWebViewToJar(rawUrl: String?): Int {
        val url = toCookieSyncUrl(rawUrl) ?: return 0
        val jar = activeJarOrNull() ?: return 0
        return runCatching {
            val header = store.getCookie(url.toString()) ?: return@runCatching 0
            val cookies = parseCookieManagerCookies(url, header, clock())
            if (cookies.isEmpty()) return@runCatching 0
            jar.acceptWebViewCookies(url, cookies)
            cookies.size
        }.getOrDefault(0)
    }

    /** Pulls cookies for several URLs (initial + redirected/final URL) in one call. */
    fun pullWebViewToJar(rawUrls: Collection<String?>): Int {
        var pulled = 0
        val seen = HashSet<String>()
        for (raw in rawUrls) {
            val url = toCookieSyncUrl(raw) ?: continue
            if (!seen.add(url.toString())) continue
            pulled += pullWebViewToJar(url.toString())
        }
        return pulled
    }

    /**
     * Flushes `CookieManager` to disk. `flush()` may perform I/O, so [WebViewJsExecutor] calls this
     * on `Dispatchers.IO`, never on the main thread. No-op without an active jar.
     */
    fun flushWebViewStore() {
        if (activeJarOrNull() == null) return
        runCatching { store.flush() }
    }

    // ---- test hooks (plain JVM unit tests) ----

    internal fun installForTests(newStore: CookieStore, jar: WebViewCookieJar?, nowMs: () -> Long) {
        storeOverride = newStore
        clock = nowMs
        activeJar = jar?.let { WeakReference(it) }
    }

    internal fun resetForTests() {
        storeOverride = null
        clock = { System.currentTimeMillis() }
        activeJar = null
    }
}
