package com.baystudio.droide.core

enum class DroideHighlightKind {
    NORMAL, KEYWORD, COMMENT, STRING, NUMBER, OPERATOR, FUNCTION, TYPE, VARIABLE,
    ANNOTATION, TAG, ATTRIBUTE, PROPERTY, REGEXP, CSS_PROPERTY, CSS_VALUE, SELECTOR, PARAMETER,
    /** Words that steer the program, such as `if`, `return` and `import`. */
    CONTROL,
    /** Built-in values, word operators and modifiers, such as `true`, `null`, `not` and `private`. */
    LANGUAGE,
    /** Names that never change their meaning, such as `this` and `MAX_SIZE`. */
    CONSTANT,
    /** `<`, `</`, `>` and `/>` around a tag. */
    TAG_MARK,
    BRACKET_1, BRACKET_2, BRACKET_3;

    /** Marks give up their color first when a long file runs out of spans. */
    val isMark: Boolean get() = this == OPERATOR || this >= TAG_MARK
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

/**
 * Colors found so far, at most [limit]. Punctuation takes most of them, so a file that reaches the
 * limit gives up the color of its punctuation and keeps words, text and comments colored further down.
 */
internal class HighlightSpans(private val limit: Int, capacity: Int) : ArrayList<DroideHighlightSpan>(capacity) {
    private var punctuation = true

    override fun add(element: DroideHighlightSpan): Boolean {
        if (punctuation && size >= limit - 1) {
            punctuation = false
            removeAll { it.kind.isMark }
        }
        return (punctuation || !element.kind.isMark) && super.add(element)
    }
}

/** Colors each pair of brackets by its depth. A closing bracket without its partner stays plain. */
internal class BracketPairs {
    private val open = CharArray(128)
    private var size = 0

    fun kind(bracket: Char): DroideHighlightKind? {
        val partner = when (bracket) { ')' -> '('; ']' -> '['; '}' -> '{'; else -> null }
        if (partner == null) {
            if (size == open.size) return null
            open[size] = bracket
            return colors[size++ % colors.size]
        }
        var at = size - 1
        while (at >= 0 && open[at] != partner) at--
        if (at < 0) return null
        size = at
        return colors[at % colors.size]
    }

    private companion object {
        val colors = arrayOf(DroideHighlightKind.BRACKET_1, DroideHighlightKind.BRACKET_2, DroideHighlightKind.BRACKET_3)
    }
}

// This is deliberately conservative: malformed or oversized input becomes plain text, never a hot loop.


object DroideSyntaxSemanticEngine {
    const val MAX_HIGHLIGHT_CHARS = 1_048_576
    const val MAX_HIGHLIGHT_SPANS = 20_000

    private enum class Family { CODE, HTML, CSS, JSON, YAML, MARKDOWN }
    /** What is still open at the end of a line. [lines] allows a heredoc to be believed only when its end really exists. */
    private class State(val lines: List<String> = emptyList()) {
        var blockComment: String? = null
        var tripleQuote: String? = null
        var multilineQuote: Char? = null
        var quoteEscapes = true
        /** The text continues only while each line ends with a backslash. */
        var quoteContinued = false
        var documentation = false
        val heredocs = ArrayDeque<Heredoc>()
        val unfinished = HashSet<String>()
        var delimiter: Delimiter? = null
        /** Text around `<?php ... ?>`. */
        var markup = false
        val brackets = BracketPairs()
        /** Open JSX elements. A value inside `{ }` can hold the next one. */
        val jsx = ArrayDeque<JsxMarkup>()
    }
    private class Heredoc(val end: String, val indented: Boolean)
    private class Delimiter(val open: Char, val close: Char, var depth: Int = 1)

