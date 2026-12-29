package com.mangalume.reader.sources

import android.graphics.BitmapFactory
import android.util.Base64
import okhttp3.CookieJar
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.koitharu.kotatsu.parsers.MangaLoaderContext
import org.koitharu.kotatsu.parsers.MangaParser
import org.koitharu.kotatsu.parsers.ParsersBundle
import org.koitharu.kotatsu.parsers.bitmap.Bitmap
import org.koitharu.kotatsu.parsers.config.ConfigKey
import org.koitharu.kotatsu.parsers.config.MangaSourceConfig
import org.koitharu.kotatsu.parsers.model.MangaSource
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import android.graphics.Bitmap as AndroidBitmap

internal const val BROWSER_USER_AGENT: String =
    "Mozilla/5.0 (Linux; Android 16; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

/**
 * Android implementation of the parser library's [MangaLoaderContext].
 * JS evaluation runs in a throwaway headless WebView ([WebViewJsExecutor]); cookies are synchronized
 * bidirectionally between the OkHttp [cookieJar] (`PersistentCookieJar`) and WebView `CookieManager`
 * by `WebViewCookieSync`. WebView request interception and Cloudflare automation are still not supported.
 */
internal class AndroidLoaderContext(
    override val httpClient: OkHttpClient,
    override val cookieJar: CookieJar,
    override val parsers: ParsersBundle,
    private val jsExecutor: WebViewJsExecutor,
) : MangaLoaderContext() {

    private val configs = ConcurrentHashMap<String, MangaSourceConfig>()

    override fun encodeBase64(data: ByteArray): String = Base64.encodeToString(data, Base64.NO_WRAP)

    override fun decodeBase64(data: String): ByteArray = Base64.decode(data, Base64.DEFAULT)

    override fun getPreferredLocales(): List<Locale> = listOf(Locale.getDefault())

    @Deprecated("Provide a base url")
    override suspend fun evaluateJs(script: String): String? =
        evaluateJs("about:blank", script, DEFAULT_JS_TIMEOUT_MS)

    override suspend fun evaluateJs(baseUrl: String, script: String, timeout: Long): String? =
        jsExecutor.evaluateJs(baseUrl, script, timeout)

    override fun requestBrowserAction(parser: MangaParser, url: String): Nothing {
        throw UnsupportedOperationException("Источник требует действия в браузере: $url")
    }

    override fun getConfig(source: MangaSource): MangaSourceConfig =
        configs.getOrPut(source.name) { DefaultMangaSourceConfig }

    override fun getDefaultUserAgent(): String = BROWSER_USER_AGENT

    override fun createBitmap(width: Int, height: Int): Bitmap = AndroidBitmapWrapper(
        AndroidBitmap.createBitmap(
            width.coerceAtLeast(1),
            height.coerceAtLeast(1),
            AndroidBitmap.Config.ARGB_8888,
        ),
    )

    override fun redrawImageResponse(response: Response, redraw: (Bitmap) -> Bitmap): Response {
        val body = response.body
        val contentType = body.contentType()
        val bytes = body.use { it.bytes() }
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            ?: return response.newBuilder()
                .body(bytes.toResponseBody(contentType))
                .build()

        var sourceBitmap: AndroidBitmap? = null
        var resultBitmap: AndroidBitmap? = null
        try {
            val mutable = decoded.toMutableArgb8888()
            sourceBitmap = mutable
            val result = redraw(AndroidBitmapWrapper(mutable))
            val wrapper = result as? AndroidBitmapWrapper
                ?: throw IllegalStateException("redraw() must return a bitmap created by createBitmap()")
            val target = wrapper.bitmap
            resultBitmap = target
            val buffer = Buffer()
            val output = buffer.outputStream()
            val compressed = target.compress(AndroidBitmap.CompressFormat.PNG, 100, output)
            output.flush()
            check(compressed) { "Не удалось сжать перерисованное изображение" }
            return response.newBuilder()
                .body(buffer.asResponseBody("image/png".toMediaType()))
                .build()
        } finally {
            val source = sourceBitmap
            val result = resultBitmap
            if (decoded !== source) {
                runCatching { decoded.recycle() }
            }
            if (source != null && source !== result) {
                runCatching { source.recycle() }
            }
            if (result != null) {
                runCatching { result.recycle() }
            }
        }
    }

    private fun AndroidBitmap.toMutableArgb8888(): AndroidBitmap {
        if (isMutable && config == AndroidBitmap.Config.ARGB_8888) return this
        return copy(AndroidBitmap.Config.ARGB_8888, true)
            ?: throw IllegalStateException("Не удалось подготовить изображение для перерисовки")
    }

    private companion object {
        const val DEFAULT_JS_TIMEOUT_MS = 10_000L
    }
}

/** Read-only config: every key resolves to its declared default (default domain, user agent, etc.). */
internal object DefaultMangaSourceConfig : MangaSourceConfig {
    override fun <T> get(key: ConfigKey<T>): T = key.defaultValue
}
