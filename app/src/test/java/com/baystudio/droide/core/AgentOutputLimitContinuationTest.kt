package com.baystudio.droide.core

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A model that spends its whole output limit on thinking or one long answer goes on by itself, but not forever. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AgentOutputLimitContinuationTest {
    @Before fun openApplicationSession() {
        ApplicationWorkAdmission.initialize(org.robolectric.RuntimeEnvironment.getApplication())
        ApplicationWorkAdmission.reopenFromUser()
    }

    private fun JsonObject.sent() = getValue("messages").jsonArray.map { it.jsonObject }
    private fun JsonObject.text() = (this["content"] as? JsonPrimitive)?.contentOrNull.orEmpty()

    @Test(timeout = 30_000) fun aCutAnswerContinuesOnceItsTextIsKept() = withAgentProvider { env ->
        env.provider.response = { call, _, _ -> when (call) {
            1 -> env.text("First part, ") + env.readCall("length") + DONE
            2 -> env.readCall("tool_calls") + DONE
            else -> env.text("second part.", "stop") + DONE
        } }
        env.agent.chat("Explain the evidence", env.provider.config, maxTurns = 6)
        val requests = env.provider.conversationRequests
        assertEquals(3, requests.size)
        val continued = requests[1].sent().takeLast(2)
        assertEquals(JsonPrimitive("assistant"), continued[0]["role"])
        assertEquals("First part, ", continued[0].text())
        assertFalse("A cut tool call must not come back", continued[0].containsKey("tool_calls"))
        assertEquals(JsonPrimitive("user"), continued[1]["role"])
        assertTrue(AgentResponseOutcome.isContinuationNote(continued[1].text()))
        val saved = env.saved()
        assertEquals("The complete call ran, the cut one did not", 1, saved.apiHistory.count { it["role"] == JsonPrimitive("tool") })
        assertEquals(listOf("First part, ", "second part."), saved.messages.filter { it.role == "assistant" && it.streamPart == null && it.content.isNotBlank() }.map { it.content })
        assertFalse("The note is for the model, not a user bubble", saved.messages.any { AgentResponseOutcome.isContinuationNote(it.content) })
        assertFalse(saved.messages.any { it.content.startsWith("Error:") })
        assertEquals(1, saved.messages.count { it.streamPart?.title == "Output limit reached" })
        assertEquals("Every answer is counted once", 3L, env.agent.tokens.usage.value.requestCount)
        assertFalse(env.agent.busy.value)
    }

    @Test(timeout = 30_000) fun thinkingWithoutTextStopsAfterTwoContinuations() = withAgentProvider { env ->
        env.provider.response = { _, _, _ -> env.thinking("long thoughts", "length") + DONE }
        env.agent.chat("Solve it", env.provider.config, maxTurns = 9)
        assertEquals(3, env.provider.conversationRequests.size)
        val saved = env.saved()
        val error = saved.messages.single { it.content.startsWith("Error:") }.content
        assertTrue(error, error.contains("again after 2 automatic continuations"))
        assertFalse(saved.messages.toString().contains("long thoughts"))
        assertFalse(env.agent.busy.value)
    }

    @Test(timeout = 30_000) fun aReconnectedStepCanContinueToo() = withAgentProvider { env ->
        env.provider.response = { call, _, _ -> when (call) {
            1 -> env.text("Lost")
            2 -> env.text("Kept, ", "length") + DONE
            else -> env.states.add(env.agent.streamState.value).let { env.text("done.", "stop") + DONE }
        } }
        env.provider.cut = { it == 1 }
        env.agent.chat("Explain", env.provider.config, maxTurns = 9)
        assertEquals(3, env.provider.conversationRequests.size)
        val shown = env.saved().messages.filter { it.role == "assistant" && it.streamPart == null && it.content.isNotBlank() }.map { it.content }
        assertEquals(listOf("Kept, ", "done."), shown)
        assertEquals(listOf(AgentStreamPartState.COMPLETED),
            env.states.last().parts.filter { it.kind == AgentStreamPartKind.RETRY }.map { it.state })
    }

    @Test(timeout = 30_000) fun aFinishedStepRestoresTheAllowance() = withAgentProvider { env ->
        env.provider.response = { call, _, _ -> when (call) {
            1, 2, 4, 5 -> env.thinking("thoughts", "length") + DONE
            3 -> env.readCall("tool_calls") + DONE
            else -> env.text("Done.", "stop") + DONE
        } }
        env.agent.chat("Solve it", env.provider.config, maxTurns = 9)
        assertEquals(6, env.provider.conversationRequests.size)
        assertFalse(env.saved().messages.any { it.content.startsWith("Error:") })
    }

    @Test(timeout = 30_000) fun theLastAllowedStepStillReportsTheLimit() = withAgentProvider { env ->
        env.provider.response = { _, _, _ -> env.text("Partial", "length") + DONE }
        env.agent.chat("Explain", env.provider.config, maxTurns = 1)
        assertEquals(1, env.provider.conversationRequests.size)
        assertTrue(env.saved().messages.any { it.content.startsWith("Error:") && it.content.contains("output limit") })
    }

    @Test(timeout = 60_000) fun otherProtocolsContinueWithAUserTurnToo() {
        val cut = mapOf<ProviderWireProtocol, (ProviderStreamFixture) -> String>(
            ProviderWireProtocol.ANTHROPIC_MESSAGES to { it.prefix().substringBefore("data: {\"type\":\"content_block_start\",\"index\":1") +
                it.event("""{"type":"message_delta","delta":{"stop_reason":"max_tokens"},"usage":{"output_tokens":3}}""") + it.event("""{"type":"message_stop"}""") },
            ProviderWireProtocol.GOOGLE_GENERATE_CONTENT to { it.event("""{"candidates":[{"content":{"role":"model","parts":[{"text":"public partial"}]},"finishReason":"MAX_TOKENS"}]}""") },
        )
        cut.forEach { (protocol, answer) -> withAgentProvider(protocol) { env ->
            env.provider.response = { _, _, _ -> answer(env.provider) }
            env.agent.chat("Explain", env.provider.config, maxTurns = 9)
            assertEquals("$protocol", 3, env.provider.conversationRequests.size)
            val turns = env.provider.conversationRequests[1].let { it["messages"] ?: it["contents"] }!!.jsonArray.map { it.jsonObject }
            assertEquals("$protocol", "user", turns.last().getValue("role").jsonPrimitive.content)
            assertTrue("$protocol", turns.last().toString().contains("Output limit reached"))
            assertTrue("$protocol", env.saved().messages.any { it.content.contains("again after 2 automatic continuations") })
        } }
    }

    @Test fun theNoteStaysOutOfForkedConversations() {
        val api = listOf(
            buildJsonObject { put("role", "user"); put("content", "Explain") },
            buildJsonObject { put("role", "assistant"); put("content", "First part") },
            AgentResponseOutcome.continueAfterOutputLimit,
            buildJsonObject { put("role", "assistant"); put("content", "second part") },
        )
        val shown = listOf(AgentMessage("user", "Explain"), AgentMessage("assistant", "First part"), AgentMessage("assistant", "second part"))
        assertEquals(listOf(1, 2, 4), SessionForkHistory.annotate(shown, api).map { it.forkHistoryEnd })
    }

    private companion object { const val DONE = "data: [DONE]\n\n" }
}
