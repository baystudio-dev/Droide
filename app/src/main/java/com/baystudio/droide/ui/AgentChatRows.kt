package com.baystudio.droide.ui

import com.baystudio.droide.core.AgentMessage
import com.baystudio.droide.core.AgentStreamPart
import com.baystudio.droide.core.AgentStreamPartKind
import com.baystudio.droide.core.AgentStreamState
import com.baystudio.droide.core.AgentTextPresentation
import com.baystudio.droide.core.PluginHistoryWindow

// The service resets the stream (including baseMessageCount) before clearing busy.
// That transient IDLE snapshot must show history, never a zero-length frozen prefix.
internal fun AgentStreamState.chatBaseCount(busy: Boolean, messageCount: Int): Int? =
    baseMessageCount.takeIf { busy && status != AgentStreamState.Status.IDLE && it in 0..messageCount }

// The service names a finished reply an answer once nothing continues it, possibly before it leaves the bridge below.
private val FINISHED_REPLY = setOf(AgentTextPresentation.RESPONSE, AgentTextPresentation.ANSWER)

/**
 * Keep a reply's lazy-list anchor through live, pending and saved projections.
 * Native replies carry a presentation ID. ACP stores text as a logical message,
 * which may span several SQLite parts. Keep the physical part for archive restore.
 */
internal class AgentChatRows(
    messages: List<AgentMessage>,
    visibleIndices: List<Int>,
    external: Boolean,
    window: PluginHistoryWindow?,
    runId: Long?,
) {
    private val nativeReplies = hashSetOf<String>()
    private val archiveByKey = mutableMapOf<String, Long>()
    val archiveParts: Map<String, Long> get() = archiveByKey
    private val firstLogical = when {
        !external -> null
        window == null -> 0L
        window.hasLater || window.readOnlyReason != null -> null
        else -> (window.summary.messageCount.toLong() - window.messages.size).takeIf { it >= 0 }
    }
    private val nextLogical = firstLogical?.plus(messages.size)

    val keys = visibleIndices.map { index ->
        val message = messages[index]
        val saved = window?.messageKeys?.getOrNull(index)
        when {
            !external && message.role == "assistant" && message.streamPart == null &&
                message.presentationId.isNotBlank() && nativeReplies.add(message.presentationId) ->
                "reply:${message.presentationId}"
            firstLogical != null && message.role == "assistant" && message.streamPart == null ->
                "acp-reply:${firstLogical + index}".also { if (saved != null) archiveByKey[it] = saved }
            else -> {
                val identity = if (window != null && saved == null) "pending:$runId:$index" else (saved ?: index).toString()
                "message:$identity:${message.role}:${message.streamPart?.id.orEmpty()}"
            }
        }
    }

    fun nativeKey(runId: Long, part: AgentStreamPart): String =
        if (part.kind == AgentStreamPartKind.TEXT && part.presentationId.isNotBlank() &&
            part.presentationId !in nativeReplies) "reply:${part.presentationId}"
        else agentActivityItemKey(runId, part.id)

    // A source-backed turn can retire the live part while the saved message is
    // still outside the frozen prefix. Bridge that interval with the same anchor.
    fun pendingArchiveKey(messages: List<AgentMessage>, baseCount: Int?, parts: List<AgentStreamPart>): String? {
        if (baseCount == null || baseCount >= messages.size) return null
        val last = messages.last()
        if (last.publicContent?.complete != true || last.role != "assistant" ||
            last.textPresentation !in FINISHED_REPLY || last.presentationId.isBlank() ||
            last.presentationId in nativeReplies || parts.any { it.presentationId == last.presentationId }) return null
        return "reply:${last.presentationId}"
    }

    fun externalKey(index: Int, part: AgentStreamPart, completePrefix: Boolean): String =
        if (part.kind == AgentStreamPartKind.TEXT && nextLogical != null && completePrefix)
            "acp-reply:${nextLogical + index}"
        else part.id
}
