package com.burpmcp.ultra.bridge

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/**
 * Client for the local miniapp-runtime HTTP bridge.
 *
 * The bridge (Python) is the single owner of the CDP connection to First's
 * proxy (ws://127.0.0.1:62000). Keeping one owner is required: First closes
 * the proxy listener when the last debugger session disconnects.
 */
object MiniAppBridge {
    val baseUrl: String = System.getProperty("burpmcp.miniapp.url")
        ?: System.getenv("BURP_MINIAPP_BRIDGE")
        ?: "http://127.0.0.1:6399"

    private val http: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(3))
        .build()

    fun health(): Boolean = try {
        val req = HttpRequest.newBuilder(URI.create("$baseUrl/health"))
            .timeout(Duration.ofSeconds(4))
            .GET()
            .build()
        val resp = http.send(req, HttpResponse.BodyHandlers.ofString())
        val obj = Json.parseToJsonElement(resp.body()).jsonObject
        resp.statusCode() == 200 && (obj["ok"]?.jsonPrimitive?.booleanOrNull == true)
    } catch (_: Exception) {
        false
    }

    /** True when the HTTP bridge process is up, even if its CDP session is down. */
    fun reachable(): Boolean = try {
        val req = HttpRequest.newBuilder(URI.create("$baseUrl/health"))
            .timeout(Duration.ofSeconds(4))
            .GET()
            .build()
        http.send(req, HttpResponse.BodyHandlers.ofString()).statusCode() == 200
    } catch (_: Exception) {
        false
    }

    fun call(tool: String, args: JsonObject = JsonObject(emptyMap())): String {
        val payload = buildJsonObject {
            put("method", tool)
            put("params", args)
        }
        val req = HttpRequest.newBuilder(URI.create("$baseUrl/rpc"))
            .timeout(Duration.ofSeconds(120))
            .header("Content-Type", "application/json; charset=utf-8")
            .POST(HttpRequest.BodyPublishers.ofString(payload.toString()))
            .build()
        val resp = http.send(req, HttpResponse.BodyHandlers.ofString())
        val obj = try {
            Json.parseToJsonElement(resp.body()).jsonObject
        } catch (_: Exception) {
            throw RuntimeException("bridge returned non-JSON (HTTP ${resp.statusCode()})")
        }
        val ok = obj["ok"]?.jsonPrimitive?.booleanOrNull ?: false
        if (!ok) {
            throw RuntimeException(obj["error"]?.jsonPrimitive?.contentOrNull ?: "bridge error")
        }
        return obj["result"]?.toString() ?: "null"
    }
}
