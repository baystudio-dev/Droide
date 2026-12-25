package com.baystudio.droide.core

enum class DroideHighlightKind {
    NORMAL, KEYWORD, COMMENT, STRING, NUMBER, OPERATOR, FUNCTION, TYPE, VARIABLE,
    ANNOTATION, TAG, ATTRIBUTE, PROPERTY, REGEXP, CSS_PROPERTY,
}

data class DroideHighlightSpan(
    val line: Int,
    val start: Int,
    val end: Int,
    val kind: DroideHighlightKind,
    val semantic: Boolean = false,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val strike: Boolean = false,
)

data class DroideHighlightResult(
    val lineCount: Int,
    val spans: List<DroideHighlightSpan>,
    val skippedForSize: Boolean = false,
)

// This is deliberately conservative: malformed or oversized input becomes plain text, never a hot loop.


object DroideSyntaxSemanticEngine {
    const val MAX_HIGHLIGHT_CHARS = 1_048_576
    const val MAX_HIGHLIGHT_SPANS = 20_000

    private enum class Family { C, PYTHON, HASH, SQL, LUA, HTML, CSS, JSON, YAML, MARKDOWN, LISP, PLAIN }
    private class State {
        var blockComment: String? = null
        var tripleQuote: String? = null
        var multilineQuote: Char? = null
    }

    private val commonKeywords = setOf(
        "if", "else", "for", "while", "do", "switch", "case", "break", "continue", "return", "throw", "try", "catch", "finally",
        "class", "interface", "enum", "struct", "trait", "object", "extends", "implements", "new", "this", "super", "public", "private",
        "protected", "internal", "static", "final", "const", "let", "var", "val", "fun", "function", "def", "fn", "func", "void", "async",
        "await", "yield", "import", "from", "export", "package", "module", "namespace", "using", "in", "is", "as", "with", "where", "when",
        "match", "type", "typeof", "sizeof", "true", "false", "null", "nil", "none", "self", "operator", "override", "abstract", "sealed",
        "data", "record", "readonly", "mutable", "unsafe", "extern", "inline", "virtual", "suspend", "synchronized", "volatile", "transient",
    )
    // Lua leaves words such as `new`, `data` and `type` free for names, so it does not share the common set.
    private val luaWords = setOf("and", "break", "do", "else", "elseif", "end", "false", "for", "function", "if", "in",
        "local", "nil", "not", "or", "repeat", "return", "self", "then", "true", "until", "while")
    private val luauStatement = Regex("""(?:export|type|const)(?=\s+(?!(?:and|or|then|do|end|else|elseif|until|in)\b)[A-Za-z_])|continue(?!\s*[=.,:(\[])""")
    private val luauPrimitives = setOf("any", "boolean", "buffer", "never", "number", "string", "thread", "unknown")
    private val perLanguageKeywords = mapOf(
        "python" to setOf("and", "or", "not", "elif", "lambda", "nonlocal", "global", "pass", "raise", "assert", "del", "None", "True", "False"),
        "kotlin" to setOf("companion", "reified", "crossinline", "noinline", "lateinit", "tailrec", "infix", "actual", "expect"),
        "java" to setOf("instanceof", "native", "strictfp", "assert"),
        "rust" to setOf("crate", "impl", "dyn", "move", "mut", "pub", "ref", "loop", "use", "mod", "macro_rules"),
        "go" to setOf("chan", "defer", "fallthrough", "go", "map", "range", "select", "go", "interface"),
        "swift" to setOf("guard", "defer", "protocol", "extension", "associatedtype", "some", "any"),
        "ruby" to setOf("begin", "rescue", "ensure", "unless", "until", "elsif", "end", "require", "include"),
        "lua" to luaWords + "goto",
        "luau" to luaWords,
        "php" to setOf("echo", "foreach", "elseif", "endif", "endforeach", "require", "include", "namespace", "use"),
        "sql" to setOf("select", "from", "where", "join", "left", "right", "inner", "outer", "on", "group", "order", "by", "having", "insert", "into", "update", "delete", "create", "alter", "drop", "table", "index", "values", "set", "distinct", "limit", "offset", "union", "all", "and", "or", "not", "null", "as", "case", "when", "then", "end"),
        "dart" to setOf("mixin", "extension", "required", "late", "factory"),
        "scala" to setOf("given", "implicit", "lazy", "opaque", "extension"),
        "elixir" to setOf("defmodule", "defp", "defmacro", "cond", "unless", "end"),
    )

