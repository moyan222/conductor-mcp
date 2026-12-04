package com.burpmcp.ultra.bridge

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
