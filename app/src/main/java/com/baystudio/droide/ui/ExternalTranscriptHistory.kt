package com.baystudio.droide.ui

import androidx.compose.ui.res.stringResource
import com.baystudio.droide.R
import androidx.compose.foundation.layout.*
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.baystudio.droide.core.AgentMessage
import com.baystudio.droide.core.AgentTextPresentation
import com.baystudio.droide.core.PluginHistoryWindow
import com.baystudio.droide.core.PluginTranscriptReader
import java.io.File
import kotlinx.coroutines.CancellationException

// The tail window may start halfway through a saved message. Give the archive its whole
// first message, up to the next known boundary. Subsequent rows keep the existing live UI.
internal fun PluginHistoryWindow.archiveEnd(): Long =
    if (hasEarlier && messages.isNotEmpty()) messageKeys.getOrNull(1) ?: endPart else 0L

internal fun archiveBlockCount(end: Long): Int =
    if (end == 0L) 0 else Math.toIntExact((end - 1) / PluginTranscriptReader.PARTS_PER_BLOCK + 1)

internal fun archiveBlockKey(index: Int) = "external-history:$index"

internal data class ExternalTranscriptBlock(val id: String, val start: Long, val end: Long, val readOnly: Boolean)

/** Workspace-local and bounded, including when switching backends or reopening the panel. */
internal class ExternalTranscriptCache {
    private val blocks = object : LinkedHashMap<ExternalTranscriptBlock, List<AgentMessage>>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<ExternalTranscriptBlock, List<AgentMessage>>?) = size > 4
    }
    operator fun get(block: ExternalTranscriptBlock): List<AgentMessage>? = blocks[block]
    fun put(block: ExternalTranscriptBlock, messages: List<AgentMessage>) { blocks[block] = messages }
    fun clear() = blocks.clear()
}

@Composable
internal fun ArchivedExternalMessages(reader: PluginTranscriptReader, cache: ExternalTranscriptCache,
    block: ExternalTranscriptBlock, ready: Boolean, details: Boolean, workDir: File, spacing: Dp) {
    // Keep the rendered rows while a new turn extends this block at the archive/tail boundary.
    // A background read must never replace the reader's anchor with a shorter loading row.
    var messages by remember(cache, block.id, block.start, block.readOnly) { mutableStateOf(cache[block]) }
    var failed by remember(block) { mutableStateOf(false) }
    var attempt by remember(block) { mutableIntStateOf(0) }
    var lastHeight by rememberSaveable(block.id, block.start, details) { mutableIntStateOf(0) }
    LaunchedEffect(reader, block, ready, attempt) {
        if (!ready) return@LaunchedEffect
        try {
            messages = cache[block] ?: reader.readTranscriptBlock(block.id, block.start, block.end, block.readOnly)
                .also { cache.put(block, it) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        }
    }
    val rows = messages
    when {
        rows != null -> Column(Modifier.fillMaxWidth().onSizeChanged { lastHeight = it.height },
            verticalArrangement = Arrangement.spacedBy(spacing)) {
            rows.forEachIndexed { index, message ->
                if (message.streamPart?.visibleInChat(details) != false) key(index) {
                    AgentTranscriptItem(message, details, workDir, legacyAssistantPresentation = AgentTextPresentation.RESPONSE)
                }
            }
        }
        failed -> Unit
        else -> Box(Modifier.fillMaxWidth().height(if (lastHeight > 0) with(LocalDensity.current) { lastHeight.toDp() } else 64.dp),
            contentAlignment = Alignment.Center) { if (ready) LinearProgressIndicator(Modifier.width(64.dp)) }
    }
    if (failed) TextButton(onClick = { failed = false; attempt++ }) { Text(stringResource(R.string.ui_couldn_t_load_these_messages_retry)) }
}
