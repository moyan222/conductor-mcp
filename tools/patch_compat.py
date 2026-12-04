# -*- coding: utf-8 -*-
"""Patch BurpMCP-Ultra v2.0.1 sources to compile against the Burp 2025.1 API."""
import io
import sys

BASE = "src/main/kotlin/com/burpmcp/ultra/bridge/"


def patch(path, pairs):
    s = io.open(path, encoding="utf-8").read()
    for old, new in pairs:
        n = s.count(old)
        if n != 1:
            print("[FAIL] %s: pattern count=%d :: %r" % (path, n, old[:80]))
            sys.exit(1)
        s = s.replace(old, new)
    io.open(path, "w", encoding="utf-8", newline="\n").write(s)
    print("[OK] %s patched (%d edits)" % (path, len(pairs)))


# ---------------- AiBridge.kt : full rewrite (reflection, graceful degrade) ----------------
ai = r'''package com.burpmcp.ultra.bridge

import burp.api.montoya.MontoyaApi
import kotlinx.serialization.json.*

/**
 * Bridge wrapping the Montoya AI API (Burp Suite Professional, 2025.2+).
 *
 * This build is compiled against Burp 2025.1, whose Montoya API has no `ai()`
 * accessor, so the AI surface is reached reflectively: on newer Burp builds the
 * tools keep working, on 2025.1 they return "not available" instead of crashing.
 */
class AiBridge(private val api: MontoyaApi) {

    private fun aiApi(): Any? {
        return try {
            Class.forName("burp.api.montoya.MontoyaApi")
                .getMethod("ai")
                .invoke(api)
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Checks whether the Montoya AI feature is enabled in the running
     * Burp Suite instance.
     */
    fun isEnabled(): JsonObject {
        val ai = aiApi() ?: return buildJsonObject {
            put("enabled", false)
            put("available", false)
            put("reason", "AI API is not available in this Burp version (requires Burp 2025.2+)")
        }
        return try {
            val enabled = Class.forName("burp.api.montoya.ai.Ai")
                .getMethod("isEnabled")
                .invoke(ai) as Boolean
            buildJsonObject {
                put("enabled", enabled)
                put("available", true)
            }
        } catch (e: Exception) {
            buildJsonObject {
                put("enabled", false)
                put("available", false)
                put("reason", "Failed to check AI status: ${e.message}")
            }
        }
    }

    /**
     * Sends a prompt to Burp Suite's AI and returns the response.
     */
    fun prompt(messages: List<String>, context: String?): JsonObject {
        val ai = aiApi() ?: return buildJsonObject {
            put("error", "AI API is not available in this Burp version (requires Burp 2025.2+)")
            put("available", false)
        }
        return try {
            val enabled = Class.forName("burp.api.montoya.ai.Ai")
                .getMethod("isEnabled")
                .invoke(ai) as Boolean
            if (!enabled) {
                return buildJsonObject {
                    put("error", "AI is not enabled in Burp Suite. Enable it in Settings > AI.")
                    put("enabled", false)
                }
            }

            val fullPrompt = if (context != null) {
                "Context: $context\n\n${messages.joinToString("\n")}"
            } else {
                messages.joinToString("\n")
            }

            val promptBuilder = ai.javaClass.getMethod("prompt").invoke(ai)
            val response = try {
                promptBuilder.javaClass
                    .getMethod("execute", Array<String>::class.java)
                    .invoke(promptBuilder, messages.toTypedArray())
            } catch (_: NoSuchMethodException) {
                promptBuilder.javaClass
                    .getMethod("execute", String::class.java)
                    .invoke(promptBuilder, fullPrompt)
            }
            val content = response.javaClass.getMethod("content").invoke(response).toString()

            buildJsonObject {
                put("response", content)
                put("message_count", messages.size)
                put("has_context", context != null)
            }
        } catch (e: Exception) {
            buildJsonObject {
                put("error", "AI prompt failed: ${e.message}")
            }
        }
    }
}
'''
io.open(BASE + "AiBridge.kt", "w", encoding="utf-8", newline="\n").write(ai)
print("[OK] AiBridge.kt rewritten")

