package com.mangalume.reader.ai

import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Locale
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

data class AiChatMessage(val role: String, val content: String)

data class AiUsage(
    val promptTokens: Int = 0,
    val completionTokens: Int = 0,
    val reasoningTokens: Int = 0,
    val totalTokens: Int = 0,
)

data class AiChatResult(
    val content: String,
    val reasoning: String?,
    val model: String,
    val usage: AiUsage,
    val latencyMs: Long,
    val finishReason: String?,
)

enum class AiErrorKind {
    CONFIG, AUTH, MODEL_NOT_FOUND, RATE_LIMIT, TIMEOUT, NETWORK, SERVER, BAD_REQUEST, EMPTY_RESPONSE, TRUNCATED, UNKNOWN
}

class AiException(
    val kind: AiErrorKind,
    message: String,
    val httpCode: Int? = null,
    cause: Throwable? = null,
) : Exception(message, cause)

data class AiConnectionCheck(
    val ok: Boolean,
    val message: String,
    val latencyMs: Long,
    val modelListed: Boolean? = null,
)

/** Pure request-body builder (unit-testable): verified `reasoning_effort` + optional `response_format`. */
fun buildChatRequestBody(
    model: String,
    messages: List<AiChatMessage>,
    temperature: Double,
    maxTokens: Int,
    reasoningEffort: String?,
    jsonMode: Boolean,
    includeReasoning: Boolean = true,
    includeResponseFormat: Boolean = true,
    useMaxCompletionTokens: Boolean = false,
): JsonObject = buildJsonObject {
    put("model", model)
    put(
        "messages",
        buildJsonArray {
            messages.forEach { message ->
                add(
                    buildJsonObject {
                        put("role", message.role)
                        put("content", message.content)
                    }
                )
            }
        },
    )
    put("temperature", temperature)
    if (useMaxCompletionTokens) put("max_completion_tokens", maxTokens.coerceAtLeast(1))
    else put("max_tokens", maxTokens.coerceAtLeast(1))
    if (includeReasoning && !reasoningEffort.isNullOrBlank()) {
        // Verified live against api.airaw.top: low / medium / high are accepted; response exposes reasoning_content.
        put("reasoning_effort", normalizeAiReasoning(reasoningEffort))
    }
    if (jsonMode && includeResponseFormat) {
        put("response_format", buildJsonObject { put("type", "json_object") })
    }
}

/** Maps HTTP errors from an OpenAI-compatible gateway to readable Russian messages. */
fun mapAiHttpError(code: Int, body: String, model: String): AiException {
    val detail = errorBodyMessage(body)?.takeIf { it.isNotBlank() }?.take(180)
    val lower = body.lowercase(Locale.ROOT)
    return when {
        code == 401 || code == 403 -> AiException(
            AiErrorKind.AUTH,
            "Неверный или просроченный API-ключ. Проверьте ключ в настройках ИИ.",
            code,
        )
        code == 404 && (lower.contains("model") || lower.contains("model_not_found")) -> AiException(
            AiErrorKind.MODEL_NOT_FOUND,
            "Модель «${normalizeAiModel(model)}» не найдена у провайдера. Проверьте название модели в настройках ИИ.",
            code,
        )
        code == 429 -> AiException(
            AiErrorKind.RATE_LIMIT,
            "Слишком много запросов к ИИ. Подождите немного и попробуйте снова.",
            code,
        )
        code in 500..599 -> AiException(
            AiErrorKind.SERVER,
            "Сервис ИИ временно недоступен (HTTP $code). Попробуйте ещё раз.",
            code,
        )
        code == 404 -> AiException(
            AiErrorKind.CONFIG,
            "Сервис ИИ вернул 404. Проверьте адрес API в настройках ИИ (обычно он заканчивается на /v1).",
            code,
        )
        else -> AiException(
            AiErrorKind.BAD_REQUEST,
            "ИИ отклонил запрос" + (detail?.let { ": $it" } ?: " (HTTP $code)") + ".",
            code,
        )
    }
}

