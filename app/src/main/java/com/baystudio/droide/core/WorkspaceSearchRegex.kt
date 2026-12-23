package com.baystudio.droide.core

import org.jcodings.specific.UTF8Encoding
import org.joni.Option
import org.joni.Regex
import org.joni.Syntax
import org.joni.WarnCallback
import org.joni.exception.JOniException
import org.joni.exception.TimeoutException

/** One search's regular expression. This engine can stop inside a line; java.util.regex cannot. */
internal class WorkspaceSearchRegex(pattern: String, caseSensitive: Boolean) {
    private val regex: Regex = try {
        val bytes = pattern.toByteArray(Charsets.UTF_8)
        Regex(bytes, 0, bytes.size, if (caseSensitive) Option.NONE else Option.IGNORECASE,
            UTF8Encoding.INSTANCE, Syntax.Java, WarnCallback.NONE)
    } catch (invalid: JOniException) {
        throw IllegalArgumentException("Invalid regular expression: ${invalid.message}. Escape special characters, or omit regex to search literal text.")
    }

    fun scan(line: String, budget: WorkspaceSearchBudget) = Scan(line, budget)

    inner class Scan(private val line: String, private val budget: WorkspaceSearchBudget) {
        private val bytes = line.toByteArray(Charsets.UTF_8)
        private val ascii = bytes.size == line.length

        /** Character range of the next match; an empty range is a match without text. */
        fun find(from: Int): IntRange? {
            val left = budget.deadline.remainingNanos()
            if (left == 0L) budget.stop(WorkspaceSearchStopReason.DEADLINE)
            val matcher = regex.matcher(bytes, 0, bytes.size, left)
            val at = try { matcher.searchInterruptible(byteOffset(from), bytes.size, Option.NONE) }
                catch (_: TimeoutException) { budget.stop(WorkspaceSearchStopReason.DEADLINE) }
            return if (at < 0) null else charOffset(at) until charOffset(matcher.end)
        }

        private fun byteOffset(chars: Int) = if (ascii || chars == 0) chars else line.substring(0, chars).toByteArray(Charsets.UTF_8).size
        private fun charOffset(offset: Int) = if (ascii) offset else String(bytes, 0, offset, Charsets.UTF_8).length
    }
}
