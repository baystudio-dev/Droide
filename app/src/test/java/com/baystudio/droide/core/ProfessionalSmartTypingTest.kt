package com.baystudio.droide.core

import org.junit.Assert.*
import org.junit.Test

class ProfessionalSmartTypingTest {
    @Test fun structuralPairOvertypeNeedsAnUnmatchedOpen() {
        assertTrue(ProfessionalSmartTyping.shouldOvertypeClosing("call(x)", 6, ')', "kotlin"))
        assertFalse(ProfessionalSmartTyping.shouldOvertypeClosing("x)", 1, ')', "kotlin"))
        assertFalse(ProfessionalSmartTyping.shouldOvertypeClosing("x)", 1, ')', "markdown"))
    }

    @Test fun quotesOvertypeOnlyWhenCurrentLineHasOpenQuote() {
        assertTrue(ProfessionalSmartTyping.shouldOvertypeClosing("\"abc\"", 4, '"', "kotlin"))
        assertFalse(ProfessionalSmartTyping.shouldOvertypeClosing("abc\"", 3, '"', "kotlin"))
        assertFalse(ProfessionalSmartTyping.shouldAutoPairQuote("dont", 4, '\'', "javascript", false))
        assertTrue(ProfessionalSmartTyping.shouldAutoPairQuote("", 0, '\'', "javascript", false))
    }

    @Test fun emptyPairDeletionIsLanguageAware() {
        assertEquals(0..1, ProfessionalSmartTyping.pairedDeleteRange("()", 1, "kotlin"))
        assertEquals(0..1, ProfessionalSmartTyping.pairedDeleteRange("\"\"", 1, "json"))
        assertNull(ProfessionalSmartTyping.pairedDeleteRange("<>", 1, "kotlin"))
    }

    @Test fun indentationIsConservativeAndLanguageAware() {
        assertEquals(4, ProfessionalSmartTyping.indentAdvance("kotlin", "if (ok) {"))
        assertEquals(4, ProfessionalSmartTyping.indentAdvance("python", "if ok:"))
        assertEquals(4, ProfessionalSmartTyping.indentAdvance("yaml", "server:"))
        assertEquals(0, ProfessionalSmartTyping.indentAdvance("python", "# note:"))
        assertEquals(0, ProfessionalSmartTyping.indentAdvance("kotlin", "return value"))
    }

    @Test fun smartEnterRecognizesOnlyConfiguredMatchingPairs() {
        assertTrue(ProfessionalSmartTyping.betweenMatchingPair("kotlin", "if (x) {", "}"))
        assertTrue(ProfessionalSmartTyping.betweenMatchingPair("json", "[", "]"))
        assertFalse(ProfessionalSmartTyping.betweenMatchingPair("markdown", "{", "}"))
        assertFalse(ProfessionalSmartTyping.betweenMatchingPair("kotlin", "<", ">"))
    }

    @Test fun rubyIndentsOnlyAfterLinesThatOpenABlock() {
        fun advance(line: String) = ProfessionalSmartTyping.indentAdvance("ruby", line, 2)
        for (line in listOf("def call(a)", "  private def x", "def self.run", "def ==(other)", "class A < B", "class << self", "module M", "if x", "elsif y # note",
            "else", "ensure", "rescue IOError => e", "case value", "when 1, 2", "in {name:}", "items.each do |item|", "loop do", "while x do", "x = if ready",
            "y ||= begin", "total = case kind", "begin", "for i in list", "puts \"#{a}\" if b; loop do"))
            assertEquals(line, 2, advance(line))
        for (line in listOf("return nil if x.nil?", "end if x", "end while y", "x = 1 # for test", "# if this", "puts 'do'", "raise \"case\" unless ok", "end",
            "def one; 1; end", "def sq(x) = x * x", "when 1 then \"a\"", "if a then b end", "x.end", "redo", "begin_at = 1", "if_ready", "done do_it", "format: value if a"))
            assertEquals(line, 0, advance(line))
    }
}
