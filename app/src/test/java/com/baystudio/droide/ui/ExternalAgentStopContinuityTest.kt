package com.baystudio.droide.ui

import com.baystudio.droide.core.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class ExternalAgentStopContinuityTest {
    @get:Rule val admission: org.junit.rules.TestRule = ApplicationWorkAdmissionFixture()
    private val spec = WorkspaceAgentPluginCatalog.entries.single { it.id == "opencode" }

    private fun withChat(block: suspend (ExternalAgentSessionController, SqlitePluginConversationHistory,
                                         WorkspaceAgentPluginHost, WorkspaceAcpHostTurnBoundaryR30Test.Peer) -> Unit) =
        WorkspaceAcpHostTurnBoundaryR30Test().withLiveOnlyPeer { host, peer, root ->
            val owner = SupervisorJob(coroutineContext[Job])
            val history = SqlitePluginConversationHistory(root)
            val controller = ExternalAgentSessionController(CoroutineScope(coroutineContext + owner), history = history)
            try { block(controller, history, host, peer) } finally {
                controller.close()
                withContext(NonCancellable) { owner.cancelAndJoin(); history.close() }
            }
        }

    private suspend fun ExternalAgentSessionController.idle() {
        while (busy) delay(5)
    }

    @Test fun manualStopWaitsForTheMatchingReplyAndReusesALiveOnlySession() = withChat { chat, history, host, peer ->
        assertTrue(chat.submit(host, spec, "first", WorkspaceAgentMode.PLAN))
        val first = peer.next("session/prompt")
        peer.text("before")
        while (chat[spec.id].liveText != "before") delay(5)
        assertTrue(chat.submit(host, spec, "queued", WorkspaceAgentMode.PLAN, AgentPromptDelivery.QUEUE))
        assertTrue(chat.submit(host, spec, "redirect", WorkspaceAgentMode.PLAN, AgentPromptDelivery.STEER))
        yield()
        chat.cancel(host)
        chat.cancel(host)
        peer.next("session/cancel")
        assertTrue(chat.busy)
        assertFalse(chat[spec.id].progress.finished)
        assertFalse(chat.submit(host, spec, "too soon", WorkspaceAgentMode.PLAN))
        peer.finish(JsonObject(first + ("id" to JsonPrimitive(99_999))), "cancelled")
        peer.text(" tail")
        while (chat[spec.id].liveText != "before tail") delay(5)
        peer.finish(first, "cancelled")
        chat.idle()
        assertTrue(peer.process.isAlive)
        assertEquals(1, peer.methods.count { it == "session/cancel" })
        assertEquals(1, peer.methods.count { it == "session/prompt" })
        val id = checkNotNull(chat[spec.id].historyId)
        val saved = checkNotNull(history.load(id))
        assertEquals(PluginHistoryStatus.STOPPED, saved.summary.status)
        assertEquals("session_one", saved.summary.nativeSessionId)
        assertTrue(saved.messages.any { it.content == "before tail" })
        val pending = chat.pendingInputsFor(spec.id)
        assertEquals(listOf("queued", "redirect"), pending.map { it.text })
        pending.forEach { chat.removePendingInput(it.id) }
        assertTrue(chat.submit(host, spec, "continue", WorkspaceAgentMode.PLAN))
        val next = peer.next("session/prompt")
        assertEquals(JsonPrimitive("session_one"), next.getValue("params").jsonObject["sessionId"])
        peer.text("continued")
        peer.finish(next)
        chat.idle()
        assertEquals(id, chat[spec.id].historyId)
        assertEquals("continued", chat[spec.id].messages.last().content)
        assertEquals(1, peer.methods.count { it == "session/new" })
    }

    @Test fun aCliIgnoringStopIsRetiredAndItsPartialReplyAndNativeIdStayInHistory() = withChat { chat, history, host, peer ->
        assertTrue(chat.submit(host, spec, "work", WorkspaceAgentMode.PLAN))
        peer.next("session/prompt")
        peer.text("partial")
        while (chat[spec.id].liveText != "partial") delay(5)
        chat.cancel(host)
        peer.next("session/cancel")
        chat.idle()
        assertFalse(peer.process.isAlive)
        val id = checkNotNull(chat[spec.id].historyId)
        val saved = checkNotNull(history.load(id))
        assertEquals(PluginHistoryStatus.STOPPED, saved.summary.status)
        assertEquals("session_one", saved.summary.nativeSessionId)
        assertTrue(saved.messages.any { it.content == "partial" })
        assertTrue(saved.messages.last().content.contains("did not confirm"))
        assertTrue(chat.submit(host, spec, "continue", WorkspaceAgentMode.PLAN))
        chat.idle()
        assertTrue(checkNotNull(history.load(id)).messages.last().content.contains("cannot resume ACP sessions"))
    }

    @Test fun disconnectDuringStopKeepsThePartialReplyAndRecordsUnconfirmedContinuity() = withChat { chat, history, host, peer ->
        assertTrue(chat.submit(host, spec, "work", WorkspaceAgentMode.PLAN))
        peer.next("session/prompt")
        peer.text("saved before disconnect")
        while (chat[spec.id].liveText.isEmpty()) delay(5)
        chat.cancel(host)
        peer.next("session/cancel")
        peer.close()
        chat.idle()
        val saved = checkNotNull(history.load(checkNotNull(chat[spec.id].historyId)))
        assertEquals("session_one", saved.summary.nativeSessionId)
        assertTrue(saved.messages.any { it.content == "saved before disconnect" })
        assertTrue(saved.messages.last().content.contains("did not confirm"))
    }

    @Test fun exitDuringStopCheckpointsTheInterruptedTurnAndKeepsQueuedInput() = withChat { chat, history, host, peer ->
        assertTrue(chat.submit(host, spec, "work", WorkspaceAgentMode.PLAN))
        peer.next("session/prompt")
        peer.text("before exit")
        while (chat[spec.id].liveText.isEmpty()) delay(5)
        assertTrue(chat.submit(host, spec, "queued", WorkspaceAgentMode.PLAN, AgentPromptDelivery.QUEUE))
        chat.cancel(host)
        peer.next("session/cancel")
        chat.stopAndCheckpointForExit(host)
        val saved = checkNotNull(history.load(checkNotNull(chat[spec.id].historyId)))
        assertEquals(PluginHistoryStatus.STOPPED, saved.summary.status)
        assertTrue(saved.messages.any { it.content == "before exit" })
        assertEquals(listOf("queued"), chat.pendingInputsFor(spec.id).map { it.text })
        assertEquals(1, peer.methods.count { it == "session/prompt" })
        assertFalse(chat.busy)
    }
}
