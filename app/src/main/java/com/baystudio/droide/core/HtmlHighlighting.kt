package com.baystudio.droide.core

import com.baystudio.droide.core.DroideHighlightKind as Kind
import com.baystudio.droide.core.DroideSyntaxSemanticEngine.MAX_HIGHLIGHT_SPANS

/** HTML and CSS share the output budget. Never rescan or copy the document for an embedded language. */
internal class HtmlHighlighting(private val allowStyles: Boolean, startsInsideStyle: Boolean) {
    private var comment = false
    private var inTag = false
    private var rawTag: String? = if (startsInsideStyle) "style" else null
    private var css: CssHighlighting? = if (startsInsideStyle) CssHighlighting() else null
    private var styleAttribute = false
    private var afterEquals = false
    private var quote: Char? = null

    fun scan(line: String, row: Int, out: MutableList<DroideHighlightSpan>) {
        fun add(start: Int, end: Int, kind: Kind) {
            if (start < end && out.size < MAX_HIGHLIGHT_SPANS) out += DroideHighlightSpan(row, start, end, kind)
        }
        var i = 0
        while (i < line.length && out.size < MAX_HIGHLIGHT_SPANS) {
            if (!inTag) {
                val raw = rawTag
                if (raw != null) {
                    val end = closingTag(line, i, raw)
                    css?.scan(line, row, out, i, end)
                    if (end == line.length) return
                    css = null
                    rawTag = null
                    i = end
                }
                if (comment || line.startsWith("<!--", i)) {
                    val close = line.indexOf("-->", if (comment) i else i + 4)
                    comment = close < 0
                    val end = if (comment) line.length else close + 3
                    add(i, end, Kind.COMMENT)
                    i = end
                    continue
                }
                if (line[i] != '<') { i++; continue }
                val start = i++
                val closing = line.getOrNull(i) == '/'
                if (closing) i++
                val name = i
                while (i < line.length && (line[i].isLetterOrDigit() || line[i] in "-:_!?")) i++
                if (name == i) continue
                add(start, i, Kind.TAG)
                inTag = true
                if (!closing && allowStyles) {
                    // Raw text in a script or textarea can contain literal "<style>" markup.
                    rawTag = rawTags.firstOrNull { it.length == i - name && line.regionMatches(name, it, 0, it.length, true) }
                }
                continue
            }

            val c = line[i]
            when {
                quote != null || afterEquals && (c == '"' || c == '\'') -> {
                    val q = quote ?: c
                    val start = if (quote == null) i + 1 else i
                    val close = line.indexOf(q, start)
                    val end = if (close < 0) line.length else close
                    if (styleAttribute) {
                        add(i, start, Kind.STRING)
                        if (quote == null) css = CssHighlighting()
                        css?.scan(line, row, out, start, end)
                        if (close >= 0) add(close, close + 1, Kind.STRING)
                    } else add(i, if (close < 0) end else end + 1, Kind.STRING)
                    if (close < 0) { quote = q; return }
                    i = close + 1
                    quote = null
                    css = null
                    afterEquals = false
                    styleAttribute = false
                }
                c.isWhitespace() -> i++
                c == '>' || c == '/' && line.getOrNull(i + 1) == '>' -> {
                    if (c == '/') { rawTag = null; i++ }
                    if (rawTag == "style") css = CssHighlighting()
                    inTag = false
                    afterEquals = false
                    styleAttribute = false
                    i++
                }
                afterEquals -> {
                    val start = i
                    while (i < line.length && line[i] != '>' && !line[i].isWhitespace()) i++
                    if (styleAttribute) CssHighlighting().scan(line, row, out, start, i)
                    else add(start, i, Kind.STRING)
                    afterEquals = false
                    styleAttribute = false
                }
                c == '=' -> { add(i, i + 1, Kind.OPERATOR); afterEquals = true; i++ }
                else -> {
                    val start = i
                    while (i < line.length && !line[i].isWhitespace() && line[i] !in "=/><") i++
                    if (start == i) { i++; continue }
                    add(start, i, Kind.ATTRIBUTE)
                    styleAttribute = allowStyles && i - start == 5 && line.regionMatches(start, "style", 0, 5, true)
                }
            }
        }
    }

    private fun closingTag(line: String, start: Int, name: String): Int {
        var i = line.indexOf("</", start)
        while (i >= 0) {
            val end = i + 2 + name.length
            if (line.regionMatches(i + 2, name, 0, name.length, true) &&
                (end == line.length || line[end].isWhitespace() || line[end] in ">/")) return i
            i = line.indexOf("</", i + 2)
        }
        return line.length
    }

    companion object {
        private val rawTags = listOf("style", "script", "textarea", "title")
        private val declaration = Regex("""^(?:--[\w-]+|-[a-zA-Z][\w-]*|[a-zA-Z][\w-]*)\s*:[^;{}<>]+[;}]""")
        private val rule = Regex("""^(?:[.#:@][\w-]|\*\s*\{|[a-zA-Z][\w-]*(?::[\w-]+)?\s*\{)""")
        private val value = Regex(
            """^(?:--[\w-]+\s*:|(?:[\w-]+\s*:\s*)?(?:#[0-9a-fA-F]{3,8}\b|(?:var|rgba?|hsla?|calc|(?:linear|radial)-gradient)\())"""
        )

        /** Only previews can start mid-style. Inspect a short prefix before the first HTML tag. */
        fun startsInsideStyle(lines: List<String>): Boolean {
            var candidate = false
            for (index in 0 until minOf(lines.size, 12)) {
                val line = lines[index].take(512).trimStart()
                val tag = line.indexOf('<')
                if (tag >= 0 && line.getOrNull(tag + 1)?.let { it.isLetter() || it in "/!?" } == true) {
                    return line.regionMatches(tag, "</style", 0, 7, true) &&
                        (tag + 7 == line.length || line[tag + 7] in " \t>/")
                }
                if (!candidate) {
                    candidate = declaration.containsMatchIn(line) || value.containsMatchIn(line) ||
                        ('{' in line && rule.containsMatchIn(line))
                }
            }
            return candidate
        }
    }
}