/** Extracts a human-readable error message from an OpenAI-compatible error body. */
internal fun errorBodyMessage(body: String): String? {
    val root = AiJson.extractJsonObject(body) ?: return null
    val error = AiJson.objField(root, "error")
    if (error != null) {
        return AiJson.stringField(error, "message") ?: AiJson.stringField(error, "code")
    }
    return AiJson.stringField(root, "message") ?: AiJson.stringField(root, "detail")
}

fun mapAiNetworkError(t: Throwable): AiException = when (t) {
    is AiException -> t
    is SocketTimeoutException -> AiException(
        AiErrorKind.TIMEOUT,
        "ИИ не ответил вовремя. Проверьте интернет и попробуйте ещё раз.",
        cause = t,
    )
    is InterruptedIOException -> AiException(
        AiErrorKind.TIMEOUT,
        "ИИ не ответил вовремя. Проверьте интернет и попробуйте ещё раз.",
        cause = t,
    )
    is UnknownHostException, is ConnectException, is SSLException -> AiException(
        AiErrorKind.NETWORK,
        "Не удалось подключиться к сервису ИИ. Проверьте интернет и адрес API в настройках ИИ.",
        cause = t,
    )
    is IOException -> AiException(
        AiErrorKind.NETWORK,
        "Ошибка сети при обращении к ИИ. Проверьте подключение и попробуйте ещё раз.",
        cause = t,
    )
    else -> AiException(
        AiErrorKind.UNKNOWN,
        "Не удалось выполнить ИИ-поиск. Попробуйте ещё раз.",
        cause = t,
    )
}

fun friendlyAiMessage(t: Throwable): String = mapAiNetworkError(t).message
    ?: "Не удалось выполнить ИИ-поиск. Попробуйте ещё раз."

/** Parsing of OpenAI-compatible `/models` payloads (pure, unit-tested). */
object AiModels {
    fun parseIds(body: String): List<String> {
        val root = AiJson.extractJsonObject(body) ?: return emptyList()
        val data = root["data"] as? JsonArray ?: return emptyList()
        return data.mapNotNull { element ->
            (element as? JsonObject)?.let { AiJson.stringField(it, "id") }?.trim()?.takeIf { it.isNotEmpty() }
        }
    }
}

/**
 * OpenAI-compatible chat-completions client.
 *
 * - POST `{base}/chat/completions` with Bearer auth.
 * - Sends the verified `reasoning_effort` and `response_format: {type: json_object}`.
 * - Tolerates gateways that reject those optional fields: retries once without the offending parameter.
 * - Cancels the OkHttp call when the calling coroutine is cancelled.
 */
