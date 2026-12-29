package com.mangalume.reader.ai

import android.content.SharedPreferences
import com.mangalume.reader.BuildConfig
import java.util.Locale
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/** Compile-time defaults (populated from local.properties by app/build.gradle.kts). */
data class AiDefaults(
    val baseUrl: String = BUILTIN_BASE_URL,
    val apiKey: String = "",
    val model: String = BUILTIN_MODEL,
    val reasoningEffort: String = BUILTIN_REASONING,
) {
    companion object {
        const val BUILTIN_BASE_URL: String = "https://api.airaw.top/v1"
        const val BUILTIN_MODEL: String = "deepseek-v4.1-flash"
        const val BUILTIN_REASONING: String = "high"

        /**
         * Defaults baked into BuildConfig. The API key is never hardcoded in source:
         * it comes from the gitignored local.properties (`mangalume.ai.key`) or is empty.
         */
        fun fromBuildConfig(): AiDefaults = AiDefaults(
            baseUrl = BuildConfig.AI_API_BASE.ifBlank { BUILTIN_BASE_URL },
            apiKey = BuildConfig.AI_API_KEY,
            model = BuildConfig.AI_MODEL.ifBlank { BUILTIN_MODEL },
            reasoningEffort = BuildConfig.AI_REASONING.ifBlank { BUILTIN_REASONING },
        )
    }
}

/** User-selectable reasoning effort; the gateway accepts low / medium / high (verified live). */
enum class AiReasoning(val apiValue: String, val label: String, val subtitle: String) {
    LOW("low", "Низкое", "Быстрее, меньше размышлений"),
    MEDIUM("medium", "Среднее", "Баланс скорости и качества"),
    HIGH("high", "Высокое", "Глубокий разбор запроса (рекомендуется)");

    companion object {
        fun fromApi(raw: String?): AiReasoning {
            val value = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
            return when (value) {
                "minimal", "low", "низкое", "низкий" -> LOW
                "medium", "среднее", "средний" -> MEDIUM
                "high", "высокое", "высокий" -> HIGH
                else -> HIGH
            }
        }
    }
}

/** Effective AI search configuration (prefs override BuildConfig defaults). */
data class AiConfig(
    val baseUrl: String = AiDefaults.BUILTIN_BASE_URL,
    val apiKey: String = "",
    val model: String = AiDefaults.BUILTIN_MODEL,
    val reasoningEffort: String = AiDefaults.BUILTIN_REASONING,
    val webSearchEnabled: Boolean = true,
) {
    val normalizedBaseUrl: String get() = normalizeAiBaseUrl(baseUrl)
    val normalizedModel: String get() = normalizeAiModel(model)
    val normalizedReasoning: String get() = AiReasoning.fromApi(reasoningEffort).apiValue
    val normalizedApiKey: String get() = apiKey.trim()
    val isConfigured: Boolean get() = normalizedApiKey.isNotEmpty()

    fun normalized(): AiConfig = copy(
        baseUrl = normalizedBaseUrl,
        apiKey = normalizedApiKey,
        model = normalizedModel,
        reasoningEffort = normalizedReasoning,
    )

    companion object {
        fun fromDefaults(defaults: AiDefaults, webSearchEnabled: Boolean = true): AiConfig = AiConfig(
            baseUrl = normalizeAiBaseUrl(defaults.baseUrl),
            apiKey = defaults.apiKey.trim(),
            model = normalizeAiModel(defaults.model),
            reasoningEffort = AiReasoning.fromApi(defaults.reasoningEffort).apiValue,
            webSearchEnabled = webSearchEnabled,
        )
    }
}

/** Trims and normalizes an OpenAI-compatible base URL. Accepts a full chat-completions URL too. */
fun normalizeAiBaseUrl(raw: String): String {
    var value = raw.trim().trimEnd('/')
    if (value.isEmpty()) return AiDefaults.BUILTIN_BASE_URL
    if (!value.startsWith("http://", ignoreCase = true) && !value.startsWith("https://", ignoreCase = true)) {
        value = "https://$value"
    }
    if (value.endsWith("/chat/completions", ignoreCase = true)) {
        value = value.dropLast("/chat/completions".length).trimEnd('/')
    }
    return value.ifEmpty { AiDefaults.BUILTIN_BASE_URL }
}

fun normalizeAiModel(raw: String?): String =
    raw?.trim().orEmpty().ifEmpty { AiDefaults.BUILTIN_MODEL }

fun normalizeAiReasoning(raw: String?): String = AiReasoning.fromApi(raw).apiValue

/** Builds an endpoint URL under the provider base, e.g. `https://host/v1` + `models`. */
fun aiEndpoint(baseUrl: String, path: String): String =
    normalizeAiBaseUrl(baseUrl).trimEnd('/') + "/" + path.trimStart('/')

/** Masked API key for status hints; never exposes more than the last 4 characters. */
fun maskAiKey(key: String): String {
    val clean = key.trim()
    if (clean.isEmpty()) return "не задан"
    return if (clean.length <= 8) "••••••••" else "••••••••" + clean.takeLast(4)
}

/** SharedPreferences persistence for AI configuration, web toggle, history and plan cache. */
object AiConfigStore {
    const val KEY_BASE = "ai_base_url"
    const val KEY_API_KEY = "ai_api_key"
    const val KEY_MODEL = "ai_model"
    const val KEY_REASONING = "ai_reasoning"
    const val KEY_WEB_SEARCH = "ai_web_search_enabled"
    const val KEY_HISTORY = "ai_history_v1"
    const val KEY_PLAN_CACHE = "ai_plan_cache_v1"

