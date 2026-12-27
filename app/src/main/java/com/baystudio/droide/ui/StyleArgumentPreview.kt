package com.baystudio.droide.ui

import com.baystudio.droide.core.DroideHighlightKind
import com.baystudio.droide.core.DroideSyntaxSemanticEngine.MAX_HIGHLIGHT_SPANS
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonPrimitive

private val sourceFields = setOf("content", "text", "oldText", "newText", "old_text", "new_text", "old_string", "new_string")

/** Map source colors onto the original escaped tool diagnostic. Never reconstruct the displayed JSON. */
internal fun styleArgumentSpans(text: String, json: List<CodePreviewSpan>, language: String): List<CodePreviewSpan> {
    val result = ArrayList<CodePreviewSpan>(json.size)
    for ((index, span) in json.withIndex()) {
        if (result.size >= MAX_HIGHLIGHT_SPANS) break
        val key = json.getOrNull(index - 1)
        if (span.kind != DroideHighlightKind.STRING || key?.kind != DroideHighlightKind.PROPERTY ||
            text.substring(key.end, span.start).trim() != ":" || key.end - key.start < 2 ||
            text.substring(key.start + 1, key.end - 1) !in sourceFields || text[span.start] != '"') {
            result += span
            continue
        }
        val quoted = text.substring(span.start, span.end)
        val complete = quoted.length >= 2 && quoted.last() == '"'
        val source = try {
            Json.parseToJsonElement(if (complete) quoted else quoted + '"').jsonPrimitive.content
        } catch (_: IllegalArgumentException) {
            // The preview budget can end in the middle of an escape.
            result += span
            continue
        }
        val colors = tokenizeCodePreview(source, language)
        if (colors.isEmpty() || result.size + colors.size + 2 > MAX_HIGHLIGHT_SPANS) {
            result += span
            continue
        }
        val offsets = IntArray(source.length + 1)
        var raw = span.start + 1
        for (i in source.indices) {
            offsets[i] = raw
            raw += when {
                text[raw] != '\\' -> 1
                text[raw + 1] == 'u' -> 6
                else -> 2
            }
        }
        offsets[source.length] = raw
        result += span.copy(end = span.start + 1)
        for (color in colors) result += color.copy(start = offsets[color.start], end = offsets[color.end])
        if (complete) result += span.copy(start = span.end - 1)
    }
    return result
}
