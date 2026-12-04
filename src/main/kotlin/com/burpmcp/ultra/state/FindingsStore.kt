package com.burpmcp.ultra.state

import com.burpmcp.ultra.bridge.PersistenceBridge
import kotlinx.serialization.json.*
import java.time.Instant

/**
 * Persistent store of security findings recorded by the AI agent or the
 * operator. Findings are surfaced in the Mission Control dashboard and can
 * be exported to Markdown for reports.
 *
 * Backed by Burp extension persistence, so findings survive extension and
 * project reloads.
 */
class FindingsStore(private val persistence: PersistenceBridge) {

    companion object {
        const val KEY = "_burpmcp_findings"

        private val SEVERITIES = listOf("critical", "high", "medium", "low", "info")
        private val STATUSES = listOf("todo", "confirmed", "false_positive", "retest")
    }

    private val lock = Any()
    private val items = mutableListOf<JsonObject>()
    private var counter = 0L

    init {
        try {
            val stored = persistence.get(KEY)
            if (stored["found"]?.jsonPrimitive?.booleanOrNull == true) {
                val raw = stored["value"]?.jsonPrimitive?.contentOrNull
                if (!raw.isNullOrBlank()) {
                    Json.parseToJsonElement(raw).jsonArray.forEach { el ->
                        if (el is JsonObject) items.add(el)
                    }
                    counter = items.mapNotNull {
                        it["id"]?.jsonPrimitive?.contentOrNull
                            ?.removePrefix("F-")?.toLongOrNull()
                    }.maxOrNull() ?: items.size.toLong()
                }
            }
        } catch (_: Exception) {
            // Corrupted persistence or first run -- start empty
        }
    }

    fun count(): Int = synchronized(lock) { items.size }

    fun query(status: String?, severity: String?): List<JsonObject> = synchronized(lock) {
        items.asReversed().filter { f ->
            (status == null || f.str("status").equals(status, ignoreCase = true)) &&
                (severity == null || f.str("severity").equals(severity, ignoreCase = true))
        }
    }

    fun get(id: String): JsonObject? = synchronized(lock) {
        items.find { it.str("id") == id }
    }

    fun add(
        title: String,
        severity: String?,
        status: String?,
        host: String?,
        url: String?,
        type: String?,
        evidence: String?,
        notes: String?,
        requestIndex: Int?
    ): JsonObject = synchronized(lock) {
        val now = Instant.now().toString()
        counter += 1
        val finding = buildJsonObject {
            put("id", "F-$counter")
            put("title", title)
            put("severity", normalize(severity, SEVERITIES, "info"))
            put("status", normalize(status, STATUSES, "todo"))
            if (host != null) put("host", host)
            if (url != null) put("url", url)
            if (type != null) put("type", type)
            if (evidence != null) put("evidence", evidence)
            if (notes != null) put("notes", notes)
            if (requestIndex != null) put("request_index", requestIndex)
            put("created_at", now)
            put("updated_at", now)
        }
        items.add(finding)
        persist()
        finding
    }

    fun update(id: String, fields: Map<String, JsonElement>): JsonObject? = synchronized(lock) {
        val idx = items.indexOfFirst { it.str("id") == id }
        if (idx < 0) return null

        val merged = items[idx].toMutableMap()
        listOf("title", "severity", "status", "host", "url", "type", "evidence", "notes").forEach { key ->
            val value = fields[key]
            if (value is JsonPrimitive && value.isString) merged[key] = value
        }
        (fields["request_index"] as? JsonPrimitive)?.intOrNull?.let {
            merged["request_index"] = JsonPrimitive(it)
        }
        merged["updated_at"] = JsonPrimitive(Instant.now().toString())

        val updated = JsonObject(merged)
        items[idx] = updated
        persist()
        updated
    }

    fun delete(id: String): Boolean = synchronized(lock) {
        val removed = items.removeAll { it.str("id") == id }
        if (removed) persist()
        removed
    }

    fun summary(): JsonObject = synchronized(lock) {
        buildJsonObject {
            put("total", items.size)
            put("open", items.count { it.str("status") == "todo" })
            put("by_severity", buildJsonObject {
                SEVERITIES.forEach { sev ->
                    put(sev, items.count { it.str("severity") == sev })
                }
            })
        }
    }

    fun exportMarkdown(): String = synchronized(lock) {
        val sb = StringBuilder()
        sb.appendLine("# 漏洞发现清单（ConductorMCP Mission Control）")
        sb.appendLine()
        sb.appendLine("- 导出时间：${Instant.now()}")
        sb.appendLine("- 共 ${items.size} 条")
        sb.appendLine()

        items.asReversed().forEach { f ->
            sb.appendLine("## [${f.str("severity").uppercase()}] ${f.str("title")}")
            sb.appendLine()
            sb.appendLine("- **ID**：${f.str("id")}　**状态**：${f.str("status")}")
            f.optStr("type")?.let { sb.appendLine("- **类型**：$it") }
            f.optStr("host")?.let { sb.appendLine("- **目标**：$it") }
            f.optStr("url")?.let { sb.appendLine("- **URL**：$it") }
            f["request_index"]?.jsonPrimitive?.intOrNull?.let {
                sb.appendLine("- **请求索引**：$it（proxy_history_item 可回取）")
            }
            f.optStr("evidence")?.let {
                sb.appendLine("- **证据**：")
                sb.appendLine()
                sb.appendLine("```text")
                sb.appendLine(it)
                sb.appendLine("```")
            }
            f.optStr("notes")?.let { sb.appendLine("- **备注**：$it") }
            sb.appendLine()
        }
        sb.toString()
    }

    private fun persist() {
        try {
            persistence.store(KEY, JsonArray(items).toString())
        } catch (_: Exception) {
            // Never let persistence failures break the tool call
        }
    }

    private fun normalize(value: String?, allowed: List<String>, fallback: String): String {
        if (value == null) return fallback
        val normalized = value.lowercase().replace(" ", "_")
        return if (allowed.contains(normalized)) normalized else fallback
    }

    private fun JsonObject.str(key: String): String =
        this[key]?.jsonPrimitive?.contentOrNull ?: ""

    private fun JsonObject.optStr(key: String): String? =
        this[key]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
}
