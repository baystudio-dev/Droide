package com.baystudio.droide.core

/** Finite matcher for the existing discovery grammar, not the richer root-ignore grammar. Braces and classes also
 * keep their literal reading, because names such as "[slug].tsx" are ordinary files. */
internal class WorkspaceGlobMatcher(pattern: String, private val ignoreCase: Boolean = false) {
    private class Token(val kind: Int, val literal: Int = 0, val ranges: List<IntRange> = emptyList())
    private val alternatives: List<List<Token>>

    init {
        require(pattern.length <= 256)
        val plain = pattern.removePrefix("./").ifEmpty { pattern }
        val choices = if ('{' in plain) (listOf(plain) + expand(plain)).distinct() else listOf(plain)
        val bracketed = choices.filter { '[' in it }
        // One bounded extra reading for route folders such as app/[slug]/*.[jt]s.
        val routes = bracketed.filter { it.indexOf('[') < it.lastIndexOf('/') && it.lastIndexOf('[') > it.lastIndexOf('/') }
        alternatives = choices.map { parse(it, classes = false) } + bracketed.map { parse(it, classes = true) } +
            routes.map { parse(it, classes = true, startClasses = it.lastIndexOf('/') + 1) }
    }

    private fun parse(pattern: String, classes: Boolean, startClasses: Int = 0): List<Token> {
        val parsed = ArrayList<Token>()
        var index = 0
        while (index < pattern.length) {
            when {
                pattern.startsWith("**/", index) -> { parsed += Token(DIRECTORIES); index += 3 }
                pattern.startsWith("**", index) -> { parsed += Token(DOT_STAR); index += 2 }
                pattern[index] == '*' -> { parsed += Token(SEGMENT_STAR); index++ }
                pattern[index] == '?' -> { parsed += Token(SEGMENT_ONE); index++ }
                classes && index >= startClasses && pattern[index] == '[' && classEnd(pattern, index) > 0 -> {
                    val end = classEnd(pattern, index)
                    parsed += classToken(pattern.substring(index + 1, end)); index = end + 1
                }
                else -> {
                    val first = pattern[index]
                    if (quotedSurrogatesJoin && Character.isHighSurrogate(first) && index + 1 < pattern.length &&
                        Character.isLowSurrogate(pattern[index + 1])) {
                        parsed += Token(LITERAL, fold(Character.toCodePoint(first, pattern[index + 1])))
                        index += 2
                    } else {
                        parsed += Token(LITERAL, fold(first.code))
                        index++
                    }
                }
            }
        }
        return parsed
    }

    private fun fold(point: Int) = if (ignoreCase) Character.toLowerCase(Character.toUpperCase(point)) else point

    private fun classToken(body: String): Token {
        val excluded = body[0] == '!' || body[0] == '^'
        val points = body.drop(if (excluded) 1 else 0).codePoints().toArray().map(::fold)
        val ranges = ArrayList<IntRange>()
        var index = 0
        while (index < points.size) {
            if (index + 2 < points.size && points[index + 1] == '-'.code) { ranges += points[index]..points[index + 2]; index += 3 }
            else { ranges += points[index]..points[index]; index++ }
        }
        return Token(if (excluded) CLASS_EXCLUDED else CLASS, ranges = ranges)
    }

    fun matches(path: String, budget: WorkspaceSearchBudget): Boolean {
        budget.checkpoint()
        if (path.length > budget.limits.pathChars) budget.stop(WorkspaceSearchStopReason.INPUT_LIMIT)
        val count = Character.codePointCount(path, 0, path.length)
        val points = IntArray(count)
        var pointIndex = 0
        var offset = 0
        while (offset < path.length) {
            val point = Character.codePointAt(path, offset)
            points[pointIndex++] = fold(point)
            offset += Character.charCount(point)
        }
        return alternatives.any { (alternatives.size == 1 || endsAlike(it, points)) && matches(it, points, budget) }
    }

    /** Most choices differ only in the extension, so compare the fixed ending before the full match. */
    private fun endsAlike(tokens: List<Token>, points: IntArray): Boolean {
        var at = points.size
        for (token in tokens.asReversed()) {
            if (token.kind != LITERAL) return true
            if (--at < 0 || points[at] != token.literal) return false
        }
        return at == 0
    }

