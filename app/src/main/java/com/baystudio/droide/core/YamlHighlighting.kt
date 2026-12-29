package com.baystudio.droide.core

/** Keys, values and block text of YAML. A block or a quoted text keeps its color on every line it covers. */
internal class YamlHighlighting {
    private var quote: Char? = null
    /** Lines indented deeper than this belong to the open `|` or `>` text. */
    private var block: Int? = null
    private var flow = 0
    /** Indentation of the last value without quotes, which may continue on deeper lines. */
    private var plain: Int? = null
    private val brackets = BracketPairs()

    fun scan(line: String, row: Int, out: MutableList<DroideHighlightSpan>) {
        fun add(start: Int, end: Int, kind: DroideHighlightKind) { if (end > start) out += DroideHighlightSpan(row, start, end, kind) }
        val length = line.trimEnd().length
        val indent = line.indexOfFirst { it != ' ' }
        block?.let { parent ->
            if (length == 0 || indent > parent) { add(indent.coerceAtLeast(0), length, DroideHighlightKind.STRING); return }
            block = null
        }
        var i = 0
        quote?.let { open ->
            val end = quoteEnd(line, 0, open)
            add(indent.coerceIn(0, end ?: length), end ?: length, DroideHighlightKind.STRING)
            if (end == null) return
            quote = null
            i = end
        }
        if (i == 0 && length == 0) return
        if (i == 0 && (line.startsWith("---") || line.startsWith("...")) && (length == 3 || line[3].isWhitespace())) {
            add(0, 3, DroideHighlightKind.CONSTANT)
            flow = 0; plain = null; i = 3
        } else if (i == 0 && line[0] == '%') { add(0, length, DroideHighlightKind.CONTROL); return }
        val continued = i == 0 && flow == 0 && plain?.let { indent > it } == true
        if (i == 0) plain = null
        // Where the current node starts; a block under `- key: |` ends at the column of its key.
        var column = if (i > 0) -1 else indent
        var parent = column
        while (i < length) {
            val ch = line[i]
            if (ch.isWhitespace()) { i++; continue }
            if (ch == '#' && (i == 0 || line[i - 1].isWhitespace())) { add(i, length, DroideHighlightKind.COMMENT); return }
            if (ch in "[{") { flow++; brackets.kind(ch)?.let { add(i, i + 1, it) }; i++; continue }
            if (flow > 0 && ch in "]}") { flow--; brackets.kind(ch)?.let { add(i, i + 1, it) }; i++; continue }
            if (flow > 0 && ch == ',') { i++; continue }
            val spaced = i + 1 >= length || line[i + 1].isWhitespace()
            if (ch in "-?:" && spaced) {
                if (ch == '-' && flow == 0) { parent = i; column = i }
                i++
                if (ch == '-') { val next = (i until length).firstOrNull { !line[it].isWhitespace() }; if (next != null) column = next }
                continue
            }
            if (ch == '"' || ch == '\'') {
                val end = quoteEnd(line, i + 1, ch)
                val key = end != null && keyEnd(line, end, length)
                add(i, end ?: length, if (key) DroideHighlightKind.PROPERTY else DroideHighlightKind.STRING)
                if (end == null) { quote = ch; return }
                if (key) parent = column
                i = end
                continue
            }
            if (ch in "&*!") {
                var j = i + 1; while (j < length && !line[j].isWhitespace() && !(flow > 0 && line[j] in ",]}")) j++
                if (ch == '!') add(i, j, DroideHighlightKind.KEYWORD) else add(i, i + 1, DroideHighlightKind.CONTROL)
                i = j
                continue
            }
            if (flow == 0 && ch in "|>" && blockStart.matchAt(line, i) != null) {
                var j = i + 1; while (j < length && line[j] in "+-0123456789") j++
                add(i, j, DroideHighlightKind.CONTROL)
                block = parent
                i = j
                continue
            }
            var j = i
            while (j < length) {
                val at = line[j]
                if (at == ':' && (j + 1 >= length || line[j + 1].isWhitespace() || flow > 0 && line[j + 1] in ",[]{}")) break
                if (at == '#' && line[j - 1].isWhitespace() || flow > 0 && at in ",[]{}") break
                j++
            }
            var end = j; while (end > i && line[end - 1].isWhitespace()) end--
            if (end == i) { i++; continue }
            if (line.getOrNull(j) == ':' && j < length) {
                add(i, end, if (end - i == 2 && line.startsWith("<<", i)) DroideHighlightKind.LANGUAGE else DroideHighlightKind.PROPERTY)
                parent = column
            } else {
                val word = line.substring(i, end)
                add(i, end, if (continued) DroideHighlightKind.STRING else when {
                    word in constants -> DroideHighlightKind.LANGUAGE
                    word[0] in "+-.0123456789" && number.matches(word) -> DroideHighlightKind.NUMBER
                    else -> DroideHighlightKind.STRING
                })
                if (flow == 0) plain = parent
            }
            i = j
        }
    }

    private fun keyEnd(line: String, from: Int, length: Int): Boolean {
        var i = from; while (i < length && line[i].isWhitespace()) i++
        return i < length && line[i] == ':' && (i + 1 >= length || line[i + 1].isWhitespace() || flow > 0)
    }

    private fun quoteEnd(line: String, from: Int, quote: Char): Int? {
        var i = from
        while (i < line.length) {
            if (line[i] == quote) {
                if (quote == '"' || line.getOrNull(i + 1) != '\'') return i + 1
                i++
            } else if (quote == '"' && line[i] == '\\') i++
            i++
        }
        return null
    }

    private companion object {
        val constants = setOf("true", "True", "TRUE", "false", "False", "FALSE", "null", "Null", "NULL", "~")
        val number = Regex("""[-+]?(?:0x[0-9a-fA-F]+|0o[0-7]+|(?:[0-9]+(?:\.[0-9]*)?|\.[0-9]+)(?:[eE][-+]?[0-9]+)?|\.(?:inf|Inf|INF))|\.(?:nan|NaN|NAN)""")
        val blockStart = Regex("""[|>][+\-0-9]{0,2}(?=\s*(?:$|\s#))""")
    }
}