    fun highlight(
        text: String,
        languageId: String,
        semanticTokens: List<LspSemanticToken> = emptyList(),
        preview: Boolean = false,
    ): DroideHighlightResult {
        val lineCount = text.count { it == '\n' } + 1
        if (text.length > MAX_HIGHLIGHT_CHARS) return DroideHighlightResult(lineCount, emptyList(), skippedForSize = true)
        if (languageId == "plaintext") return DroideHighlightResult(lineCount, emptyList())
        val lines = text.split('\n')
        val declarativeSpans = DeclarativeTextMateRegistry.highlight(text, languageId, MAX_HIGHLIGHT_SPANS)
            ?: if (languageId == "properties") JavaPropertiesHighlighting.highlight(text, MAX_HIGHLIGHT_SPANS)
            else BuiltInEditorGrammars.highlight(text, languageId, MAX_HIGHLIGHT_SPANS)
        val spans = if (declarativeSpans != null) {
            ArrayList<DroideHighlightSpan>(declarativeSpans)
        } else {
            val family = family(languageId)
            val state = State()
            val css = if (family == Family.CSS) CssHighlighting(languageId) else null
            val html = if (family == Family.HTML) HtmlHighlighting(
                allowStyles = languageId != "xml",
                startsInsideStyle = preview && languageId != "xml" && HtmlHighlighting.startsInsideStyle(lines),
            ) else null
            ArrayList<DroideHighlightSpan>(minOf(text.length / 6, MAX_HIGHLIGHT_SPANS)).also { lexical ->
                for ((lineIndex, line) in lines.withIndex()) {
                    if (lexical.size >= MAX_HIGHLIGHT_SPANS) break
                    when {
                        css != null -> css.scan(line, lineIndex, lexical)
                        html != null -> html.scan(line, lineIndex, lexical)
                        family == Family.MARKDOWN -> scanMarkdown(line, lineIndex, lexical)
                        family == Family.JSON -> scanJson(line, lineIndex, languageId == "jsonc", state, lexical)
                        family == Family.YAML -> scanYaml(line, lineIndex, lexical)
                        else -> scanCode(line, lineIndex, languageId, family, state, lexical)
                    }
                }
            }
        }
        val lexical = DroideHighlightResult(lineCount, spans)
        return if (semanticTokens.isEmpty()) lexical else withSemanticTokens(lexical, lines, semanticTokens)
    }

    /**
     * Script content inside HTML, scanned exactly like a standalone file of [languageId].
     * State lives until the closing tag, so comments and template strings never leak into markup.
     */
    internal class EmbeddedCode(private val languageId: String) {
        private val state = State()

        fun scan(line: String, row: Int, out: MutableList<DroideHighlightSpan>, start: Int, end: Int) {
            if (start >= end || out.size >= MAX_HIGHLIGHT_SPANS) return
            // Copy at most this line's segment so a trailing comment cannot cover "</script>".
            val segment = if (start == 0 && end == line.length) line else line.substring(start, end)
            if (languageId == "json") scanJson(segment, row, false, state, out, start)
            else scanCode(segment, row, languageId, family(languageId), state, out, start)
        }
    }

    internal fun withSemanticTokens(lexical: DroideHighlightResult, lines: List<String>, tokens: List<LspSemanticToken>): DroideHighlightResult {
        if (lexical.skippedForSize || tokens.isEmpty() || lexical.spans.size >= MAX_HIGHLIGHT_SPANS) return lexical
        val overlay = ArrayList<DroideHighlightSpan>()
        for (token in tokens) {
            if (lexical.spans.size + overlay.size >= MAX_HIGHLIGHT_SPANS) break
            val line = lines.getOrNull(token.line) ?: continue
            val start = token.startCharacter
            val contentLength = line.length - if (line.endsWith('\r')) 1 else 0
            if (start !in 0 until contentLength || token.length !in 1..(contentLength - start)) continue
            val end = start + token.length
            if ((start > 0 && line[start].isLowSurrogate() && line[start - 1].isHighSurrogate()) ||
                (end < contentLength && line[end].isLowSurrogate() && line[end - 1].isHighSurrogate())) continue
            semanticSpan(token, start, end)?.let(overlay::add)
        }
        return if (overlay.isEmpty()) lexical else lexical.copy(spans = lexical.spans + overlay)
    }

