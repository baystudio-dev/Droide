package com.baystudio.droide.ui

import com.baystudio.droide.core.DiffUtil
import com.baystudio.droide.core.DroideHighlightKind as Kind
import com.baystudio.droide.core.DroideSyntaxSemanticEngine
import org.junit.Assert.*
import org.junit.Test

class CssCodePreviewTest {
    private fun properties(text: String, language: String) = tokenizeCodePreview(text, language)
        .filter { it.kind == Kind.CSS_PROPERTY }.map { text.substring(it.start, it.end) }

    @Test fun chatReadAndPermissionSourcesShareTheEditorLanguage() {
        val code = ".card { color: #123; padding: 1rem; }"
        val path = "assets/theme.dark.CSS"
        assertEquals("css", codeLanguage(path))
        assertEquals("css", stylePreviewLanguage(path))
        assertEquals("html", stylePreviewLanguage("index.htm"))
        assertNull(stylePreviewLanguage("readme.md"))
        val expected = tokenizeCodePreview(code, codeLanguage(path))
        assertEquals(listOf("color", "padding"), properties(code, "css"))
        for (hint in listOf("css", "CSS", ".css", "text/css")) {
            assertEquals(expected, tokenizeCodePreview(code, codeFenceLanguage(hint)))
        }
        assertTrue(tokenizeCodePreview(code, "plaintext").isEmpty())
    }

    @Test fun clippedStyleHunksAndReadPagesKeepOffsetsAndStopAtClosingTag() {
        val snippet = "    --bg-1: #0b1020;\r\n    color: var(--text);\r\n  }</STYLE><p title='😀'>Hello</p>"
        assertEquals(listOf("--bg-1", "color", "--text"), properties(snippet, codeLanguage("game-ular.html")))
        assertTrue(tokenizeCodePreview(snippet, "html").any {
            it.kind == Kind.ATTRIBUTE && snippet.substring(it.start, it.end) == "title"
        })
        val oneLine = "    color: var(--text);"
        assertEquals(listOf("color", "--text"), properties(oneLine, "html"))
        assertEquals(listOf("background"), properties("background: #0b1020", "html"))
        assertTrue(DroideSyntaxSemanticEngine.highlight(oneLine, "html").spans.isEmpty())
        assertTrue(properties("<p>color: red;</p><script>const css = 'a { color: blue; }'</script>", "html").isEmpty())
        assertTrue(properties("function run() {\n  return true;\n}", "html").isEmpty())
    }

    @Test fun markdownPatchAndAcpApprovalKeepHeadersAndSeparateBothSides() {
        val patch = "--- a/main.css\r\n+++ b/main.css\r\n@@ -3,2 +3,2 @@\r\n" +
            "-  color: red; /*\r\n+  color: #123;\r\n   margin: 1rem;\r\n"
        for (hint in listOf("diff", "patch")) {
            assertEquals(listOf("color", "color", "margin"), properties(patch, codeFenceLanguage(hint)))
            for (span in tokenizeCodePreview(patch, "diff")) {
                assertTrue(span.start > patch.indexOf("\r\n-"))
                assertFalse(patch.substring(span.start, span.end).contains('\r'))
                assertTrue(span.start > patch.lastIndexOf('\n', span.start) + 1)
            }
        }
        val approval = "Review changes\n\napp.css · executable=no\n" +
            DiffUtil.unified("color: blue;", "padding: 0;") +
            "\n\nindex.html · executable=yes\n" + DiffUtil.unified("--old: #fff;", "--new: #000;") +
            "\n\nnotes.txt · executable=no\n" + DiffUtil.unified("plain: text;", "other: text;")
        assertEquals(listOf("color", "padding", "--old", "--new"), properties(approval, "diff"))
    }

    @Test fun unicodePartialDocumentsAndStreamingBudgetsNeverProduceInvalidRanges() {
        val text = "/* 🌍 */\r\n.🎨 { color: #123; }"
        for (limit in 0..text.length) {
            for (span in tokenizeCodePreview(text, "css", limit)) {
                assertTrue(span.start >= 0 && span.end in (span.start + 1)..limit)
                assertFalse(text[span.start].isLowSurrogate())
                assertFalse(text[span.end - 1].isHighSurrogate())
            }
        }
    }

    @Test fun acpWriteColorsOnlySourceFieldsAtOriginalJsonOffsets() {
        val text = """{"title":"color: red;","rawInput":{"path":"theme.css","content":"/* \u2605 */\n.panel { content: \"a\\b\"; color: #fff; }"}}"""
        val spans = tokenizeCodePreview(text, "json", embeddedStyle = stylePreviewLanguage("theme.css"))
        val properties = spans.filter { it.kind == Kind.CSS_PROPERTY }.map { text.substring(it.start, it.end) }
        assertEquals(listOf("content", "color"), properties)
        assertTrue(spans.any { it.kind == Kind.CSS_VALUE && text.substring(it.start, it.end) == "#fff" })
        assertTrue(spans.any { it.kind == Kind.COMMENT && text.substring(it.start, it.end) == """/* \u2605 */""" })
        assertTrue(spans.any { it.kind == Kind.STRING && text.substring(it.start, it.end) == "\"color: red;\"" })
        assertTrue(tokenizeCodePreview(text, "json").none { it.kind == Kind.CSS_PROPERTY })
        for (end in 1..text.length) {
            val prefix = tokenizeCodePreview(text, "json", end, "css")
            assertTrue(prefix.isNotEmpty())
            assertTrue(prefix.all { it.start >= 0 && it.end in (it.start + 1)..end })
        }
    }
}
