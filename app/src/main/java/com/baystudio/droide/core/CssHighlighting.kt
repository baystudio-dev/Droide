package com.baystudio.droide.core

import com.baystudio.droide.core.DroideHighlightKind as Kind
import com.baystudio.droide.core.DroideSyntaxSemanticEngine.MAX_HIGHLIGHT_SPANS

/** One scanner per stylesheet or style attribute. Columns always refer to the original UTF-16 line. */
internal class CssHighlighting(dialect: String = "css") {
    private val lineComments = dialect == "scss" || dialect == "less"
    private val less = dialect == "less"
    private var inComment = false
    private var continuedString: Char? = null
    private var parentheses = 0
    private var statementStart = true
    private var inValue = false
    private val brackets = BracketPairs()

    fun scan(line: String, row: Int, out: MutableList<DroideHighlightSpan>, start: Int = 0, end: Int = line.length) {
        var i = start
        while (i < end && out.size < MAX_HIGHLIGHT_SPANS) {
            val from = i
            val c = line[i]
            val next = if (i + 1 < end) line[i + 1] else '\u0000'
            val kind = when {
                inComment || c == '/' && next == '*' -> {
                    if (!inComment) i += 2
                    while (i + 1 < end && !(line[i] == '*' && line[i + 1] == '/')) i++
                    inComment = i + 1 >= end
                    i = if (inComment) end else i + 2
                    Kind.COMMENT
                }
                continuedString != null || c == '"' || c == '\'' -> {
                    val quote = continuedString ?: c
                    if (continuedString == null) i++
                    continuedString = null
                    while (i < end) {
                        val ch = line[i++]
                        if (ch == quote) break
                        if (ch == '\\') {
                            if (i == end || i == end - 1 && line[i] == '\r') continuedString = quote
                            if (i < end) i++
                        }
                    }
                    Kind.STRING
                }
                c.isWhitespace() -> { i++; continue }
                lineComments && parentheses == 0 && c == '/' && next == '/' -> {
                    i = end
                    Kind.COMMENT
                }
                isNumberStart(line, i, end) -> {
                    i = numberEnd(line, i, end)
                    statementStart = false
                    Kind.NUMBER
                }
                c == '-' && !isNameChar(next) && next != '\\' -> { i++; Kind.OPERATOR }
                c == '#' || c == '.' || c == '@' || c == '$' || c == '!' -> {
                    i = nameEnd(line, i + 1, end)
                    statementStart = false
                    when {
                        i == from + 1 -> Kind.OPERATOR
                        c == '#' && inValue -> Kind.CSS_VALUE
                        c == '@' -> if (less && line.substring(from + 1, i) !in atRules) Kind.CSS_PROPERTY else Kind.CONTROL
                        c == '!' -> Kind.KEYWORD
                        c == '$' -> Kind.CSS_PROPERTY
                        else -> Kind.SELECTOR
                    }
                }
                c == ':' && !inValue -> {
                    i = nameEnd(line, i + if (next == ':') 2 else 1, end)
                    statementStart = false
                    Kind.SELECTOR
                }
                isNameChar(c) || c == '\\' -> {
                    i = nameEnd(line, i, end)
                    val colon = if (statementStart) propertyColon(line, i, end) else -1
                    statementStart = false
                    if (colon >= 0) {
                        // Fragments in a diff and inline styles can start directly with declarations.
                        out += DroideHighlightSpan(row, from, i, Kind.CSS_PROPERTY)
                        inValue = true
                        i = colon + 1
                        continue
                    }
                    when {
                        i < end && line[i] == '(' -> Kind.FUNCTION
                        c == '-' && next == '-' -> Kind.CSS_PROPERTY
                        inValue -> Kind.CSS_VALUE
                        else -> Kind.SELECTOR
                    }
                }
                else -> {
                    i++
                    if (c == '(') parentheses++
                    if (c == ')' && parentheses > 0) parentheses--
                    statementStart = c in "{};" && parentheses == 0
                    if (statementStart) inValue = false
                    if (c in "()[]{}") brackets.kind(c) ?: continue
                    else if ((c == '*' || c == '&') && !inValue) Kind.SELECTOR
                    else continue
                }
            }
            out += DroideHighlightSpan(row, from, i, kind)
        }
    }

    // Check only the first name in a statement. A selector such as a:hover opens a block.
    private fun propertyColon(line: String, after: Int, end: Int): Int {
        var colon = after
        while (colon < end && line[colon].isWhitespace()) colon++
        if (colon == end || line[colon] != ':') return -1
        var i = colon + 1
        if (i < end && line[i] == ':') return -1
        // A pseudo-class starts immediately after the colon. Quotes in an attribute
        // selector (a:hover, [title="}"]) do not terminate the selector list.
        if (i == end || !isNameChar(line[i]) || line[i].isDigit()) return colon
        var quote: Char? = null
        while (i < end) {
            val c = line[i++]
            if (c == '\\') { i++; continue }
            if (quote != null) {
                if (c == quote) quote = null
                continue
            }
            when (c) {
                '"', '\'' -> quote = c
                '{' -> return -1
                ';', '}', '/' -> break
            }
        }
        return colon
    }

    private fun isNameChar(c: Char) = c == '-' || c == '_' || c.isLetterOrDigit() || c.code >= 128

    private fun nameEnd(line: String, start: Int, end: Int): Int {
        var i = start
        while (i < end) {
            when {
                line[i] == '\\' -> i = minOf(end, i + 2)
                isNameChar(line[i]) -> i++
                else -> break
            }
        }
        return i
    }

    private fun isNumberStart(line: String, start: Int, end: Int): Boolean {
        var i = start
        if (line[i] == '+' || line[i] == '-') i++
        if (i < end && line[i] == '.') i++
        return i < end && line[i].isDigit()
    }

    private fun numberEnd(line: String, start: Int, end: Int): Int {
        var i = start
        if (line[i] == '+' || line[i] == '-') i++
        while (i < end && line[i].isDigit()) i++
        if (i + 1 < end && line[i] == '.' && line[i + 1].isDigit()) {
            i++
            while (i < end && line[i].isDigit()) i++
        }
        if (i < end && line[i] in "eE") {
            var exponent = i + 1
            if (exponent < end && line[exponent] in "+-") exponent++
            if (exponent < end && line[exponent].isDigit()) {
                i = exponent
                while (i < end && line[i].isDigit()) i++
            }
        }
        if (i < end && line[i] == '%') return i + 1
        while (i < end && line[i].isLetter()) i++
        return i
    }

    private companion object {
        /** In Less, `@` also starts a variable. */
        val atRules = setOf("charset", "container", "font-face", "import", "keyframes", "-webkit-keyframes", "layer", "media", "namespace", "page", "plugin", "property", "supports")
    }
}