    private fun scanCode(
        line: String, lineIndex: Int, languageId: String, family: Family, state: State,
        out: MutableList<DroideHighlightSpan>, offset: Int = 0,
    ) {
        val own = perLanguageKeywords[languageId].orEmpty()
        val keywords = if (family == Family.LUA) own else commonKeywords + own
        var i = 0
        fun add(start: Int, end: Int, kind: DroideHighlightKind) {
            if (end > start && out.size < MAX_HIGHLIGHT_SPANS) out += DroideHighlightSpan(lineIndex, start + offset, end + offset, kind)
        }
        state.blockComment?.let { endMarker ->
            val end = line.indexOf(endMarker)
            if (end < 0) { add(0, line.length, DroideHighlightKind.COMMENT); return }
            add(0, end + endMarker.length, DroideHighlightKind.COMMENT)
            i = end + endMarker.length
            state.blockComment = null
        }
        state.tripleQuote?.let { marker ->
            val end = line.indexOf(marker)
            if (end < 0) { add(0, line.length, DroideHighlightKind.STRING); return }
            add(0, end + marker.length, DroideHighlightKind.STRING)
            i = end + marker.length
            state.tripleQuote = null
        }
        state.multilineQuote?.let { quote ->
            val close = quoteEnd(line, 0, quote)
            add(0, close?.plus(1) ?: line.length, DroideHighlightKind.STRING)
            if (close == null) return
            i = close + 1
            state.multilineQuote = null
        }
        while (i < line.length && out.size < MAX_HIGHLIGHT_SPANS) {
            if (isLineCommentStart(line, i, family)) { add(i, line.length, DroideHighlightKind.COMMENT); break }
            val block = blockCommentAt(line, i, family)
            if (block != null) {
                val (open, close) = block
                val end = line.indexOf(close, i + open.length)
                if (end < 0) { add(i, line.length, DroideHighlightKind.COMMENT); state.blockComment = close; break }
                add(i, end + close.length, DroideHighlightKind.COMMENT); i = end + close.length; continue
            }
            val triple = if (family == Family.LUA) luaLongClose(line, i) else tripleQuoteAt(line, i, languageId)
            if (triple != null) {
                val end = line.indexOf(triple, i + triple.length)
                if (end < 0) { add(i, line.length, DroideHighlightKind.STRING); state.tripleQuote = triple; break }
                add(i, end + triple.length, DroideHighlightKind.STRING); i = end + triple.length; continue
            }
            val ch = line[i]
            if (ch == '\'' || ch == '"' || (ch == '`' && languageId in setOf("javascript", "typescript", "react", "svelte", "vue", "go", "luau"))) {
                val close = quoteEnd(line, i + 1, ch)
                val end = close?.plus(1) ?: line.length
                val canContinue = (ch == '`' && family != Family.LUA) || languageId in setOf("ruby", "shell") || (languageId == "rust" && ch == '"')
                if (close == null && canContinue) state.multilineQuote = ch
                add(i, end, DroideHighlightKind.STRING); i = end; continue
            }
            if (ch.isDigit()) {
                val j = numberEnd(line, i)
                add(i, j, DroideHighlightKind.NUMBER); i = j; continue
            }
            if (ch == '@' && i + 1 < line.length && isIdentifierStart(line[i + 1])) {
                var j = i + 2; while (j < line.length && isIdentifierPart(line[j])) j++
                add(i, j, DroideHighlightKind.ANNOTATION); i = j; continue
            }
            if (isIdentifierStart(ch) || (ch == '$' && languageId in setOf("php", "javascript", "typescript", "react"))) {
                var j = i + 1; while (j < line.length && isIdentifierPart(line[j])) j++
                val word = line.substring(i, j)
                val keywordHit = word in keywords || (languageId == "sql" && word.lowercase() in perLanguageKeywords["sql"].orEmpty()) ||
                    (languageId == "luau" && isLuauStatementWord(line, i, j))
                if (keywordHit) add(i, j, DroideHighlightKind.KEYWORD)
                else {
                    var k = j; while (k < line.length && line[k].isWhitespace()) k++
                    when {
                        k < line.length && line[k] == '(' -> add(i, j, DroideHighlightKind.FUNCTION)
                        word.firstOrNull()?.isUpperCase() == true && family == Family.C -> add(i, j, DroideHighlightKind.TYPE)
                        languageId == "luau" && isLuauType(line, i, word, line.getOrNull(k)) -> add(i, j, DroideHighlightKind.TYPE)
                    }
                }
                i = j; continue
            }
            if (!ch.isWhitespace() && ch in "+-*/%=!<>:&|^~?.;,()[]{}") add(i, i + 1, DroideHighlightKind.OPERATOR)
            i++
        }
    }

