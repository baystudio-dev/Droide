package com.baystudio.droide.ui

import com.baystudio.droide.core.DiffLineKind
import com.baystudio.droide.core.DroideSyntaxSemanticEngine
import com.baystudio.droide.core.UnifiedDiffParser

/**
 * Markdown patches and ACP workspace approvals display the exact original text, including
 * warnings and file metadata. Map only code spans back onto it, leaving +/- and headers alone.
 */
internal fun stylePatchSpans(text: String): List<CodePreviewSpan> {
    val spans = mutableListOf<CodePreviewSpan>()
    var cursor = 0
    fun nextLine(): Int {
        val start = cursor
        cursor = text.indexOf('\n', start).let { if (it < 0) text.length else it + 1 }
        return start
    }
    for (file in UnifiedDiffParser.parse(text)) {
        for (hunk in file.hunks) {
            val header = text.indexOf(hunk.header, cursor)
            if (header < 0) return spans
            // ACP labels each legacy hunk with "<path> · executable=..." on the preceding line.
            val label = if (header > 0 && hunk.header.startsWith("@@ old ")) {
                val start = text.lastIndexOf('\n', header - 2) + 1
                text.substring(start, header - 1).substringBeforeLast(" · executable=", "")
            } else ""
            cursor = header
            nextLine()
            val starts = IntArray(hunk.lines.size) { nextLine() }
            fun side(kind: DiffLineKind, path: String) {
                val language = stylePreviewLanguage(path) ?: return
                val rows = hunk.lines.indices.filter {
                    val row = hunk.lines[it]
                    row.kind == kind || row.kind == DiffLineKind.CONTEXT
                }
                val source = rows.joinToString("\n") { hunk.lines[it].text }
                val tokens = DroideSyntaxSemanticEngine.highlight(source, language, preview = true)
                for (token in tokens.spans) {
                    if (spans.size >= DroideSyntaxSemanticEngine.MAX_HIGHLIGHT_SPANS) return
                    val row = rows.getOrNull(token.line) ?: continue
                    val original = hunk.lines[row]
                    if (kind == DiffLineKind.REMOVE && original.kind == DiffLineKind.CONTEXT) continue
                    val offset = starts[row] + 1
                    if (token.end <= original.text.length && offset + token.end <= text.length) {
                        spans += CodePreviewSpan(offset + token.start, offset + token.end, token.kind,
                            token.bold, token.italic, token.strike)
                    }
                }
            }
            side(DiffLineKind.REMOVE, file.oldPath ?: file.newPath ?: label)
            side(DiffLineKind.ADD, file.newPath ?: file.oldPath ?: label)
            if (spans.size >= DroideSyntaxSemanticEngine.MAX_HIGHLIGHT_SPANS) return spans
        }
    }
    return spans
}
