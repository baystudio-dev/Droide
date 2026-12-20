package com.baystudio.droide.core

import kotlinx.serialization.json.*

/** A distinct provider identity keeps the user's regular OpenRouter key and models independent. */
internal object OpenRouterFree {
    const val ID = "openrouter-free"
    const val AUTO = "openrouter/free"
    const val API = "https://openrouter.ai/api/v1"
    const val METHOD = "openrouter-pkce"

    private val freeVariant = Regex("[A-Za-z0-9._-]+/[A-Za-z0-9._-]+:free")
    private val zero = Regex("0(?:\\.0+)?")
    private val routing = buildJsonObject {
        putJsonObject("max_price") {
            put("prompt", 0)
            put("completion", 0)
            put("request", 0)
            put("image", 0)
        }
    }

    fun allows(model: String) = model == AUTO || freeVariant.matches(model)

    fun models(provider: AiProvider, entries: List<ProviderModelCatalog.Entry>): List<ModelCapabilities> {
        require(provider.id == ID && provider.baseUrl == API)
        return entries.mapNotNull { entry ->
            if (!allows(entry.id)) return@mapNotNull null
            val metadata = entry.metadata ?: return@mapNotNull null
            if (metadata["id"] != JsonPrimitive(entry.id)) return@mapNotNull null
            val prices = metadata["pricing"] as? JsonObject ?: return@mapNotNull null
            if ("prompt" !in prices || "completion" !in prices ||
                prices.values.any { (it as? JsonPrimitive)?.contentOrNull?.matches(zero) != true }
            ) return@mapNotNull null
            val parameters = metadata["supported_parameters"] as? JsonArray ?: return@mapNotNull null
            if (JsonPrimitive("tools") !in parameters) return@mapNotNull null
            val model = ProviderRuntimeCapabilities.parse(provider, entry) ?: return@mapNotNull null
            model.takeIf { it.toolCall == true && "text" in it.outputModalities && "text" in it.inputModalities }
        }.sortedWith(compareByDescending<ModelCapabilities> { it.modelId == AUTO }
            .thenByDescending { it.contextTokens }.thenBy { it.modelId })
    }

    // Applied at the common wire boundary for chat, streaming, titles and compaction.
    fun constrain(body: JsonObject): JsonObject {
        val model = body["model"] as? JsonPrimitive
        require(model != null && model.isString && allows(model.content)) {
            "Choose a free OpenRouter model."
        }
        require(body.keys.none { it in alternateRoutes }) {
            "OpenRouter Free only supports free chat and local function tools."
        }
        return JsonObject(body + ("provider" to routing))
    }

    private val alternateRoutes = setOf(
        "models", "route", "preset", "plugins", "web_search_options", "modalities",
        "audio", "image_config", "transforms", "provider", "extra_body",
    )
}
