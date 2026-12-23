package com.baystudio.droide.core

import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/**
 * Adds new errors to the result of an edit. Only a language server that already runs is asked, and edits
 * made in one step are checked together after the last of them.
 */
internal class AgentEditProblems(private val lsp: LspManager, private val root: File, private val waitMillis: Long = 1_000) {
    private val edited = LinkedHashMap<String, List<LspDiagnostic>?>()
    private val known = LinkedHashMap<String, List<LspDiagnostic>>()

    /** The published reports are immutable, so keeping them before an edit costs nothing. */
    fun before(): Map<String, List<LspDiagnostic>> = lsp.diagnostics.value

    @Synchronized fun edited(paths: List<String>, before: Map<String, List<LspDiagnostic>>) = paths.forEach { path ->
        if (path !in edited) edited[path] = before[File(root, path).toURI().toString()] ?: known[path]
    }

    suspend fun report(): String {
        val batch = synchronized(this) { edited.toMap().also { edited.clear() } }
        // Stopping the task here must not hide that the edit itself was applied.
        val checked = try { coroutineScope {
            batch.entries.take(MAX_FILES).map { (path, earlier) -> async { Triple(path, earlier, check(path)) } }.awaitAll()
        } } catch (_: CancellationException) { return "" }
        val lines = ArrayList<String>()
        for ((path, earlier, now) in checked) {
            if (now == null) continue
            val errors = now.filter { it.severity == null || it.severity == 1 }
            remember(path, errors)
            // Lines move while editing. An error with the same text is the same error.
            val before = earlier.orEmpty().groupingBy { it.message }.eachCount().toMutableMap()
            val fresh = errors.filter { error -> (before[error.message] ?: 0).let { count -> before[error.message] = count - 1; count <= 0 } }
            if (fresh.isEmpty()) continue
            lines += if (earlier == null) "$path has ${fresh.size} error(s); some may be older than this edit:" else "$path has ${fresh.size} new error(s) after this edit:"
            fresh.take(MAX_ERRORS).forEach { lines += "  ${it.line}:${it.column} ${it.message.lineSequence().first().take(MAX_MESSAGE_CHARS)}" }
            if (fresh.size > MAX_ERRORS) lines += "  … ${fresh.size - MAX_ERRORS} more; use diagnose for the full list"
        }
        return if (lines.isEmpty()) "" else lines.joinToString("\n", "\n[DROIDE_EDIT_PROBLEMS reported_by=language_server]\n")
    }

    private suspend fun check(path: String): List<LspDiagnostic>? =
        try { lsp.checkEdited(path, waitMillis) } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }

    @Synchronized private fun remember(path: String, errors: List<LspDiagnostic>) {
        known.remove(path)
        known[path] = errors
        if (known.size > MAX_KNOWN) known.remove(known.keys.first())
    }

    companion object {
        private const val MAX_FILES = 8
        private const val MAX_ERRORS = 10
        private const val MAX_MESSAGE_CHARS = 300
        private const val MAX_KNOWN = 64
        private val tools = setOf("edit_file", "write_file", "apply_patch", "edit", "write", "lsp_edit")
        fun isEdit(tool: String) = tool in tools
    }
}
