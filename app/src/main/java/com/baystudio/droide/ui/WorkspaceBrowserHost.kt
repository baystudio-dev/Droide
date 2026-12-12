package com.baystudio.droide.ui

import androidx.compose.ui.res.stringResource
import com.baystudio.droide.R
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlin.math.roundToInt
import com.baystudio.droide.core.AgentBrowserController

internal data class WorkspaceBrowserGeometry(val viewport: Rect, val visible: Rect) {
    val hasVisibleArea: Boolean get() = visible.width > 0f && visible.height > 0f
    val fullyVisible: Boolean get() = visible.left <= viewport.left + 1f && visible.top <= viewport.top + 1f &&
        visible.right >= viewport.right - 1f && visible.bottom >= viewport.bottom - 1f
}

private fun Rect.hasFiniteCoordinates(): Boolean = left.isFinite() && top.isFinite() && right.isFinite() && bottom.isFinite()

/** Geometry reporters never own the native browser, even while the workspace changes layout. */
@Stable
internal class WorkspaceBrowserPlacement {
    private data class SlotBounds(val owner: Any, val geometry: WorkspaceBrowserGeometry? = null)
    private val slots = mutableStateMapOf<WorkspaceBrowserSlot, SlotBounds>()
    private var selectedSlot: WorkspaceBrowserSlot? = null
    var rootBounds by mutableStateOf(Rect.Zero)
        private set
    var lastGeometry by mutableStateOf<WorkspaceBrowserGeometry?>(null)
        private set

    fun updateRoot(bounds: Rect) { if (bounds.hasFiniteCoordinates() && rootBounds != bounds) rootBounds = bounds }

    fun claim(slot: WorkspaceBrowserSlot, owner: Any) {
        if (slots[slot]?.owner !== owner) slots[slot] = SlotBounds(owner)
    }

    fun select(slot: WorkspaceBrowserSlot?) {
        selectedSlot = slot
        slot?.let { slots[it]?.geometry }?.let(::retainViewport)
    }

    fun update(slot: WorkspaceBrowserSlot, owner: Any, viewport: Rect, visible: Rect = viewport) {
        if (slots[slot]?.owner !== owner) return
        if (!viewport.hasFiniteCoordinates() || !visible.hasFiniteCoordinates() || viewport.width <= 0f || viewport.height <= 0f ||
            !viewport.width.isFinite() || !viewport.height.isFinite() || visible.width < 0f || visible.height < 0f) {
            slots[slot] = SlotBounds(owner)
            return
        }
        val geometry = WorkspaceBrowserGeometry(viewport, visible)
        val next = SlotBounds(owner, geometry)
        if (slots[slot] != next) slots[slot] = next
        if (slot == selectedSlot) retainViewport(geometry)
    }

    private fun retainViewport(geometry: WorkspaceBrowserGeometry) {
        // Clipping an existing pane must not turn the retained renderer into a tiny viewport.
        val retained = geometry.copy(visible = geometry.viewport)
        if (lastGeometry != retained) lastGeometry = retained
    }

    fun release(slot: WorkspaceBrowserSlot, owner: Any) {
        if (slots[slot]?.owner === owner) slots.remove(slot)
    }

    fun geometry(slot: WorkspaceBrowserSlot?): WorkspaceBrowserGeometry? = slot?.let { slots[it]?.geometry }
    fun bounds(slot: WorkspaceBrowserSlot?): Rect? = geometry(slot)?.visible?.takeIf { it.width > 0f && it.height > 0f }
}

@Composable
internal fun WorkspaceBrowserPlaceholder(placement: WorkspaceBrowserPlacement, slot: WorkspaceBrowserSlot) {
    val owner = remember(placement, slot) { Any() }
    DisposableEffect(placement, slot, owner) {
        placement.claim(slot, owner)
        onDispose { placement.release(slot, owner) }
    }
    Box(Modifier.fillMaxSize().testTag("browser-slot-${slot.name.lowercase()}")
        .onGloballyPositioned {
            placement.update(slot, owner, Rect(it.positionInRoot(), Size(it.size.width.toFloat(), it.size.height.toFloat())), it.boundsInRoot())
        })
}

