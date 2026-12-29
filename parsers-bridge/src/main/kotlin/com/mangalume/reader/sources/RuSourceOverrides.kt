package com.mangalume.reader.sources

import java.util.Locale
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.ResponseBody.Companion.toResponseBody

/**
 * Isolated workaround for Russian sources whose backend requires a `Referer` header the bundled parser does not
 * send.
 *
 * Verified live on 2026-12-29 (see docs/RU_SOURCES.md):
 * - `api.cdnlibs.org` (MangaLib = site 1, SlashLib/YAOILIB = site 2, HentaiLib = site 4; parser `LibSocialParser`)
 *   answers **403** ("Client does not have access rights", Google front-end) to `/api/manga`, `/api/manga/{slug}`,
 *   `/api/manga/{slug}/chapters` and `/api/manga/{slug}/chapters/{vol}/{num}` unless the request carries an
 *   allowlisted `Referer`. With `Referer: https://mangalib.org/` (or `https://v2.slashlib.me/`,
 *   `https://v1.hentailib.org/`) list/search/details/chapters return 200. The allowlist is host-wide: any of these
 *   Referers works for every site id (`Site-Id` is still sent by the parser and selects the site), so a constant
 *   fallback is enough and no per-site logic (or seeing the parser's `Site-Id` header) is required.
 * - `/api/tags` and `/api/genres` still return 403 even with the Referer; `getFilterOptions()` then degrades to
 *   sort orders only (KotatsuSourcesFacade.loadFilterOptions catches it), which is acceptable.
 *
 * Integration (one line in `KotatsuSourcesFacade.buildMangaLumeHttpClient(...)`):
 *
 *   .addInterceptor(RuSourceOverrides.refererInterceptor())
 *
 * NOTE (v0.3.1): this file is self-contained and changes nothing until that line is added in
 * KotatsuSourcesFacade.kt (owned by the bridge agent). The live probe test applies the same interceptor to its
 * OkHttpClient to verify MANGALIB / YAOILIB end to end.
 */
object RuSourceOverrides {

    internal const val CDNLIBS_HOST: String = "api.cdnlibs.org"

    /** A Referer accepted by the api.cdnlibs.org front-end gate for every LibSocial site (1, 2, 4). */
    internal const val CDNLIBS_REFERER: String = "https://mangalib.org/"

    /**
     * `Site-Id` header value for LibSocial sources backed by `api.cdnlibs.org`.
     * The parser's own `MangaParser.intercept()` adds it (along with the auth token from WebView localStorage), but
     * our shared OkHttp client never installed the parser as an interceptor, so `/api/manga/{slug}` details and
     * chapter pages answered 404. The token is only relevant for logged-in users; the site id is always required.
     */
    internal fun cdnlibsSiteId(sourceName: String): Int? = when (sourceName) {
        "MANGALIB" -> 1
        "YAOILIB" -> 2
        "HENTAILIB" -> 4
        else -> null
    }

    /**
     * Grouple hosts (v0.7.0): the new Grouple front-end answers **404** to `/list`, search and details unless
     * `Referer` points to the same host root. The bundled MintMangaParser adds that header in its own
     * `getRequestHeaders()`, but the shared OkHttp client never installs the parser as an interceptor, so the
     * requests arrived without it (the same root cause as the LibSocial `Site-Id`). With
     * `Referer: https://<host>/` lists/search/details return 200.
     */
    internal fun groupleRefererFor(host: String): String? {
        val h = host.lowercase(Locale.ROOT)
        val exact = h == "web.usagi.one" || h == "3.readmanga.ru" || h == "mintmanga.live" || h == "mintmanga.com"
        val suffix = h.endsWith(".allhen.online") || h.endsWith(".mintmanga.one")
        return if (exact || suffix) "https://$h/" else null
    }

    /** Referer override for [host]: cdnlibs hosts get the shared allowlisted referer, Grouple hosts their own root. */
    internal fun refererForHost(host: String): String? = when {
        host.equals(CDNLIBS_HOST, ignoreCase = true) -> CDNLIBS_REFERER
        else -> groupleRefererFor(host)
    }

