package com.baystudio.droide.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

internal object PromptCacheSupport {
    fun systemMessage(config: AgentConfig, systemText: String, tools: JsonArray?, availableBreakpoints: Int = 1): JsonObject {
        val explicit = availableBreakpoints > 0 && tools != null && supportsExplicitCacheControl(config.providerId, config.model)
        return buildJsonObject {
            put("role", "system")
            if (explicit) {
                // Only split an exact, owned prefix. Project/profile/mode/capability text remains in its original
                // order after it, without an extra separator.
                val prefix = if (availableBreakpoints >= 2) stablePrefix(systemText) else null
                put("content", buildJsonArray {
                    add(buildJsonObject {
                        put("type", "text")
                        put("text", prefix ?: systemText)
                        put("cache_control", EPHEMERAL)
                    })
                    if (prefix != null && prefix.length < systemText.length) {
                        add(buildJsonObject {
                            put("type", "text")
                            put("text", systemText.substring(prefix.length))
                            // Preserve the previous whole-system cache boundary too.
                            put("cache_control", EPHEMERAL)
                        })
                    }
                })
            } else {
                put("content", systemText)
            }
        }
    }

    /** Anthropic and its documented OpenRouter route allow four request breakpoints. Iterative traversal avoids
     * adding a recursive walk to request preparation. */
    internal fun availableBreakpoints(history: List<JsonObject>, tools: JsonArray?): Int {
        val pending = java.util.ArrayDeque<JsonElement>()
        history.forEach(pending::addLast)
        tools?.let(pending::addLast)
        var remaining = 4
        while (pending.isNotEmpty() && remaining > 0) {
            when (val value = pending.removeLast()) {
                is JsonObject -> {
                    if ("cache_control" in value) remaining--
                    value.values.forEach(pending::addLast)
                }
                is JsonArray -> value.forEach(pending::addLast)
                else -> Unit
            }
        }
        return remaining
    }

    /** Asks the provider to cache the conversation too, so that a later step does not pay for it again. Needs one free breakpoint. */
    fun conversation(config: AgentConfig, history: List<JsonObject>, tools: JsonArray?): JsonObject? =
        EPHEMERAL.takeIf { history.isNotEmpty() && tools != null && supportsExplicitCacheControl(config.providerId, config.model) }

    /**
     * Native form of [conversation]: the newest user or tool turn and the one before it. The older mark still
     * matches when a step added more blocks than the provider looks back. Four marks are allowed in one request.
     */
    fun markConversation(messages: JsonArray, system: JsonElement?): JsonArray {
        var remaining = minOf(2, availableBreakpoints(messages.map { it as JsonObject } + JsonObject(mapOf("system" to (system ?: JsonNull))), null))
        val out = messages.toMutableList()
        for (index in out.indices.reversed()) {
            if (remaining == 0) break
            val message = out[index] as? JsonObject ?: continue
            if (message["role"] != JsonPrimitive("user")) continue
            val blocks = message["content"] as? JsonArray ?: continue
            val last = blocks.indexOfLast { (it as? JsonObject)?.get("type") in cacheableBlocks }
            if (last < 0 || "cache_control" in blocks[last].jsonObject) continue
            val marked = blocks.toMutableList().also { it[last] = JsonObject(blocks[last].jsonObject + ("cache_control" to EPHEMERAL)) }
            out[index] = JsonObject(message + ("content" to JsonArray(marked)))
            remaining--
        }
        return JsonArray(out)
    }

    private val EPHEMERAL = buildJsonObject { put("type", "ephemeral") }
    private val cacheableBlocks = listOf("text", "image", "tool_result").map(::JsonPrimitive)

    private fun stablePrefix(text: String): String? = when {
        text.startsWith(AgentSystemPrompt.STABLE_PREFIX) -> AgentSystemPrompt.STABLE_PREFIX
        text.startsWith(AgentSystemPrompt.GREETING_TEXT) -> AgentSystemPrompt.GREETING_TEXT
        else -> null // Unknown call sites keep their existing single-block behavior.
    }

    // Retain the existing explicit-provider allowlist. A routed model name alone does not authorize metadata on
    // arbitrary/custom OpenAI-compatible endpoints.
    internal fun supportsExplicitCacheControl(providerId: String, model: String): Boolean {
        if (providerId.equals("anthropic", ignoreCase = true)) return true
        if (!providerId.equals("openrouter", ignoreCase = true)) return false
        return model.trim().lowercase().startsWith("anthropic/")
    }
}
