# -*- coding: utf-8 -*-
"""Mission Control patch: findings store, dashboard API/UI, new MCP tools."""
import io
import sys

SRC = "src/main/kotlin/com/burpmcp/ultra/"


def patch(path, pairs):
    s = io.open(path, encoding="utf-8").read()
    for old, new in pairs:
        n = s.count(old)
        if n != 1:
            print("[FAIL] %s: pattern count=%d :: %r" % (path, n, old[:90]))
            sys.exit(1)
        s = s.replace(old, new)
    io.open(path, "w", encoding="utf-8", newline="\n").write(s)
    print("[OK] %s (%d edits)" % (path, len(pairs)))


# ---------------------------------------------------------------------------
# 1) ProxyBridge: public getHistoryItem(index)
# ---------------------------------------------------------------------------
patch(SRC + "bridge/ProxyBridge.kt", [(
    """    /**
     * Serializes a [ProxyHttpRequestResponse] to a [JsonObject].
     */
    private fun serializeHistoryItem(""",
    """    /**
     * Returns a single proxy history item (by its stable index) with the full
     * request and response text. Used by the dashboard traffic browser and the
     * proxy_history_item MCP tool.
     */
    fun getHistoryItem(
        index: Int,
        includeRequest: Boolean = true,
        includeResponse: Boolean = true,
        maxResponseLength: Int? = null
    ): JsonObject {
        val history = api.proxy().history()
        val item = history.getOrNull(index)
            ?: return buildJsonObject { put("error", "History item with index $index not found") }
        return serializeHistoryItem(item, includeRequest, includeResponse, maxResponseLength, index)
    }

    /**
     * Serializes a [ProxyHttpRequestResponse] to a [JsonObject].
     */
    private fun serializeHistoryItem(""",
)])

# ---------------------------------------------------------------------------
# 2) ProxyTools: proxy_history_item tool
# ---------------------------------------------------------------------------
patch(SRC + "tools/proxy/ProxyTools.kt", [(
    """    // ---------------------------------------------------------------
    // Helper: serialize a ProxyRule to JSON
    // ---------------------------------------------------------------""",
    """    // ---------------------------------------------------------------
    // proxy_history_item
    // ---------------------------------------------------------------
    server.addTool(
        name = "proxy_history_item",
        description = "Fetch one proxy history entry by its index (as returned by proxy_history), " +
            "including the full request and response text. Use it to inspect a specific message " +
            "without paging through the whole history."
    ) { request ->
        try {
            val args = request.params.arguments ?: emptyMap()
            val index = args["index"]?.jsonPrimitive?.intOrNull
                ?: return@addTool CallToolResult(
                    content = listOf(TextContent(buildJsonObject {
                        put("error", "Parameter 'index' is required")
                    }.toString())),
                    isError = true
                )
            val includeRequest = args["include_request"]?.jsonPrimitive?.booleanOrNull ?: true
            val includeResponse = args["include_response"]?.jsonPrimitive?.booleanOrNull ?: true
            val maxResponseLength = args["max_response_length"]?.jsonPrimitive?.intOrNull
            val item = bridge.getHistoryItem(index, includeRequest, includeResponse, maxResponseLength)
            CallToolResult(content = listOf(TextContent(item.toString())))
        } catch (e: Exception) {
            CallToolResult(
                content = listOf(TextContent(buildJsonObject {
                    put("error", e.message ?: "Unknown error")
                }.toString())),
                isError = true
            )
        }
    }

    // ---------------------------------------------------------------
    // Helper: serialize a ProxyRule to JSON
    // ---------------------------------------------------------------""",
)])

# ---------------------------------------------------------------------------
# 3) BridgeFactory: findings store
# ---------------------------------------------------------------------------
patch(SRC + "bridge/BridgeFactory.kt", [
    (
        """import com.burpmcp.ultra.events.EventBus
import com.burpmcp.ultra.state.StateManager""",
        """import com.burpmcp.ultra.events.EventBus
import com.burpmcp.ultra.state.FindingsStore
import com.burpmcp.ultra.state.StateManager""",
    ),
    (
        """        val apiImport: ApiImportBridge,
        val passiveIntel: PassiveIntelBridge
    )""",
        """        val apiImport: ApiImportBridge,
        val passiveIntel: PassiveIntelBridge,
        val findings: FindingsStore
    )""",
    ),
    (
        """        ): Bridges {
            return Bridges(""",
        """        ): Bridges {
            val persistenceBridge = PersistenceBridge(api)
            return Bridges(""",
    ),
    (
        """                persistence = PersistenceBridge(api),""",
        """                persistence = persistenceBridge,""",
    ),
    (
        """                passiveIntel = PassiveIntelBridge(api)
            )""",
        """                passiveIntel = PassiveIntelBridge(api),
                findings = FindingsStore(persistenceBridge)
            )""",
    ),
])

