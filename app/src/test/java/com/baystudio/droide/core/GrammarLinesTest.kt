package com.baystudio.droide.core

import kotlin.random.Random
import org.eclipse.tm4e.core.grammar.IGrammar
import org.eclipse.tm4e.core.registry.IGrammarSource
import org.eclipse.tm4e.core.registry.Registry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class GrammarLinesTest {
    private val grammar: IGrammar = Registry().addGrammar(IGrammarSource.fromResource(BuiltInEditorGrammars::class.java, "/droide/grammars/batchfile.tmLanguage.json"))
    private val body = listOf("@echo off", "rem note", "set NAME=value %PATH%", "if exist \"a b.txt\" (", "  echo hi %NAME% & goto :end", ") else (", "  call :work 12", ")", ":end")
    private fun source(lines: Int) = (0 until lines).joinToString("\n") { body[it % body.size] }
    private fun whole(text: String) = GrammarLines(grammar) { 0L }.highlight(text, 1_000_000)

    @Test fun typingInALongFileReadsOneLineAndColorsAllOfIt() {
        val lines = GrammarLines(grammar) { 0L }
        val text = source(3_000)
        lines.highlight(text, 1_000_000)
        assertEquals(3_000, lines.readLines)
        val edited = text.replaceFirst("echo hi", "echo hi there")
        val spans = lines.highlight(edited, 1_000_000)
        assertEquals(1, lines.readLines)
        assertEquals(whole(edited), spans)
        assertTrue(spans.any { it.line >= 2_990 })
        val longer = edited.replaceFirst("rem note", "rem note\nrem more")
        assertEquals(whole(longer), lines.highlight(longer, 1_000_000))
        assertTrue("${lines.readLines}", lines.readLines <= 2)
    }

    @Test fun aSlowDeviceContinuesWhereItStoppedUntilEverythingIsColored() {
        var clock = 0L
        // Each look at the clock costs 100 ms, so one pass covers only a few lines.
        val lines = GrammarLines(grammar) { clock.also { clock += 100_000_000L } }
        val text = source(40)
        var passes = 0
        var spans: List<DroideHighlightSpan>
        do { spans = lines.highlight(text, 1_000_000); passes++; assertTrue(passes < 100) } while (lines.unfinished(text))
        assertTrue("$passes", passes > 3)
        assertEquals(whole(text), spans)
        assertFalse(lines.unfinished("another text"))
    }

    @Test fun randomEditsMatchReadingTheWholeFile() {
        val random = Random(11)
        val lines = GrammarLines(grammar) { 0L }
        var text = source(60)
        val inserts = listOf("(", ")", "\"", "\n", "::", "%A%", "^", "if 1==1 (\n", "\r\n", "rem x\n")
        repeat(250) {
            val at = random.nextInt(text.length + 1)
            text = if (random.nextInt(3) == 0) text.removeRange(at, minOf(text.length, at + random.nextInt(50))) else text.substring(0, at) + inserts.random(random) + text.substring(at)
            if (text.length < 100) text = source(40)
            assertEquals(text, whole(text), lines.highlight(text, 1_000_000))
        }
    }
}
