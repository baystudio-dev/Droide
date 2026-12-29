package com.baystudio.droide.ui

import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlin.math.roundToInt

internal data class AgentChatConversationKey(val backendId: String, val sessionId: String?)

internal data class AgentChatActivity(
    val messages: Int,
    val parts: Int,
    val textBucket: Int,
    val outputBucket: Int,
    val terminalParts: Int,
    val parallel: Int,
    val external: Int,
    val runId: String?,
    val busy: Boolean,
    val webSourceCount: Int = 0,
) {
    fun addedSince(previous: AgentChatActivity): Int {
        val rows = (messages - previous.messages).coerceAtLeast(0) + (parts - previous.parts).coerceAtLeast(0)
        return rows + if (rows == 0 && this != previous) 1 else 0
    }
}

/** Data only: no Activity, layout, coroutine, or LazyListState is retained by the workspace. */
internal data class AgentChatPosition(
    val anchorKey: String?,
    val index: Int,
    val offset: Int,
    val following: Boolean,
    val unread: Int,
    val activity: AgentChatActivity,
    val showDetails: Boolean,
    val disclosureSpacePx: Int = 0,
    val archivePart: Long? = null,
)

private const val MAX_SETTLE_FRAMES = 30

/** This object belongs to the composition. Only [position] is saved outside it. */
internal class AgentChatViewport(
    val listState: LazyListState,
    val saved: AgentChatPosition?,
    activity: AgentChatActivity,
) {
    var ready by mutableStateOf(false)
    var following by mutableStateOf(saved?.following ?: true)
    var unread by mutableIntStateOf(saved?.unread ?: 0)
    var dragging by mutableStateOf(false)
    var appScrolls by mutableIntStateOf(0)
    private var returnToLatestJob: Job? = null
    var disclosureSpacePx by mutableIntStateOf(saved?.disclosureSpacePx ?: 0)
        private set
    private var disclosurePadding: Pair<Int, Int>? = null
    private var disclosureSettled = true
    private val activeDisclosures = mutableSetOf<Any>()
    var disclosureMotions by mutableIntStateOf(0)
        private set
    var disclosureGeneration by mutableIntStateOf(0)
        private set

    fun measuredDisclosurePadding(base: Int, extra: Int) {
        disclosurePadding = base to extra
    }

    fun disclosureMotion(owner: Any, active: Boolean) {
        if (active) { disclosureSettled = false; activeDisclosures.add(owner) } else activeDisclosures.remove(owner)
        disclosureMotions = activeDisclosures.size
    }
    private class HeldRow(val key: Any, var index: Int, val offset: Int, val following: Boolean)
    private var heldRow by mutableStateOf<HeldRow?>(null)
    val holdsRow get() = heldRow != null
    var lastActivity = saved?.activity ?: activity
    var showDetails = saved?.showDetails ?: false
    var lastHeight = 0
    var lastBottomPadding = 0
    var archiveParts: Map<String, Long> = emptyMap()

    // A wheel or touchpad need not emit a DragInteraction. Yield as soon as the list
    // really moved toward history. Never consume the gesture or intercept code scrolling.
    val readerInput = object : NestedScrollConnection {
        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
            if (ready && source == NestedScrollSource.UserInput && consumed.y > 0f) {
                cancelReturnToLatest()
                following = false
            }
            return Offset.Zero
        }
    }

    fun position(): AgentChatPosition? {
        if (!ready || listState.layoutInfo.visibleItemsInfo.isEmpty()) return null
        val anchor = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == listState.firstVisibleItemIndex }
        val key = anchor?.key as? String
        return AgentChatPosition(key, listState.firstVisibleItemIndex,
            listState.firstVisibleItemScrollOffset, following, unread, lastActivity, showDetails, disclosureSpacePx,
            key?.let(archiveParts::get))
    }

    fun beginDisclosure() {
        if (!ready) return
        cancelReturnToLatest()
        heldRow = null
        following = false
        val info = listState.layoutInfo
        disclosureSettled = false
        disclosureGeneration++
        disclosureSpacePx = (info.viewportEndOffset - info.viewportStartOffset).coerceAtLeast(0)
    }

    /** For a row whose button also changes rows above it: that row, not the first visible one, stays in place. */
    fun beginRowDisclosure(key: Any) {
        val followed = following || heldRow?.following == true
        beginDisclosure()
        if (!ready) return
        val row = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key } ?: return
        heldRow = HeldRow(key, row.index, row.offset, followed)
    }

    fun heldRowIndex(keys: List<String>, archiveBlocks: Int): Int? =
        keys.indexOf(heldRow?.key).takeIf { it >= 0 }?.plus(archiveBlocks)

    /** Runs before every layout of the change, so no frame shows the row displaced. It moves up only to fit its own
     * details above the end of the list. */
    fun pinHeldRow(index: Int? = heldRow?.index) {
        val held = heldRow ?: return
        if (index == null || dragging || listState.isScrollInProgress) { releaseHeldRow(); return }
        held.index = index
        val info = listState.layoutInfo
        val height = info.visibleItemsInfo.firstOrNull { it.key == held.key }?.size ?: 0
        val fitting = (info.viewportEndOffset - (disclosurePadding?.first ?: 0) - height).coerceAtLeast(0)
        listState.requestScrollToItem(index, -minOf(held.offset, fitting))
    }

    /** New output ends a disclosure's motion early, but a size change already under way still finishes. */
    suspend fun awaitSteadyTail() {
        fun bottom() = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.let { it.offset + it.size }
        var before = withFrameNanos { bottom() }
        repeat(MAX_SETTLE_FRAMES) {
            val now = withFrameNanos { bottom() }
            if (now == before) return
            before = now
        }
    }

    /** A reader at the end of the chat did not leave it by opening the details there. */
    fun releaseHeldRow() {
        val held = heldRow ?: return
        heldRow = null
        if (!held.following || dragging || listState.isScrollInProgress) return
        following = true
        unread = 0
    }

    fun releaseDisclosure() { heldRow = null; disclosureSpacePx = 0 }

    // Take one measurement from the outgoing live row. Observing layoutInfo on
    // every scroll here would recompose the Markdown tree on every frame.
    @Composable
    fun previousRowHeight(key: String): Int = remember(this, key) {
        Snapshot.withoutReadObservation {
            listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }?.size ?: 0
        }
    }

    /** Removing the status instantly clamps even a slightly detached reader toward
     * history. Reserve only its visible footprint, including the list's item spacing.
     * A reader keeps that space until they scroll. Followers get a short, one-way exit. */
    @Composable
    fun bottomSpacePx(statusVisible: Boolean, statusKey: String): Int {
        val closing = remember(this, statusVisible, statusKey) {
            val gap = if (statusVisible) 0 else Snapshot.withoutReadObservation {
                val info = listState.layoutInfo
                val status = info.visibleItemsInfo.lastOrNull()
                if (!ready || status?.key != statusKey || disclosureSpacePx > 0) 0
                else (info.viewportEndOffset - info.afterContentPadding - status.offset + info.mainAxisItemSpacing)
                    .coerceIn(0, status.size + info.mainAxisItemSpacing)
            }
            mutableIntStateOf(gap)
        }
        if (closing.intValue > 0) {
            LaunchedEffect(closing, following) {
                if (following) {
                    animate(closing.intValue.toFloat(), 0f, animationSpec = tween(
                        AgentActivityMotion.StatusMillis, easing = LinearOutSlowInEasing
                    )) { value, _ -> closing.intValue = value.roundToInt() }
                } else if (returnToLatestJob == null) {
                    disclosureSpacePx = maxOf(disclosureSpacePx, closing.intValue)
                }
                closing.intValue = 0
            }
        }
        return maxOf(disclosureSpacePx, closing.intValue)
    }

    /** User input releases the reading hold, not the space supporting the current anchor. Removing that space in
     * one step makes LazyColumn clamp the reader by an entire viewport after a collapsed tool card. */
    fun settleDisclosure() {
        if (!ready || disclosureMotions > 0) return
        disclosureSettled = true
        trimDisclosureSpace()
    }

    fun trimDisclosureSpace() {
        if (!ready || !disclosureSettled || disclosureSpacePx == 0 || disclosureMotions > 0) return
        val info = listState.layoutInfo
        val (normalPadding, appliedSpace) = disclosurePadding ?: return
        // Composition can publish new padding before the LazyColumn has measured it.
        // Never derive a base gutter by subtracting a stale/unclamped reservation.
        if (appliedSpace == 0 || info.afterContentPadding != normalPadding + appliedSpace) return
        val tail = info.visibleItemsInfo.lastOrNull() ?: return
        val required = if (tail.index < info.totalItemsCount - 1) 0 else {
            (info.viewportEndOffset.toLong() - tail.offset - tail.size - normalPadding)
                .coerceIn(0L, minOf(disclosureSpacePx, appliedSpace).toLong()).toInt()
        }
        disclosureSpacePx = required
    }

    suspend fun latest() {
        releaseDisclosure()
        appScrolls++
        try {
            listState.scrollToChatTail()
            following = true
            unread = 0
        } finally { appScrolls-- }
    }

    suspend fun returnToLatest() {
        if (!ready || dragging || returnToLatestJob != null) return
        coroutineScope {
            val owner = currentCoroutineContext().job
            returnToLatestJob = owner
            following = false
            appScrolls++
            try {
                val hadDisclosureSpace = disclosureSpacePx > 0
                releaseDisclosure()
                if (hadDisclosureSpace) withFrameNanos { }
                listState.scrollToChatTail(animate = true)
                currentCoroutineContext().ensureActive()
                if (!dragging) {
                    following = true
                    unread = 0
                }
            } finally {
                if (returnToLatestJob === owner) returnToLatestJob = null
                appScrolls--
            }
        }
    }

    fun cancelReturnToLatest() {
        returnToLatestJob?.cancel()
    }

    /** Automatic resize/output following does not jump a visible final row back to its start. */
    suspend fun followLatest(smoothReply: Boolean = false) {
        if (!ready || !following || dragging || listState.isScrollInProgress || !listState.canScrollForward) return
        appScrolls++
        try {
            // Layout observations can arrive before the current measurement finishes.
            val measuredAt = withFrameMillis { it }
            if (!following || dragging || listState.isScrollInProgress || !listState.canScrollForward) return
            // The last tokens may arrive in the same frame the status disappears.
            // Chasing its temporary clearance would scroll down and then back up.
            // The measured padding change wakes the observer again at the real end.
            if ((disclosurePadding?.second ?: 0) > 0) return
            val info = listState.layoutInfo
            val tail = info.visibleItemsInfo.lastOrNull()
            val adjustment = agentChatTailAdjustment(following, dragging, info.totalItemsCount,
                tail?.index, tail?.offset ?: 0, tail?.size ?: 0, info.afterContentPadding, info.viewportEndOffset)
            // MutatorMutex can cancel the job that owns a scroll. Give each correction
            // its own lifetime so an interrupt cannot retire the layout observer.
            coroutineScope {
                if (adjustment.jumpToLast) {
                    listState.scrollToChatTail()
                } else if (adjustment.scrollByPixels > 0) {
                    if (smoothReply) {
                        listState.followChatReplyGrowth(measuredAt) {
                            following && !dragging && (disclosurePadding?.second ?: 0) == 0
                        }
                    } else listState.scrollBy(adjustment.scrollByPixels.toFloat())
                }
            }
            if (following && !dragging) unread = 0
        } catch (cancelled: CancellationException) {
            // User input may cancel a scroll mutation without cancelling this observer's owner.
            // Do not lose future resize/output observations, or swallow disposal cancellation.
            currentCoroutineContext().ensureActive()
        } finally { appScrolls-- }
    }
}

