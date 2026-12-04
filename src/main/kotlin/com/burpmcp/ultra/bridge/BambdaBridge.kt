package com.burpmcp.ultra.bridge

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
