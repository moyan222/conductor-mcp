package com.burpmcp.ultra.bridge

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Pretty-printer for mini-app bridge results.
 *
 * Network drains get a human-readable block layout:
 *
 *   #1  [200] GET https://host/path
 *       requestId: ...
 *       postData:
 *         { ...indented JSON... }
 *
 * Everything else is re-serialized with 2-space indentation.
 */
object MiniAppFormat {
    private const val MAX_CHARS = 20000
    private const val MAX_FIELD = 2000

    fun pretty(raw: String): String {
        val element = try {
            Json.parseToJsonElement(raw)
        } catch (_: Exception) {
            return truncate(raw, MAX_CHARS)
        }
        return when {
            element is JsonArray && looksLikeNetwork(element) -> prettyNetwork(element)
            else -> prettyGeneric(element)
        }
    }

    private fun looksLikeNetwork(arr: JsonArray): Boolean {
        val objs = arr.filterIsInstance<JsonObject>()
        if (objs.isEmpty()) return false
        val hits = objs.count { it.containsKey("url") && it.containsKey("method") }
        return hits * 2 >= objs.size
    }

    private fun prettyNetwork(arr: JsonArray): String {
        val sb = StringBuilder()
        arr.forEachIndexed { index, el ->
            val o = el as? JsonObject ?: return@forEachIndexed
            val status = o["status"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.contentOrNull ?: "-"
            val method = o["method"]?.jsonPrimitive?.contentOrNull ?: "?"
            val url = o["url"]?.jsonPrimitive?.contentOrNull ?: ""
            sb.append('#').append(index + 1).append("  [").append(status).append("] ")
                .append(method).append(' ').append(url).append('\n')

            o["requestId"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let {
                sb.append("    requestId: ").append(it).append('\n')
            }
            o["type"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let {
                sb.append("    type: ").append(it).append('\n')
            }
            o["mimeType"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let {
                sb.append("    mimeType: ").append(it).append('\n')
            }
            o["postData"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let {
                sb.append("    postData:\n")
                sb.append(indent(prettyOrRaw(it), "      ")).append('\n')
            }
            o["failed"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let {
                sb.append("    failed: ").append(it).append('\n')
            }
            sb.append('\n')
        }
        return truncate(sb.toString().trimEnd(), MAX_CHARS)
    }

    private fun prettyGeneric(element: JsonElement): String {
        val text = try {
            val json = Json { prettyPrint = true }
            json.encodeToString(JsonElement.serializer(), element)
        } catch (_: Exception) {
            element.toString()
        }
        return truncate(text, MAX_CHARS)
    }

    private fun prettyOrRaw(text: String): String {
        val trimmed = text.trim()
        if (!(trimmed.startsWith("{") || trimmed.startsWith("["))) return truncate(text, MAX_FIELD)
        return try {
            val json = Json { prettyPrint = true }
            truncate(json.encodeToString(JsonElement.serializer(), Json.parseToJsonElement(trimmed)), MAX_FIELD)
        } catch (_: Exception) {
            truncate(text, MAX_FIELD)
        }
    }

    private fun indent(text: String, prefix: String): String =
        text.lines().joinToString("\n") { prefix + it }

    private fun truncate(text: String, max: Int): String =
        if (text.length <= max) text else text.take(max) + "\n… (共 ${text.length} 字符，已截断)"
}