private data class ChatViewportObservation(
    val index: Int, val offset: Int, val forward: Boolean, val height: Int, val bottomPadding: Int, val count: Int,
    val scrolling: Boolean, val appScrolls: Int, val ready: Boolean, val unread: Int, val following: Boolean,
    val anchor: Any?, val anchorHeight: Int, val activity: AgentChatActivity,
)

private data class ChatViewportUpdate(val activity: AgentChatActivity, val height: Int, val bottomPadding: Int,
    val count: Int, val ready: Boolean, val behind: Boolean, val lastKey: Any?, val lastBottom: Long)

private fun restoredChatIndex(saved: AgentChatPosition, keys: List<String>, archiveBlocks: Int): Int {
    val key = saved.anchorKey
    if (archiveBlocks > 0 && key != null && key.startsWith("external-history:")) {
        key.substringAfter(':').toIntOrNull()?.takeIf { it in 0 until archiveBlocks }?.let { return it }
    }
    val index = key?.let(keys::indexOf) ?: -1
    if (index >= 0) return archiveBlocks + index
    if (archiveBlocks > 0 && key != null) {
        val part = saved.archivePart ?: key.takeIf { it.startsWith("message:") }
            ?.substringAfter(':')?.substringBefore(':')?.toLongOrNull()
        if (part != null && part >= 0) {
            val block = part / com.baystudio.droide.core.PluginTranscriptReader.PARTS_PER_BLOCK
            if (block < archiveBlocks) return block.toInt()
        }
    }
    return saved.index.coerceIn(0, (archiveBlocks + keys.size - 1).coerceAtLeast(0))
}

