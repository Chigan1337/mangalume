package com.mangalume.reader.sources

import android.content.Context
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * OkHttp [CookieJar] kept in memory and mirrored into SharedPreferences so sessions survive restarts.
 * Storage layout: StringSet of `"<responseUrl>\t<cookie.toString()>"` lines. Malformed entries are skipped.
 */
internal class PersistentCookieJar(context: Context) : CookieJar {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val entries = LinkedHashMap<String, Entry>()
    private var loaded = false

    @Synchronized
    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (cookies.isEmpty()) return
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
                entries[key] = Entry(url.toString(), cookie)
                dirty = true
            }
        }
        if (dirty) {
            persist()
        }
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