# ---------------- BambdaBridge.kt : full rewrite (reflection, graceful degrade) ----------------
bambda = r'''package com.burpmcp.ultra.bridge

import burp.api.montoya.MontoyaApi
import kotlinx.serialization.json.*

/**
 * Bridge wrapping the Montoya Bambda API (Burp 2025.4+).
 *
 * Resolved reflectively because this build targets the Burp 2025.1 API, which
 * predates the Bambda API.
 */
class BambdaBridge(private val api: MontoyaApi) {

    /**
     * Imports a Bambda script into Burp Suite.
     *
     * @param script The Bambda script content (Java lambda expression).
     * @return JSON object confirming the import or reporting an error.
     */
    fun importBambda(script: String): JsonObject {
        val bambda = try {
            Class.forName("burp.api.montoya.MontoyaApi")
                .getMethod("bambda")
                .invoke(api)
        } catch (_: Throwable) {
            null
        } ?: return buildJsonObject {
            put("error", "Bambda API is not available in this Burp version (requires Burp 2025.4+)")
            put("available", false)
        }

        return try {
            Class.forName("burp.api.montoya.bambda.Bambda")
                .getMethod("importBambda", String::class.java)
                .invoke(bambda, script)
            buildJsonObject {
                put("status", "imported")
                put("script_length", script.length)
            }
        } catch (e: Exception) {
            buildJsonObject {
                put("error", "Failed to import Bambda: ${e.message}")
                put("script_length", script.length)
            }
        }
    }
}
'''
io.open(BASE + "BambdaBridge.kt", "w", encoding="utf-8", newline="\n").write(bambda)
print("[OK] BambdaBridge.kt rewritten")

# ---------------- OrganizerBridge.kt : reflective items(), graceful degrade ----------------
patch(BASE + "OrganizerBridge.kt", [
    (
        "import burp.api.montoya.http.message.HttpRequestResponse\n",
        "import burp.api.montoya.http.message.HttpRequestResponse\n"
        "import burp.api.montoya.proxy.ProxyHttpRequestResponse\n",
    ),
    (
        """    fun getItems(urlPrefix: String?, maxResults: Int): JsonObject {
        val allItems = api.organizer().items()
""",
        """    fun getItems(urlPrefix: String?, maxResults: Int): JsonObject {
        // Organizer listing (Organizer.items()) only exists in Burp 2025.7+; this
        // build targets the 2025.1 API, so resolve it reflectively and degrade
        // gracefully instead of failing with NoSuchMethodError.
        val allItems: List<ProxyHttpRequestResponse> = try {
            val items = Class.forName("burp.api.montoya.organizer.Organizer")
                .getMethod("items")
                .invoke(api.organizer())
            (items as? List<*>)?.filterIsInstance<ProxyHttpRequestResponse>() ?: emptyList()
        } catch (_: Throwable) {
            return buildJsonObject {
                put("supported", false)
                put(
                    "note",
                    "Organizer listing requires Burp 2025.7+. This Burp version can still " +
                        "send items to the Organizer, but cannot list them via MCP."
                )
                put("total_items", 0)
                put("filtered_items", 0)
                put("returned_items", 0)
                putJsonArray("items") {}
            }
        }
""",
    ),
])

# ---------------- ProjectBridge.kt : reflective project.id() ----------------
patch(BASE + "ProjectBridge.kt", [
    (
        """            buildJsonObject {
                put("name", project.name())
                put("id", project.id())
            }
""",
        """            buildJsonObject {
                put("name", project.name())
                // Project.id() only exists in Burp 2025.2+; resolve reflectively.
                val projectId: Any? = try {
                    Class.forName("burp.api.montoya.project.Project")
                        .getMethod("id")
                        .invoke(project)
                } catch (_: Throwable) {
                    null
                }
                put("id", projectId?.toString() ?: "")
            }
""",
    ),
])

