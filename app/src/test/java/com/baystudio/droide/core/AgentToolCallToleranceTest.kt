package com.baystudio.droide.core

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AgentToolCallToleranceTest {
    @get:Rule val applicationWork: TestRule = ApplicationWorkAdmissionFixture()
    private val write = """{"path":"a.txt","content":"text"}"""

    private class Run(val root: File, val requests: List<JsonObject>, val messages: List<AgentMessage>) {
        val results get() = requests.last().getValue("messages").jsonArray.map { it.jsonObject }.filter { it["role"] == JsonPrimitive("tool") }
            .associate { it.getValue("tool_call_id").jsonPrimitive.content to it.getValue("content").jsonPrimitive.content }
        val replayed get() = requests.last().getValue("messages").jsonArray.flatMap { it.jsonObject["tool_calls"]?.jsonArray.orEmpty() }
            .map { it.jsonObject.getValue("function").jsonObject.getValue("arguments").jsonPrimitive.content }
    }

    private fun run(protocol: ProviderWireProtocol = ProviderWireProtocol.OPENAI_CHAT_COMPLETIONS,
        first: (ProviderStreamFixture) -> String, check: (Run) -> Unit) = runBlocking {
        val root = Files.createTempDirectory("droide-tool-tolerance-").toFile()
        try {
            withProviderStreamFixture(protocol) { fixture ->
                val agent = AgentService(FileRepository(root), AgentWorkflowTerminal(), GitManager(root),
                    perms = PermissionEngine(listOf(PermRule("*", "*", PermEffect.ALLOW))), maxSubagentDepth = 0)
                fixture.response = { call, _, _ -> if (call == 1) first(fixture) else if (protocol == ProviderWireProtocol.ANTHROPIC_MESSAGES)
                    anthropic(fixture, """{"type":"text","text":""}""", """{"type":"text_delta","text":"finished"}""", "end_turn")
                else fixture.event("""{"choices":[{"index":0,"delta":{"content":"finished"},"finish_reason":"stop"}]}""") + "data: [DONE]\n\n" }
                try {
                    runBlocking { withTimeout(20_000) { agent.chat("Edit and inspect", fixture.config, maxTurns = 3) } }
                    assertFalse(agent.busy.value)
                    check(Run(root, fixture.requests.toList(), agent.messages.value))
                } finally { agent.shutdown() }
            }
        } finally { PathSecurity.deleteTreeNoFollow(root) }
    }

    private fun chat(fixture: ProviderStreamFixture, calls: List<Triple<String, String, String>>, finish: String = "tool_calls") =
        fixture.event("""{"choices":[{"index":0,"delta":{"tool_calls":${buildJsonArray { calls.forEachIndexed { index, (id, name, arguments) ->
            add(buildJsonObject { put("index", index); put("id", id); put("type", "function")
                put("function", buildJsonObject { put("name", name); put("arguments", arguments) }) })
        } }}},"finish_reason":"$finish"}]}""") + "data: [DONE]\n\n"

    private fun anthropic(fixture: ProviderStreamFixture, block: String, delta: String, stop: String) = listOf(
        """{"type":"message_start","message":{"id":"m","type":"message","role":"assistant","content":[],"model":"x","usage":{"input_tokens":1,"output_tokens":1}}}""",
        """{"type":"content_block_start","index":0,"content_block":$block}""",
        """{"type":"content_block_delta","index":0,"delta":$delta}""", """{"type":"content_block_stop","index":0}""",
        """{"type":"message_delta","delta":{"stop_reason":"$stop"},"usage":{"output_tokens":2}}""", """{"type":"message_stop"}""",
    ).joinToString("") { fixture.event(it) }

    @Test(timeout = 60_000) fun oneDamagedCallIsReportedWhileItsSiblingsFinishAndTheRunContinues() = run(first = {
        chat(it, listOf(Triple("good", "write_file", write), Triple("bad", "write_file", "{\"path\":\"b.txt\",\"content\":\"cut"), Triple("status", "todowrite", "")))
    }) { run ->
        assertEquals("text", run.root.resolve("a.txt").readText()); assertFalse(run.root.resolve("b.txt").exists())
        assertEquals(2, run.requests.size); assertEquals(setOf("good", "bad", "status"), run.results.keys)
        assertTrue(run.results.getValue("bad"), run.results.getValue("bad").contains("INVALID_TOOL_ARGUMENTS") && run.results.getValue("bad").contains("before the object was complete"))
        assertFalse(run.results.getValue("status").contains("INVALID_TOOL_ARGUMENTS"))
        // A strict endpoint rejects the whole next request when replayed arguments are not JSON.
        assertTrue(run.replayed.size == 3 && run.replayed.all { Json.parseToJsonElement(it) is JsonObject })
        assertTrue(run.messages.any { it.content == "finished" })
    }

    @Test(timeout = 60_000) fun rawLineBreaksAndAStopReasonStillWriteTheExactText() = run(first = {
        chat(it, listOf(Triple("a", "write_file", "{\"path\":\"a.txt\",\"content\":\"one\n\ttwo\"}")), finish = "stop")
    }) { run -> assertEquals("one\n\ttwo", run.root.resolve("a.txt").readText()); assertEquals(2, run.requests.size) }

    @Test(timeout = 60_000) fun damagedAnthropicInputIsReportedInsteadOfEndingTheRun() = run(ProviderWireProtocol.ANTHROPIC_MESSAGES, first = {
        anthropic(it, """{"type":"tool_use","id":"t","name":"write_file","input":{}}""", buildJsonObject {
            put("type", "input_json_delta"); put("partial_json", "{\"path\":\"a.txt\",")
        }.toString(), "tool_use")
    }) { run ->
        assertFalse(run.root.resolve("a.txt").exists()); assertEquals(2, run.requests.size)
        assertTrue(run.requests.last().toString().contains("INVALID_TOOL_ARGUMENTS"))
    }

    @Test(timeout = 60_000) fun aLargeBatchKeepsItsWriteWhenASmallSiblingIsUnknownOrDamaged() = run(first = {
        chat(it, listOf(Triple("large", "exec_command", "{\"cmd\":\"true #" + "\\u0078".repeat(23_000) + "\"}"),
            Triple("unknown", "undo_agent_edit", "{}"), Triple("bad", "write_file", "{broken")))
    }) { run ->
        assertEquals(run.messages.joinToString { it.content.take(300) }, 2, run.requests.size)
        assertTrue(run.results.getValue("unknown").contains("not advertised")); assertTrue(run.results.getValue("bad").contains("INVALID_TOOL_ARGUMENTS"))
        assertFalse(run.results.getValue("large").contains("not advertised"))
    }

    @Test(timeout = 60_000) fun anOutputLimitIsNamedAndNeverRunsItsTools() = run(first = {
        chat(it, listOf(Triple("a", "write_file", write)), finish = "length")
    }) { run ->
        assertFalse(run.root.resolve("a.txt").exists()); assertEquals("The model gets one more step", 2, run.requests.size)
        assertTrue(run.messages.any { it.streamPart?.title == "Output limit reached" })
        assertTrue(run.messages.any { it.content == "finished" })
    }
}
