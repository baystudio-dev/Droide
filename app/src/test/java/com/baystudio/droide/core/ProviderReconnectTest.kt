package com.baystudio.droide.core

import java.io.EOFException
import java.io.FileNotFoundException
import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.NoRouteToHostException
import java.net.ProtocolException
import java.net.ServerSocket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.net.UnknownServiceException
import java.security.cert.CertificateException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.internal.http2.ErrorCode
import okhttp3.internal.http2.StreamResetException
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Connections that really break under the production client, and the agent step that starts again after them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ProviderReconnectTest {
    @Before fun openApplicationSession() {
        ApplicationWorkAdmission.initialize(org.robolectric.RuntimeEnvironment.getApplication())
        ApplicationWorkAdmission.reopenFromUser()
    }

    private fun lost(loss: ProviderConnectionLoss?) = LlmProviderStreamException(ProviderStreamFailureKind.UNKNOWN,
        null, 200, "", "fixture", connectionLoss = loss)

    @Test fun onlyALostConnectionIsClassifiedAsOne() {
        val expected = mapOf(
            UnknownHostException("host") to ProviderConnectionLoss.NOT_SENT,
            ConnectException("refused") to ProviderConnectionLoss.NOT_SENT,
            NoRouteToHostException("unreachable") to ProviderConnectionLoss.NOT_SENT,
            StreamResetException(ErrorCode.INTERNAL_ERROR) to ProviderConnectionLoss.INTERRUPTED,
            SocketException("Software caused connection abort") to ProviderConnectionLoss.INTERRUPTED,
            EOFException("closed") to ProviderConnectionLoss.INTERRUPTED,
            ProtocolException("unexpected end of stream") to ProviderConnectionLoss.INTERRUPTED,
            SSLHandshakeException("Connection closed by peer") to ProviderConnectionLoss.INTERRUPTED,
            SocketTimeoutException("failed to connect to provider") to ProviderConnectionLoss.INTERRUPTED,
            SocketTimeoutException("timeout") to ProviderConnectionLoss.ENDED_EARLY,
            ProtocolException("Too many follow-up requests: 21") to null,
            UnknownServiceException("CLEARTEXT communication not permitted") to null,
            SSLPeerUnverifiedException("host") to null,
            SSLHandshakeException("trust").apply { initCause(CertificateException("expired")) } to null,
            FileNotFoundException("attachment") to null,
        )
        expected.forEach { (failure, loss) -> assertEquals(failure.toString(), loss, ProviderConnectionLoss.classify(failure as IOException)) }
        assertEquals(ProviderConnectionLoss.NOT_SENT, ProviderConnectionLoss.of(UnknownHostException("lookup before the request")))
        assertNull(ProviderConnectionLoss.of(LlmHttpException(503, "busy")))
        assertNull(ProviderConnectionLoss.of(CancellationException("Stop")))
        assertNull(ProviderConnectionLoss.of(lost(null)))
    }

    @Test fun everyKindOfLossHasItsOwnBoundedWaits() {
        fun waits(loss: ProviderConnectionLoss) = ProviderReconnects().let { all -> generateSequence { all.nextDelayMs(lost(loss)) }.toList() }
        assertEquals(listOf(1_000L, 2_000, 4_000, 8_000, 16_000), waits(ProviderConnectionLoss.INTERRUPTED))
        assertEquals(listOf(1_000L, 2_000), waits(ProviderConnectionLoss.ENDED_EARLY))
        assertEquals(181_000L, waits(ProviderConnectionLoss.NOT_SENT).sum())
        val mixed = ProviderReconnects()
        repeat(10) { assertNotNull(mixed.nextDelayMs(lost(ProviderConnectionLoss.NOT_SENT))) }
        assertEquals("No signal does not use up the tries for a broken answer", 1_000L, mixed.nextDelayMs(lost(ProviderConnectionLoss.INTERRUPTED)))
        assertEquals(11, mixed.attempt)
    }

    @Test(timeout = 30_000) fun brokenAndEarlyEndedStreamsAreRecognizedAcrossFourProtocols() {
        ProviderWireProtocol.entries.forEach { protocol -> listOf(true, false).forEach { cut -> withProviderStreamFixture(protocol) { fixture ->
            fixture.response = { _, _, _ -> fixture.prefix() }
            fixture.cut = { cut }
            val events = mutableListOf<LlmStreamEvent>()
            val failure = assertThrows(LlmProviderStreamException::class.java) { runBlocking { withTimeout(4_000) { fixture.stream(events) } } }
            assertEquals("$protocol cut=$cut", if (cut) ProviderConnectionLoss.INTERRUPTED else ProviderConnectionLoss.ENDED_EARLY, failure.connectionLoss)
            assertTrue(failure.message!!, failure.message!!.startsWith("The connection to the provider was lost"))
            assertEquals("public partial", failure.publicSnapshot!!.publicText)
            assertEquals("The caller decides about a replay, never the transport", 1, fixture.requests.size)
        } } }
    }

    @Test(timeout = 30_000) fun providerErrorsAndUnreadableAnswersAreNotLostConnections() {
        ProviderWireProtocol.entries.forEach { protocol -> withProviderStreamFixture(protocol) { fixture ->
            for (wire in listOf(null, fixture.prefix() + fixture.event("{"))) {
                fixture.response = wire?.let { body -> { _, _, _ -> body } }
                val failure = assertThrows(LlmProviderStreamException::class.java) { runBlocking { withTimeout(4_000) { fixture.stream(mutableListOf()) } } }
                assertNull("$protocol", failure.connectionLoss)
            }
        } }
    }

    @Test(timeout = 30_000) fun aStoppedServerOnThisDeviceIsReportedAtOnce() {
        val port = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        withProviderStreamFixture(ProviderWireProtocol.OPENAI_CHAT_COMPLETIONS) { fixture ->
            val stopped = fixture.provider.copy(id = fixture.provider.id + ".stopped", baseUrl = "http://127.0.0.1:$port/v1")
            val client = LlmClient(ProviderRegistry.ConfiguredSnapshot(listOf(stopped)))
            ProviderModelCertificationRegistry.certify(stopped, listOf(fixture.model))
            val failure = assertThrows(LlmProviderStreamException::class.java) { runBlocking { withTimeout(4_000) {
                client.chatCompletions(stopped.id, stopped.baseUrl, fixture.secret, fixture.model,
                    """{"model":"${fixture.model}","messages":[{"role":"user","content":"hello"}]}""")
            } } }
            assertNull(failure.connectionLoss)
            assertTrue(failure.message!!, failure.message!!.startsWith("Could not connect to the provider"))
        }
    }

    @Test(timeout = 30_000) fun aBufferedRequestIsSentAgain() = withProviderStreamFixture(ProviderWireProtocol.OPENAI_CHAT_COMPLETIONS) { fixture ->
        fixture.forceBufferedResponse = true
        fixture.response = { _, _, _ -> """{"choices":[{"message":{"role":"assistant","content":"Summary"},"finish_reason":"stop"}]}""" }
        fixture.cut = { it == 1 }
        val answer = runBlocking { withTimeout(8_000) { fixture.buffered() } }
        assertTrue(answer.contains("Summary"))
        assertEquals(2, fixture.requests.size)
    }

    @Test(timeout = 30_000) fun aLostAnswerIsReplacedAndItsToolRunsOnce() = withAgentProvider { env ->
        env.provider.response = { call, _, _ -> when (call) {
            1 -> env.text("Half an ans") + env.readCall(finish = null)
            2 -> env.text("Reading the file.") + env.readCall(finish = "tool_calls") + DONE
            3 -> env.text("The evi")
            else -> env.text("The evidence is complete.", "stop") + DONE
        } }
        env.provider.cut = { it == 1 || it == 3 }
        env.agent.chat("Inspect the evidence", env.provider.config, maxTurns = 4)
        assertEquals(4, env.provider.conversationRequests.size)
        assertEquals(listOf(1_000L, 1_000L), env.waits)
        assertEquals("The retried step must send the same conversation", env.provider.conversationRequests[0]["messages"], env.provider.conversationRequests[1]["messages"])
        val saved = env.saved()
        val shown = saved.messages.joinToString("\n") { it.content + it.streamPart?.text.orEmpty() }
        assertFalse(shown, shown.contains("Half an ans"))
        assertFalse(saved.apiHistory.toString().contains("Half an ans"))
        assertEquals(1, saved.apiHistory.count { it["role"] == JsonPrimitive("tool") })
        assertEquals(1, saved.messages.count { it.streamPart?.kind == AgentStreamPartKind.TOOL })
        assertEquals("The evidence is complete.", saved.apiHistory.last().getValue("content").jsonPrimitive.content)
        assertFalse(saved.messages.any { it.content.startsWith("Error:") })
        assertTrue(env.states.any { state -> state.status == AgentStreamState.Status.RETRYING &&
            state.parts.any { it.kind == AgentStreamPartKind.RETRY && it.title == "Reconnecting to provider" && it.detail == "unexpected end of stream" } })
    }

    @Test(timeout = 30_000) fun anUnknownHostShowsItsReasonDuringTheWait() = withAgentProvider { env ->
        val wrong = env.provider.provider.copy(id = env.provider.provider.id + ".wrong", baseUrl = "https://provider.invalid/v1",
            networkScope = ProviderNetworkScope.PUBLIC_HTTPS)
        ProviderRegistry.installConfigured(listOf(env.provider.provider, wrong))
        ProviderModelCertificationRegistry.certify(wrong, listOf(wrong.model))
        try {
            env.agent.chat("Explain", AgentConfig(wrong.baseUrl, "", wrong.model, wrong.id), maxTurns = 1)
        } finally {
            ProviderModelCertificationRegistry.revoke(wrong.id)
            ProviderRegistry.installConfigured(listOf(env.provider.provider))
        }
        assertEquals(10, env.waits.size)
        assertEquals("Could not resolve the provider host. Check the server address and DNS.",
            env.states.first().parts.single { it.kind == AgentStreamPartKind.RETRY }.detail)
        assertTrue(env.saved().messages.any { it.content.startsWith("Error: Could not resolve the provider host") })
        assertEquals(0, env.provider.requests.size)
    }

    @Test(timeout = 30_000) fun whenTheConnectionStaysBrokenTheLastPartialAnswerIsKeptOnce() = withAgentProvider { env ->
        env.provider.response = { call, _, _ -> if (call < 6) env.text("Partial answer $call") else ": waiting\n\n" }
        env.provider.cut = { true }
        env.agent.chat("Explain", env.provider.config, maxTurns = 1)
        assertEquals(6, env.provider.requests.size)
        assertEquals(listOf(1_000L, 2_000, 4_000, 8_000, 16_000), env.waits)
        val saved = env.saved()
        assertEquals(listOf("Partial answer 5"), saved.messages.mapNotNull { it.streamPart?.takeIf { part -> part.kind == AgentStreamPartKind.TEXT }?.text })
        val error = saved.messages.single { it.content.startsWith("Error:") }.content
        assertTrue(error, error.contains("The connection to the provider was lost before its answer was complete"))
        assertFalse(env.agent.busy.value)
    }

    @Test(timeout = 30_000) fun stopDuringTheWaitKeepsThePartialAnswerAndSendsNothingMore() = withAgentProvider { env ->
        env.provider.response = { _, _, _ -> env.text("Visible so far") }
        env.provider.cut = { true }
        val waiting = CompletableDeferred<Unit>()
        env.agent.reconnectWait = { waiting.complete(Unit); awaitCancellation() }
        val run = env.scope.launch(Dispatchers.Default) { env.agent.chat("Explain", env.provider.config, maxTurns = 1) }
        waiting.await()
        run.cancelAndJoin()
        assertEquals(1, env.provider.requests.size)
        val saved = env.saved()
        assertEquals(listOf("Visible so far"), saved.messages.mapNotNull { it.streamPart?.takeIf { part -> part.kind == AgentStreamPartKind.TEXT }?.text })
        assertTrue(saved.messages.any { it.content == "Stopped by user." })
    }

    private companion object { const val DONE = "data: [DONE]\n\n" }
}
