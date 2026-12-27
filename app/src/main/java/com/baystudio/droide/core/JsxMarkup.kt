package com.baystudio.droide.core

import com.baystudio.droide.core.DroideHighlightKind as Kind

/** One JSX element inside a script, from its first `<` to its last `>`. Code in `{ }` goes back to the script scanner. */
internal class JsxMarkup {
    /** Set while the script scanner reads an expression. [braces] then counts its open `{`. */
    var inCode = false
        private set
    var ended = false
        private set
    private var braces = 0
    private var elements = 0
    private var inTag = false
    private var closing = false
    private var comment = false
    private var quote: Char? = null
    /** Depth of `<` inside a tag, as in `<List<Item> items={a} />`. */
    private var typeArguments = 0

    /** The script scanner reports every brace of the expression, so that markup resumes after the last one. */
    fun brace(c: Char) {
        if (c == '{') braces++ else if (--braces <= 0) { braces = 0; inCode = false }
    }

    /** Colors markup from [start] and returns where the script scanner continues. */
    fun scan(line: String, start: Int, add: (Int, Int, Kind) -> Unit): Int {
        var i = start
        while (i < line.length && !ended) {
            val c = line[i]
            val from = i
            when {
                comment -> {
                    val end = line.indexOf("*/", i)
                    comment = end < 0
                    i = if (comment) line.length else end + 2
                    add(from, i, Kind.COMMENT)
                }
                quote != null -> {
                    val end = line.indexOf(quote!!, i)
                    i = if (end < 0) line.length else end + 1
                    if (end >= 0) quote = null
                    add(from, i, Kind.STRING)
                }
                c == '{' && typeArguments == 0 -> { inCode = true; return i }
                !inTag -> if (c == '<') {
                    closing = line.getOrNull(i + 1) == '/'
                    val mark = i + if (closing) 2 else 1
                    var name = mark
                    while (line.getOrNull(name) == ' ') name++
                    i = nameEnd(line, name)
                    add(from, mark, Kind.TAG_MARK)
                    add(name, i, Kind.TAG)
                    inTag = true
                } else i++
                c == '"' || c == '\'' -> {
                    val end = line.indexOf(c, i + 1)
                    if (end < 0) quote = c
                    i = if (end < 0) line.length else end + 1
                    add(from, i, Kind.STRING)
                }
                c == '<' -> { typeArguments++; i++ }
                c == '>' && typeArguments > 0 -> { if (line.getOrNull(i - 1) != '=') typeArguments--; i++ }
                c == '>' || c == '/' && line.getOrNull(i + 1) == '>' -> {
                    i += if (c == '/') 2 else 1
                    add(from, i, Kind.TAG_MARK)
                    if (c == '>') elements += if (closing) -1 else 1
                    inTag = false
                    ended = elements <= 0
                }
                c == '/' && line.getOrNull(i + 1) == '*' -> comment = true
                c == '/' && line.getOrNull(i + 1) == '/' -> { i = line.length; add(from, i, Kind.COMMENT) }
                isNameChar(c) -> {
                    i = nameEnd(line, i)
                    add(from, i, if (typeArguments > 0) Kind.TYPE else Kind.ATTRIBUTE)
                }
                else -> i++
            }
        }
        return i
    }

    companion object {
        private val valueWords = setOf("return", "default", "yield", "else", "await", "case")

        /** Markup starts only where a value can. `<T,>(x)`, `<T extends A>(x)` and `<T>(x) => y` stay type parameters. */
        fun startsAt(line: String, i: Int): Boolean {
            val next = line.getOrNull(i + 1) ?: return false
            if (next != '>' && !next.isLetter() && next != '_' && next != '$') return false
            var before = i - 1
            while (before >= 0 && line[before].isWhitespace()) before--
            if (before >= 0) {
                val c = line[before]
                if (c.isLetterOrDigit() || c == '_' || c == '$') {
                    var word = before
                    while (word > 0 && (line[word - 1].isLetterOrDigit() || line[word - 1] in "_$.")) word--
                    if (line.substring(word, before + 1) !in valueWords) return false
                } else if (c == '>') { if (line.getOrNull(before - 1) != '=') return false }
                else if (c !in "(,=?:[{&|;") return false
            }
            val name = nameEnd(line, i + 1)
            var after = name
            while (after < line.length && line[after] == ' ') after++
            if (line.getOrNull(after) == ',' || line.startsWith("extends ", after) && after > name) return false
            if (name - i == 6 && line.startsWith("const ", i + 1)) return false
            if (line.startsWith(">(", after)) {
                val ahead = line.substring(after, minOf(line.length, after + 200))
                if ("=>" in ahead && "</" !in ahead) return false
            }
            return true
        }

        private fun isNameChar(c: Char) = c.isLetterOrDigit() || c in "_$-.:"

        private fun nameEnd(line: String, start: Int): Int {
            var i = start
            while (i < line.length && isNameChar(line[i])) i++
            return i
        }
    }
}
