package com.baystudio.droide.core

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

// Saiki CLI iso menehi jeneng chat-e dewe, gak njupuk baris pertama thok koyok mbiyen. Josjisss.
/**
 * The title an ACP agent gives its own session (`session_info_update`). Claude Agent, Codex and
 * OpenCode send the title their CLI generated; a `null` title clears it. Presentation metadata only:
 * it never enters the transcript or the prompt.
 */
internal object AcpSessionTitle {
    /** The same bound as the provisional first-line title of a plugin conversation. */
    const val MAX_CHARS = 120
    private const val SCAN_CHARS = 4_096

    /** [title] is null when the agent cleared its title. */
    data class Change(val title: String?)

    /** Null when [update] does not change the title: another update, no `title` field, or a non-string value. */
    fun parse(update: JsonObject): Change? {
        if ((update["sessionUpdate"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull != "session_info_update") return null
        if (!update.containsKey("title")) return null
        return when (val value = update["title"]) {
            JsonNull -> Change(null)
            is JsonPrimitive -> if (value.isString) Change(clean(value.content)) else null
            else -> null
        }
    }

    /** One line, collapsed whitespace, no control or direction-override characters; blank means no title. */
    fun clean(raw: String): String? {
        val text = StringBuilder()
        var pendingSpace = false
        var truncated = false
        var index = 0
        val end = minOf(raw.length, SCAN_CHARS)
        while (index < end) {
            val cp = raw.codePointAt(index)
            index += Character.charCount(cp)
            val type = Character.getType(cp)
            when {
                Character.isWhitespace(cp) || Character.isSpaceChar(cp) || Character.isISOControl(cp) -> pendingSpace = text.isNotEmpty()
                type == Character.SURROGATE.toInt() -> Unit
                // Keep the joiners emoji and some scripts need; drop direction overrides and invisible marks.
                type == Character.FORMAT.toInt() && cp != 0x200C && cp != 0x200D -> Unit
                else -> {
                    val separator = if (pendingSpace) 1 else 0
                    if (text.length + separator + Character.charCount(cp) > MAX_CHARS) { truncated = true; break }
                    if (pendingSpace) text.append(' ')
                    pendingSpace = false
                    text.appendCodePoint(cp)
                }
            }
        }
        if (text.isEmpty()) return null
        if (!truncated && (index until raw.length).any { !raw[it].isWhitespace() }) truncated = true
        if (!truncated) return text.toString()
        while (text.length > MAX_CHARS - 1) text.setLength(text.length - Character.charCount(text.codePointBefore(text.length)))
        return text.toString().trimEnd() + "…"
    }
}

/**
 * Hands a session's latest title to its listener, also when the title arrives before the listener
 * is installed (during `session/new` or `session/load`). Called from the ordered ACP reader.
 */
internal class AcpSessionTitleDelivery {
    private val lock = Any()
    private var retained: Pair<String, AcpSessionTitle.Change>? = null
    private var listener: Pair<String, (String?) -> Unit>? = null

    fun observe(sessionId: String, update: JsonObject) {
        val change = AcpSessionTitle.parse(update) ?: return
        val target = synchronized(lock) {
            retained = sessionId to change
            listener?.takeIf { it.first == sessionId }?.second
        }
        target?.invoke(change.title)
    }

    fun install(sessionId: String, onTitle: (String?) -> Unit) {
        val replay = synchronized(lock) {
            listener = sessionId to onTitle
            retained?.takeIf { it.first == sessionId }?.second
        }
        replay?.let { onTitle(it.title) }
    }
}
