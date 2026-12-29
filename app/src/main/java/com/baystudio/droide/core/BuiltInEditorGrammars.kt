package com.baystudio.droide.core

import java.lang.ref.SoftReference
import java.time.Duration
import org.eclipse.tm4e.core.grammar.IGrammar
import org.eclipse.tm4e.core.grammar.IStateStack
import org.eclipse.tm4e.core.registry.IGrammarSource
import org.eclipse.tm4e.core.registry.Registry

/** Small, immutable upstream syntax data. No guest process, file scan or installer. */
internal object BuiltInEditorGrammars {
    private class Entry(val resource: String) {
        // Cache both success and failure: a broken resource must not be parsed on each edit.
        val grammar: IGrammar? by lazy {
            try {
                Registry().addGrammar(IGrammarSource.fromResource(BuiltInEditorGrammars::class.java, resource))
            } catch (_: Exception) { null }
        }
        /** Dropped by the system when memory is short; the next pass then reads the whole document again. */
        var lines: SoftReference<GrammarLines>? = null
    }

    private val entries = mapOf(
        "goose" to Entry("/droide/grammars/goose.tmLanguage.json"),
        "batch" to Entry("/droide/grammars/batchfile.tmLanguage.json"),
        "ini" to Entry("/droide/grammars/ini.tmLanguage.json"),
    )

    fun languageIds(): Set<String> = entries.keys

    fun highlight(text: String, languageId: String, maxSpans: Int): List<DroideHighlightSpan>? {
        val entry = entries[languageId] ?: return null
        if (text.length > DroideSyntaxSemanticEngine.MAX_HIGHLIGHT_CHARS || maxSpans <= 0) return emptyList()
        val grammar = entry.grammar ?: return emptyList()
        // TM4E's grammar cache is not made for several threads.
        return synchronized(grammar) {
            val lines = entry.lines?.get() ?: GrammarLines(grammar).also { entry.lines = SoftReference(it) }
            lines.highlight(text, maxSpans)
        }
    }

    /** True while [highlight] ran out of time on this text; another call continues where it stopped. */
    fun unfinished(text: String, languageId: String): Boolean {
        val entry = entries[languageId] ?: return false
        val grammar = entry.grammar ?: return false
        return synchronized(grammar) { entry.lines?.get()?.unfinished(text) == true }
    }
}

/**
 * The colors of the last document, line by line. An edit reads only the lines it changed and those
 * after them until the grammar is back in the state it had there before.
 */
internal class GrammarLines(private val grammar: IGrammar, private val now: () -> Long = System::nanoTime) {
    private class Line(val text: String, val after: IStateStack?, val spans: List<DroideHighlightSpan>)

    private var text = ""
    private var known: List<Line> = emptyList()
    private var all: List<String> = emptyList()
    var readLines = 0
        private set

    fun unfinished(text: String): Boolean = known.size < all.size && this.text == text

    fun highlight(text: String, maxSpans: Int): List<DroideHighlightSpan> {
        val next = text.split('\n')
        val deadline = now() + BUDGET_NANOS
        val done = ArrayList<Line>(next.size)
        while (done.size < minOf(known.size, next.size) && known[done.size].text == next[done.size]) done += known[done.size]
        var tail = 0
        while (tail < minOf(all.size, next.size) - done.size && all[all.size - 1 - tail] == next[next.size - 1 - tail]) tail++
        val shift = next.size - all.size
        readLines = 0
        while (done.size < next.size) {
            val row = done.size
            val state = done.lastOrNull()?.after
            val old = row - shift
            if (row >= next.size - tail && old in 1 until known.size && known[old - 1].after == state) {
                for (at in old until known.size) done += known[at].let { if (shift == 0) it else Line(it.text, it.after, it.spans.map { span -> span.copy(line = span.line + shift) }) }
                continue
            }
            val left = deadline - now()
            if (left <= 0) break
            val spans = ArrayList<DroideHighlightSpan>()
            // A line that cannot be read stays plain and hands on the state before it.
            val after = try { DeclarativeTextMateRegistry.tokenize(grammar, next[row], row, state, Duration.ofNanos(left)) { spans += it } }
                catch (_: Exception) { spans.clear(); state }
            // Only a line that used up a whole pass by itself is given up as plain text.
            if (after == null && spans.isEmpty() && readLines > 0) break
            readLines++
            done += Line(next[row], after ?: state, spans)
        }
        this.text = text; all = next; known = done
        val result = HighlightSpans(maxSpans, minOf(maxSpans, text.length / 5 + 8))
        for (line in done) for (span in line.spans) result.add(span)
        return result
    }

    private companion object { const val BUDGET_NANOS = 400_000_000L }
}
