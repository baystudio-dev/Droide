package com.baystudio.droide.core

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal object WorkspaceTextMatcher {
    private const val CONTEXT_LINE_CHARS = 240
    private const val EXCERPT_MATCH_CHARS = 256

    suspend fun appendLine(
        path: String,
        line: Int,
        raw: String,
        query: String,
        options: TextSearchOptions,
        limit: Int,
        hits: MutableList<TextSearchHit>,
        budget: WorkspaceSearchBudget? = null,
        indexOf: (String, String, Int, Boolean) -> Int = { text, needle, start, ignoreCase ->
            text.indexOf(needle, start, ignoreCase = ignoreCase)
        },
    ) {
        var from = 0
        while (from <= raw.length - query.length && hits.size < limit) {
            currentCoroutineContext().ensureActive()
            // A longer query must not end the search of a large project earlier; the deadline bounds unusual lines.
            budget?.beforeMatch((raw.length - from).toLong())
            val at = indexOf(raw, query, from, !options.caseSensitive)
            budget?.checkpoint()
            if (at < 0) break
            val end = at + query.length
            if (!options.wholeWord || isWholeWord(raw, at, end)) {
                hits += TextSearchHit(path, line, at + 1, excerpt(raw, at, end))
                from = end
            } else {
                // A rejected prefix may overlap the next valid whole word.
                from = at + 1
            }
        }
    }

    suspend fun appendLine(path: String, line: Int, raw: String, regex: WorkspaceSearchRegex, options: TextSearchOptions,
                           limit: Int, hits: MutableList<TextSearchHit>, budget: WorkspaceSearchBudget) {
        val scan = regex.scan(raw, budget)
        var from = 0
        while (from <= raw.length && hits.size < limit) {
            currentCoroutineContext().ensureActive()
            budget.beforeMatch((raw.length - from + 1).toLong())
            val match = scan.find(from) ?: break
            val end = match.last + 1
            val accepted = !options.wholeWord || isWholeWord(raw, match.first, end)
            if (accepted) hits += TextSearchHit(path, line, match.first + 1, excerpt(raw, match.first, end))
            // One hit is enough for an expression that also matches nothing, such as ^ or \s*.
            if (match.isEmpty()) break
            from = if (accepted) end else match.first + Character.charCount(raw.codePointAt(match.first))
        }
    }

    fun contextLine(number: Int, raw: String) =
        TextSearchLine(number, if (raw.length <= CONTEXT_LINE_CHARS) raw else cut(raw, 0, CONTEXT_LINE_CHARS) + "…")

    private fun excerpt(raw: String, at: Int, end: Int): String {
        val start = (at - 60).coerceAtLeast(0)
        val stop = (minOf(end, at + EXCERPT_MATCH_CHARS) + 120).coerceAtMost(raw.length)
        return (if (start > 0) "…" else "") + raw.substring(start, stop) + (if (stop < raw.length) "…" else "")
    }

    private fun cut(raw: String, start: Int, end: Int): String =
        raw.substring(start, if (raw[end - 1].isHighSurrogate()) end - 1 else end)

    private fun isWholeWord(raw: String, at: Int, end: Int): Boolean =
        (at == 0 || !isWordCodePoint(Character.codePointBefore(raw, at))) &&
            (end == raw.length || !isWordCodePoint(Character.codePointAt(raw, end)))

    private fun isWordCodePoint(codePoint: Int): Boolean {
        val type = Character.getType(codePoint)
        return Character.isLetterOrDigit(codePoint) || codePoint == '_'.code ||
            type == Character.NON_SPACING_MARK.toInt() ||
            type == Character.COMBINING_SPACING_MARK.toInt() ||
            type == Character.ENCLOSING_MARK.toInt()
    }
}

/** Collects one file's matches and the lines around them while the file streams past once. */
internal class WorkspaceFileMatches(
    private val path: String,
    private val options: TextSearchOptions,
    private val limit: Int,
    private val hits: MutableList<TextSearchHit>,
    private val match: suspend (Int, String) -> Unit,
) {
    private val previous = ArrayDeque<TextSearchLine>()
    private var following: MutableList<TextSearchLine>? = null

    fun shouldContinue(): Boolean = hits.size < limit || following.let { it != null && it.size < options.contextLines }

    suspend fun accept(number: Int, raw: String) {
        val first = hits.size
        if (first < limit) match(number, raw)
        if (options.contextLines == 0) return
        if (hits.size > first) {
            // A line belongs to one match only, so neighbouring matches never repeat it.
            hits[first] = hits[first].copy(before = previous.toList())
            previous.clear()
            following = ArrayList<TextSearchLine>(options.contextLines).also {
                hits[hits.lastIndex] = hits.last().copy(after = it)
            }
            return
        }
        val line = WorkspaceTextMatcher.contextLine(number, raw)
        val open = following
        if (open != null && open.size < options.contextLines) { open += line; return }
        if (previous.size == options.contextLines) previous.removeFirst()
        previous.addLast(line)
    }
}
