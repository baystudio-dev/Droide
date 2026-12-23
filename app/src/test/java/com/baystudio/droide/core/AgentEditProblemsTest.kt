package com.baystudio.droide.core

import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AgentEditProblemsTest {
    private val root = File("/project")
    private fun error(line: Int, message: String, severity: Int? = 1) = LspDiagnostic(line, 1, line, 2, severity, message, "server")
    private inner class Server : LspManager {
        override val diagnostics = MutableStateFlow<Map<String, List<LspDiagnostic>>>(emptyMap())
        val answers = HashMap<String, List<LspDiagnostic>?>()
        val checked = CopyOnWriteArrayList<String>()
        override suspend fun checkEdited(path: String, waitMillis: Long): List<LspDiagnostic>? { checked += path; return answers[path] }
        override suspend fun diagnose(relPath: String) = error("The agent did not ask for this")
        override suspend fun lsp(op: String, path: String, line: Int, col: Int) = error("unused")
        fun published(path: String, vararg items: LspDiagnostic) { diagnostics.value = mapOf(File(root, path).toURI().toString() to items.toList()) }
    }

    @Test fun onlyErrorsThatTheEditBroughtAreReported() = runBlocking {
        val server = Server().apply { published("a.ts", error(3, "old"), error(9, "twice")) }
        val problems = AgentEditProblems(server, root, 0)
        val before = problems.before()
        server.answers["a.ts"] = listOf(error(4, "old"), error(10, "twice"), error(12, "twice"), error(1, "Cannot find name 'x'\nmore"), error(2, "unused", severity = 2))
        problems.edited(listOf("a.ts"), before)
        val report = problems.report()
        assertTrue(report, report.contains("a.ts has 2 new error(s) after this edit:\n  12:1 twice\n  1:1 Cannot find name 'x'"))
        assertFalse(report.contains("old") || report.contains("unused") || report.contains("more"))
        assertTrue(report.startsWith("\n[DROIDE_EDIT_PROBLEMS"))
        assertEquals("Nothing is checked twice", "", problems.report()); assertEquals(1, server.checked.size)
    }

    @Test fun editsOfOneStepAreCheckedTogetherAgainstTheTextBeforeTheFirst() = runBlocking {
        val server = Server().apply { published("a.ts") }
        val problems = AgentEditProblems(server, root, 0)
        problems.edited(listOf("a.ts"), problems.before())
        server.published("a.ts", error(1, "half done"))
        problems.edited(listOf("a.ts", "b.ts"), problems.before())
        server.answers["a.ts"] = listOf(error(1, "half done")); server.answers["b.ts"] = emptyList()
        assertTrue(problems.report().contains("a.ts has 1 new error(s)"))
        assertEquals(listOf("a.ts", "b.ts"), server.checked.sorted())
    }

    @Test fun anUnknownStartIsSaidOnceAndASilentServerSaysNothing() = runBlocking {
        val server = Server(); val problems = AgentEditProblems(server, root, 0)
        server.answers["a.ts"] = listOf(error(1, "missing module"))
        problems.edited(listOf("a.ts"), problems.before())
        assertTrue(problems.report().contains("some may be older than this edit"))
        problems.edited(listOf("a.ts"), problems.before())
        assertEquals("The same error is not repeated after every edit", "", problems.report())
        problems.edited(listOf("quiet.kt"), problems.before())
        assertEquals("", problems.report())
    }
}