# ---------------------------------------------------------------------------
# 4) ToolRegistry: register findings tools
# ---------------------------------------------------------------------------
patch(SRC + "transport/ToolRegistry.kt", [
    (
        """import com.burpmcp.ultra.tools.passiveintel.PassiveIntelTools""",
        """import com.burpmcp.ultra.tools.passiveintel.PassiveIntelTools
import com.burpmcp.ultra.tools.findings.FindingsTools""",
    ),
    (
        """        // Passive Intel tools: scan proxy history for leaked secrets, tokens, internal URLs, etc.
        PassiveIntelTools.register(server, bridges.passiveIntel)
    }""",
        """        // Passive Intel tools: scan proxy history for leaked secrets, tokens, internal URLs, etc.
        PassiveIntelTools.register(server, bridges.passiveIntel)

        // Findings tools: Mission Control findings board (persisted, dashboard-visible)
        FindingsTools.register(server, bridges.findings)
    }""",
    ),
])

# ---------------------------------------------------------------------------
# 5) DashboardServer: CORS, stats, mission-control API, resource-driven HTML
# ---------------------------------------------------------------------------
patch(SRC + "transport/DashboardServer.kt", [
    (
        """import io.ktor.server.response.*
import io.ktor.server.routing.*""",
        """import io.ktor.server.request.receiveText
import io.ktor.server.response.*
import io.ktor.server.routing.*""",
    ),
    (
        """                        allowMethod(HttpMethod.Get)
                        allowNonSimpleContentTypes = true""",
        """                        allowMethod(HttpMethod.Get)
                        allowMethod(HttpMethod.Post)
                        allowMethod(HttpMethod.Delete)
                        allowMethod(HttpMethod.Patch)
                        allowNonSimpleContentTypes = true""",
    ),
    (
        """                                    put("collaborator_clients", stateManager.collaboratorClients.size)
                                }.toString(), ContentType.Application.Json)""",
        """                                    put("collaborator_clients", stateManager.collaboratorClients.size)
                                    put("findings_count", bridges.findings.count())
                                    put("findings_summary", bridges.findings.summary())
                                }.toString(), ContentType.Application.Json)""",
    ),
    (
        """                        route("/api") {""",
        """                        route("/api") {
                            // -------------------------------------------------------
                            // Mission Control API (AI-assisted pentest workflow)
                            // -------------------------------------------------------

                            get("/connect") {
                                call.respondText(buildJsonObject {
                                    put("dashboard", "http://127.0.0.1:$port/")
                                    put("sse", "http://127.0.0.1:9876/")
                                    put("streamable_http", "http://127.0.0.1:9877/")
                                }.toString(), ContentType.Application.Json)
                            }

                            get("/findings") {
                                val status = call.parameters["status"]
                                val severity = call.parameters["severity"]
                                val items = bridges.findings.query(status, severity)
                                call.respondText(buildJsonObject {
                                    put("count", items.size)
                                    put("summary", bridges.findings.summary())
                                    put("items", buildJsonArray { items.forEach { add(it) } })
                                }.toString(), ContentType.Application.Json)
                            }

                            get("/findings/export") {
                                call.respondText(
                                    bridges.findings.exportMarkdown(),
                                    ContentType.Text.Plain
                                )
                            }

                            post("/findings") {
                                val body = try {
                                    Json.parseToJsonElement(call.receiveText()).jsonObject
                                } catch (_: Exception) {
                                    JsonObject(emptyMap())
                                }
                                val title = body["title"]?.jsonPrimitive?.contentOrNull
                                if (title.isNullOrBlank()) {
                                    call.respondText(
                                        \"\"\"{"error":"title is required"}\"\"\",
                                        ContentType.Application.Json
                                    )
                                } else {
                                    val created = bridges.findings.add(
                                        title = title,
                                        severity = body["severity"]?.jsonPrimitive?.contentOrNull,
                                        status = body["status"]?.jsonPrimitive?.contentOrNull,
                                        host = body["host"]?.jsonPrimitive?.contentOrNull,
                                        url = body["url"]?.jsonPrimitive?.contentOrNull,
                                        type = body["type"]?.jsonPrimitive?.contentOrNull,
                                        evidence = body["evidence"]?.jsonPrimitive?.contentOrNull,
                                        notes = body["notes"]?.jsonPrimitive?.contentOrNull,
                                        requestIndex = body["request_index"]?.jsonPrimitive?.intOrNull
                                    )
                                    call.respondText(created.toString(), ContentType.Application.Json)
                                }
                            }

                            patch("/findings/{id}") {
                                val id = call.parameters["id"] ?: ""
                                val body = try {
                                    Json.parseToJsonElement(call.receiveText()).jsonObject
                                } catch (_: Exception) {
                                    JsonObject(emptyMap())
                                }
                                val updated = bridges.findings.update(id, body)
                                if (updated == null) {
                                    call.respondText(
                                        \"\"\"{"error":"finding not found"}\"\"\",
                                        ContentType.Application.Json
                                    )
                                } else {
                                    call.respondText(updated.toString(), ContentType.Application.Json)
                                }
                            }

                            delete("/findings/{id}") {
                                val id = call.parameters["id"] ?: ""
                                call.respondText(buildJsonObject {
                                    put("id", id)
                                    put("deleted", bridges.findings.delete(id))
                                }.toString(), ContentType.Application.Json)
                            }

                            get("/proxy") {
                                val start = call.parameters["start"]?.toIntOrNull() ?: 0
                                val count = call.parameters["count"]?.toIntOrNull() ?: 50
                                val host = call.parameters["host"]
                                val method = call.parameters["method"]
                                val status = call.parameters["status"]?.toIntOrNull()
                                val search = call.parameters["search"]
                                val result = if (!search.isNullOrBlank()) {
                                    bridges.proxy.searchHistory(search, "both", false, 500, false)
                                } else {
                                    bridges.proxy.getHistory(start, count, host, method, status, null, false)
                                }
                                call.respondText(result.toString(), ContentType.Application.Json)
                            }

                            get("/proxy/item") {
                                val index = call.parameters["index"]?.toIntOrNull() ?: -1
                                val maxLen = call.parameters["max_response_length"]?.toIntOrNull() ?: 400000
                                call.respondText(
                                    bridges.proxy.getHistoryItem(index, true, true, maxLen).toString(),
                                    ContentType.Application.Json
                                )
                            }

                            post("/proxy/repeater") {
                                val index = call.parameters["index"]?.toIntOrNull() ?: -1
                                val tab = call.parameters["tab"] ?: "MCP-Dashboard"
                                val item = bridges.proxy.getHistoryItem(index, true, false)
                                val host = item["host"]?.jsonPrimitive?.contentOrNull
                                val port = item["port"]?.jsonPrimitive?.intOrNull ?: 443
                                val secure = item["secure"]?.jsonPrimitive?.booleanOrNull ?: true
                                val raw = item["request"]?.jsonPrimitive?.contentOrNull
                                if (host == null || raw == null) {
                                    call.respondText(
                                        \"\"\"{"error":"history item not found"}\"\"\",
                                        ContentType.Application.Json
                                    )
                                } else {
                                    call.respondText(
                                        bridges.repeater.sendToRepeater(raw, host, port, secure, tab).toString(),
                                        ContentType.Application.Json
                                    )
                                }
                            }""",
    ),
    (
        """    private fun getDashboardHtml(): String {
        return DASHBOARD_HTML
    }""",
        """    private fun getDashboardHtml(): String {
        // Prefer the packaged resource so the UI can be edited without touching
        // a giant Kotlin string literal; fall back to the embedded page.
        return try {
            val stream = DashboardServer::class.java.classLoader
                ?.getResourceAsStream("burpmcp/dashboard.html")
                ?: Thread.currentThread().contextClassLoader
                    ?.getResourceAsStream("burpmcp/dashboard.html")
            stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: DASHBOARD_HTML
        } catch (_: Exception) {
            DASHBOARD_HTML
        }
    }""",
    ),
])

print("MISSION CONTROL PATCHES APPLIED")