    private fun matches(tokens: List<Token>, points: IntArray, budget: WorkspaceSearchBudget): Boolean {
        val count = points.size
        budget.beforeMatch((tokens.size + 1).toLong() * (count + 1).toLong())
        var previous = BooleanArray(count + 1)
        var current = BooleanArray(count + 1)
        previous[0] = true
        for (token in tokens) {
            budget.checkpoint()
            current.fill(false)
            current[0] = token.kind in STAR_KINDS && previous[0]
            var directoryRun = previous[0]
            for (index in 1..count) {
                if ((index and 0xff) == 0) budget.checkpoint()
                val point = points[index - 1]
                current[index] = when (token.kind) {
                    LITERAL -> previous[index - 1] && point == token.literal
                    SEGMENT_ONE -> previous[index - 1] && point != '/'.code
                    CLASS, CLASS_EXCLUDED -> previous[index - 1] && point != '/'.code &&
                        token.ranges.any { point in it } == (token.kind == CLASS)
                    SEGMENT_STAR -> previous[index] || (current[index - 1] && point != '/'.code)
                    DOT_STAR -> previous[index] || (current[index - 1] && dotMatches(point))
                    DIRECTORIES -> previous[index] || (point == '/'.code && directoryRun)
                    else -> error("Unknown glob token")
                }
                if (token.kind == DIRECTORIES) directoryRun = previous[index] || (directoryRun && dotMatches(point))
            }
            val old = previous
            previous = current
            current = old
        }
        budget.checkpoint()
        return previous[count]
    }

    companion object {
        private const val LITERAL = 0
        private const val SEGMENT_ONE = 1
        private const val SEGMENT_STAR = 2
        private const val DOT_STAR = 3
        private const val DIRECTORIES = 4
        private const val CLASS = 5
        private const val CLASS_EXCLUDED = 6
        private const val MAX_ALTERNATIVES = 64
        private val STAR_KINDS = setOf(SEGMENT_STAR, DOT_STAR, DIRECTORIES)

        /** Index of the "]" that closes a non-empty class at [start], or -1 when "[" is an ordinary character. */
        private fun classEnd(pattern: String, start: Int): Int {
            val first = if (start + 1 < pattern.length && pattern[start + 1] in "!^") start + 2 else start + 1
            val end = if (first < pattern.length) pattern.indexOf(']', first + 1) else -1
            return if (end > first && '/' !in pattern.substring(first, end)) end else -1
        }

        /** Every reading of the comma groups. A brace without a matching group stays an ordinary character. */
        private fun expand(pattern: String): List<String> {
            val done = ArrayList<String>()
            val open = ArrayDeque(listOf(pattern to 0))
            while (open.isNotEmpty()) {
                val (text, from) = open.removeFirst()
                val start = text.indexOf('{', from)
                if (start < 0) {
                    done += text
                    require(done.size <= MAX_ALTERNATIVES) { "Too many { } choices in the pattern; use fewer or search again" }
                    continue
                }
                var depth = 0
                val cuts = arrayListOf(start)
                var end = -1
                for (index in start until text.length) when (text[index]) {
                    '{' -> depth++
                    ',' -> if (depth == 1) cuts += index
                    '}' -> if (--depth == 0) { end = index; break }
                }
                if (end < 0 || cuts.size == 1) { open.addFirst(text to start + 1); continue }
                cuts += end
                for (option in cuts.size - 2 downTo 0) {
                    open.addFirst(text.substring(0, start) + text.substring(cuts[option] + 1, cuts[option + 1]) + text.substring(end + 1) to start)
                }
            }
            return done
        }

        // Fixed, one-character platform probes preserve Android ICU vs host-JVM behavior.
        // No user pattern is ever compiled as a regular expression.
        private val dotAllowsVt = Regex(".").matches("\u000b")
        private val dotAllowsFf = Regex(".").matches("\u000c")
        private val quotedSurrogatesJoin = Regex(
            "^" + Regex.escape("\uD83D") + Regex.escape("\uDE00") + "$",
        ).matches("\uD83D\uDE00")

        private fun dotMatches(point: Int): Boolean = when (point) {
            '\n'.code, '\r'.code, 0x85, 0x2028, 0x2029 -> false
            0x0b -> dotAllowsVt
            0x0c -> dotAllowsFf
            else -> true
        }
    }
}
