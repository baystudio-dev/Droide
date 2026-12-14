package com.baystudio.droide.ui

import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.baystudio.droide.DroideApplication
import com.baystudio.droide.core.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29, 35], application = DroideApplication::class, qualifiers = "w360dp-h640dp",
    instrumentedPackages = ["androidx.compose.foundation.lazy.layout"])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AgentChatCompletionTest {
    @get:Rule val compose = createComposeRule()
    private val app get() = RuntimeEnvironment.getApplication() as DroideApplication
    private val ui by lazy { AgentWorkspaceUiState(app.workspaceHost.runtimeScope, app) }
    private lateinit var viewport: AgentChatViewport
    private lateinit var scope: CoroutineScope
    private var busy by mutableStateOf(true)
    private var status by mutableStateOf(true)
    private var replyHeight by mutableStateOf(1200.dp)
    private var extra by mutableIntStateOf(0)
    private var phase by mutableStateOf("live")
    private var dropped by mutableIntStateOf(0)
    private val list get() = viewport.listState

    @Before fun openSession() {
        ApplicationWorkAdmission.initialize(app)
        ApplicationWorkAdmission.reopenFromUser()
    }

    @After fun closeSession() { ui.close(); app.workspaceHost.close() }

    private fun mount(backend: String) {
        val external = backend == "acp"
        val history = List(30) { AgentMessage("user", "Instruction $it") }
        val live = AgentStreamPart("text:1", 1, AgentStreamPartKind.TEXT, AgentStreamPartState.RUNNING,
            text = "Answer", presentationId = "public:1")
        val reply = AgentMessage("assistant", live.text, presentationId = if (external) "" else live.presentationId)

        compose.setContent { DroideTheme {
            scope = rememberCoroutineScope()
            val conversation = AgentChatConversationKey(backend, "stream")
            val streaming = phase == "live"
            val saved = phase == "saved"
            val loading = phase == "loading"
            val showStatus = status
            val leadingItems = history.size - dropped + extra
            val prior = history.drop(dropped)
            val messages = if (streaming) prior else prior + reply
            val window = if (external) {
                val stored = if (saved) messages else prior
                val end = (stored.size + dropped).toLong()
                val info = PluginHistorySummary("stream", backend, "History", 1, 2, null,
                    WorkspaceAgentMode.EDIT, null, end.toInt(), end, PluginHistoryStatus.COMPLETED)
                PluginHistoryWindow(info, stored, (dropped.toLong() until end).toList(), dropped.toLong(), end)
            } else null
            val rows = AgentChatRows(messages, messages.indices.toList(), external, window, 1L)
            val replyKey = when {
                !streaming -> rows.keys.last()
                external -> rows.externalKey(0, live, true)
                else -> rows.nativeKey(1L, live)
            }
            val keys = rows.keys.take(prior.size) + List(extra) { "tool:$it" } + replyKey +
                listOfNotNull("status".takeIf { showStatus })
            viewport = rememberAgentChatViewport(ui, conversation, null, { keys },
                AgentChatActivity(30, if (busy) 1 else 0, 0, 0, 0, 0, 0, "run", busy), false,
                archiveParts = rows.archiveParts)
            val gap = viewport.bottomSpacePx(showStatus, "status")
            val density = LocalDensity.current
            SideEffect { viewport.measuredDisclosurePadding(with(density) { 18.dp.roundToPx() }, gap) }
            LazyColumn(Modifier.size(340.dp, 340.dp).nestedScroll(viewport.readerInput).testTag("chat"), state = list,
                contentPadding = PaddingValues(top = 8.dp, bottom = 18.dp + with(density) { gap.toDp() }),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(leadingItems, key = { keys[it] }) { Box(Modifier.fillMaxWidth().height(48.dp)) }
                if (loading) item(key = replyKey) {
                    AgentArchiveLoading(viewport.previousRowHeight(replyKey))
                } else item(key = replyKey, contentType = if (streaming) AgentStreamPartKind.TEXT else null) {
                    Box(Modifier.fillMaxWidth().height(replyHeight))
                }
                if (showStatus) item(key = "status") { Box(Modifier.fillMaxWidth().height(64.dp)) }
            }
        } }
        compose.waitUntil(5_000) { compose.waitForIdle(); ::viewport.isInitialized && viewport.ready }
        tail()
    }

    private fun tail() {
        compose.waitForIdle()
        assertFalse("End out of view at ${viewport.position()}", list.canScrollForward)
        assertTrue(viewport.following)
        assertEquals(0, viewport.appScrolls)
    }

    private fun complete() {
        compose.runOnIdle { busy = false; status = false; phase = "saved" }
        compose.waitForIdle()
    }

    @Test fun nativeCompletionThenLateLayout() {
        mount("droide")
        complete()
        tail()
        compose.runOnIdle { replyHeight += 240.dp }
        tail()
    }

    @Test fun externalPendingToHistoryWhileStatusStillVisible() {
        mount("acp")
        compose.runOnIdle { phase = "pending" }
        compose.waitForIdle()
        compose.runOnIdle { phase = "saved"; replyHeight += 32.dp }
        tail()
        complete()
        tail()
    }

    @Test fun aSmallScrollHoldsThroughCompletionAndReflow() {
        mount("acp")
        compose.runOnIdle { scope.launch { list.scrollBy(-14f) } }
        compose.waitForIdle()
        val before = list.firstVisibleItemScrollOffset
        assertFalse(viewport.following)
        compose.runOnIdle { replyHeight += 140.dp }
        complete()
        compose.runOnIdle { replyHeight += 120.dp }
        compose.waitForIdle()
        assertFalse(viewport.following)
        assertEquals(before, list.firstVisibleItemScrollOffset)
    }

    @Test fun disappearingStatusDoesNotPullASlightlyDetachedReaderUp() {
        mount("droide")
        compose.runOnIdle { scope.launch { list.scrollBy(-14f) } }
        compose.waitForIdle()
        val before = viewport.position()!!
        assertFalse(before.following)
        complete()
        assertEquals(before.offset, list.firstVisibleItemScrollOffset)
        assertFalse(viewport.following)
        compose.runOnIdle { scope.launch { viewport.returnToLatest() } }
        tail()
        assertEquals(0, viewport.disclosureSpacePx)
    }

    @Test fun statusLeavesInOneDirectionAndReleasesItsWholeFootprint() = checkStatusExit(0)

    @Test fun finalLinesAndDisappearingStatusDoNotMoveInOppositeDirections() = checkStatusExit(36)

    private fun checkStatusExit(extraLinesDp: Int) {
        mount("acp")
        val initial = list.firstVisibleItemScrollOffset
        compose.mainClock.autoAdvance = false
        compose.runOnIdle { phase = "saved"; status = false; busy = false; replyHeight += extraLinesDp.dp }
        val offsets = (1..16).map {
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
            list.firstVisibleItemScrollOffset
        }
        assertEquals(initial, offsets.first())
        assertTrue("No intermediate positions in $offsets", offsets.distinct().size > 3)
        assertTrue("Reversed direction in $offsets", offsets.zipWithNext().all { (a, b) -> a >= b })
        assertEquals(0, viewport.disclosureSpacePx)
        tail()
    }

    @Test fun aSmallTouchAfterCompletionKeepsItsPlaceThroughLaterLayout() {
        mount("droide")
        complete()
        val start = list.firstVisibleItemScrollOffset
        compose.onNodeWithTag("chat").performTouchInput {
            down(center)
            moveBy(Offset(0f, 38f), delayMillis = 120)
            advanceEventTime(250)
            up()
        }
        compose.waitForIdle()
        val after = list.firstVisibleItemScrollOffset
        assertTrue("Unexpected displacement ${start - after}", (start - after) in 1..40)
        assertFalse(viewport.following)
        compose.runOnIdle { replyHeight += 60.dp }
        compose.waitForIdle()
        assertEquals(after, list.firstVisibleItemScrollOffset)
    }

    @Test fun cancellingAutomaticScrollDoesNotBreakFutureFollowing() {
        mount("droide")
        compose.mainClock.autoAdvance = false
        compose.runOnIdle { replyHeight += 56.dp }
        repeat(4) { compose.mainClock.advanceTimeByFrame(); compose.waitForIdle() }
        assertTrue("Expected an active follow at ${viewport.position()}", list.isScrollInProgress)
        compose.onNodeWithTag("chat").performTouchInput {
            down(center)
            moveBy(Offset(0f, 65f), delayMillis = 60)
        }
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        compose.onNodeWithTag("chat").performTouchInput { advanceEventTime(220); up() }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertFalse(viewport.following)
        compose.runOnIdle { scope.launch { viewport.returnToLatest() } }
        tail()
        compose.runOnIdle { replyHeight += 64.dp }
        tail()
    }

    @Test fun returningToAJustOffscreenStatusNeverStartsAboveTheReader() {
        mount("acp")
        val distance = with(compose.density) { 110.dp.toPx() }
        compose.runOnIdle { scope.launch { list.scrollBy(-distance) } }
        compose.waitForIdle()
        assertNotEquals("status", list.layoutInfo.visibleItemsInfo.last().key)
        val start = list.firstVisibleItemScrollOffset
        compose.mainClock.autoAdvance = false
        compose.runOnIdle { scope.launch { viewport.returnToLatest() } }
        val offsets = (1..18).map {
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
            list.firstVisibleItemScrollOffset
        }
        assertTrue("Moved backward in $offsets", offsets.all { it >= start })
        assertTrue("No animation in $offsets", offsets.distinct().size > 3)
        assertTrue(offsets.zipWithNext().all { (a, b) -> a <= b })
        tail()
    }

    @Test fun removingLiveToolsAboveReadingAnchor() {
        extra = 4
        mount("droide")
        compose.runOnIdle { scope.launch { list.scrollBy(-256f) } }
        compose.waitForIdle()
        val before = list.firstVisibleItemScrollOffset
        assertFalse(viewport.following)
        compose.runOnIdle { extra = 0; busy = false; status = false; phase = "saved" }
        compose.waitForIdle()
        assertFalse(viewport.following)
        assertEquals(before, list.firstVisibleItemScrollOffset)
    }

    @Test fun externalReplyKeepsTheSameLineAsTheSavedWindowSlides() {
        mount("acp")
        compose.runOnIdle { scope.launch { list.scrollBy(-160f) } }
        compose.waitForIdle()
        val before = viewport.position()!!
        compose.runOnIdle { phase = "pending" }
        compose.waitForIdle()
        compose.runOnIdle { dropped = 4; phase = "saved"; busy = false; status = false }
        compose.waitForIdle()
        val after = viewport.position()!!
        assertFalse(after.following)
        assertEquals(before.anchorKey, after.anchorKey)
        assertEquals(before.offset, after.offset)
        assertEquals(30L, after.archivePart)
    }

    @Test fun delayedTallAnswerWhileFollowing() {
        mount("droide")
        compose.runOnIdle { replyHeight = 48.dp; busy = false; status = false; phase = "saved" }
        compose.waitForIdle()
        compose.runOnIdle { replyHeight = 1060.dp }
        tail()
    }

    @Test fun loadingTheArchiveDoesNotCollapseTheRowAroundTheReader() {
        mount("droide")
        compose.runOnIdle { scope.launch { list.scrollBy(-230f) } }
        compose.waitForIdle()
        val before = viewport.position()!!
        compose.runOnIdle { phase = "loading" }
        compose.waitForIdle()
        assertEquals(before.anchorKey, viewport.position()!!.anchorKey)
        assertEquals(before.offset, list.firstVisibleItemScrollOffset)
        complete()
        assertFalse(viewport.following)
        assertEquals(before.offset, list.firstVisibleItemScrollOffset)
    }
}
