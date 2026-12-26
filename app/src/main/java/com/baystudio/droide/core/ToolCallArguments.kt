package com.baystudio.droide.core

import java.io.InputStream
import java.io.StringReader
import kotlinx.serialization.json.*

/** Streams one call's arguments and repairs only what has a single reading: a missing document, a leading
 * empty placeholder, and raw control characters inside strings. Anything else is reported, never guessed. */
internal class ToolCallArguments(private val sink: (CharSequence) -> Unit) {
    private val head = StringBuilder()
    private var started = false
    private var inString = false
    private var escaped = false
    private var depth = 0

    /** True once the outermost object or array has closed. An empty "{}" may still be a placeholder. */
    var complete = false
        private set

    fun append(fragment: String) {
        if (started) return emit(fragment)
        head.append(fragment)
        if (head.length <= MAX_HEAD_CHARS && UNDECIDED.matches(head)) return
        started = true
        emit(head.replaceFirst(EMPTY_PREFIX, ""))
    }

    fun finish() {
        if (started) return
        started = true
        val text = head.trim()
        emit(if (text.isEmpty() || text == "null") "{}" else text)
    }

    private fun emit(text: CharSequence) {
        var fixed: StringBuilder? = null
        var copied = 0
        for (i in text.indices) {
            val c = text[i]
            when {
                !inString -> when (c) {
                    '"' -> inString = true
                    '{', '[' -> depth++
                    '}', ']' -> if (--depth <= 0) complete = true
                }
                escaped -> escaped = false
                c == '\\' -> escaped = true
                c == '"' -> inString = false
                c < ' ' -> {
                    fixed = (fixed ?: StringBuilder(text.length + 16)).append(text, copied, i)
                        .append("\\u").append(c.code.toString(16).padStart(4, '0'))
                    copied = i + 1
                }
            }
        }
        sink(fixed?.append(text, copied, text.length) ?: text)
    }

    companion object {
        /** A single unmistakable key keeps replayed history valid and tells the model its input was unreadable. */
        private const val INVALID_KEY = "INVALID_JSON"
        private const val MAX_HEAD_CHARS = 4096
        private val UNDECIDED = Regex("\\s*(?:\\{\\s*\\}?\\s*|n(?:u(?:l(?:l\\s*)?)?)?)?")
        private val EMPTY_PREFIX = Regex("^\\s*\\{\\s*\\}\\s*(?=\\{)")

        fun complete(raw: String): String {
            val text = StringBuilder(raw.length)
            ToolCallArguments { text.append(it) }.run { append(raw); finish() }
            return problem { StreamedJsonValidator.validate(StringReader(text.toString())) }?.let(::invalid) ?: text.toString()
        }

        /** Reads the whole document. Null means it is one valid JSON object. */
        fun problem(input: InputStream): String? = problem { StreamedJsonValidator.requireObject(input) }?.also {
            val rest = ByteArray(8192)
            while (input.read(rest) >= 0) Unit
        }

        private inline fun problem(validate: () -> Unit): String? = try { validate(); null } catch (bad: StreamedJsonValidator.Malformed) {
            if (bad.ended) "JSON ended after ${bad.offset} characters, before the object was complete: ${bad.near}"
            else "JSON is not valid at character ${bad.offset}: ${bad.near}"
        }

        fun invalid(problem: String): String = buildJsonObject { put(INVALID_KEY, problem) }.toString()

        fun invalidReason(arguments: JsonObject): String? =
            (arguments[INVALID_KEY] as? JsonPrimitive)?.takeIf { arguments.size == 1 && it.isString }?.content
    }
}
