package com.baystudio.droide.core

import java.net.URI
import java.time.LocalDate
import java.time.OffsetDateTime
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.*

/** One choice. The agent receives [value]; the user reads the label and the description. */
data class AgentQuestionOption(val value: String, val label: String = value, val description: String = "")

/** One thing an agent wants to know. Limits are only checked here, never silently applied to the answer. */
data class AgentQuestionField(
    val key: String,
    val title: String,
    val description: String = "",
    val type: Type = Type.TEXT,
    val options: List<AgentQuestionOption> = emptyList(),
    val multiple: Boolean = false,
    val required: Boolean = false,
    /** Where the user's own words go when none of the options fits. */
    val ownKey: String? = null,
    val minimum: Double? = null,
    val maximum: Double? = null,
    /** Characters of a text, or number of picks. */
    val minSize: Int? = null,
    val maxSize: Int? = null,
    val pattern: String? = null,
    val format: String? = null,
    val secret: Boolean = false,
    val initial: JsonElement? = null,
) {
    enum class Type { CHOICE, TEXT, NUMBER, INTEGER, SWITCH }

    /** What the user entered so far. [text] is the free text, the number, or the own answer beside a choice. */
    data class Draft(val picks: List<String> = emptyList(), val text: String = "", val own: Boolean = false, val on: Boolean? = null)

    fun draft(): Draft = when (type) {
        Type.CHOICE -> {
            val wanted = (initial as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                ?: listOfNotNull((initial as? JsonPrimitive)?.contentOrNull)
            Draft(picks = options.map { it.value }.filter(wanted::contains).let { if (multiple) it else it.take(1) })
        }
        Type.SWITCH -> Draft(on = (initial as? JsonPrimitive)?.booleanOrNull ?: if (required) false else null)
        else -> Draft(text = (initial as? JsonPrimitive)?.contentOrNull.orEmpty())
    }

    fun pick(draft: Draft, value: String): Draft {
        val on = value in draft.picks
        if (multiple) {
            val chosen = if (on) draft.picks - value else draft.picks + value
            return draft.copy(picks = options.map { it.value }.filter(chosen::contains))
        }
        return draft.copy(picks = if (on && !required) emptyList() else listOf(value), own = draft.own && required)
    }

    /** One choice is either an option or the user's own words, unless the agent insists on an option. */
    fun toggleOwn(draft: Draft): Draft {
        val own = !draft.own
        return draft.copy(own = own, picks = if (own && !multiple && !required) emptyList() else draft.picks)
    }

    fun blank(draft: Draft): Boolean = when (type) {
        Type.CHOICE -> draft.picks.isEmpty() && (ownKey == null || !draft.own || draft.text.isBlank())
        Type.SWITCH -> draft.on == null
        else -> draft.text.isBlank()
    }

    fun valid(draft: Draft): Boolean {
        if (type == Type.CHOICE) {
            if (draft.picks.isEmpty()) return !required
            return !multiple || draft.picks.size >= (minSize ?: 0) && draft.picks.size <= (maxSize ?: Int.MAX_VALUE)
        }
        if (blank(draft)) return !required
        return when (type) {
            Type.NUMBER, Type.INTEGER -> number(draft.text)?.toDouble()?.let { it >= (minimum ?: it) && it <= (maximum ?: it) } == true
            Type.TEXT -> draft.text.codePointCount(0, draft.text.length) in (minSize ?: 0)..(maxSize ?: Int.MAX_VALUE) && formatted(draft.text)
            else -> true
        }
    }

    /** Leaves out what the user left empty, so an agent can tell it from an answer. */
    fun write(draft: Draft, into: JsonObjectBuilder) {
        when {
            type == Type.CHOICE -> {
                if (draft.picks.isNotEmpty()) into.put(key, if (multiple) JsonArray(draft.picks.map(::JsonPrimitive)) else JsonPrimitive(draft.picks.first()))
                if (ownKey != null && draft.own && draft.text.isNotBlank()) into.put(ownKey, draft.text.trim())
            }
            blank(draft) -> Unit
            type == Type.SWITCH -> into.put(key, draft.on)
            type == Type.TEXT -> into.put(key, draft.text)
            else -> number(draft.text)?.let { into.put(key, it) }
        }
    }

    private fun number(text: String): Number? {
        val value = text.trim().replace(',', '.')
        return if (type == Type.INTEGER) value.toLongOrNull() else value.takeIf { it.length <= 64 }?.toDoubleOrNull()?.takeIf { it.isFinite() }
    }

    private fun formatted(text: String): Boolean = when (format) {
        "email" -> Regex("[^\\s@]+@[^\\s@]+").matches(text)
        "uri" -> runCatching { URI(text).isAbsolute }.getOrDefault(false)
        "date" -> runCatching { LocalDate.parse(text) }.isSuccess
        "date-time" -> runCatching { OffsetDateTime.parse(text) }.isSuccess
        else -> true
    }
}

/** The built-in question tool: accepts one flat question or several, and reports the outcome in plain words. */
internal object AgentQuestionTool {
    private const val MAX_QUESTIONS = 12
    private const val MAX_OPTIONS = 40
    private const val MAX_TEXT = 4_000

    fun fields(args: JsonObject): List<AgentQuestionField> {
        val several = (args["questions"] as? JsonArray)?.mapNotNull { it as? JsonObject ?: (it as? JsonPrimitive)?.contentOrNull?.let(::plain) }
        if (several.isNullOrEmpty()) return listOf(field("1", args, listOf("Yes", "No").map(::AgentQuestionOption)))
        require(several.size <= MAX_QUESTIONS) { "Ask at most $MAX_QUESTIONS questions at once" }
        return several.mapIndexed { index, value -> field("${index + 1}", value, emptyList()) }
    }

    private fun plain(question: String) = buildJsonObject { put("question", question) }

    private fun field(key: String, value: JsonObject, fallback: List<AgentQuestionOption>): AgentQuestionField {
        val question = text(value["question"]).ifBlank { throw IllegalArgumentException("missing required arg: question") }
        val options = (value["options"] as? JsonArray).orEmpty().mapNotNull { option ->
            val entry = option as? JsonObject
            val label = text(entry?.let { it["label"] ?: it["title"] ?: it["value"] } ?: option.takeIf { entry == null })
            if (label.isBlank()) null else AgentQuestionOption(label, description = text(entry?.get("description")))
        }.distinctBy { it.value }.take(MAX_OPTIONS).ifEmpty { fallback }
        return AgentQuestionField(key, question, text(value["detail"] ?: value["description"]),
            if (options.isEmpty()) AgentQuestionField.Type.TEXT else AgentQuestionField.Type.CHOICE, options,
            multiple = (value["multiple"] as? JsonPrimitive)?.booleanOrNull == true, ownKey = "$key.own".takeIf { options.isNotEmpty() })
    }

    private fun text(value: JsonElement?): String = (value as? JsonPrimitive)?.contentOrNull.orEmpty().trim().take(MAX_TEXT)

    /** What the user answered to [field], empty when it was skipped. */
    fun answer(field: AgentQuestionField, content: JsonObject): String {
        val picks = when (val value = content[field.key]) {
            is JsonArray -> value.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            is JsonPrimitive -> listOfNotNull(value.contentOrNull)
            else -> emptyList()
        }
        return (picks + listOfNotNull(field.ownKey?.let { (content[it] as? JsonPrimitive)?.contentOrNull })).joinToString(", ") { it.trim() }.trim()
    }

    fun result(fields: List<AgentQuestionField>, content: JsonObject): String {
        val answers = fields.map { answer(it, content) }
        return when {
            answers.all(String::isEmpty) -> "The user skipped ${if (fields.size == 1) "this question" else "these questions"} and gave no answer. " +
                "This is not an approval. Continue with a safe assumption and tell the user which one you made."
            fields.size == 1 -> "User answered: ${answers.single()}"
            else -> "User answered:\n" + fields.indices.joinToString("\n") {
                "${it + 1}. ${fields[it].title}\n   ${answers[it].ifEmpty { "(skipped by the user, no answer)" }}"
            }
        }
    }
}

/** Questions that connected external agents have open, oldest first. Each one belongs to the agent that asked. */
class ExternalAgentQuestions {
    sealed interface Reply {
        data class Accept(val content: JsonObject) : Reply
        /** The user refused to answer; the agent continues without it. */
        data object Decline : Reply
        /** The user closed the question, or it lost its session. */
        data object Cancel : Reply
    }
    data class Pending(val id: Long, val agentId: String, val message: String, val fields: List<AgentQuestionField>)

    private val open = linkedMapOf<Long, Pair<Pending, CompletableDeferred<Reply>>>()
    private val visible = MutableStateFlow<List<Pending>>(emptyList())
    private var nextId = 1L
    val pending: StateFlow<List<Pending>> = visible.asStateFlow()

    suspend fun ask(agentId: String, message: String, fields: List<AgentQuestionField>): Reply {
        val reply = CompletableDeferred<Reply>()
        val id = synchronized(open) {
            val id = nextId++
            open[id] = Pending(id, agentId, message, fields) to reply
            publish()
            id
        }
        try { return reply.await() } finally { synchronized(open) { if (open.remove(id) != null) publish() } }
    }

    /** A second tap, or an answer to a withdrawn question, has no effect. */
    fun reply(id: Long, reply: Reply): Boolean = synchronized(open) {
        val waiting = open.remove(id)?.second ?: return false
        publish()
        waiting.complete(reply)
    }

    private fun publish() { visible.value = open.values.map { it.first } }
}
