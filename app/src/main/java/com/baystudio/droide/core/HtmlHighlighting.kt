package com.baystudio.droide.core

import com.baystudio.droide.core.DroideHighlightKind as Kind
import com.baystudio.droide.core.DroideSyntaxSemanticEngine.MAX_HIGHLIGHT_SPANS

/** HTML, CSS and scripts share the output budget. Never rescan or copy the document for an embedded language. */
internal class HtmlHighlighting(private val allowStyles: Boolean, startsInsideStyle: Boolean) {
    private var comment = false
    private var inTag = false
    private var rawTag: String? = if (startsInsideStyle) "style" else null
    private var css: CssHighlighting? = if (startsInsideStyle) CssHighlighting() else null
    private var script: DroideSyntaxSemanticEngine.EmbeddedCode? = null
    private var styleAttribute = false
    private var scriptAttribute: String? = null
    private var scriptType: String? = null
    private var scriptLang: String? = null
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
                    script?.scan(line, row, out, i, end)
                    if (end == line.length) return
                    css = null
                    script = null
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
                add(start, name, Kind.TAG_MARK)
                add(name, i, Kind.TAG)
                inTag = true
                scriptType = null
                scriptLang = null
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
                    if (quote == null) recordScriptAttribute(line.substring(start, end))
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
                    scriptAttribute = null
                }
                c.isWhitespace() -> i++
                c == '>' || c == '/' && line.getOrNull(i + 1) == '>' -> {
                    add(i, i + if (c == '/') 2 else 1, Kind.TAG_MARK)
                    if (c == '/') { rawTag = null; i++ }
                    if (rawTag == "style") css = CssHighlighting()
                    if (rawTag == "script") script = scriptCode(scriptLang ?: scriptType)
                    inTag = false
                    afterEquals = false
                    styleAttribute = false
                    scriptAttribute = null
                    i++
                }
                afterEquals -> {
                    val start = i
                    while (i < line.length && line[i] != '>' && !line[i].isWhitespace()) i++
                    recordScriptAttribute(line.substring(start, i))
                    if (styleAttribute) CssHighlighting().scan(line, row, out, start, i)
                    else add(start, i, Kind.STRING)
                    afterEquals = false
                    styleAttribute = false
                    scriptAttribute = null
                }
                c == '=' -> { afterEquals = true; i++ }
                else -> {
                    val start = i
                    while (i < line.length && !line[i].isWhitespace() && line[i] !in "=/><") i++
                    if (start == i) { i++; continue }
                    add(start, i, Kind.ATTRIBUTE)
                    styleAttribute = allowStyles && i - start == 5 && line.regionMatches(start, "style", 0, 5, true)
                    scriptAttribute = if (rawTag != "script") null else
                        scriptAttributes.firstOrNull { it.length == i - start && line.regionMatches(start, it, 0, it.length, true) }
                }
            }
        }
    }

    private fun recordScriptAttribute(value: String) {
        when (scriptAttribute) {
            "type" -> scriptType = value
            "lang" -> scriptLang = value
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
        private val scriptAttributes = listOf("type", "lang")
        private val javaScriptMime = Regex("""(?:text|application)/(?:x-)?(?:java|ecma)script(?:1\.[0-5])?""")
        private val javaScriptTypes = setOf("module", "js", "mjs", "text/jscript", "text/livescript", "text/babel", "babel")
        private val typeScriptTypes = setOf("ts", "mts", "typescript", "text/typescript", "application/typescript")
        private val reactTypes = setOf("jsx", "tsx", "text/jsx", "text/tsx")

        /**
         * A script without a type, a classic or module script, or a Vue/Svelte `lang` uses the
         * standalone file's colors. JSON data blocks use JSON colors; templates and unknown data stay plain.
         */
        internal fun scriptCode(type: String?): DroideSyntaxSemanticEngine.EmbeddedCode? {
            val declared = type?.substringBefore(';')?.trim()?.lowercase().orEmpty()
            val language = when {
                declared.isEmpty() || declared in javaScriptTypes || javaScriptMime.matches(declared) -> "javascript"
                declared in typeScriptTypes -> "typescript"
                declared in reactTypes -> "react"
                declared == "importmap" || declared == "speculationrules" || declared.endsWith("json") -> "json"
                else -> return null
            }
            return DroideSyntaxSemanticEngine.EmbeddedCode(language)
        }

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