/** One stable call site owns one native view. Hidden retention keeps the last nonzero viewport. */
@Composable
internal fun BoxScope.WorkspaceBrowserHost(
    placement: WorkspaceBrowserPlacement,
    selectedSlot: WorkspaceBrowserSlot?,
    keepActive: Boolean,
    stopping: Boolean,
    selectedTab: Boolean = true,
    browser: @Composable (presented: Boolean, captureReady: Boolean) -> Unit,
) {
    SideEffect { placement.select(selectedSlot) }
    val current by remember(placement, selectedSlot) { derivedStateOf { placement.geometry(selectedSlot) } }
    val geometry by remember(placement, selectedSlot) {
        derivedStateOf { current?.takeIf { it.hasVisibleArea } ?: placement.lastGeometry }
    }
    val mounted by remember(placement, selectedSlot, keepActive, stopping) {
        derivedStateOf {
            geometry != null && (keepActive || stopping || (selectedSlot != null && current?.hasVisibleArea != false))
        }
    }
    if (!mounted) return
    val presented by remember(placement, selectedSlot, selectedTab) {
        derivedStateOf { selectedTab && current?.hasVisibleArea == true }
    }
    val captureReady by remember(placement, selectedSlot, selectedTab) {
        derivedStateOf { presented && current?.fullyVisible == true }
    }
    var modifier = Modifier
        .align(AbsoluteAlignment.TopLeft)
        .absoluteOffset {
            val bounds = geometry?.visible ?: return@absoluteOffset IntOffset.Zero
            val root = placement.rootBounds
            IntOffset((bounds.left - root.left).roundToInt(), (bounds.top - root.top).roundToInt())
        }
        .browserBoundsSize { geometry?.visible }
        .clipToBounds()
        .zIndex(if (presented) 1f else -1f)
        .graphicsLayer { alpha = if (presented) 1f else 0f }
        .testTag("workspace-browser-host")
    if (!presented) modifier = modifier.clearAndSetSemantics {}.pointerInput(Unit) {
        // The hidden native view is INVISIBLE as well. Consume before any hidden toolbar
        // child so a click through empty workspace space cannot activate browser controls.
        awaitPointerEventScope {
            while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
        }
    }
    Box(modifier) {
        Box(Modifier.wrapContentSize(AbsoluteAlignment.TopLeft, unbounded = true)
            .absoluteOffset {
                val frame = geometry ?: return@absoluteOffset IntOffset.Zero
                IntOffset((frame.viewport.left - frame.visible.left).roundToInt(), (frame.viewport.top - frame.visible.top).roundToInt())
            }
            .browserBoundsSize { geometry?.viewport }) {
            browser(presented, captureReady)
        }
    }
}

private fun Modifier.browserBoundsSize(bounds: () -> Rect?): Modifier = layout { measurable, _ ->
    val rect = bounds() ?: Rect.Zero
    val child = measurable.measure(Constraints.fixed(rect.width.roundToInt(), rect.height.roundToInt()))
    layout(child.width, child.height) { child.place(0, 0) }
}

@Composable
internal fun BoxScope.WorkspaceBrowserTabHosts(
    placement: WorkspaceBrowserPlacement,
    slot: WorkspaceBrowserSlot?,
    user: AgentBrowserController,
    agent: AgentBrowserController,
    viewingAgent: Boolean,
    chatVisible: Boolean,
    userTabShared: Boolean,
    content: @Composable (AgentBrowserController, Boolean, Boolean, Boolean) -> Unit,
) {
    val panes = remember(user, agent) { listOf(user, agent).distinct() }
    for (pane in panes) key(pane) {
        val personal = pane === user
        val selected = if (personal) !viewingAgent else viewingAgent
        val state by pane.retention.collectAsState()
        if (selected || state.attached || state.stopping) {
            val retainPage = state.attached && (!selected || chatVisible || (personal && userTabShared))
            WorkspaceBrowserHost(placement, slot, state.keepActive || retainPage, state.stopping, selected) { presented, ready ->
                content(pane, presented, ready, selected && slot != null)
            }
        }
    }
}

@Composable
internal fun BrowserRetentionNotice(attached: Boolean, dialogPending: Boolean, onOpenBrowser: () -> Unit) {
    Surface(color = DroideColors.Surface) {
        WorkspaceNotice("browser.retention", when {
            dialogPending -> "Browser needs a response"
            attached -> "Browser kept active · uses RAM"
            else -> "Keep active is on · browser not loaded"
        }, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, actions = {
            TextButton(onClick = onOpenBrowser, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.ui_view_browser)) }
        })
    }
}
