package com.mangalume.reader.ai

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/** Raw HTTP response used by both the LLM client and the keyless web research stage. */
internal data class AiHttpResponse(
    val code: Int,
    val body: String,
    val contentType: String?,
)

/**
 * Enqueues an OkHttp call and resumes with the full response body. Cancelling the coroutine
 * cancels the underlying HTTP call immediately (no blocking threads, no leaked requests).
 */
internal suspend fun OkHttpClient.awaitHttp(request: Request): AiHttpResponse = suspendCancellableCoroutine { cont ->
    val call = newCall(request)
    cont.invokeOnCancellation {
        runCatching { call.cancel() }
    }
    call.enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (cont.isActive) cont.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            try {
                response.use { r ->
                    val body = r.body.string()
                    val contentType = r.header("Content-Type")
                    if (cont.isActive) cont.resume(AiHttpResponse(r.code, body, contentType))
                }
            } catch (e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            } catch (t: Throwable) {
                if (cont.isActive) cont.resumeWithException(t)
            }
        }
    })
}

internal object AiHttpClients {
    /** Dedicated LLM client: connect 8 s, read 45 s, write 15 s, whole call 50 s. */
    fun llm(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .callTimeout(50, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    /** Dedicated web research client: short timeouts; per-request deadlines are also capped by coroutines. */
    fun web(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .writeTimeout(5, TimeUnit.SECONDS)
        .callTimeout(10, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()
}