    /**
     * Adds the missing `Referer` to requests hitting [CDNLIBS_HOST] or a Grouple host; everything else (and
     * requests that already carry a Referer) passes through untouched.
     */
    fun refererInterceptor(): Interceptor = Interceptor { chain ->
        val request = chain.request()
        if (request.header("Referer") == null) {
            val referer = refererForHost(request.url.host)
            if (referer != null) {
                return@Interceptor chain.proceed(request.newBuilder().header("Referer", referer).build())
            }
        }
        chain.proceed(request)
    }

    /**
     * v0.7.0: the Grouple new engine no longer accepts the legacy `?mtr=1` reader parameter that the bundled
     * parser appends when building chapter page URLs — `.../vol1/2?mtr=1` answers 404 while `.../vol1/2`
     * returns 200 (new-engine HTML with `window.__PAGE_DATA__`). Removes `mtr` on Grouple hosts only;
     * other query parameters and non-Grouple URLs are preserved.
     */
    internal fun cleanGroupleUrl(url: HttpUrl): HttpUrl =
        if (groupleRefererFor(url.host) != null && url.queryParameterNames.contains("mtr")) {
            url.newBuilder().removeAllQueryParameters("mtr").build()
        } else {
            url
        }

    fun groupleReaderQueryInterceptor(): Interceptor = Interceptor { chain ->
        val request = chain.request()
        val cleaned = cleanGroupleUrl(request.url)
        if (cleaned != request.url) {
            return@Interceptor chain.proceed(request.newBuilder().url(cleaned).build())
        }
        chain.proceed(request)
    }

    /**
     * Adds `Site-Id: [siteId]` to requests hitting [CDNLIBS_HOST] when the parser did not add it itself.
     */
    fun siteIdInterceptor(siteId: Int): Interceptor = Interceptor { chain ->
        val request = chain.request()
        if (request.url.host.equals(CDNLIBS_HOST, ignoreCase = true) && request.header("Site-Id") == null) {
            return@Interceptor chain.proceed(request.newBuilder().header("Site-Id", siteId.toString()).build())
        }
        chain.proceed(request)
    }

    /**
     * Compatibility shim for the bundled LibSocialParser (MangaLib / SlashLib / HentaiLib).
     *
     * The parser was written when `/api/manga/{slug}` returned `data.summary` as a plain string; the current API
     * returns `{"type":...,"content":"..."}` and the parser's `getJSONObject("data").getString("summary")` throws
     * `JSONException: JSONObject["summary"] is not a string`. Rewriting only that field to its text content keeps
     * the rest of the payload untouched and makes details/chapters/pages work again.
     */
    fun detailsResponseShim(): Interceptor = Interceptor { chain ->
        val request = chain.request()
        val response = chain.proceed(request)
        val url = request.url
        val isMangaDetails = request.method == "GET" &&
            url.host.equals(CDNLIBS_HOST, ignoreCase = true) &&
            url.encodedPath.startsWith("/api/manga/") &&
            !url.encodedPath.contains("/chapters") &&
            url.encodedPath.substringAfter("/api/manga/").isNotBlank()
        if (!isMangaDetails) return@Interceptor response
        val body = response.body ?: return@Interceptor response
        val contentType = body.contentType()
        if (contentType?.subtype?.contains("json", ignoreCase = true) != true) return@Interceptor response
        val raw = try {
            body.string()
        } catch (_: Throwable) {
            return@Interceptor response
        }
        val normalized = normalizeMangaDetailsJson(raw)
        response.newBuilder()
            .body(normalized.toResponseBody(contentType))
            .build()
    }

    /** Rewrites `data.summary` object → its `content` string; returns [raw] unchanged on any parse error. */
    internal fun normalizeMangaDetailsJson(raw: String): String = try {
        val root = org.json.JSONObject(raw)
        val data = root.opt("data")
        if (data is org.json.JSONObject) {
            val summary = data.opt("summary")
            if (summary is org.json.JSONObject) {
                val text = summary.optString("content")
                if (text.isNotEmpty()) {
                    data.put("summary", text)
                    root.toString()
                } else raw
            } else raw
        } else raw
    } catch (_: Throwable) {
        raw
    }
}
