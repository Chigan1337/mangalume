package com.mangalume.reader.sources

import android.annotation.SuppressLint
import android.content.Context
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
        }
    }

    private suspend fun evaluateOnMainThread(url: String, script: String): String? {
        val webView = try {
            createWebView()
        } catch (e: Throwable) {
            return null
        }
        try {
            return suspendCancellableCoroutine { continuation ->
                val handler = Handler(Looper.getMainLooper())
                val finished = AtomicBoolean(false)

                fun finish(rawResult: String?) {
                    if (!finished.compareAndSet(false, true)) return
                    handler.removeCallbacksAndMessages(null)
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
                    override fun onPageFinished(view: WebView?, loadedUrl: String?) {
                        if (finished.get()) return
                        runScript(webView, script) { raw -> finish(raw) }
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
