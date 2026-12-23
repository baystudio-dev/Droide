package com.baystudio.droide.core

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What the model really receives between two steps of the built-in agent. */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [35])
class AgentStepFeedbackTest {
    @get:Rule val admission: TestRule = ApplicationWorkAdmissionFixture()

    private class Call(val name: String, val arguments: JsonObject)
    private fun call(name: String, arguments: JsonObjectBuilder.() -> Unit) = Call(name, buildJsonObject(arguments))
    private val quiet = object : LspManager {
        override val diagnostics = MutableStateFlow<Map<String, List<LspDiagnostic>>>(emptyMap())
        override suspend fun diagnose(relPath: String) = ""
        override suspend fun lsp(op: String, path: String, line: Int, col: Int) = ""
    }

    /** Runs [steps], then a final answer, and returns every request the provider received. */
    private fun run(root: File, vararg steps: List<Call>, contextTokens: Int? = null, lsp: LspManager = quiet): List<JsonObject> {
        var requests = emptyList<JsonObject>()
        withProviderStreamFixture(ProviderWireProtocol.OPENAI_CHAT_COMPLETIONS) { provider ->
            contextTokens?.let { ModelContextRegistry.remember(provider.provider.id, provider.model, it) }
            val agent = AgentService(FileRepository(root), AgentWorkflowTerminal(), GitManager(root), lsp = lsp,
                perms = PermissionEngine(listOf(PermRule("*", "*", PermEffect.ALLOW))), maxSubagentDepth = 0)
            var step = 0
            provider.response = { _, request, _ ->
                val calls = if (provider.isTitleRequest(request)) null else steps.getOrNull(step++)
                if (calls == null) provider.event("""{"choices":[{"index":0,"delta":{"content":"Done"},"finish_reason":"stop"}]}""") + "data: [DONE]\n\n"
                else {
                    val wire = buildJsonArray { calls.forEachIndexed { index, call -> add(buildJsonObject {
                        put("index", index); put("id", "call-$step-$index"); put("type", "function")
                        put("function", buildJsonObject { put("name", call.name); put("arguments", call.arguments.toString()) })
                    }) } }
                    provider.event("""{"choices":[{"index":0,"delta":{"tool_calls":$wire},"finish_reason":"tool_calls"}]}""") + "data: [DONE]\n\n"
                }
            }
            try { runBlocking { agent.chat("Work on this project", provider.config, maxTurns = steps.size + 2) } } finally { agent.shutdown() }
            requests = provider.conversationRequests.toList()
        }
        assertEquals("Every step reached the provider", steps.size + 1, requests.size)
        return requests
    }
    private fun results(request: JsonObject) = request.getValue("messages").jsonArray.map { it.jsonObject }
        .filter { it["role"] == JsonPrimitive("tool") }.map { it.getValue("content").jsonPrimitive.content }
    private fun project(body: (File) -> Unit) {
        val root = Files.createTempDirectory("agent-feedback-").toRealPath().toFile()
        try { body(root) } finally { PathSecurity.deleteTreeNoFollow(root) }
    }

    @Test fun aLargeFileArrivesWholeWhenTheModelHasRoomForIt() = project { root ->
        val text = (1..900).joinToString("\n") { "line $it ${"x".repeat(30)}" }
        root.resolve("big.txt").writeText(text)
        val read = listOf(call("read_file") { put("path", "big.txt") })
        assertTrue(text.length in 30_000..59_000)
        assertTrue(results(run(root, read, contextTokens = 200_000)[1]).single().contains(text))
        val small = results(run(root, read)[1]).single()
        assertTrue("An unknown model keeps the small page", small.length < 11_000 && small.contains("truncated=true"))
        val several = run(root, List(8) { call("read_file") { put("path", "big.txt"); put("offset", it) } }, contextTokens = 100_000)
        assertTrue("Reads made together share the room", results(several[1]).size == 8 && results(several[1]).sumOf { it.length } < 110_000)
    }

    @Test fun theEndOfABackgroundCommandIsReportedOnceWithItsLastOutput() = project { root ->
        val requests = run(root,
            listOf(call("exec_command") { put("cmd", "sleep 1; echo built-ok; exit 3"); put("yield_time_ms", 0) }),
            listOf(call("exec_command") { put("cmd", "sleep 2; echo other"); put("yield_time_ms", 10_000) }),
            listOf(call("list_files") { put("path", "") }))
        assertFalse(results(requests[1]).last().contains("DROIDE_COMMAND_FINISHED"))
        val second = results(requests[2]).last()
        assertTrue(second, second.contains("[DROIDE_COMMAND_FINISHED id=bg-") && second.contains("state=failed exit=3") && second.contains("Last output:\nbuilt-ok"))
        assertTrue("The new command keeps its own result", second.substringBefore("[DROIDE_COMMAND_FINISHED").contains("other"))
        assertFalse("Reported once", results(requests[3]).last().contains("built-ok"))
        assertTrue(requests[0].getValue("messages").jsonArray.first().toString().contains("ENVIRONMENT: Today is "))
    }

    @Test fun newErrorsFollowTheLastEditOfAStep() = project { root ->
        root.resolve("a.ts").writeText("let a = 1"); root.resolve("b.ts").writeText("let b = 1")
        val server = object : LspManager by quiet {
            override suspend fun checkEdited(path: String, waitMillis: Long) =
                listOf(LspDiagnostic(1, 5, 1, 6, 1, "problem in $path: ${root.resolve(path).readText()}", "server"))
        }
        val requests = run(root, listOf("a.ts", "b.ts").map { path ->
            call("edit_file") { put("path", path); put("search", "1"); put("replace", "'text'") }
        }, listOf(call("read_file") { put("path", "a.ts") }), lsp = server)
        val (first, last) = results(requests[1])
        assertFalse(first.contains("DROIDE_EDIT_PROBLEMS"))
        assertTrue(last, last.contains("problem in a.ts: let a = 'text'") && last.contains("problem in b.ts: let b = 'text'") && last.contains("state=SUCCEEDED"))
        assertFalse("Only edits are checked", results(requests[2]).last().contains("DROIDE_EDIT_PROBLEMS"))
    }
}
