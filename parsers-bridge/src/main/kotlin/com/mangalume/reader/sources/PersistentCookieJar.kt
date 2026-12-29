package com.mangalume.reader.sources

import android.content.Context
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * OkHttp [CookieJar] kept in memory and mirrored into SharedPreferences so sessions survive restarts.
 * Storage layout: StringSet of `"<responseUrl>\t<cookie.toString()>"` lines. Malformed entries are skipped.
 *
 * Cookies are also synchronized with the WebView `CookieManager` through [WebViewCookieSync]:
 * - every cookie saved from an OkHttp response is mirrored to `CookieManager` (expired ones as
 *   deletions), so sessions obtained by parsers are visible inside [WebViewJsExecutor];
 * - the jar registers itself as the active WebView cookie sink on creation, so cookies set by
 *   JS / challenges / age gates inside the WebView are pulled back into this jar.
 */
internal class PersistentCookieJar(context: Context) : CookieJar, WebViewCookieJar {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val entries = LinkedHashMap<String, Entry>()
    private var loaded = false

    init {
        WebViewCookieSync.registerJar(this)
    }

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (cookies.isEmpty()) return
        synchronized(this) { storeLocked(url, cookies) }
        // CookieManager calls happen outside the jar monitor and never throw into OkHttp.
        WebViewCookieSync.mirrorResponseToWebView(url, cookies)
    }

    override fun cookiesForWebView(url: HttpUrl): List<Cookie> = loadForRequest(url)

    override fun acceptWebViewCookies(url: HttpUrl, cookies: List<Cookie>) {
        if (cookies.isEmpty()) return
        // Already stored by CookieManager: persist locally, but do not mirror back to it.
        synchronized(this) { storeLocked(url, cookies) }
    }

    @Synchronized
    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        ensureLoaded()
        val now = System.currentTimeMillis()
        var result: MutableList<Cookie>? = null
        val expired = ArrayList<String>()
        for ((key, entry) in entries) {
            val cookie = entry.cookie
            if (cookie.expiresAt <= now) {
                expired += key
            } else if (cookie.matches(url)) {
                if (result == null) {
                    result = ArrayList()
                }
                result += cookie
            }
        }
        if (expired.isNotEmpty()) {
            for (key in expired) {
                entries.remove(key)
            }
            persist()
        }
        return result ?: emptyList()
    }

    /** Stores [cookies] and persists when anything changed. Caller must hold this jar's monitor. */
    private fun storeLocked(url: HttpUrl, cookies: List<Cookie>) {
        ensureLoaded()
        val now = System.currentTimeMillis()
        var dirty = false
        for (cookie in cookies) {
            val key = keyOf(cookie)
            if (cookie.expiresAt <= now) {
                if (entries.remove(key) != null) {
                    dirty = true
                }
            } else {
                val existing = entries[key]?.cookie
                if (existing != cookie) {
                    entries[key] = Entry(url.toString(), cookie)
                    dirty = true
                }
            }
        }
        if (dirty) {
            persist()
        }
    }

    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        val stored = runCatching { prefs.getStringSet(KEY_COOKIES, emptySet()) }.getOrNull().orEmpty()
        val now = System.currentTimeMillis()
        for (line in stored) {
            runCatching {
                val separator = line.indexOf('\t')
                if (separator <= 0 || separator >= line.length - 1) return@runCatching
                val urlString = line.substring(0, separator)
                val cookieString = line.substring(separator + 1)
                val url = urlString.toHttpUrlOrNull() ?: return@runCatching
                val cookie = Cookie.parse(url, cookieString) ?: return@runCatching
                if (cookie.expiresAt > now) {
                    entries[keyOf(cookie)] = Entry(urlString, cookie)
                }
            }
        }
    }

    private fun persist() {
        val snapshot = HashSet<String>(entries.size)
        for (entry in entries.values) {
            snapshot += entry.url + "\t" + entry.cookie.toString()
        }
        runCatching { prefs.edit().putStringSet(KEY_COOKIES, snapshot).apply() }
    }

    private fun keyOf(cookie: Cookie): String = cookie.name + "|" + cookie.domain + "|" + cookie.path

    private class Entry(val url: String, val cookie: Cookie)

    private companion object {
        const val PREFS_NAME = "mangalume_parsers_cookies"
        const val KEY_COOKIES = "cookies_v1"
    }
}
