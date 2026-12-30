package com.baystudio.droide.core

import kotlinx.serialization.json.*

internal class AcpInvalidParamsException(message: String) : IllegalArgumentException(message)

/** Form questions of the Agent Client Protocol (elicitation/create). Only the form mode is advertised. */
internal object AcpElicitation {
    const val METHOD = "elicitation/create"
    val capability: JsonObject = buildJsonObject { put("form", JsonObject(emptyMap())) }
    private const val MAX_FIELDS = 64
    private const val MAX_OPTIONS = 256
    private const val MAX_TEXT = 8_000

    data class Form(val message: String, val fields: List<AgentQuestionField>)

    fun parse(params: JsonObject): Form {
        requireParams(text(params["mode"]) == "form") { "Droide supports only form elicitation" }
        val message = text(params["message"]) ?: throw AcpInvalidParamsException("Elicitation is missing its message")
        val schema = params["requestedSchema"] as? JsonObject ?: throw AcpInvalidParamsException("Elicitation is missing requestedSchema")
        val required = (schema["required"] as? JsonArray).orEmpty().mapNotNullTo(hashSetOf(), ::text)
        val properties = (schema["properties"] as? JsonObject).orEmpty()
        requireParams(properties.size <= MAX_FIELDS) { "Elicitation has more than $MAX_FIELDS fields" }
        val fields = mutableListOf<AgentQuestionField>()
        for ((key, value) in properties) {
            val field = (value as? JsonObject)?.let { field(key, it, key in required) }
            // An optional field of an unknown kind can be left empty; a required one cannot be answered honestly.
            if (field == null) { requireParams(key !in required) { "Unsupported required elicitation field: ${key.take(120)}" }; continue }
            val choice = fields.lastOrNull()
            if (choice != null && field.isNoteFor(choice)) fields[fields.lastIndex] = choice.copy(ownKey = key) else fields += field
        }
        return Form(message.take(MAX_TEXT), fields)
    }

    fun response(reply: ExternalAgentQuestions.Reply): JsonObject = buildJsonObject {
        when (reply) {
            is ExternalAgentQuestions.Reply.Accept -> { put("action", "accept"); put("content", reply.content) }
            ExternalAgentQuestions.Reply.Decline -> put("action", "decline")
            ExternalAgentQuestions.Reply.Cancel -> put("action", "cancel")
        }
    }

    /** Agents add a plain optional text right after a choice, named after it, for an answer in the user's own words. */
    private fun AgentQuestionField.isNoteFor(choice: AgentQuestionField): Boolean =
        type == AgentQuestionField.Type.TEXT && !required && choice.type == AgentQuestionField.Type.CHOICE && choice.ownKey == null &&
            key.startsWith("${choice.key}_") && initial == null && minSize == null && maxSize == null && pattern == null && format == null && !secret

    private fun field(key: String, value: JsonObject, required: Boolean): AgentQuestionField? {
        fun number(name: String) = (value[name] as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() }
        fun size(name: String) = (value[name] as? JsonPrimitive)?.longOrNull?.takeIf { it >= 0 }?.coerceAtMost(Int.MAX_VALUE.toLong())?.toInt()
        val base = AgentQuestionField(key, text(value["title"]).orEmpty().trim().take(MAX_TEXT),
            text(value["description"]).orEmpty().take(MAX_TEXT), required = required,
            initial = value["default"]?.takeIf { it != JsonNull }, secret = secret(value["_meta"]))
        return when (text(value["type"])) {
            "string" -> {
                val options = options(value)
                if (options != null) base.copy(type = AgentQuestionField.Type.CHOICE, options = options)
                else base.copy(minSize = size("minLength"), maxSize = size("maxLength"), pattern = text(value["pattern"])?.take(200), format = text(value["format"]))
            }
            "number", "integer" -> base.copy(type = if (text(value["type"]) == "integer") AgentQuestionField.Type.INTEGER else AgentQuestionField.Type.NUMBER,
                minimum = number("minimum"), maximum = number("maximum"))
            "boolean" -> base.copy(type = AgentQuestionField.Type.SWITCH)
            "array" -> options(value["items"] as? JsonObject ?: return null)?.let {
                base.copy(type = AgentQuestionField.Type.CHOICE, options = it, multiple = true, minSize = size("minItems"), maxSize = size("maxItems"))
            }
            else -> null
        }
    }

    private fun options(value: JsonObject): List<AgentQuestionOption>? {
        val titled = value["oneOf"] as? JsonArray ?: value["anyOf"] as? JsonArray
        val names = value["enumNames"] as? JsonArray
        val options = titled?.mapNotNull { entry ->
            val option = entry as? JsonObject
            val const = text(option?.get("const")) ?: return@mapNotNull null
            AgentQuestionOption(const, text(option?.get("title"))?.take(MAX_TEXT) ?: const, text(option?.get("description")).orEmpty().take(MAX_TEXT))
        } ?: (value["enum"] as? JsonArray)?.mapIndexedNotNull { index, entry ->
            text(entry)?.let { AgentQuestionOption(it, text(names?.getOrNull(index)) ?: it) }
        } ?: return null
        requireParams(options.size <= MAX_OPTIONS) { "Elicitation field has more than $MAX_OPTIONS choices" }
        return options.takeIf { it.isNotEmpty() }
    }

    private fun secret(meta: JsonElement?): Boolean = (meta as? JsonObject)?.values?.any {
        ((it as? JsonObject)?.get("isSecret") as? JsonPrimitive)?.booleanOrNull == true
    } == true

    private fun text(value: JsonElement?): String? = (value as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

    private inline fun requireParams(condition: Boolean, message: () -> String) {
        if (!condition) throw AcpInvalidParamsException(message())
    }
}