    private fun scanJson(
        line: String, lineIndex: Int, comments: Boolean, state: State,
        out: MutableList<DroideHighlightSpan>, offset: Int = 0,
    ) {
        var i = 0
        fun add(a: Int, b: Int, k: DroideHighlightKind) {
            if (b > a && out.size < MAX_HIGHLIGHT_SPANS) out += DroideHighlightSpan(lineIndex, a + offset, b + offset, k)
        }
        if (comments && state.blockComment != null) {
            val end = line.indexOf("*/")
            if (end < 0) { add(0, line.length, DroideHighlightKind.COMMENT); return }
            i = end + 2
            add(0, i, DroideHighlightKind.COMMENT)
            state.blockComment = null
        }
        while (i < line.length && out.size < MAX_HIGHLIGHT_SPANS) {
            val ch = line[i]
            if (comments && line.startsWith("//", i)) {
                add(i, line.length, DroideHighlightKind.COMMENT)
                break
            } else if (comments && line.startsWith("/*", i)) {
                val end = line.indexOf("*/", i + 2)
                if (end < 0) { add(i, line.length, DroideHighlightKind.COMMENT); state.blockComment = "*/"; break }
                add(i, end + 2, DroideHighlightKind.COMMENT)
                i = end + 2
            } else if (ch == '"') {
                val e = scanQuoted(line, i, ch)
                var k = e; while (k < line.length && line[k].isWhitespace()) k++
                add(i, e, if (k < line.length && line[k] == ':') DroideHighlightKind.PROPERTY else DroideHighlightKind.STRING)
                i = e
            } else if (ch.isDigit() || (ch == '-' && i + 1 < line.length && line[i + 1].isDigit())) {
                val j = numberEnd(line, if (ch == '-') i + 1 else i, json = true)
                add(i, j, DroideHighlightKind.NUMBER); i = j
            } else if (line.startsWith("true", i) || line.startsWith("false", i) || line.startsWith("null", i)) {
                val len = when { line.startsWith("false", i) -> 5; line.startsWith("true", i) -> 4; else -> 4 }
                add(i, i + len, DroideHighlightKind.KEYWORD); i += len
            } else { if (!ch.isWhitespace() && ch in "{}[],:" ) add(i, i + 1, DroideHighlightKind.OPERATOR); i++ }
        }
    }

