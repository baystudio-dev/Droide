package com.baystudio.droide.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentMarkdownBlockScanTest {
    private fun single(markdown: String): AgentMarkdownBlock = AgentMarkdownParser.parse(markdown).single()

    @Test fun headingsKeepTheirTextAndOnlyASpacedClosingRunIsRemoved() {
        assertEquals(AgentMarkdownBlock.Heading(1, "Title"), single("# Title"))
        assertEquals(AgentMarkdownBlock.Heading(3, "Title"), single("   ### Title ###  "))
        assertEquals(AgentMarkdownBlock.Heading(2, "Using C#"), single("## Using C#"))
        assertEquals(AgentMarkdownBlock.Heading(2, "F# and C#"), single("## F# and C# #"))
        assertEquals(AgentMarkdownBlock.Heading(6, "#tag"), single("###### #tag"))
        assertEquals(AgentMarkdownBlock.Heading(1, "a    b"), single("#\ta    b\t"))
        assertEquals(AgentMarkdownBlock.Paragraph("####### seven"), single("####### seven"))
        assertEquals(AgentMarkdownBlock.Paragraph("#hashtag"), single("#hashtag"))
        assertEquals(AgentMarkdownBlock.Paragraph("    # indented"), single("    # indented"))
        // A heading line ends the paragraph above it.
        assertEquals(listOf(AgentMarkdownBlock.Paragraph("text"), AgentMarkdownBlock.Heading(2, "Next")),
            AgentMarkdownParser.parse("text\n## Next"))
    }

    @Test fun rulesNeedThreeOfOneMarkerWithOnlySpacesBetween() {
        listOf("---", "***", "___", " - - -", "   *  *  *  ", "-----------", "_\t_\t_").forEach {
            assertEquals(it, AgentMarkdownBlock.Rule, single(it))
        }
        listOf("--", "-*-", "--- x", "    ---").forEach {
            assertTrue(it, single(it) !is AgentMarkdownBlock.Rule)
        }
    }

    @Test fun longRunsOfSpacesAndMarkersParseInLinearTime() {
        val hostile = listOf(
            "# a" + " ".repeat(20_000) + "b",
            "## x" + " #".repeat(20_000) + " y",
            "-".repeat(64_000),
            "- ".repeat(32_000),
            "*".repeat(64_000) + "x",
            "_ ".repeat(32_000) + "y",
        )
        hostile.forEach { AgentMarkdownParser.parse(it) }
        val start = System.nanoTime()
        val blocks = hostile.map { AgentMarkdownParser.parse(it) }
        val elapsedMs = (System.nanoTime() - start) / 1_000_000
        assertTrue("Hostile lines took $elapsedMs ms", elapsedMs < 250)
        assertEquals(AgentMarkdownBlock.Heading(1, "a" + " ".repeat(20_000) + "b"), blocks[0].single())
        assertEquals(AgentMarkdownBlock.Rule, blocks[2].single())
        assertEquals(AgentMarkdownBlock.Rule, blocks[3].single())
    }

    @Test fun aRejectedUrlTokenIsReadOnceAndLaterLinksStillWork() {
        fun links(source: String) = AgentMarkdownParser.parseInline(source)
            .filter { it.kind == AgentMarkdownInlineKind.LINK }.map { it.url }
        assertEquals(listOf("https://example.com/docs"), links("Read https://example.com/docs now."))
        assertEquals(listOf("https://ok.example.com"), links("x http://" + "a".repeat(20_000) + " then https://ok.example.com"))
        assertEquals(listOf("https://a.example.com", "https://b.example.com"),
            links("one https://a.example.com two https://b.example.com"))

        val repeated = "http://".repeat(9_100)
        AgentMarkdownParser.parseInline(repeated)
        val start = System.nanoTime()
        val tokens = AgentMarkdownParser.parseInline(repeated)
        val elapsedMs = (System.nanoTime() - start) / 1_000_000
        assertTrue("A 64K token of schemes took $elapsedMs ms", elapsedMs < 100)
        assertEquals(repeated, tokens.joinToString("") { it.text })
    }
}
