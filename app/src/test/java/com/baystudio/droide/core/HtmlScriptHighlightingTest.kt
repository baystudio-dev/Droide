package com.baystudio.droide.core

import com.baystudio.droide.core.DroideHighlightKind as Kind
import com.baystudio.droide.ui.tokenizeCodePreview
import org.junit.Assert.*
import org.junit.Test

class HtmlScriptHighlightingTest {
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

    @Test fun scriptsUseTheSameTokensAsStandaloneJavaScript() {
        val js = """(() => {
            |  const GRID_SIZE = 20;
            |  const STORAGE_KEY = "ular_neon_best_score_v1";
            |  const ctx = canvas.getContext("2d");
            |  /* multi
            |     line */ let food = { x: 14, y: 10 };
            |  const label = `Skor
            |    ${'$'}{score}`;
            |  if (bestScore > 0) return; // selesai
            |})();""".trimMargin()
        val standalone = tokens(js, LanguageRegistry.forFile("web/game.js")!!.id)
        val embedded = tokens("<script>$js</script>", "html")
        assertEquals(listOf("<" to Kind.TAG_MARK, "script" to Kind.TAG, ">" to Kind.TAG_MARK), embedded.take(3))
        assertEquals(listOf("</" to Kind.TAG_MARK, "script" to Kind.TAG, ">" to Kind.TAG_MARK), embedded.takeLast(3))
        assertEquals(standalone, embedded.drop(3).dropLast(3))
        for (keyword in listOf("const", "let")) assertTrue(keyword, keyword to Kind.KEYWORD in standalone)
        for (keyword in listOf("if", "return")) assertTrue(keyword, keyword to Kind.CONTROL in standalone)
        assertTrue("GRID_SIZE" to Kind.CONSTANT in standalone)
        assertTrue("20" to Kind.NUMBER in standalone)
        assertTrue("\"2d\"" to Kind.STRING in standalone)
        assertTrue("getContext" to Kind.FUNCTION in standalone)
        assertTrue("// selesai" to Kind.COMMENT in standalone)
    }

    @Test fun longPageScriptIsColoredAndMarkupResumesAfterIt() {
        val html = """<body>
            |  <main class="app">
            |    <p class="hint">Spasi: Jeda/Lanjut</p>
            |  </main>
            |
            |  <script>
            |    (() => {
            |      const GRID_SIZE = 20;
            |      const boardWrap = document.getElementById("boardWrap");
            |    })();
            |  </script>
            |  <footer id="end"></footer>
            |</body>""".trimMargin()
        val result = tokens(html, "html")
        assertEquals(2, result.count { it == "const" to Kind.KEYWORD })
        assertTrue("getElementById" to Kind.FUNCTION in result)
        assertTrue("\"boardWrap\"" to Kind.STRING in result)
        assertEquals(listOf("class", "class", "id"), result.filter { it.second == Kind.ATTRIBUTE }.map { it.first })
        assertEquals("body" to Kind.TAG, result[result.size - 2])
    }

    @Test fun scriptTypeAndLangChooseTheLanguage() {
        val module = tokens("<script type=\"module\">import { start } from \"./game.js\";</script>", "html")
        assertTrue("import" to Kind.CONTROL in module)
        assertTrue("from" to Kind.CONTROL in module)
        assertTrue("let" to Kind.KEYWORD in tokens("<SCRIPT TYPE=text/javascript>let a = 1</SCRIPT>", "html"))
        assertTrue("var" to Kind.KEYWORD in tokens("<script type='text/javascript; charset=utf-8'>var a</script>", "html"))

        val data = tokens("<script type=\"application/ld+json\">{\"name\": \"Droide\", \"version\": 61}</script>", "html")
        assertTrue("\"name\"" to Kind.PROPERTY in data)
        assertTrue("\"Droide\"" to Kind.STRING in data)
        assertTrue("61" to Kind.NUMBER in data)
        assertTrue("\"imports\"" to Kind.PROPERTY in tokens("<script type=\"importmap\">{\"imports\": {}}</script>", "html"))

        val template = tokens("<script type=\"text/x-template\"><div class=\"a\">{{ msg }}</div></script>", "html")
        assertEquals(
            listOf("<" to Kind.TAG_MARK, "script" to Kind.TAG, "type" to Kind.ATTRIBUTE, "\"text/x-template\"" to Kind.STRING, ">" to Kind.TAG_MARK,
                "</" to Kind.TAG_MARK, "script" to Kind.TAG, ">" to Kind.TAG_MARK),
            template,
        )

        val vue = tokens("<template><p>{{ count }}</p></template>\n<script setup lang=\"ts\">\nconst count: number = 1\n</script>", "vue")
        assertTrue("const" to Kind.KEYWORD in vue)
        assertTrue("1" to Kind.NUMBER in vue)
        assertTrue("let" to Kind.KEYWORD in tokens("<script>let x = 'Hello'</script>", "svelte"))
        assertTrue(tokens("<script src=\"app.js\" defer></script><p id=\"a\"></p>", "html").contains("id" to Kind.ATTRIBUTE))
    }

    @Test fun closingTagEndsScriptStateAndCommentsNeverHideMarkup() {
        val html = """<script>/* open comment
            |</script><p id="a">x</p>
            |<script>const s = `open template
            |</script><b class="c">y</b>
            |<script>run(); // note </script><i title="t">z</i>
            |<script>const s = "</script><u lang="id">w</u>""".trimMargin()
        val result = tokens(html, "html")
        assertEquals(listOf("id", "class", "title", "lang"), result.filter { it.second == Kind.ATTRIBUTE }.map { it.first })
        assertEquals(8, result.count { it == "script" to Kind.TAG })
        assertTrue("// note " to Kind.COMMENT in result)
    }

    @Test fun xmlScriptsStayPlainAndBudgetsHold() {
        assertFalse(tokens("<script>const a = 1</script>", "xml").any { it.second == Kind.KEYWORD })
        val dense = "<script>" + "a=1;".repeat(30_000) + "</script>"
        assertEquals(DroideSyntaxSemanticEngine.MAX_HIGHLIGHT_SPANS, tokens(dense, "html").size)
        tokens("<script>/*", "html")
        assertTrue(tokens("/* a */ const b", "javascript").contains("const" to Kind.KEYWORD))
    }

    @Test fun codePreviewsColorScriptsWithDocumentOffsets() {
        val code = "<p>Ok</p>\n<script>\n  const ctx = canvas.getContext(\"2d\");\n</script>"
        val spans = tokenizeCodePreview(code, "html")
        assertTrue(spans.any { it.kind == Kind.KEYWORD && code.substring(it.start, it.end) == "const" })
        assertTrue(spans.any { it.kind == Kind.STRING && code.substring(it.start, it.end) == "\"2d\"" })
    }
}
