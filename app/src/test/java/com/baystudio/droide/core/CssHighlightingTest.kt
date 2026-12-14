package com.baystudio.droide.core

import com.baystudio.droide.core.DroideHighlightKind as Kind
import org.junit.Assert.*
import org.junit.Test

class CssHighlightingTest {
    private fun tokens(text: String, language: String): List<Pair<String, Kind>> {
        val lines = text.split('\n')
        val result = DroideSyntaxSemanticEngine.highlight(text, language)
        assertFalse(result.skippedForSize)
        var row = -1
        var column = 0
        return result.spans.map {
            assertTrue(it.line > row || it.line == row && it.start >= column)
            assertTrue(it.start < it.end && it.end <= lines[it.line].length)
            row = it.line
            column = it.end
            lines[it.line].substring(it.start, it.end) to it.kind
        }
    }

    @Test fun standaloneAndEmbeddedStylesUseTheSameTokens() {
        val css = """:root {
            |  --bg-1: #0b1020;
            |  --panel: rgba(20, 29, 56, 0.85);
            |}
            |* { box-sizing: border-box; -webkit-tap-highlight-color: transparent; }
            |body {
            |  min-height: 100dvh;
            |  background:
            |    radial-gradient(circle at 20% 15%, rgba(34,0,0,.7)),
            |    linear-gradient(160deg, var(--bg-1), var(--bg-2));
            |  display: flex;
            |}
            |.app { color: var(--text); }""".trimMargin()
        val standalone = tokens(css, LanguageRegistry.forFile("web/App.module.CSS")!!.id)
        val embedded = tokens("<style>$css</style>", "html")
        assertEquals(standalone, embedded.drop(1).dropLast(1))
        for (name in listOf("--bg-1", "--panel", "box-sizing", "-webkit-tap-highlight-color", "min-height", "background", "display", "color")) {
            assertTrue(name, name to Kind.CSS_PROPERTY in standalone)
        }
        for (value in listOf("#0b1020", "0.85", "100dvh", "20%", ".7", "160deg")) {
            assertTrue(value, value to Kind.NUMBER in standalone)
        }
        for (name in listOf("rgba", "radial-gradient", "linear-gradient", "var")) {
            assertTrue(name, name to Kind.FUNCTION in standalone)
        }
        assertTrue(":root" to Kind.KEYWORD in standalone)
        assertTrue(".app" to Kind.TYPE in standalone)
        assertTrue("body" to Kind.TAG in standalone)
        assertTrue("--bg-1" to Kind.ANNOTATION in standalone)
        assertTrue("flex" to Kind.STRING in standalone)
    }

    @Test fun selectorsColorsRulesAndQuotedTextStayDistinct() {
        val text = """@media (width > 20rem) {
            |  a:hover, #abc::before, [title="}"] {
            |    /* color:
            |       #bad; */ color: #abc !important;
            |    content: "/* } 😀 ; */"; margin: -.25em 1e-2px;
            |    background: url(https://example.org/bg.png);
            |  }
            |}""".trimMargin()
        val css = tokens(text, "css")
        assertTrue("@media" to Kind.KEYWORD in css)
        assertTrue(":hover" to Kind.KEYWORD in css)
        assertTrue("::before" to Kind.KEYWORD in css)
        assertTrue("#abc" to Kind.TYPE in css)
        assertTrue("#abc" to Kind.NUMBER in css)
        assertEquals(2, css.count { it.second == Kind.COMMENT })
        assertEquals(1, css.count { it == "color" to Kind.CSS_PROPERTY })
        assertTrue("!important" to Kind.KEYWORD in css)
        assertTrue("\"/* } 😀 ; */\"" to Kind.STRING in css)
        assertTrue("-.25em" to Kind.NUMBER in css)
        assertTrue("1e-2px" to Kind.NUMBER in css)
    }

    @Test fun multilineAndInlineStylesKeepTheirOwnStateAndResumeHtml() {
        val html = """<!-- <style>fake: red;</style> -->
            |<script>const s = "<style>fake: red;</style>";</script>
            |<STYLE
            | data-test=">" type="text/css">.a { /* unfinished </STYLE>
            |<div data-style="fake: blue;" STYLE =
            | "color: #123;
            | padding: 4px" id="after">background: green;</div>
            |<style>.b { opacity: .8 }</style><p>Ok</p>""".trimMargin()
        val result = tokens(html, "html")
        assertEquals(listOf("color", "padding", "opacity"), result.filter { it.second == Kind.CSS_PROPERTY }.map { it.first })
        assertTrue("id" to Kind.ATTRIBUTE in result)
        assertTrue("\"after\"" to Kind.STRING in result)
        assertEquals("</p" to Kind.TAG, result.last())
        assertFalse(tokens("<style><item name=\"color\">red</item></style>", "xml").any { it.second == Kind.CSS_PROPERTY })
    }

    @Test fun budgetsAndDocumentStateAreIsolated() {
        tokens("<style>/*", "html")
        assertTrue("color" to Kind.CSS_PROPERTY in tokens("color:#fff", "css"))
        val dense = "<style>" + ".a{color:red;}".repeat(10_000) + "</style>"
        assertEquals(DroideSyntaxSemanticEngine.MAX_HIGHLIGHT_SPANS, tokens(dense, "html").size)
        assertTrue(DroideSyntaxSemanticEngine.highlight("a".repeat(DroideSyntaxSemanticEngine.MAX_HIGHLIGHT_CHARS + 1), "css").skippedForSize)
    }
}