@Composable
internal fun rememberAgentChatViewport(
    owner: AgentWorkspaceUiState,
    conversation: AgentChatConversationKey,
    saved: AgentChatPosition?,
    restoreKeys: () -> List<String>,
    activity: AgentChatActivity,
    showDetails: Boolean,
    archiveBlocks: Int = 0,
    archiveParts: Map<String, Long> = emptyMap(),
): AgentChatViewport {
    val viewport = remember(owner, conversation) {
        val index = if (saved == null) archiveBlocks else restoredChatIndex(saved, restoreKeys(), archiveBlocks)
        AgentChatViewport(LazyListState(index, saved?.offset ?: 0), saved, activity)
    }
    val currentDetails by rememberUpdatedState(showDetails)
    val currentActivity by rememberUpdatedState(activity)
    // Resolve this here: equal references to a local function can hide a newer row list from the effect.
    val heldIndex = if (viewport.holdsRow) viewport.heldRowIndex(restoreKeys(), archiveBlocks) else null
    SideEffect {
        viewport.archiveParts = archiveParts
        viewport.pinHeldRow(heldIndex)
    }
    DisposableEffect(owner, conversation, viewport) {
        onDispose {
            viewport.cancelReturnToLatest()
            viewport.showDetails = currentDetails
            viewport.position()?.let { owner.saveChatPosition(conversation, it) }
        }
    }
    val pendingKeys = if (viewport.ready) null else restoreKeys()
    LaunchedEffect(viewport, pendingKeys, if (viewport.ready) 0 else archiveBlocks) {
        val keys = pendingKeys ?: return@LaunchedEffect
        // An existing session may publish its messages after its ID. Do not overwrite its anchor
        // with a temporary welcome row while restore is still preparing the real transcript.
        if (saved?.anchorKey != null && saved.anchorKey != "welcome" && archiveBlocks == 0 && keys == listOf("welcome")) return@LaunchedEffect
        snapshotFlow { viewport.listState.layoutInfo.totalItemsCount }.first { it == archiveBlocks + keys.size }
        viewport.appScrolls++
        try {
            withFrameNanos { }
            if (saved != null) {
                val index = restoredChatIndex(saved, keys, archiveBlocks)
                viewport.listState.scrollToItem(index, saved.offset)
                // Restore the exact reading anchor, even if new output arrived while hidden.
                viewport.following = saved.following && !viewport.listState.canScrollForward
                viewport.unread = (saved.unread + activity.addedSince(saved.activity)).coerceAtMost(10_000)
            } else viewport.latest()
            viewport.lastActivity = activity
            viewport.lastHeight = viewport.listState.layoutInfo.viewportEndOffset - viewport.listState.layoutInfo.viewportStartOffset
            viewport.lastBottomPadding = viewport.listState.layoutInfo.afterContentPadding
            viewport.ready = true
        } finally { viewport.appScrolls-- }
    }
    LaunchedEffect(viewport) {
        viewport.listState.interactionSource.interactions.collect { interaction ->
            when (interaction) {
                is DragInteraction.Start -> {
                    viewport.cancelReturnToLatest()
                    viewport.dragging = true
                    viewport.following = false
                    viewport.trimDisclosureSpace()
                }
                is DragInteraction.Stop, is DragInteraction.Cancel -> {
                    viewport.dragging = false
                    viewport.following = viewport.disclosureSpacePx == 0 && !viewport.listState.canScrollForward
                    if (viewport.following) viewport.unread = 0
                }
            }
        }
    }
    // Retire only surplus clearance after the disclosure transition settles. Keep the
    // remaining space supporting the reader, including across touch-down and cancellation.
    LaunchedEffect(viewport, viewport.ready, viewport.disclosureGeneration, viewport.disclosureMotions) {
        if (viewport.disclosureMotions == 0) {
            withFrameNanos { }
            withFrameNanos { }
            viewport.awaitSteadyTail()
            viewport.releaseHeldRow()
            viewport.settleDisclosure()
        }
    }
    LaunchedEffect(viewport, viewport.holdsRow) {
        while (viewport.holdsRow) withFrameNanos { viewport.pinHeldRow() }
    }
    LaunchedEffect(owner, conversation, viewport) {
        var previous: ChatViewportObservation? = null
        snapshotFlow {
            val list = viewport.listState
            val anchor = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == list.firstVisibleItemIndex }
            ChatViewportObservation(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset,
                list.canScrollForward, list.layoutInfo.viewportEndOffset - list.layoutInfo.viewportStartOffset,
                list.layoutInfo.afterContentPadding, list.layoutInfo.totalItemsCount, list.isScrollInProgress, viewport.appScrolls,
                viewport.ready, viewport.unread, viewport.following, anchor?.key, anchor?.size ?: 0, currentActivity)
        }.collect { now ->
            val old = previous
            if (now.ready && now.appScrolls == 0) viewport.trimDisclosureSpace()
            // Accessibility jumps and very short scrolls can start and finish between
            // snapshots. A remeasured answer or replaced status is not such a gesture.
            val moved = old != null && old.appScrolls == 0 && old.ready &&
                (old.index != now.index || old.offset != now.offset) &&
                old.height == now.height && old.bottomPadding == now.bottomPadding && old.count == now.count &&
                old.activity == now.activity && (old.index != now.index ||
                    (old.anchor == now.anchor && old.anchorHeight == now.anchorHeight))
            val userScrollEnded = old?.scrolling == true && !now.scrolling && old.appScrolls == 0
            if (now.ready && now.appScrolls == 0 && !viewport.dragging && viewport.disclosureSpacePx == 0 &&
                (userScrollEnded || moved || now.scrolling)) {
                // canScrollForward can still describe the old layout during scrollToItem.
                // Hold following during movement, then use the settled geometry when it ends.
                viewport.following = if (now.scrolling) false else !now.forward
            }
            if (now.ready && !now.forward && !viewport.dragging) viewport.unread = 0
            viewport.showDetails = currentDetails
            viewport.position()?.let { owner.saveChatPosition(conversation, it) }
            previous = now
        }
    }
    // Observe measurements outside composition. IME pixels do not restart this effect or make
    // the entire AgentPane recompose just to request another scroll to the same final row.
    LaunchedEffect(viewport) {
        var previous: ChatViewportUpdate? = null
        snapshotFlow {
            val list = viewport.listState
            val info = list.layoutInfo
            // A saved reply no longer has a streaming content type. Its final measurement
            // can also arrive after the busy flag and the last activity event.
            val behind = viewport.following && !viewport.dragging && !list.isScrollInProgress && list.canScrollForward
            val last = if (behind) info.visibleItemsInfo.lastOrNull() else null
            ChatViewportUpdate(currentActivity, info.viewportEndOffset - info.viewportStartOffset,
                info.afterContentPadding, info.totalItemsCount, viewport.ready, behind, last?.key,
                if (last == null) 0L else last.offset.toLong() + last.size)
        }.collect { update ->
            val old = previous
            previous = update
            if (!update.ready) return@collect
            val changed = update.activity != viewport.lastActivity
            val resized = update.height != viewport.lastHeight || update.bottomPadding > viewport.lastBottomPadding
            val added = update.activity.addedSince(viewport.lastActivity)
            viewport.lastActivity = update.activity
            viewport.lastHeight = update.height
            viewport.lastBottomPadding = update.bottomPadding
            if (update.behind && update.lastKey != null) {
                viewport.followLatest(smoothReply = !resized && old?.ready == true)
            }
            // A drag may have interrupted following while the scroll mutation suspended.
            if (changed && (!viewport.following || viewport.dragging)) {
                viewport.unread = (viewport.unread + added).coerceAtMost(10_000)
            }
        }
    }
    return viewport
}
