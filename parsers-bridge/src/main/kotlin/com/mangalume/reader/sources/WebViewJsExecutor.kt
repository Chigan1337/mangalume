package com.mangalume.reader.sources

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONTokener
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/**
 * Crash-safe JavaScript evaluator built on a throwaway headless [WebView].
 * A fresh WebView is created and destroyed per call (serialized by [mutex]); every failure returns `null`
 * instead of throwing, except coroutine cancellation.
 *
 * Cookies are synchronized bidirectionally with OkHttp via [WebViewCookieSync]: the active
 * `PersistentCookieJar` is pushed into `CookieManager` before loading the URL, and cookies set by
 * the page / JS / redirects are pulled back into the jar when evaluation finishes, fails, times
 * out or is cancelled.
 */
internal class WebViewJsExecutor(context: Context) {

    private val appContext: Context = context.applicationContext
    private val mutex = Mutex()

    suspend fun evaluateJs(baseUrl: String, script: String, timeoutMs: Long): String? = mutex.withLock {
        val targetUrl = baseUrl.trim().ifEmpty { ABOUT_BLANK }
        val timeout = timeoutMs.coerceIn(MIN_TIMEOUT_MS, MAX_TIMEOUT_MS)
        try {
            withContext(Dispatchers.Main.immediate) {
                withTimeoutOrNull(timeout) {
                    evaluateOnMainThread(targetUrl, script)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            null
        } finally {
            // CookieManager.flush() may perform I/O: never block the main thread with it.
            withContext(NonCancellable + Dispatchers.IO) {
                WebViewCookieSync.flushWebViewStore()
            }
        }
    }

    private suspend fun evaluateOnMainThread(url: String, script: String): String? {
        val webView = try {
            createWebView()
        } catch (e: Throwable) {
            return null
        }
        // Every URL the WebView navigates to (initial + redirect hops) is a cookie pull candidate.
        val visitedUrls = LinkedHashSet<String>()
        visitedUrls += url

        fun pullCookies() {
            // WebView -> OkHttp: cookies set by JS, challenges or redirects go back into the jar.
            runCatching { WebViewCookieSync.pullWebViewToJar(visitedUrls) }
        }

        try {
            // OkHttp -> WebView: cookies stored by parsers (login, age gate) must be visible to the page.
            runCatching { WebViewCookieSync.pushJarToWebView(url) }
            return suspendCancellableCoroutine { continuation ->
                val handler = Handler(Looper.getMainLooper())
                val finished = AtomicBoolean(false)

                fun finish(rawResult: String?) {
                    if (!finished.compareAndSet(false, true)) return
                    handler.removeCallbacksAndMessages(null)
                    pullCookies()
                    if (continuation.isActive) {
                        continuation.resume(decodeJsResult(rawResult))
                    }
                }

                fun schedulePoll(delayMs: Long) {
                    handler.postDelayed({
                        if (finished.get()) return@postDelayed
                        runScript(webView, script) { raw ->
                            if (finished.get()) return@runScript
                            if (decodeJsResult(raw) != null) {
                                finish(raw)
                            } else {
                                schedulePoll(POLL_INTERVAL_MS)
                            }
                        }
                    }, delayMs)
                }

                continuation.invokeOnCancellation {
                    if (finished.compareAndSet(false, true)) {
                        handler.removeCallbacksAndMessages(null)
                    }
                }

                webView.webViewClient = object : WebViewClient() {
                    override fun onPageStarted(view: WebView?, startedUrl: String?, favicon: Bitmap?) {
                        if (!finished.get() && !startedUrl.isNullOrBlank()) {
                            visitedUrls += startedUrl
                        }
                    }

                    override fun onPageFinished(view: WebView?, loadedUrl: String?) {
                        if (finished.get()) return
                        if (!loadedUrl.isNullOrBlank()) {
                            visitedUrls += loadedUrl
                        }
                        runScript(webView, script) { raw ->
                            if (finished.get()) return@runScript
                            // The value may not be ready when onPageFinished fires (challenge scripts still
                            // running): keep polling instead of returning null immediately.
                            if (decodeJsResult(raw) != null) {
                                finish(raw)
                            } else {
                                schedulePoll(POLL_INTERVAL_MS)
                            }
                        }
                    }

                    override fun onReceivedError(
                        view: WebView?,
                        request: WebResourceRequest?,
                        error: WebResourceError?,
                    ) {
                        if (request?.isForMainFrame == true) {
                            finish(null)
                        }
                    }
                }

                if (url == ABOUT_BLANK) {
                    webView.loadDataWithBaseURL(null, EMPTY_HTML, "text/html", "utf-8", null)
                } else {
                    webView.loadUrl(url)
                }
                // Safety net for pages that never emit onPageFinished (blocked redirects, downloads, etc.).
                schedulePoll(FALLBACK_DELAY_MS)
            }
        } finally {
            // Covers timeout, cancellation, load errors and normal completion.
            pullCookies()
            runCatching { webView.stopLoading() }
            runCatching { webView.webViewClient = WebViewClient() }
            runCatching { webView.destroy() }
        }
    }

    private fun runScript(webView: WebView, script: String, onResult: (String?) -> Unit) {
        try {
            webView.evaluateJavascript(script) { value -> onResult(value) }
        } catch (e: Throwable) {
            onResult(null)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView(): WebView {
        val webView = WebView(appContext)
        webView.setBackgroundColor(Color.TRANSPARENT)
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            loadsImagesAutomatically = false
            blockNetworkImage = true
            userAgentString = BROWSER_USER_AGENT
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            javaScriptCanOpenWindowsAutomatically = false
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
            allowFileAccess = false
            allowContentAccess = false
        }
        runCatching {
            CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)
        }
        return webView
    }

    /** Turns the JSON-encoded value produced by `evaluateJavascript` into a plain string. */
    private fun decodeJsResult(raw: String?): String? {
        if (raw == null || raw == "null") return null
        val trimmed = raw.trim()
        if (trimmed.length >= 2 && trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
            return runCatching { JSONTokener(trimmed).nextValue() as? String }.getOrNull()
                ?: trimmed.substring(1, trimmed.length - 1)
        }
        return raw
    }

    private companion object {
        const val ABOUT_BLANK = "about:blank"
        const val EMPTY_HTML = "<!DOCTYPE html><html><head></head><body></body></html>"
        const val MIN_TIMEOUT_MS = 1_000L
        const val MAX_TIMEOUT_MS = 120_000L
        const val FALLBACK_DELAY_MS = 2_000L
        const val POLL_INTERVAL_MS = 1_000L
    }
}
