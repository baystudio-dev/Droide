package com.baystudio.droide.core

enum class ConflictChoice { CURRENT, INCOMING, BOTH }

data class MergeConflictBlock(
    val index: Int,
    val currentLabel: String,
    val incomingLabel: String,
    val current: String,
    val incoming: String,
    val base: String? = null,
)

object MergeConflictResolver {
    private data class ParsedBlock(
        val preview: MergeConflictBlock,
        val start: Int,
        val end: Int,
        val current: String,
        val incoming: String,
    )

    fun blocks(text: String, maxBlocks: Int = 200): List<MergeConflictBlock> =
        parse(text, maxBlocks).map { it.preview }

    private const val DEFAULT_WIDTH = 7

    private fun markerWidth(text: String, start: Int): Int {
        val mark = text.getOrNull(start) ?: return 0
        if (mark !in "<|=>") return 0
        var end = start + 1
        while (end < text.length && text[end] == mark) end++
        val width = end - start
        if (width < DEFAULT_WIDTH) return 0
        val next = text.getOrNull(end)
        val endOfLine = next == null || next == '\n' ||
            (next == '\r' && (end + 1 == text.length || text[end + 1] == '\n'))
        return if (endOfLine || (mark != '=' && (next == ' ' || next == '\t'))) width else 0
    }

    fun hasMarkers(text: String): Boolean = text.lineSequence().any { line ->
        val width = markerWidth(line, 0)
        width > 0 && (line[0] != '=' || width == DEFAULT_WIDTH)
    }

    fun resolve(text: String, blockIndex: Int, choice: ConflictChoice): String {
        val block = parse(text, 500).getOrNull(blockIndex)
            ?: throw IllegalArgumentException("Conflict block $blockIndex no longer exists")
        val selected = when (choice) {
            ConflictChoice.CURRENT -> block.current
            ConflictChoice.INCOMING -> block.incoming
            ConflictChoice.BOTH -> block.current + block.incoming
        }
        val replacement = if (block.end == text.length && !text.endsWith('\n')) withoutLastLineEnding(selected) else selected
        return text.replaceRange(block.start, block.end, replacement)
    }

    private fun withoutLastLineEnding(text: String): String =
        if (text.endsWith("\r\n")) text.dropLast(2) else text.removeSuffix("\n")

    private fun display(text: String): String = withoutLastLineEnding(text).replace("\r\n", "\n")

    private fun parse(text: String, maxBlocks: Int): List<ParsedBlock> {
        fun nextLine(start: Int): Int {
            val newline = text.indexOf('\n', start)
            return if (newline < 0) text.length else newline + 1
        }
        fun marker(from: Int, allowed: String, width: Int = 0): Int {
            var line = from
            while (line < text.length) {
                val foundWidth = markerWidth(text, line)
                if (foundWidth > 0 && (width == 0 || width == foundWidth)) {
                    if (text[line] in allowed) return line
                    // A second opening or out-of-order marker cannot complete this block.
                    if (width != 0) return text.length
                }
                line = nextLine(line)
            }
            return text.length
        }
        val blocks = mutableListOf<ParsedBlock>()
        var cursor = 0
        while (cursor < text.length && blocks.size < maxBlocks.coerceIn(1, 500)) {
            val start = marker(cursor, "<")
            if (start == text.length) break
            val width = markerWidth(text, start)
            val currentStart = nextLine(start)
            val currentEnd = marker(currentStart, "=|", width)
            val hasBase = text.getOrNull(currentEnd) == '|'
            val baseStart = if (hasBase) nextLine(currentEnd) else currentEnd
            val divider = if (hasBase) marker(baseStart, "=", width) else currentEnd
            if (divider == text.length) break
            val incomingStart = nextLine(divider)
            val close = marker(incomingStart, ">", width)
            if (close == text.length) break
            cursor = nextLine(close)
            val current = text.substring(currentStart, currentEnd)
            val incoming = text.substring(incomingStart, close)
            val preview = MergeConflictBlock(
                blocks.size, text.substring(start + width, currentStart).trim().ifBlank { "Current" },
                text.substring(close + width, cursor).trim().ifBlank { "Incoming" }, display(current), display(incoming),
                if (hasBase) display(text.substring(baseStart, divider)) else null,
            )
            blocks += ParsedBlock(preview, start, cursor, current, incoming)
        }
        return blocks
    }
}