class AiClient(
    private val json: Json = Json { ignoreUnknownKeys = true; isLenient = true },
    private val client: OkHttpClient = AiHttpClients.llm(),
) {
    suspend fun chat(
        config: AiConfig,
        messages: List<AiChatMessage>,
        temperature: Double = 0.25,
        maxTokens: Int = 3000,
        jsonMode: Boolean = true,
        reasoningEffort: String? = config.normalizedReasoning,
        includeReasoning: Boolean = true,
    ): AiChatResult {
        val normalized = config.normalized()
        if (normalized.apiKey.isEmpty()) {
            throw AiException(
                AiErrorKind.CONFIG,
                "Не задан API-ключ для ИИ. Откройте настройки ИИ и укажите ключ.",
            )
        }
        val url = aiEndpoint(normalized.normalizedBaseUrl, "chat/completions")
        if (url.toHttpUrlOrNull() == null) {
            throw AiException(AiErrorKind.CONFIG, "Некорректный адрес API ИИ. Проверьте адрес в настройках ИИ.")
        }
        val started = System.nanoTime()
        var useReasoning = includeReasoning && !reasoningEffort.isNullOrBlank()
        var useResponseFormat = true
        var useMaxCompletionTokens = false
        var attempt = 0
        while (true) {
            attempt++
            val body = buildChatRequestBody(
                model = normalized.normalizedModel,
                messages = messages,
                temperature = temperature,
                maxTokens = maxTokens,
                reasoningEffort = reasoningEffort,
                jsonMode = jsonMode,
                includeReasoning = useReasoning,
                includeResponseFormat = useResponseFormat,
                useMaxCompletionTokens = useMaxCompletionTokens,
            )
            val request = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer ${normalized.normalizedApiKey}")
                .header("Accept", "application/json")
                .header("User-Agent", USER_AGENT)
                .post(body.toString().toRequestBody(JSON_MEDIA))
                .build()
            val response = try {
                client.awaitHttp(request)
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                throw mapAiNetworkError(t)
            }
            if (response.code in 200..299) {
                return parseChatResponse(response.body, normalized.normalizedModel, started)
            }
            if ((response.code == 400 || response.code == 422) && attempt <= 3) {
                val lower = response.body.lowercase(Locale.ROOT)
                var changed = false
                if (!useMaxCompletionTokens && lower.contains("max_tokens") &&
                    listOf("unsupported", "not supported", "unknown", "unrecognized", "unexpected", "invalid").any { it in lower }
                ) {
                    useMaxCompletionTokens = true
                    changed = true
                }
                if (useReasoning && (
                        lower.contains("reasoning_effort") || lower.contains("reasoning effort") ||
                            (lower.contains("reasoning") && listOf("unsupported", "not supported", "unknown", "unrecognized", "extra").any { it in lower })
                        )
                ) {
                    useReasoning = false
                    changed = true
                }
                if (jsonMode && useResponseFormat && (
                        lower.contains("response_format") || lower.contains("response format") ||
                            lower.contains("json_object") || lower.contains("json mode")
                        )
                ) {
                    useResponseFormat = false
                    changed = true
                }
                if (changed) continue
            }
            throw mapAiHttpError(response.code, response.body, normalized.normalizedModel)
        }
    }

    /**
     * "Проверить подключение": GET /models (fast, free), checks the configured model is listed and
     * falls back to a tiny chat completion if the provider has no /models endpoint.
     */
    suspend fun checkConnection(config: AiConfig): AiConnectionCheck {
        val normalized = config.normalized()
        if (normalized.apiKey.isEmpty()) {
            return AiConnectionCheck(false, "Не задан API-ключ. Введите ключ и повторите проверку.", 0L)
        }
        val started = System.nanoTime()
        return try {
            val url = aiEndpoint(normalized.normalizedBaseUrl, "models")
            if (url.toHttpUrlOrNull() == null) {
                return AiConnectionCheck(false, "Некорректный адрес API ИИ. Проверьте адрес в настройках ИИ.", elapsedMs(started))
            }
            val request = Request.Builder()
                .url(url)
                .get()
                .header("Authorization", "Bearer ${normalized.normalizedApiKey}")
                .header("Accept", "application/json")
                .header("User-Agent", USER_AGENT)
                .build()
            val response = withTimeoutOrNull(15_000L) { client.awaitHttp(request) }
                ?: return AiConnectionCheck(
                    false,
                    "Сервис ИИ не ответил вовремя. Проверьте интернет и адрес API.",
                    elapsedMs(started),
                )
            when {
                response.code in 200..299 -> {
                    val ids = AiModels.parseIds(response.body)
                    if (ids.isEmpty()) return tinyChatCheck(normalized, started)
                    val wanted = normalized.normalizedModel
                    val listed = ids.any { it.equals(wanted, ignoreCase = true) || it.startsWith("$wanted:", ignoreCase = true) }
                    if (listed) {
                        AiConnectionCheck(true, "Подключено · $wanted", elapsedMs(started), modelListed = true)
                    } else {
                        // Gateways may alias model ids; a tiny chat is the definitive check.
                        tinyChatCheck(normalized, started, fallbackMessage = "Ключ принят, но модель «$wanted» не найдена у провайдера (доступно моделей: ${ids.size}).")
                    }
                }
                response.code == 404 || response.code == 405 || response.code == 501 -> tinyChatCheck(normalized, started)
                else -> {
                    val error = mapAiHttpError(response.code, response.body, normalized.normalizedModel)
                    AiConnectionCheck(false, error.message ?: "Ошибка подключения", elapsedMs(started))
                }
            }
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            val error = mapAiNetworkError(t)
            AiConnectionCheck(false, error.message ?: "Ошибка подключения", elapsedMs(started))
        }
    }

    private suspend fun tinyChatCheck(
        config: AiConfig,
        started: Long,
        fallbackMessage: String? = null,
    ): AiConnectionCheck {
        return try {
            val result = withTimeoutOrNull(15_000L) {
                chat(
                    config = config,
                    messages = listOf(AiChatMessage("user", "ping")),
                    temperature = 0.0,
                    maxTokens = 64,
                    jsonMode = false,
                    reasoningEffort = null,
                    includeReasoning = false,
                )
            }
            if (result != null) {
                AiConnectionCheck(true, "Подключено · ${config.normalizedModel}", elapsedMs(started), modelListed = fallbackMessage == null)
            } else {
                AiConnectionCheck(false, "Сервис ИИ не ответил вовремя. Проверьте интернет и адрес API.", elapsedMs(started))
            }
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            val error = mapAiNetworkError(t)
            val message = when {
                error.kind == AiErrorKind.MODEL_NOT_FOUND || error.kind == AiErrorKind.AUTH ->
                    error.message ?: "Ошибка подключения"
                fallbackMessage != null -> fallbackMessage
                else -> error.message ?: "Ошибка подключения"
            }
            AiConnectionCheck(false, message, elapsedMs(started))
        }
    }

    private fun parseChatResponse(body: String, fallbackModel: String, started: Long): AiChatResult {
        val root = AiJson.extractJsonObject(body)
            ?: throw AiException(AiErrorKind.SERVER, "Сервис ИИ вернул некорректный ответ. Попробуйте ещё раз.")
        val choices = root["choices"] as? JsonArray
        val first = choices?.firstOrNull() as? JsonObject
        val message = first?.let { AiJson.objField(it, "message") }
        val content = message?.let { AiJson.stringField(it, "content") }.orEmpty()
        val reasoning = message?.let {
            AiJson.stringField(it, "reasoning_content") ?: AiJson.stringField(it, "reasoning")
        }
        val finish = first?.let { AiJson.stringField(it, "finish_reason") }
        if (content.isBlank()) {
            if (finish.equals("length", ignoreCase = true)) {
                throw AiException(
                    AiErrorKind.TRUNCATED,
                    "Ответ ИИ обрезан по лимиту токенов. Попробуйте выбрать меньшее размышление или повторить поиск.",
                )
            }
            throw AiException(AiErrorKind.EMPTY_RESPONSE, "ИИ вернул пустой ответ. Попробуйте ещё раз.")
        }
        val usageObj = AiJson.objField(root, "usage")
        val details = usageObj?.let { AiJson.objField(it, "completion_tokens_details") }
        val usage = AiUsage(
            promptTokens = usageObj?.let { AiJson.int(it, "prompt_tokens") } ?: 0,
            completionTokens = usageObj?.let { AiJson.int(it, "completion_tokens") } ?: 0,
            reasoningTokens = details?.let { AiJson.int(it, "reasoning_tokens") } ?: 0,
            totalTokens = usageObj?.let { AiJson.int(it, "total_tokens") } ?: 0,
        )
        return AiChatResult(
            content = content,
            reasoning = reasoning,
            model = AiJson.stringField(root, "model") ?: fallbackModel,
            usage = usage,
            latencyMs = elapsedMs(started),
            finishReason = finish,
        )
    }

    private fun elapsedMs(startedNanos: Long): Long =
        ((System.nanoTime() - startedNanos) / 1_000_000L).coerceAtLeast(0L)

    companion object {
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        const val USER_AGENT: String = "MangaLume/0.4 (Android; AI search)"
    }
}
