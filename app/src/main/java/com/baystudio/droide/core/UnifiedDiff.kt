package com.baystudio.droide.core

import org.eclipse.jgit.util.QuotedString

 
enum class DiffLineKind { CONTEXT, ADD, REMOVE, META }

data class DiffLine(
    val kind: DiffLineKind,
    val text: String,
    val oldLine: Int? = null,
    val newLine: Int? = null,
)

data class DiffHunk(
    val header: String,
    val oldStart: Int,
    val oldCount: Int,
    val newStart: Int,
    val newCount: Int,
    val lines: List<DiffLine>,
)

data class DiffFile(
    val oldPath: String?,
    val newPath: String?,
    val headers: List<String>,
    val hunks: List<DiffHunk>,
)

object UnifiedDiffParser {
    private val hunk = Regex("^@@ -(\\d+)(?:,(\\d+))? \\+(\\d+)(?:,(\\d+))? @@.*$")
    private val legacyHunk = Regex("^@@ old (\\d+)-(\\d+) \\| new (\\d+)-(\\d+) @@.*$")

    private val legacyTruncation = Regex("^(?:-… [1-9][0-9]* more removed lines …|\\+… [1-9][0-9]* more added lines …)$")

    fun parse(text: String, maxLines: Int = 4_000): List<DiffFile> {
        if (text.isBlank()) return emptyList()
        val source = text.lineSequence().take(maxLines.coerceIn(1, 20_000)).toList()
        val result = mutableListOf<DiffFile>()
        var oldPath: String? = null
        var newPath: String? = null
        var standardPrefixes = true
        var headers = mutableListOf<String>()
        var hunks = mutableListOf<DiffHunk>()
        var i = 0

        fun flushFile() {
            if (headers.isNotEmpty() || hunks.isNotEmpty() || oldPath != null || newPath != null) {
                result += DiffFile(oldPath, newPath, headers.toList(), hunks.toList())
            }
            oldPath = null
            newPath = null
            standardPrefixes = true
            headers = mutableListOf()
            hunks = mutableListOf()
        }

        fun patchPath(path: String, prefix: String): String? =
            path.takeUnless { it == "/dev/null" }?.let { if (standardPrefixes) it.removePrefix(prefix) else it }

        while (i < source.size) {
            val line = source[i]
            if (line.startsWith("diff --git ")) {
                if (headers.isNotEmpty() || hunks.isNotEmpty()) flushFile()
                headers += line
                val paths = line.removePrefix("diff --git ")
                val split = gitPathSeparator(paths)
                if (split >= 0) {
                    val old = gitPath(paths.substring(0, split))
                    val new = gitPath(paths.substring(split + 1))
                    standardPrefixes = old.startsWith("a/") && new.startsWith("b/")
                    oldPath = patchPath(old, "a/")
                    newPath = patchPath(new, "b/")
                }
                i++
                continue
            }
            if (line.startsWith("--- ")) {
                if (hunks.isNotEmpty()) flushFile()
                oldPath = patchPath(gitPath(line.removePrefix("--- ").substringBefore('\t')), "a/")
                headers += line
                i++
                continue
            }
            if (line.startsWith("+++ ")) {
                newPath = patchPath(gitPath(line.removePrefix("+++ ").substringBefore('\t')), "b/")
                headers += line
                i++
                continue
            }
            when {
                line.startsWith("rename from ") || line.startsWith("copy from ") -> oldPath = gitPath(line.substringAfter(" from "))
                line.startsWith("rename to ") || line.startsWith("copy to ") -> newPath = gitPath(line.substringAfter(" to "))
            }
            val legacy = legacyHunk.matchEntire(line)
            val match = hunk.matchEntire(line) ?: legacy
            if (match != null) {
                val oldStart = match.groupValues[1].toIntOrNull()
                val oldCount = if (legacy != null) match.groupValues[2].toIntOrNull()?.let { end -> oldStart?.let { (end - it + 1).coerceAtLeast(0) } }
                    else match.groupValues[2].ifBlank { "1" }.toIntOrNull()
                val newStart = match.groupValues[3].toIntOrNull()
                val newCount = if (legacy != null) match.groupValues[4].toIntOrNull()?.let { end -> newStart?.let { (end - it + 1).coerceAtLeast(0) } }
                    else match.groupValues[4].ifBlank { "1" }.toIntOrNull()
                if (oldStart == null || oldCount == null || newStart == null || newCount == null) {
                    // Tool output can contain an incomplete or malformed hunk.
                    // Keep its text visible rather than throwing during UI composition.
                    headers += line
                    i++
                    continue
                }
                var oldLine: Int? = oldStart
                var newLine: Int? = newStart
                var consumedOld = 0
                var consumedNew = 0
                fun advance(value: Int?) = value?.takeIf { it < Int.MAX_VALUE }?.plus(1)
                val lines = mutableListOf<DiffLine>()
                val header = line
                i++
                while (i < source.size) {
                    val body = source[i]
                    if (body.startsWith("diff --git ") || hunk.matches(body) || legacyHunk.matches(body)) break
                    if (consumedOld >= oldCount && consumedNew >= newCount && !body.startsWith("\\ No newline")) break
                    when {
                        legacy != null && legacyTruncation.matches(body) -> lines += DiffLine(DiffLineKind.META, body)
                        body.startsWith("+") -> {
                            lines += DiffLine(DiffLineKind.ADD, body.drop(1), null, newLine)
                            newLine = advance(newLine)
                            consumedNew++
                        }
                        body.startsWith("-") -> {
                            lines += DiffLine(DiffLineKind.REMOVE, body.drop(1), oldLine, null)
                            oldLine = advance(oldLine)
                            consumedOld++
                        }
                        body.startsWith(" ") -> {
                            lines += DiffLine(DiffLineKind.CONTEXT, body.drop(1), oldLine, newLine)
                            oldLine = advance(oldLine)
                            newLine = advance(newLine)
                            consumedOld++
                            consumedNew++
                        }
                        else -> lines += DiffLine(DiffLineKind.META, body)
                    }
                    i++
                }
                hunks += DiffHunk(header, oldStart, oldCount, newStart, newCount, lines)
                continue
            }
            headers += line
            i++
        }
        flushFile()
        return result
    }

    private fun gitPath(path: String): String =
        if (path.startsWith('"') && path.endsWith('"')) QuotedString.GIT_PATH.dequote(path) else path

    private fun gitPathSeparator(paths: String): Int {
        if (paths.startsWith('"')) {
            var i = 1
            while (i < paths.length) {
                when (paths[i]) {
                    '\\' -> i++
                    '"' -> return if (paths.getOrNull(i + 1) == ' ') i + 1 else -1
                }
                i++
            }
            return -1
        }
        // Mode-only diffs repeat the same path, which can itself contain " b/".
        val middle = paths.length / 2
        if (paths.startsWith(" b/", middle)) return middle
        if (paths.length % 2 == 1 && paths[middle] == ' ' &&
            paths.regionMatches(0, paths, middle + 1, middle)) return middle
        val quoted = paths.indexOf(" \"b/")
        if (quoted >= 0) return quoted
        val standard = paths.indexOf(" b/")
        return if (standard >= 0) standard else paths.indexOf(' ')
    }
}
