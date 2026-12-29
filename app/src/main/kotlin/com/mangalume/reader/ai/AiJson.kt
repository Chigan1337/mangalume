package com.mangalume.reader.ai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull

/** Small, dependency-free helpers for tolerant extraction of JSON from LLM text. */
object AiJson {
    private val lenient = Json { isLenient = true; ignoreUnknownKeys = true }

    /**
     * Extracts the first valid JSON object from [raw]. Handles markdown code fences, prose around
     * the JSON and nested objects/strings with braces. Returns null when no object can be parsed.
     */
    fun extractJsonObject(raw: String): JsonObject? {
        if (raw.isBlank()) return null
        val text = raw.trim()
        parseObject(text)?.let { return it }
        var start = text.indexOf('{')
        var tries = 0
        while (start >= 0 && tries < 16) {
            val end = matchingBrace(text, start)
            if (end > start) {
                parseObject(text.substring(start, end + 1))?.let { return it }
            }
            start = text.indexOf('{', start + 1)
            tries++
        }
        return null
    }

    /** Index of the `}` matching the `{` at [start], tolerating escaped quotes inside strings. */
    fun matchingBrace(text: String, start: Int): Int {
        var depth = 0
        var inString = false
        var escaped = false
        var i = start
        while (i < text.length) {
            val ch = text[i]
            if (inString) {
                when {
                    escaped -> escaped = false
                    ch == '\\' -> escaped = true
                    ch == '"' -> inString = false
                }
            } else {
                when (ch) {
                    '"' -> inString = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) return i
                    }
                }
            }
            i++
        }
        return -1
    }

    fun stringField(obj: JsonObject, key: String): String? =
        (obj[key] as? JsonPrimitive)?.contentOrNull

    /** Reads an array of strings; JSON numbers/booleans are coerced to text, objects/null are ignored. */
    fun stringListField(obj: JsonObject, key: String): List<String> {
        val element = obj[key] ?: return emptyList()
        val array = element as? JsonArray ?: return emptyList()
        return array.mapNotNull { item ->
            (item as? JsonPrimitive)?.contentOrNull
        }
    }

    fun objField(obj: JsonObject, key: String): JsonObject? = obj[key] as? JsonObject

    fun arrayField(obj: JsonObject, key: String): JsonArray? = obj[key] as? JsonArray

    fun string(element: JsonElement?): String? = (element as? JsonPrimitive)?.contentOrNull

    fun string(obj: JsonObject, key: String): String? = string(obj[key])

    fun int(obj: JsonObject, key: String): Int? = (obj[key] as? JsonPrimitive)?.intOrNull

    fun double(obj: JsonObject, key: String): Double? = (obj[key] as? JsonPrimitive)?.doubleOrNull

    fun bool(obj: JsonObject, key: String): Boolean? = (obj[key] as? JsonPrimitive)?.booleanOrNull

    /** Collapses all whitespace (including newlines/nbsp) into single spaces and trims. */
    fun collapseWhitespace(raw: String?): String =
        raw.orEmpty().replace('\u00A0', ' ').replace(Regex("\\s+"), " ").trim()

    /** Truncates [text] to [max] characters, appending an ellipsis when shortened. */
    fun truncate(text: String, max: Int): String {
        if (max <= 0) return ""
        if (text.length <= max) return text
        if (max == 1) return "…"
        return text.take(max - 1).trimEnd() + "…"
    }

    fun parseJsonElement(raw: String): JsonElement? = try {
        lenient.parseToJsonElement(raw.trim())
    } catch (_: Throwable) {
        null
    }

    private fun parseObject(text: String): JsonObject? = parseJsonElement(text) as? JsonObject
}