    const val HISTORY_LIMIT = 10
    const val HISTORY_QUERY_MAX = 240
    const val PLAN_CACHE_LIMIT = 40

    private val storeJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun load(prefs: SharedPreferences, defaults: AiDefaults = AiDefaults.fromBuildConfig()): AiConfig {
        val base = readString(prefs, KEY_BASE)?.trim().orEmpty().ifEmpty { defaults.baseUrl }
        val key = readString(prefs, KEY_API_KEY)?.trim().orEmpty().ifEmpty { defaults.apiKey.trim() }
        val model = readString(prefs, KEY_MODEL)?.trim().orEmpty().ifEmpty { defaults.model }
        val reasoning = readString(prefs, KEY_REASONING)?.trim().orEmpty().ifEmpty { defaults.reasoningEffort }
        val web = runCatching { prefs.getBoolean(KEY_WEB_SEARCH, true) }.getOrDefault(true)
        return AiConfig(
            baseUrl = normalizeAiBaseUrl(base),
            apiKey = key,
            model = normalizeAiModel(model),
            reasoningEffort = normalizeAiReasoning(reasoning),
            webSearchEnabled = web,
        )
    }

    /**
     * Persists only values that differ from the effective defaults; blank or default values are
     * removed so an empty preference means "use BuildConfig defaults".
     */
    fun save(prefs: SharedPreferences, config: AiConfig, defaults: AiDefaults = AiDefaults.fromBuildConfig()) {
        val normalized = config.normalized()
        val defaultsConfig = AiConfig.fromDefaults(defaults)
        val editor = prefs.edit()
        putOrRemove(editor, KEY_BASE, normalized.baseUrl, defaultsConfig.normalizedBaseUrl)
        putOrRemove(editor, KEY_API_KEY, normalized.apiKey, defaultsConfig.normalizedApiKey)
        putOrRemove(editor, KEY_MODEL, normalized.model, defaultsConfig.normalizedModel)
        putOrRemove(editor, KEY_REASONING, normalized.reasoningEffort, defaultsConfig.normalizedReasoning)
        editor.putBoolean(KEY_WEB_SEARCH, normalized.webSearchEnabled)
        editor.apply()
    }

    /** Removes every AI preference (including web toggle and history); config returns to defaults. */
    fun reset(prefs: SharedPreferences) {
        prefs.edit()
            .remove(KEY_BASE)
            .remove(KEY_API_KEY)
            .remove(KEY_MODEL)
            .remove(KEY_REASONING)
            .remove(KEY_WEB_SEARCH)
            .apply()
    }

    fun clearAll(prefs: SharedPreferences) {
        reset(prefs)
        prefs.edit().remove(KEY_HISTORY).remove(KEY_PLAN_CACHE).apply()
    }

    // ------------------------------------------------------------------ history

    fun cleanHistoryQuery(raw: String): String =
        raw.trim().replace(Regex("\\s+"), " ").take(HISTORY_QUERY_MAX)

    fun loadHistory(prefs: SharedPreferences): List<String> {
        val raw = readString(prefs, KEY_HISTORY) ?: return emptyList()
        val decoded = runCatching {
            storeJson.decodeFromString(ListSerializer(String.serializer()), raw)
        }.getOrNull() ?: return emptyList()
        return decoded.map { cleanHistoryQuery(it) }.filter { it.isNotEmpty() }.distinctBy { it.lowercase(Locale.ROOT) }
            .take(HISTORY_LIMIT)
    }

    fun recordHistory(prefs: SharedPreferences, rawQuery: String, limit: Int = HISTORY_LIMIT): List<String> {
        val clean = cleanHistoryQuery(rawQuery)
        if (clean.isEmpty()) return loadHistory(prefs)
        val caps = limit.coerceIn(1, HISTORY_LIMIT)
        val current = loadHistory(prefs)
        val updated = (listOf(clean) + current.filterNot { it.equals(clean, ignoreCase = true) }).take(caps)
        prefs.edit().putString(KEY_HISTORY, storeJson.encodeToString(ListSerializer(String.serializer()), updated)).apply()
        return updated
    }

    fun clearHistory(prefs: SharedPreferences): List<String> {
        prefs.edit().remove(KEY_HISTORY).apply()
        return emptyList()
    }

    fun saveHistory(prefs: SharedPreferences, items: List<String>) {
        val clean = items.map { cleanHistoryQuery(it) }.filter { it.isNotEmpty() }
            .distinctBy { it.lowercase(Locale.ROOT) }.take(HISTORY_LIMIT)
        if (clean.isEmpty()) prefs.edit().remove(KEY_HISTORY).apply()
        else prefs.edit().putString(KEY_HISTORY, storeJson.encodeToString(ListSerializer(String.serializer()), clean)).apply()
    }

    private fun putOrRemove(editor: SharedPreferences.Editor, key: String, value: String, defaultValue: String) {
        if (value.isBlank() || value.equals(defaultValue, ignoreCase = false)) editor.remove(key) else editor.putString(key, value)
    }

    private fun readString(prefs: SharedPreferences, key: String): String? =
        runCatching { prefs.getString(key, null) }.getOrNull()
}