    private val luauStatement = Regex("""(?:export|type|const)(?=\s+(?!(?:and|or|then|do|end|else|elseif|until|in)\b)[A-Za-z_])|continue(?!\s*[=.,:(\[])""")
    private val luauPrimitives = setOf("any", "boolean", "buffer", "never", "number", "string", "thread", "unknown")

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
            val state = State(lines)
            val css = if (family == Family.CSS) CssHighlighting(languageId) else null
            val html = if (family == Family.HTML) HtmlHighlighting(
                allowStyles = languageId != "xml",
                startsInsideStyle = preview && languageId != "xml" && HtmlHighlighting.startsInsideStyle(lines),
            ) else null
            HighlightSpans(MAX_HIGHLIGHT_SPANS, minOf(text.length / 6, MAX_HIGHLIGHT_SPANS)).also { lexical ->
                for ((lineIndex, line) in lines.withIndex()) {
                    if (lexical.size >= MAX_HIGHLIGHT_SPANS) break
                    when {
                        css != null -> css.scan(line, lineIndex, lexical)
                        html != null -> html.scan(line, lineIndex, lexical)
                        family == Family.MARKDOWN -> scanMarkdown(line, lineIndex, lexical)
                        family == Family.JSON -> scanJson(line, lineIndex, languageId == "jsonc", state, lexical)
                        family == Family.YAML -> scanYaml(line, lineIndex, lexical)
                        else -> scanCode(line, lineIndex, languageId, state, lexical)
                    }
                }
            }
        }
        val lexical = DroideHighlightResult(lineCount, spans)
        return if (semanticTokens.isEmpty()) lexical else withSemanticTokens(lexical, lines, semanticTokens)
    }

    /** Whether text typed after [line] would belong to a comment that starts on this line. */
    internal fun endsInComment(line: String, languageId: String): Boolean {
        if (languageId == "properties" || languageId in BuiltInEditorGrammars.languageIds())
            return line.trimStart().firstOrNull().let { it == '#' || it == ';' && languageId == "ini" }
        val spans = ArrayList<DroideHighlightSpan>()
        when (family(languageId)) {
            Family.CODE -> scanCode(line, 0, languageId, State(), spans)
            Family.YAML -> scanYaml(line, 0, spans)
            else -> return false
        }
        return spans.any { it.kind == DroideHighlightKind.COMMENT && it.end == line.length }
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
            else scanCode(segment, row, languageId, state, out, start)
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
            semanticSpan(token, line, start, end)?.let(overlay::add)
        }
        return if (overlay.isEmpty()) lexical else lexical.copy(spans = lexical.spans + overlay)
    }

    private fun scanCode(
        line: String, lineIndex: Int, languageId: String, state: State, out: MutableList<DroideHighlightSpan>, offset: Int = 0,
    ) {
        val rules = SyntaxRules.of(languageId)
        val lua = languageId == "lua" || languageId == "luau"
        var i = 0
        fun add(start: Int, end: Int, kind: DroideHighlightKind) {
            if (end > start && out.size < MAX_HIGHLIGHT_SPANS) out += DroideHighlightSpan(lineIndex, start + offset, end + offset, kind)
        }
        state.heredocs.firstOrNull()?.let { heredoc ->
            add(0, line.length, DroideHighlightKind.STRING)
            if (endsHeredoc(line, heredoc, languageId)) state.heredocs.removeFirst()
            return
        }
        val documentation = rules.documentation
        if (documentation != null && (state.documentation || startsDocumentation(line, documentation.first))) {
            add(0, line.length, DroideHighlightKind.COMMENT)
            state.documentation = !line.startsWith(documentation.second)
            if (line.startsWith("__")) state.blockComment = "\n"
            return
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
            val close = quoteEnd(line, 0, quote, rules.escape.takeIf { state.quoteEscapes })
            add(0, close?.plus(1) ?: line.length, DroideHighlightKind.STRING)
            if (close == null) {
                if (state.quoteContinued && !endsWithBackslash(line)) state.multilineQuote = null
                return
            }
            i = close + 1
            state.multilineQuote = null
        }
        state.delimiter?.let { open ->
            i = delimitedEnd(line, 0, open)
            add(0, i, DroideHighlightKind.STRING)
            if (open.depth > 0) return
            state.delimiter = null
        }
        var first = i == 0
        // In a shell, words are keywords only where a command may start, and `in` only after `for`, `case` or `select`.
        var command = true
        var loop = false
        var regexMisses = 0
        // The name after `class`, `struct` and similar words.
        var typeName = -1
        while (i < line.length && out.size < MAX_HIGHLIGHT_SPANS) {
            val jsx = state.jsx.lastOrNull()
            if (jsx != null && !jsx.inCode) {
                i = jsx.scan(line, i, ::add)
                if (jsx.ended) state.jsx.removeLast()
                first = false
                continue
            }
            val ch = line[i]
            if (ch.isWhitespace()) { i++; continue }
            val leading = first
            first = leading && ch == '-' && languageId == "makefile"
            if (rules.marks(ch)) {
                val block = (if (lua) longComment(line, i, "--") else if (languageId == "cmake") longComment(line, i, "#") else null)
                    ?: rules.blocks.firstOrNull { line.startsWith(it.first, i) }
                if (block != null) {
                    val end = line.indexOf(block.second, i + block.first.length)
                    if (end < 0) { add(i, line.length, DroideHighlightKind.COMMENT); state.blockComment = block.second; break }
                    add(i, end + block.second.length, DroideHighlightKind.COMMENT); i = end + block.second.length; continue
                }
                if (startsComment(line, i, rules, languageId)) { add(i, line.length, DroideHighlightKind.COMMENT); break }
            }
            if (languageId == "vim" && ch == '"' && (leading || quoteEnd(line, i + 1, ch) == null)) {
                add(i, line.length, DroideHighlightKind.COMMENT); break
            }
            if (languageId == "php") {
                if (line.startsWith("?>", i)) state.markup = true
                else if (line.startsWith("<?", i)) state.markup = false
                else if (lineIndex == 0 && leading && ch == '<') state.markup = true
            }
            val triple = when {
                lua || languageId == "cmake" -> luaLongClose(line, i)?.let { it to it.length }
                rules.triples.isNotEmpty() && ch in "\"'" -> rules.triples.firstOrNull { line.startsWith(it, i) }?.let { it to it.length }
                else -> null
            } ?: rawClose(line, i, languageId)
            if (triple != null) {
                val (marker, opening) = triple
                val end = line.indexOf(marker, i + opening)
                if (end < 0) { add(i, line.length, DroideHighlightKind.STRING); state.tripleQuote = marker; break }
                add(i, end + marker.length, DroideHighlightKind.STRING); i = end + marker.length; continue
            }
            if (rules.regex && ch == '/' && regexMisses < 32 && startsRegex(line, i, languageId)) {
                val end = regexEnd(line, i)
                if (end != null) { add(i, end, DroideHighlightKind.REGEXP); i = end; continue }
                if (languageId == "perl" && previousVisible(line, i).let { it > 0 && line[it] == '~' }) {
                    add(i, line.length, DroideHighlightKind.REGEXP); state.delimiter = Delimiter('/', '/'); break
                }
                regexMisses++
            }
            if (isPlainMark(line, i, languageId)) { i += 2; continue }
            if (languageId == "latex" && ch == '\\') {
                var j = i + 1; while (j < line.length && (line[j].isLetter() || line[j] == '@')) j++
                add(i, j, DroideHighlightKind.KEYWORD); i = j; continue
            }
            if (ch == '<' && rules.jsx && JsxMarkup.startsAt(line, i)) { state.jsx.addLast(JsxMarkup()); continue }
            if (ch == rules.directive && leading && rules.directives.isNotEmpty()) {
                var a = i + 1; while (a < line.length && line[a] == ' ') a++
                var b = a; while (b < line.length && isIdentifierPart(line[b])) b++
                val word = line.substring(a, b)
                if (word in rules.directives) {
                    add(i, b, DroideHighlightKind.CONTROL)
                    if (ch == '#' && word in freeTextDirectives) return
                    i = b
                    val open = line.indexOf('<', b)
                    if (ch == '#' && word.startsWith("i") && word != "if" && open > 0 && line.substring(b, open).isBlank()) {
                        val close = line.indexOf('>', open).let { if (it < 0) line.length else it + 1 }
                        add(open, close, DroideHighlightKind.STRING); i = close
                    }
                    continue
                }
            }
            if (ch in rules.chars) {
                val end = characterEnd(line, i)
                if (end != null) add(i, end, DroideHighlightKind.STRING)
                i = end ?: (i + 1); continue
            }
            if (ch in rules.quotes && !(rules.regex && ch == '\'' && isGluedToName(line, i, rules))) {
                val verbatim = languageId == "csharp" && i > 0 && (line[i - 1] == '@' || (i > 1 && line[i - 1] == '$' && line[i - 2] == '@'))
                val raw = i > 0 && line[i - 1] == 'r' && (languageId == "rust" || languageId == "dart")
                val escapes = !verbatim && !raw && (ch !in rules.literal || (i > 0 && line[i - 1] == '$'))
                val close = quoteEnd(line, i + 1, ch, rules.escape.takeIf { escapes })
                if (close == null && ch == '`' && rules.regex && !startsTemplate(line, i, rules)) { i++; continue }
                val spans = verbatim || ch in rules.spanning
                if (close == null && !state.markup && (spans || escapes && rules.escape == '\\' && endsWithBackslash(line))) {
                    state.multilineQuote = ch; state.quoteEscapes = escapes; state.quoteContinued = !spans
                }
                val end = close?.plus(1) ?: line.length
                add(i, end, DroideHighlightKind.STRING); i = end; command = false; continue
            }
            if (ch == '<' && rules.heredoc != null) {
                val match = rules.heredoc.matchAt(line, i)
                if (match != null && openHeredoc(state, lineIndex, match, languageId)) {
                    add(i, match.range.last + 1, DroideHighlightKind.STRING); i = match.range.last + 1; continue
                }
            }
            if (ch.isDigit()) {
                val j = numberEnd(line, i)
                add(i, j, DroideHighlightKind.NUMBER); i = j; continue
            }
            if (ch == '@') {
                if (rules.heredoc?.matchAt(line, i)?.let { openHeredoc(state, lineIndex, it, languageId) } == true) {
                    add(i, line.length, DroideHighlightKind.STRING); break
                }
                if (i + 1 < line.length && isIdentifierStart(line[i + 1])) {
                    var j = i + 2; while (j < line.length && isIdentifierPart(line[j])) j++
                    when (languageId) {
                        "objectivec" -> add(i, j, DroideHighlightKind.KEYWORD)
                        "ruby", "perl" -> Unit
                        else -> add(i, j, DroideHighlightKind.ANNOTATION)
                    }
                    i = j; continue
                }
            }
            val opening = delimitedStart(line, i, languageId)
            if (opening != null) {
                val end = delimitedEnd(line, opening.first, opening.second)
                add(i, end, DroideHighlightKind.STRING); i = end
                if (opening.second.depth > 0) state.delimiter = opening.second
                continue
            }
            if (isIdentifierStart(ch) || ch == '$') {
                var j = i + 1; while (j < line.length && (isIdentifierPart(line[j]) || line[j] in rules.nameChars)) j++
                if (j < line.length && line[j] in "?!" && (languageId == "ruby" || languageId == "elixir") && line.getOrNull(j + 1) != '=') j++
                val word = line.substring(i, j)
                var k = j; while (k < line.length && line[k].isWhitespace()) k++
                val next = line.getOrNull(k)
                val keyword = if (lua) word in rules.words || (languageId == "luau" && isLuauStatementWord(line, i, j))
                    else isKeyword(line, i, j, word, k, rules, leading, languageId) &&
                        (languageId != "shell" || if (word == "in") loop else command)
                when {
                    keyword -> add(i, j, SyntaxRules.keywordKind(word, languageId))
                    ch == '$' && languageId != "javascript" && languageId != "typescript" && languageId != "react" -> Unit
                    word in rules.types && isTypePosition(line, i) || i == typeName -> add(i, j, DroideHighlightKind.TYPE)
                    languageId == "assembly" && leading && next != ':' -> add(i, j, DroideHighlightKind.KEYWORD)
                    next == '(' -> add(i, j, DroideHighlightKind.FUNCTION)
                    languageId == "rust" && (line.startsWith("!(", j) || line.startsWith("![", j)) -> add(i, j, DroideHighlightKind.FUNCTION)
                    ch.isUpperCase() && rules.constants && isConstantName(line, i, word) -> add(i, j, DroideHighlightKind.CONSTANT)
                    ch.isUpperCase() && rules.capitalTypes -> add(i, j, DroideHighlightKind.TYPE)
                    languageId == "luau" && isLuauType(line, i, word, next) -> add(i, j, DroideHighlightKind.TYPE)
                }
                command = keyword
                if (keyword) {
                    loop = word == "for" || word == "case" || word == "select"
                    if (word in typeWords) typeName = k
                }
                i = j; continue
            }
            if (ch in "()[]{}") {
                state.brackets.kind(ch)?.let { add(i, i + 1, it) }
                if (jsx != null && ch in "{}") jsx.brace(ch)
            }
            if (ch in ";&|(){}!") command = true
            i++
        }
    }

    private val typeWords = setOf("class", "struct", "interface", "enum", "union", "trait", "protocol", "object", "record", "type", "typealias", "actor", "extension")

    /** `MAX_SIZE`, but neither a type parameter such as `T` nor a type such as `URL` in `val a: URL`. */
    private fun isConstantName(line: String, start: Int, word: String): Boolean {
        if (word.length < 2 || word.any { it.isLowerCase() }) return false
        val previous = previousVisible(line, start)
        return previous < 0 || line[previous] != ':' && !(line[previous] == '<' && previous == start - 1)
    }

    private val freeTextDirectives = setOf("error", "warning", "region", "endregion", "pragma")
    private val memberKeywords = setOf("class", "this", "super", "await", "self", "Self", "init")

    private fun isKeyword(line: String, start: Int, end: Int, word: String, next: Int, rules: SyntaxRules, leading: Boolean, id: String): Boolean {
        val key = if (rules.ignoreCase) word.lowercase() else word
        if (key !in rules.words) {
            if (leading && (if (id == "dockerfile") word.lowercase() else word) in rules.leading) return true
            // A soft keyword needs a name, text or a block after it: `data class`, `from "x"`, `get { }`.
            if (word !in rules.soft || next <= end || next >= line.length) return false
            val after = line[next]
            if (!isIdentifierStart(after) && after !in "\"'`{[*$@") return false
        }
        val before = line.getOrNull(start - 1)
        if (before == '.' && line.getOrNull(start - 2) != '.' && (word !in memberKeywords || id == "ruby")) return false
        if (before == '>' && line.getOrNull(start - 2) == '-' && (id == "php" || id == "perl")) return false
        if (id == "perl" && before != null && before in "$@%&") return false
        if (id == "php" && before == '$') return false
        if (id == "ruby" || id == "elixir") {
            if (before == ':' && line.getOrNull(start - 2) != ':') return false
            if (id == "ruby" && line.getOrNull(end) == ':' && line.getOrNull(end + 1) != ':') return false
        }
        return true
    }

    private val typeStatement = Regex("""\s*(?:export\s+)?type\s""")

    private fun isTypePosition(line: String, start: Int): Boolean {
        val previous = previousVisible(line, start)
        if (previous < 0) return false
        if (line[previous] == '=') return typeStatement.matchAt(line, 0) != null
        return line[previous] in ":|&<>,(" || previous > 1 && line[previous - 2].isWhitespace() &&
            (line.startsWith("as", previous - 1) || line.startsWith("is", previous - 1))
    }

    private fun startsComment(line: String, i: Int, rules: SyntaxRules, id: String): Boolean {
        val mark = rules.comments.firstOrNull { line.startsWith(it, i) || (it.endsWith(' ') && i + 1 == line.length && line[i] == it[0]) } ?: return false
        if (mark != "#") return true
        val before = line.getOrNull(i - 1)
        return when (id) {
            "shell", "dockerfile", "powershell" -> before == null || before.isWhitespace() || before in ";&|()"
            "perl" -> before == null || before !in "$@{"
            "php" -> line.getOrNull(i + 1) != '['
            else -> true
        }
    }

    /** `=begin` in Ruby. In Perl every `=word` at the start of a line opens documentation. */
    private fun startsDocumentation(line: String, mark: String): Boolean =
        line.startsWith(mark) && (mark.length > 1 || line.getOrNull(1)?.isLetter() == true) || mark == "=" && (line == "__END__" || line == "__DATA__")

    private fun openHeredoc(state: State, row: Int, match: MatchResult, id: String): Boolean {
        val end = when (id) { "powershell" -> match.groupValues[2] + "@"; else -> match.groupValues[2] }
        if (end in state.unfinished || state.unfinished.size >= 32) return false
        val heredoc = Heredoc(end, id != "powershell" && match.groupValues[1].isNotEmpty())
        for (next in row + 1 until state.lines.size) if (endsHeredoc(state.lines[next], heredoc, id)) { state.heredocs += heredoc; return true }
        state.unfinished += end
        return false
    }

    private fun endsHeredoc(line: String, heredoc: Heredoc, id: String): Boolean {
        var a = 0
        if (heredoc.indented) while (a < line.length && line[a].isWhitespace()) a++
        if (!line.startsWith(heredoc.end, a)) return false
        val after = a + heredoc.end.length
        return if (id == "php" || id == "powershell") after == line.length || !isIdentifierPart(line[after])
            else (after until line.length).all { line[it].isWhitespace() }
    }

    /** The end of a raw string that starts at [i] and the length of its opening, such as `)"` for `R"(` or `"#` for `r#"`. */
    private fun rawClose(line: String, i: Int, id: String): Pair<String, Int>? {
        if (line[i] == '"' && id == "cpp" && line.getOrNull(i - 1) == 'R') {
            val open = line.indexOf('(', i)
            return if (open in i + 1..i + 17) ")" + line.substring(i + 1, open) + "\"" to open - i + 1 else null
        }
        if (line[i] == '#' && (id == "rust" && line.getOrNull(i - 1) == 'r' || id == "swift")) {
            var j = i; while (j < line.length && j < i + 16 && line[j] == '#') j++
            if (line.getOrNull(j) == '"') return "\"" + "#".repeat(j - i) to j - i + 1
        }
        return null
    }

    /** Marks that lose their meaning: `\"` outside text, `$"` in Ruby, Perl and Erlang, `?"` in Elixir. */
    private fun isPlainMark(line: String, i: Int, id: String): Boolean {
        val next = line.getOrNull(i + 1) ?: return false
        return when (line[i]) {
            '\\' -> !isIdentifierPart(next)
            '$' -> id == "erlang" || (id == "ruby" || id == "perl") && next in "\"'`/&,;.!@\\#"
            '?' -> id == "elixir" && next in "\"'#" && (i == 0 || !isIdentifierPart(line[i - 1]))
            else -> false
        }
    }

    private val regexWords = setOf("return", "typeof", "case", "in", "of", "do", "else", "void", "delete", "instanceof", "throw", "await", "yield",
        "if", "unless", "when", "and", "or", "not", "while", "until", "elsif", "split", "grep", "x")

    private fun startsRegex(line: String, i: Int, id: String): Boolean {
        val next = line.getOrNull(i + 1)
        if (next == null || next == '>' && id != "ruby" && id != "perl") return false
        val previous = previousVisible(line, i)
        if (previous < 0) return !next.isWhitespace()
        val before = line[previous]
        if (!isIdentifierPart(before)) return before !in ")]}\"'`<" || id == "perl" && before == '{'
        var a = previous; while (a > 0 && isIdentifierPart(line[a - 1])) a--
        if (line.substring(a, previous + 1) in regexWords) return true
        // `puts /x/` against `a / b`: only Ruby allows a call without brackets here.
        return id == "ruby" && previous < i - 1 && !next.isWhitespace() && next != '='
    }

    private fun regexEnd(line: String, start: Int): Int? {
        var group = false
        var i = start + 1
        while (i < line.length) {
            when (line[i]) {
                '\\' -> i++
                '[' -> group = true
                ']' -> group = false
                '/' -> if (!group) { i++; while (i < line.length && line[i].isLetter()) i++; return i }
            }
            i++
        }
        return null
    }

    /** Quotes that take a delimiter of choice: `qw(a b)` in Perl, `%w[a b]` in Ruby, `~r/x/` in Elixir. */
    private fun delimitedStart(line: String, i: Int, id: String): Pair<Int, Delimiter>? {
        val before = line.getOrNull(i - 1)
        var j = i
        when (id) {
            "perl" -> {
                if (line[i] !in "qmsty" || before != null && (isIdentifierPart(before) || before in "@%&>-:$")) return null
                while (j < line.length && line[j].isLetter()) j++
                if (line.substring(i, j) !in perlQuotes) return null
                if (line.getOrNull(j)?.isLetterOrDigit() != false || line[j] in "_=,;)>}") return null
                val spaces = j; while (j < line.length && line[j] == ' ') j++
                if (j == line.length || j > spaces && line[j] !in "{([") return null
            }
            "ruby" -> {
                if (line[i] != '%' || before != null && !before.isWhitespace() && before !in "([{,=") return null
                j++
                if (line.getOrNull(j)?.let { it in "wWiIqQrsx" } == true) j++
                if (line.getOrNull(j)?.let { it in "([{|!/<" } != true || j == i + 1 && line[j] !in "([{") return null
            }
            "elixir" -> {
                if (line[i] != '~' || line.getOrNull(i + 1)?.isLetter() != true) return null
                j++; while (j < line.length && line[j].isLetter()) j++
                if (line.getOrNull(j)?.let { it in "/|([{<\"'" } != true || line.startsWith("\"\"\"", j)) return null
            }
            else -> return null
        }
        val open = line[j]
        val close = when (open) { '(' -> ')'; '[' -> ']'; '{' -> '}'; '<' -> '>'; else -> open }
        val twice = id == "perl" && line[i] in "sty" && close == open
        return j + 1 to Delimiter(open, close, if (twice) 2 else 1)
    }
    private val perlQuotes = setOf("q", "qq", "qw", "qr", "qx", "m", "s", "tr", "y")

    /** Moves past text that ends with [delimiter]. Its depth stays above zero when the text continues on the next line. */
    private fun delimitedEnd(line: String, from: Int, delimiter: Delimiter): Int {
        var i = from
        while (i < line.length && delimiter.depth > 0) {
            val c = line[i]
            if (c == '\\') i++
            else if (c == delimiter.close) delimiter.depth--
            else if (c == delimiter.open) delimiter.depth++
            i++
        }
        if (delimiter.depth == 0) while (i < line.length && line[i].isLetter()) i++
        return minOf(i, line.length)
    }

    /** A character literal such as `'a'` or `'\n'`. Rust lifetimes and Haskell primes are not literals. */
    private fun characterEnd(line: String, start: Int): Int? {
        if (line.getOrNull(start + 1) == '\\') {
            val close = line.indexOf('\'', start + 3)
            return if (close in start + 3..start + 13) close + 1 else null
        }
        val close = if (line.getOrNull(start + 1)?.isHighSurrogate() == true) start + 3 else start + 2
        return if (line.getOrNull(close) == '\'') close + 1 else null
    }

    /** An apostrophe inside a word, as in the text between JSX tags. */
    private fun isGluedToName(line: String, i: Int, rules: SyntaxRules): Boolean {
        if (i == 0 || !isIdentifierPart(line[i - 1])) return false
        var a = i - 1; while (a > 0 && isIdentifierPart(line[a - 1])) a--
        return line.substring(a, i) !in rules.words
    }

    /** A template string follows an operator, a keyword or its tag. In the text between JSX tags a backtick follows a word. */
    private fun startsTemplate(line: String, i: Int, rules: SyntaxRules): Boolean {
        val previous = previousVisible(line, i)
        if (previous < 0 || previous == i - 1 && isIdentifierPart(line[previous])) return true
        if (line[previous] == '>') return previous > 0 && line[previous - 1] == '='
        if (!isIdentifierPart(line[previous])) return line[previous] !in "-.`*"
        var a = previous; while (a > 0 && isIdentifierPart(line[a - 1])) a--
        return line.substring(a, previous + 1) in rules.words
    }

    /** `--[[ ]]` in Lua and `#[[ ]]` in CMake. */
    private fun longComment(line: String, i: Int, mark: String): Pair<String, String>? =
        if (line.startsWith(mark, i)) luaLongClose(line, i + mark.length)?.let { mark + it to it } else null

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
                add(i, i + len, DroideHighlightKind.LANGUAGE); i += len
            } else { if (ch in "{}[]") state.brackets.kind(ch)?.let { add(i, i + 1, it) }; i++ }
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
            out += DroideHighlightSpan(lineIndex, trim, line.length, DroideHighlightKind.CONSTANT, bold = true)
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

    private fun semanticSpan(token: LspSemanticToken, line: String, start: Int, end: Int): DroideHighlightSpan? {
        val kind = when (token.type) {
            "keyword" -> SyntaxRules.keywordKind(line.substring(start, end))
            "modifier" -> DroideHighlightKind.LANGUAGE
            "comment" -> DroideHighlightKind.COMMENT
            "string" -> DroideHighlightKind.STRING
            "number" -> DroideHighlightKind.NUMBER
            "regexp" -> DroideHighlightKind.REGEXP
            "operator" -> DroideHighlightKind.OPERATOR
            "function", "method", "macro" -> DroideHighlightKind.FUNCTION
            "type", "class", "enum", "interface", "struct", "typeParameter", "namespace" -> DroideHighlightKind.TYPE
            "tomlArrayKey", "tomlTableKey" -> DroideHighlightKind.PROPERTY
            "enumMember" -> DroideHighlightKind.CONSTANT
            "decorator" -> DroideHighlightKind.ANNOTATION
            "parameter" -> DroideHighlightKind.PARAMETER
            "property", "event", "variable", "label" -> DroideHighlightKind.VARIABLE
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

    private fun scanQuoted(line: String, start: Int, quote: Char): Int =
        quoteEnd(line, start + 1, quote)?.plus(1) ?: line.length

    private fun endsWithBackslash(line: String): Boolean =
        line.trimEnd('\r').let { text -> text.length - text.trimEnd('\\').length } % 2 == 1

    private fun quoteEnd(line: String, from: Int, quote: Char, escape: Char? = '\\'): Int? {
        var i = from
        while (i < line.length) {
            val c = line[i]
            if (c == quote) return i
            i += if (c == escape) 2 else 1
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
        "html", "xml", "vue", "svelte" -> Family.HTML
        "css", "scss", "less" -> Family.CSS
        "json", "jsonc" -> Family.JSON
        "yaml" -> Family.YAML
        "markdown" -> Family.MARKDOWN
        else -> Family.CODE
    }
}
