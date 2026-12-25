package com.baystudio.droide.ui

import com.baystudio.droide.core.*
import org.junit.Assert.*
import org.junit.Test

class AgentChatRowsTest {
    @Test fun resettingTheNativeStreamBeforeBusyClearsCannotHidePersistedMessages() {
        val running = AgentStreamState(status = AgentStreamState.Status.BUSY, baseMessageCount = 5)
        assertEquals(5, running.chatBaseCount(true, 8))
        assertEquals(0, running.copy(baseMessageCount = 0).chatBaseCount(true, 8))
        assertNull(running.chatBaseCount(false, 8))
        assertNull(running.chatBaseCount(true, 2))
        assertNull(AgentStreamState(status = AgentStreamState.Status.IDLE).chatBaseCount(true, 8))
    }

    @Test fun legacyAndRepeatedNativeIdsCannotCollideWithEachOtherOrWithLiveText() {
        val part = AgentStreamPart("text:1", 1, AgentStreamPartKind.TEXT, AgentStreamPartState.RUNNING,
            presentationId = "public:1")
        val message = AgentMessage("assistant", "Answer", presentationId = part.presentationId)
        val history = listOf(message, message.copy(content = "Another"), message.copy(presentationId = ""))
        val rows = AgentChatRows(history, history.indices.toList(), false, null, null)
        assertEquals(3, rows.keys.distinct().size)
        assertFalse(rows.nativeKey(1, part) in rows.keys)
        assertEquals("stream:1:text:1", rows.nativeKey(1, part.copy(presentationId = "")))
    }

    @Test fun archivePlaceholderOnlyBridgesTheGapBetweenLiveAndSavedText() {
        val ref = AgentPublicContentRef(opaqueHandle = "orc1.00000000-0000-0000-0000-000000000000." + "a".repeat(43),
            runId = "turn", itemId = "answer", bytes = 6L, utf16Chars = 6L, sha256 = "0".repeat(64), complete = true)
        val message = AgentMessage("assistant", "Answer", presentationId = "public:1",
            textPresentation = AgentTextPresentation.RESPONSE, publicContent = ref)
        val history = listOf(message)
        val part = AgentStreamPart("text:1", 1, AgentStreamPartKind.TEXT, AgentStreamPartState.RUNNING,
            presentationId = message.presentationId)
        val live = AgentChatRows(emptyList(), emptyList(), false, null, null)
        val saved = AgentChatRows(history, listOf(0), false, null, null)
        assertNull(live.pendingArchiveKey(history, 0, listOf(part)))
        assertNull(live.pendingArchiveKey(history, null, emptyList()))
        assertNull(saved.pendingArchiveKey(history, 1, emptyList()))
        assertEquals(live.nativeKey(1, part), live.pendingArchiveKey(history, 0, emptyList()))
        assertEquals(saved.keys.single(), live.pendingArchiveKey(history, 0, emptyList()))
        val answered = listOf(message.copy(textPresentation = AgentTextPresentation.ANSWER))
        assertEquals(saved.keys.single(), live.pendingArchiveKey(answered, 0, emptyList()))
    }

    @Test fun acpTextAfterAToolRetainsItsLogicalIndexAndItsPhysicalArchivePart() {
        val tool = AgentStreamPart("external:tool", 1, AgentStreamPartKind.TOOL, AgentStreamPartState.COMPLETED)
        val part = AgentStreamPart("external:text", 1, AgentStreamPartKind.TEXT, AgentStreamPartState.RUNNING)
        val history = listOf(AgentMessage("user", "Question"))
        val live = AgentChatRows(history, listOf(0), true, null, 1)
        val key = live.externalKey(1, part, completePrefix = true)
        assertEquals(tool.id, live.externalKey(0, tool, true))
        assertEquals(part.id, live.externalKey(1, part, completePrefix = false))
        val messages = history + AgentMessage("assistant", "", streamPart = tool) + AgentMessage("assistant", "Answer")
        val summary = PluginHistorySummary("stream", "cli", "Title", 1, 2, "session",
            WorkspaceAgentMode.EDIT, null, messages.size, 35L, PluginHistoryStatus.COMPLETED)
        val window = PluginHistoryWindow(summary, messages, listOf(0L, 16L, 17L), 0L, 35L)
        val saved = AgentChatRows(messages, listOf(1, 2), true, window, null)
        assertEquals(key, saved.keys.last())
        assertEquals(17L, saved.archiveParts[key])
        val readOnly = AgentChatRows(messages, listOf(1, 2), true, window.copy(readOnlyReason = "interrupted"), null)
        assertEquals("message:17:assistant:", readOnly.keys.last())
    }

    @Test fun sameElapsedTimeProducesTheSameFollowDistanceAcrossFrameRates() {
        fun gap(frame: Long): Float {
            var gap = 110f
            repeat((96L / frame).toInt()) { gap -= chatFollowStep(gap, frame) }
            return gap
        }
        assertEquals(gap(16L), gap(8L), .01f)
        assertEquals(gap(16L), gap(12L), .01f)
        assertTrue(chatFollowStep(100f, 55) in 1f..90f)
        assertEquals(.5f, chatFollowStep(.5f, 8), 0f)
        assertEquals(0f, chatFollowStep(0f, 8), 0f)
    }
}