    private fun scanYaml(line: String, lineIndex: Int, out: MutableList<DroideHighlightSpan>) {
        var i = 0
        var colon = -1
        while (i < line.length && out.size < MAX_HIGHLIGHT_SPANS) {
            val ch = line[i]
            if (ch == '#' && (i == 0 || line[i - 1].isWhitespace())) {
                out += DroideHighlightSpan(lineIndex, i, line.length, DroideHighlightKind.COMMENT)
                break
            }
            if (ch == ':' && colon < 0 && (i + 1 == line.length || line[i + 1].isWhitespace())) colon = i
            if (ch == '\'' || ch == '"') {
                val e = if (ch == '"') scanQuoted(line, i, ch) else yamlSingleQuoteEnd(line, i)
                out += DroideHighlightSpan(lineIndex, i, e, DroideHighlightKind.STRING)
                i = e
            } else if (ch.isDigit()) {
                val j = numberEnd(line, i)
                out += DroideHighlightSpan(lineIndex, i, j, DroideHighlightKind.NUMBER)
                i = j
            } else i++
        }
        if (colon > 0 && out.size < MAX_HIGHLIGHT_SPANS) {
            val start = line.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)
            if (start < colon) out += DroideHighlightSpan(lineIndex, start, colon, DroideHighlightKind.PROPERTY)
        }
    }

    private fun yamlSingleQuoteEnd(line: String, start: Int): Int {
        var i = start + 1
        while (i < line.length) {
            if (line[i++] != '\'') continue
            if (i == line.length || line[i] != '\'') return i
            i++
        }
        return line.length
    }

    private fun scanMarkdown(line: String, lineIndex: Int, out: MutableList<DroideHighlightSpan>) {
        val trim = line.indexOfFirst { !it.isWhitespace() }.let { if (it < 0) line.length else it }
        var hashes = trim
        while (hashes < line.length && line[hashes] == '#') hashes++
        if (hashes > trim && hashes - trim <= 6 && hashes < line.length && line[hashes].isWhitespace()) {
            out += DroideHighlightSpan(lineIndex, trim, line.length, DroideHighlightKind.KEYWORD, bold = true)
            return
        }
        var i = 0
        while (i < line.length && out.size < MAX_HIGHLIGHT_SPANS) {
            if (line[i] == '`') {
                val fence = if (line.startsWith("```", i)) "```" else "`"
                val end = line.indexOf(fence, i + fence.length).let { if (it < 0) line.length else it + fence.length }
                out += DroideHighlightSpan(lineIndex, i, end, DroideHighlightKind.STRING); i = end
            } else if (line[i] == '[') {
                val close = line.indexOf(']', i + 1); if (close > i) { out += DroideHighlightSpan(lineIndex, i, close + 1, DroideHighlightKind.ATTRIBUTE); i = close + 1 } else i++
            } else i++
        }
    }

    private fun semanticSpan(token: LspSemanticToken, start: Int, end: Int): DroideHighlightSpan? {
        val kind = when (token.type) {
            "keyword", "modifier" -> DroideHighlightKind.KEYWORD
            "comment" -> DroideHighlightKind.COMMENT
            "string" -> DroideHighlightKind.STRING
            "number" -> DroideHighlightKind.NUMBER
            "regexp" -> DroideHighlightKind.REGEXP
            "operator" -> DroideHighlightKind.OPERATOR
            "function", "method", "macro" -> DroideHighlightKind.FUNCTION
            "type", "class", "enum", "interface", "struct", "typeParameter", "namespace" -> DroideHighlightKind.TYPE
            "property", "enumMember", "event", "tomlArrayKey", "tomlTableKey" -> DroideHighlightKind.PROPERTY
            "decorator" -> DroideHighlightKind.ANNOTATION
            "parameter", "variable", "label" -> DroideHighlightKind.VARIABLE
            else -> return null
        }
        val mods = token.modifiers
        return DroideHighlightSpan(
            line = token.line, start = start, end = end, kind = kind, semantic = true,
            bold = "declaration" in mods || "definition" in mods,
            italic = "readonly" in mods || "static" in mods || "abstract" in mods,
            strike = "deprecated" in mods,
        )
    }

    private fun isLineCommentStart(line: String, i: Int, family: Family): Boolean = when (family) {
        Family.C -> line.startsWith("//", i)
        Family.PYTHON, Family.HASH -> line[i] == '#'
        Family.SQL -> line.startsWith("--", i)
        Family.LUA -> line.startsWith("--", i) && luaLongClose(line, i + 2) == null
        Family.LISP -> line[i] == ';'
        else -> false
    }

    private fun blockCommentAt(line: String, i: Int, family: Family): Pair<String, String>? = when {
        (family == Family.C || family == Family.SQL) && line.startsWith("/*", i) -> "/*" to "*/"
        family == Family.LUA && line.startsWith("--", i) -> luaLongClose(line, i + 2)?.let { "--$it" to it }
        else -> null
    }

    /** The end of a long bracket opened at [i], such as `]]` for `[[` or `]=]` for `[=[`. Both sides have the same length. */
    private fun luaLongClose(line: String, i: Int): String? {
        if (line.getOrNull(i) != '[') return null
        var j = i + 1
        while (j < line.length && line[j] == '=') j++
        return if (line.getOrNull(j) == '[') "]" + "=".repeat(j - i - 1) + "]" else null
    }

    private fun previousVisible(line: String, before: Int): Int {
        var i = before - 1
        while (i >= 0 && line[i].isWhitespace()) i--
        return i
    }

    /** `type`, `export`, `const` and `continue` are ordinary names in Luau unless they start a statement. */
    private fun isLuauStatementWord(line: String, start: Int, end: Int): Boolean {
        if (luauStatement.matchAt(line, start)?.range?.last != end - 1) return false
        val previous = previousVisible(line, start)
        return previous < 0 || line[previous] !in ".:"
    }

    /** Names after `:`, `::`, `->` or `type`, and primitive names inside a larger type. */
    private fun isLuauType(line: String, start: Int, word: String, next: Char?): Boolean {
        val previous = previousVisible(line, start)
        if (previous < 0) return false
        if (line[previous] == ':') return next == null || next !in "\"'`{"
        if (line[previous] == '>' && previous > 0 && line[previous - 1] == '-') return true
        if (previous >= 3 && line.startsWith("type", previous - 3) && isLuauStatementWord(line, previous - 3, previous + 1) &&
            (previous == 3 || !isIdentifierPart(line[previous - 4]))) return true
        return word in luauPrimitives && line[previous] in "<|&,{(?=" && (next == null || next in ">|&}),?")
    }

    private fun tripleQuoteAt(line: String, i: Int, languageId: String): String? = when {
        languageId == "python" && line.startsWith("\"\"\"", i) -> "\"\"\""
        languageId == "python" && line.startsWith("'''", i) -> "'''"
        languageId == "kotlin" && line.startsWith("\"\"\"", i) -> "\"\"\""
        else -> null
    }

    private fun scanQuoted(line: String, start: Int, quote: Char): Int =
        quoteEnd(line, start + 1, quote)?.plus(1) ?: line.length

    private fun quoteEnd(line: String, from: Int, quote: Char): Int? {
        var i = from
        var escaped = false
        while (i < line.length) {
            val c = line[i]
            if (!escaped && c == quote) return i
            if (!escaped && c == '\\') escaped = true else escaped = false
            i++
        }
        return null
    }

    private fun isIdentifierStart(c: Char) = c == '_' || c.isLetter()
    private val codeNumber = Regex("""(?:0[xX][0-9a-fA-F_]+(?:\.[0-9a-fA-F_]+)?(?:[pP][+-]?[0-9_]+)?|0[bB][01_]+|0[oO][0-7_]+|[0-9][0-9_]*(?:\.[0-9_]+)?(?:[eE][+-]?[0-9][0-9_]*)?)(?:[uU](?:[lL]{1,2})?|[lL]{1,2}[uU]?|[fFdDnN])?(?![A-Za-z0-9_])""")
    private val decimalNumber = Regex("""[0-9]+(?:\.[0-9]+)?(?:[eE][+-]?[0-9]+)?""")
    private fun numberEnd(line: String, start: Int, json: Boolean = false): Int =
        (if (json) decimalNumber else codeNumber).matchAt(line, start)?.range?.last?.plus(1)
            ?: decimalNumber.matchAt(line, start)?.range?.last?.plus(1) ?: start + 1
    private fun isIdentifierPart(c: Char) = c == '_' || c == '$' || c.isLetterOrDigit()

    private fun family(id: String): Family = when (id) {
        "python" -> Family.PYTHON
        "ruby", "shell", "r", "perl", "powershell", "makefile", "dockerfile", "properties", "ini", "toml" -> Family.HASH
        "sql" -> Family.SQL
        "lua", "luau" -> Family.LUA
        "html", "xml", "vue", "svelte" -> Family.HTML
        "css", "scss", "less" -> Family.CSS
        "json", "jsonc" -> Family.JSON
        "yaml" -> Family.YAML
        "markdown" -> Family.MARKDOWN
        "clojure" -> Family.LISP
        "plaintext" -> Family.PLAIN
        else -> Family.C
    }
}
