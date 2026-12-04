package com.burpmcp.ultra.tools.findings

import com.burpmcp.ultra.state.FindingsStore
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import kotlinx.serialization.json.*

/**
 * MCP tools for the Mission Control findings board.
 *
 * These tools let the AI agent record confirmed or suspected vulnerabilities so
 * the human operator sees them live in the dashboard (http://127.0.0.1:9878/),
 * review them, and export them to Markdown for reports. Findings are persisted
 * in Burp's extension data and survive reloads.
 */
object FindingsTools {

    fun register(server: Server, store: FindingsStore) {

        // ---------------------------------------------------------------
        // finding_add
        // ---------------------------------------------------------------
        server.addTool(
            name = "finding_add",
            description = "Record a security finding on the Mission Control dashboard (persisted). " +
                "Call this whenever you confirm OR strongly suspect a vulnerability, so the human operator " +
                "sees it live. Parameters: title (required); severity = critical|high|medium|low|info; " +
                "status = todo|confirmed|false_positive|retest (default todo); host; url; type (e.g. IDOR, SQLi); " +
                "evidence (raw request/response snippet proving it); notes; request_index (proxy history index, " +
                "see proxy_history) so the operator can jump to the exact traffic."
        ) { request ->
            try {
                val args = request.params.arguments ?: emptyMap()
                val title = args["title"]?.jsonPrimitive?.contentOrNull
                    ?: return@addTool CallToolResult(
                        content = listOf(TextContent("""{"error":"parameter 'title' is required"}""")),
                        isError = true
                    )

                val finding = store.add(
                    title = title,
                    severity = args["severity"]?.jsonPrimitive?.contentOrNull,
                    status = args["status"]?.jsonPrimitive?.contentOrNull,
                    host = args["host"]?.jsonPrimitive?.contentOrNull,
                    url = args["url"]?.jsonPrimitive?.contentOrNull,
                    type = args["type"]?.jsonPrimitive?.contentOrNull,
                    evidence = args["evidence"]?.jsonPrimitive?.contentOrNull,
                    notes = args["notes"]?.jsonPrimitive?.contentOrNull,
                    requestIndex = args["request_index"]?.jsonPrimitive?.intOrNull
                )
                CallToolResult(content = listOf(TextContent(finding.toString())))
            } catch (e: Exception) {
                CallToolResult(
                    content = listOf(TextContent("""{"error":"${e.message ?: "unknown"}"}""")),
                    isError = true
                )
            }
        }

        // ---------------------------------------------------------------
        // finding_list
        // ---------------------------------------------------------------
        server.addTool(
            name = "finding_list",
            description = "List findings recorded on the Mission Control dashboard. " +
                "Optional filters: status = todo|confirmed|false_positive|retest, severity = critical|high|medium|low|info. " +
                "Newest first."
        ) { request ->
            try {
                val args = request.params.arguments ?: emptyMap()
                val status = args["status"]?.jsonPrimitive?.contentOrNull
                val severity = args["severity"]?.jsonPrimitive?.contentOrNull
                val items = store.query(status, severity)
                CallToolResult(content = listOf(TextContent(buildJsonObject {
                    put("count", items.size)
                    put("summary", store.summary())
                    put("items", buildJsonArray { items.forEach { add(it) } })
                }.toString())))
            } catch (e: Exception) {
                CallToolResult(
                    content = listOf(TextContent("""{"error":"${e.message ?: "unknown"}"}""")),
                    isError = true
                )
            }
        }

        // ---------------------------------------------------------------
        // finding_update
        // ---------------------------------------------------------------
        server.addTool(
            name = "finding_update",
            description = "Update a finding by id (e.g. F-1). Any of: title, severity, status, host, url, type, " +
                "evidence, notes, request_index. Use status=confirmed when the operator verifies it, " +
                "status=false_positive when ruled out."
        ) { request ->
            try {
                val args = request.params.arguments ?: emptyMap()
                val id = args["id"]?.jsonPrimitive?.contentOrNull
                    ?: return@addTool CallToolResult(
                        content = listOf(TextContent("""{"error":"parameter 'id' is required"}""")),
                        isError = true
                    )

                val fields = args.filterKeys {
                    it in setOf("title", "severity", "status", "host", "url", "type", "evidence", "notes", "request_index")
                }
                val updated = store.update(id, fields)
                    ?: return@addTool CallToolResult(
                        content = listOf(TextContent("""{"error":"finding $id not found"}""")),
                        isError = true
                    )
                CallToolResult(content = listOf(TextContent(updated.toString())))
            } catch (e: Exception) {
                CallToolResult(
                    content = listOf(TextContent("""{"error":"${e.message ?: "unknown"}"}""")),
                    isError = true
                )
            }
        }

        // ---------------------------------------------------------------
        // finding_delete
        // ---------------------------------------------------------------
        server.addTool(
            name = "finding_delete",
            description = "Delete a finding by id (e.g. F-1)."
        ) { request ->
            try {
                val args = request.params.arguments ?: emptyMap()
                val id = args["id"]?.jsonPrimitive?.contentOrNull
                    ?: return@addTool CallToolResult(
                        content = listOf(TextContent("""{"error":"parameter 'id' is required"}""")),
                        isError = true
                    )
                val deleted = store.delete(id)
                CallToolResult(content = listOf(TextContent(buildJsonObject {
                    put("id", id)
                    put("deleted", deleted)
                }.toString())))
            } catch (e: Exception) {
                CallToolResult(
                    content = listOf(TextContent("""{"error":"${e.message ?: "unknown"}"}""")),
                    isError = true
                )
            }
        }

        // ---------------------------------------------------------------
        // finding_export
        // ---------------------------------------------------------------
        server.addTool(
            name = "finding_export",
            description = "Export all recorded findings as a Markdown document, ready to be adapted into a report."
        ) { _ ->
            try {
                CallToolResult(content = listOf(TextContent(store.exportMarkdown())))
            } catch (e: Exception) {
                CallToolResult(
                    content = listOf(TextContent("""{"error":"${e.message ?: "unknown"}"}""")),
                    isError = true
                )
            }
        }
    }
}