# ---------------- ProxyBridge.kt ----------------
patch(BASE + "ProxyBridge.kt", [
    (
        """        val allItems = api.proxy().history(filter)
        val totalFiltered = allItems.size
        val slice = allItems.drop(startIndex).take(count)
""",
        """        // Burp 2025.1 has no ProxyHttpRequestResponse.id(), so the item id is its
        // stable position within the full proxy history (history is append-only).
        val allItems = api.proxy().history().withIndex().filter { (_, item) -> filter.matches(item) }
        val totalFiltered = allItems.size
        val slice = allItems.drop(startIndex).take(count)
""",
    ),
    (
        """                slice.forEach { item ->
                    add(serializeHistoryItem(item, includeRequest, includeResponse, maxResponseLength))
                }
""",
        """                slice.forEach { (id, item) ->
                    add(serializeHistoryItem(item, includeRequest, includeResponse, maxResponseLength, id))
                }
""",
    ),
    (
        """        val matches = api.proxy().history(filter)
        val limited = matches.take(maxResults)
""",
        """        val matches = api.proxy().history().withIndex().filter { (_, item) -> filter.matches(item) }
        val limited = matches.take(maxResults)
""",
    ),
    (
        """                limited.forEach { item ->
                    add(serializeHistoryItem(item, includeRequest, includeResponse, maxResponseLength))
                }
""",
        """                limited.forEach { (id, item) ->
                    add(serializeHistoryItem(item, includeRequest, includeResponse, maxResponseLength, id))
                }
""",
    ),
    (
        """        val allItems = api.proxy().webSocketHistory(filter)
""",
        """        val allItems = api.proxy().webSocketHistory().withIndex().filter { (_, item) -> filter.matches(item) }
""",
    ),
    (
        """                slice.forEach { item -> add(serializeWebSocketItem(item)) }
""",
        """                slice.forEach { (id, item) -> add(serializeWebSocketItem(item, id)) }
""",
    ),
    (
        """        val matches = api.proxy().webSocketHistory(filter)
        val limited = matches.take(maxResults)
""",
        """        val matches = api.proxy().webSocketHistory().withIndex().filter { (_, item) -> filter.matches(item) }
        val limited = matches.take(maxResults)
""",
    ),
    (
        """                limited.forEach { item -> add(serializeWebSocketItem(item)) }
""",
        """                limited.forEach { (id, item) -> add(serializeWebSocketItem(item, id)) }
""",
    ),
    (
        """        val history = api.proxy().history()
        val item = history.find { it.id() == index }
            ?: return buildJsonObject {
                put("error", "History item with id $index not found")
            }
""",
        """        val history = api.proxy().history()
        val item = history.getOrNull(index)
            ?: return buildJsonObject {
                put("error", "History item with index $index not found")
            }
""",
    ),
    (
        """    private fun serializeHistoryItem(
        item: ProxyHttpRequestResponse,
        includeRequest: Boolean,
        includeResponse: Boolean,
        maxResponseLength: Int? = null
    ): JsonObject {
        return buildJsonObject {
            put("index", item.id())
""",
        """    private fun serializeHistoryItem(
        item: ProxyHttpRequestResponse,
        includeRequest: Boolean,
        includeResponse: Boolean,
        maxResponseLength: Int? = null,
        id: Int = -1
    ): JsonObject {
        return buildJsonObject {
            put("index", id)
""",
    ),
    (
        """    private fun serializeWebSocketItem(item: ProxyWebSocketMessage): JsonObject {
        return buildJsonObject {
            put("id", item.id())
""",
        """    private fun serializeWebSocketItem(item: ProxyWebSocketMessage, id: Int = -1): JsonObject {
        return buildJsonObject {
            put("id", id)
""",
    ),
])

print("ALL PATCHES APPLIED")
