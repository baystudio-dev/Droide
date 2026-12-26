package com.baystudio.droide.ui

import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.baystudio.droide.core.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29, 35], application = Application::class, qualifiers = "w360dp-h640dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AgentReplyStreamingTest {
    private var scale by mutableStateOf(1f)
    @get:Rule val compose = createComposeRule(effectContext = object : MotionDurationScale {
        override val scaleFactor get() = scale
    })

    private val lead = "Mulai"
    private val burst = " langkah demi langkah sampai selesai.".repeat(6)
    private fun visible(): String = compose.onNodeWithText(lead, substring = true)
        .fetchSemanticsNode().config[SemanticsProperties.Text].single().text

    private fun frames(count: Int) = repeat(count) {
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
    }

    private fun exerciseStream(append: (String) -> AgentStreamPart, end: AgentStreamPartState) {
        var part by mutableStateOf(append(lead))
        compose.mainClock.autoAdvance = false
        compose.setContent { DroideTheme { Column(Modifier.width(360.dp)) {
            AgentPublicTextInteractionHost("stream-test") { AgentStreamPartItem(part, showDetails = false) }
        } } }
        frames(3)
        assertEquals(lead, visible())
        compose.runOnIdle { part = append(burst) }
        val samples = (1..5).map { frames(1); visible() }
        assertTrue("Expected progressive prefixes, saw ${samples.map { it.length }} of ${part.text.length}",
            samples.distinct().count { it.length in (lead.length + 1) until part.text.length } >= 2 &&
                samples.all(part.text::startsWith) && samples.zipWithNext().all { (a, b) -> b.startsWith(a) })

        compose.onNodeWithContentDescription("Copy response").performClick()
        val clipboard = RuntimeEnvironment.getApplication().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertEquals(lead + burst, clipboard.primaryClip!!.getItemAt(0).text.toString())
        compose.runOnIdle { part = append(" Done.").copy(state = end) }
        frames(2)
        assertEquals(lead + burst + " Done.", visible())
    }

    @Test fun nativeBurstIsPacedAndStopImmediatelyShowsAllReceivedText() {
        val state = MutableStateFlow(AgentStreamState(status = AgentStreamState.Status.BUSY))
        val projector = AgentStreamProjector(state, 100_000, 4096)
        exerciseStream({ delta ->
            projector.appendText("native", 1, delta, buffered = false)
            state.value.parts.single()
        }, AgentStreamPartState.CANCELLED)
    }

    @Test fun acpBurstIsPacedAndCompletionImmediatelyShowsAllReceivedText() {
        val transcript = ExternalAgentTranscript()
        exerciseStream({ delta ->
            transcript.accept(WorkspaceAgentEvent.Text(delta))
            transcript.liveParts.single()
        }, AgentStreamPartState.COMPLETED)
    }

    @Test fun settlingTheSameTextKeepsItsHeight() {
        var completed by mutableStateOf(false)
        compose.setContent { DroideTheme { AgentStreamingMarkdownContent(lead, "answer", completed) } }
        fun height() = compose.onNodeWithContentDescription("Agent response preview").fetchSemanticsNode().size.height
        val liveHeight = height()
        compose.runOnIdle { completed = true }
        assertEquals(liveHeight, height())
    }

    @Test fun smallDeltasCoalesceAndUnicodeClustersStayWholeEvenOnASlowFrame() {
        val clusters = listOf("e\u0301", "👩🏽\u200D💻", "🇮🇩", "中").let { it + it + it + it + it + it }
        val prefixes = clusters.runningFold(lead) { text, cluster -> text + cluster }
        val reveal = AgentReplyReveal(lead, newReply = false)
        for (next in prefixes.drop(1)) reveal.accept(next, extendsTarget = true)
        assertEquals(lead, reveal.visible)
        val samples = listOf(16L, 22L, 48L, 80L).map { reveal.advance(it); reveal.visible }
        assertEquals(samples[0], samples[1])
        assertTrue(samples.all { it in prefixes })
        assertTrue(samples.distinct().size >= 3)
        reveal.advance(450L)
        assertEquals(prefixes.last(), reveal.visible)
        assertFalse(reveal.pending)

        val whole = reveal.visible
        reveal.accept(whole + "\uD83D", extendsTarget = true)
        assertFalse(reveal.pending)
        assertEquals(whole, reveal.visible)
        reveal.accept(whole + "😀", extendsTarget = true)
        reveal.advance(490)
        assertEquals(whole + "😀", reveal.visible)
    }

    @Test fun freshBurstAlreadyOpenSnapshotAndLargeBackfillHaveDifferentStarts() {
        val all = lead + burst
        val fresh = AgentReplyReveal(all, newReply = true)
        assertTrue(fresh.visible.length in lead.length until all.length)
        val restored = AgentReplyReveal(all, newReply = false)
        assertEquals(all, restored.visible)
        assertFalse(restored.pending)
        val backfill = all + "x".repeat(12_000)
        fresh.accept(backfill, extendsTarget = true)
        assertEquals(backfill, fresh.visible)
        assertFalse(fresh.pending)
    }

    @Test fun rapidTokensShareAClockAndIdleOrDisposedRepliesRequestNoFrames() {
        val clock = BroadcastFrameClock()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + clock)
        val reveal = AgentReplyReveal(lead, newReply = false)
        try {
            reveal.schedule(scope)
            assertFalse(clock.hasAwaiters)
            var updates = 0
            var previous = reveal.visible
            for (ms in 0L..1_000L step 8) {
                reveal.accept(reveal.target + "a", extendsTarget = true)
                reveal.schedule(scope)
                clock.sendFrame(ms * 1_000_000)
                if (reveal.visible != previous) updates++
                previous = reveal.visible
            }
            assertTrue("Visible changes in one second: $updates", updates in 20..32)
            clock.sendFrame(1_200_000_000)
            assertEquals(reveal.target, reveal.visible)
            assertFalse(clock.hasAwaiters)
            reveal.accept(reveal.target + burst, extendsTarget = true)
            reveal.schedule(scope)
            assertTrue(clock.hasAwaiters)
        } finally { scope.cancel() }
        assertFalse(clock.hasAwaiters)
    }

    @Test fun shortBurstsUseMoreStepsWithinTheSameWindowWhileLongPreviewsStayBounded() {
        fun sample(prefix: String, frame: Long): List<Int> {
            val reveal = AgentReplyReveal(prefix, newReply = false)
            val text = prefix + "abcdefgh".repeat(36)
            reveal.accept(text, extendsTarget = true)
            val sizes = (0L..128L step frame).map { ms ->
                reveal.advance(ms)
                assertTrue(text.startsWith(reveal.visible))
                reveal.visible.length
            }
            assertEquals(text, reveal.visible)
            assertFalse(reveal.pending)
            return sizes.distinct()
        }
        for (frame in listOf(8L, 11L, 16L)) {
            val short = sample(lead, frame)
            assertTrue("Unexpected steps $short at ${frame}ms", short.size in 6..8)
            assertTrue(short.zipWithNext().all { (a, b) -> b > a })
            assertTrue(sample("x".repeat(5000), frame).size <= 4)
        }
    }

    @Test fun restoredLiveRowImmediatelyDisplaysEverythingReceivedWhileItWasAway() {
        var source by mutableStateOf(lead + burst)
        var mounted by mutableStateOf(true)
        compose.mainClock.autoAdvance = false
        compose.setContent { DroideTheme { CompositionLocalProvider(LocalNewAgentReply provides true) {
            val holder = rememberSaveableStateHolder()
            if (mounted) holder.SaveableStateProvider("row") {
                AgentStreamingMarkdownContent(source, "restored", completed = false)
            }
        } } }
        frames(2)
        assertTrue(visible().length < source.length)
        compose.runOnIdle { mounted = false }
        frames(2)
        compose.onNodeWithText(lead, substring = true).assertDoesNotExist()
        compose.runOnIdle { source += burst; mounted = true }
        frames(2)
        assertEquals(source, visible())
    }

    @Test fun disablingMotionAndReplacingOrSwitchingTheStreamNeverRevealStaleText() {
        var source by mutableStateOf(lead)
        var id by mutableStateOf("a")
        compose.mainClock.autoAdvance = false
        compose.setContent { DroideTheme { CompositionLocalProvider(LocalNewAgentReply provides true) {
            AgentStreamingMarkdownContent(source, id, completed = false)
        } } }
        frames(2)
        compose.runOnIdle { source += burst }
        frames(2)
        compose.runOnIdle { scale = 0f }
        frames(2)
        assertEquals(source, visible())
        compose.runOnIdle { source = "Pembaruan" + burst }
        frames(2)
        compose.onNodeWithText(source).assertExists()
        compose.runOnIdle { scale = 1f }
        frames(2)
        compose.onNodeWithText(source).assertExists()
        compose.runOnIdle { source += burst }
        frames(2)
        compose.runOnIdle { source = "Pengganti" }
        frames(2)
        compose.onNodeWithText("Pengganti").assertExists()
        compose.runOnIdle { id = "b"; source = "Baru" }
        frames(2)
        compose.onNodeWithText("Baru").assertExists()
        compose.onNodeWithText("Pengganti").assertDoesNotExist()
    }

    @Test fun copyingAnOpenCodeBlockUsesAllReceivedCodeDuringReveal() {
        val code = "val marker = 1" + "\nval next = 2".repeat(20)
        var source by mutableStateOf("```kt\nval marker = 1")
        compose.mainClock.autoAdvance = false
        compose.setContent { DroideTheme { AgentStreamingMarkdownContent(source, "fence", completed = false) } }
        frames(3)
        compose.runOnIdle { source = "```kt\n" + code + "\n```\n\nAfter the block." }
        frames(3)
        compose.onNodeWithText("After the block.").assertDoesNotExist()
        compose.onNodeWithContentDescription("Copy code").performClick()
        val clipboard = RuntimeEnvironment.getApplication().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertEquals(code, clipboard.primaryClip!!.getItemAt(0).text.toString())
        frames(12)
        compose.onNodeWithText("After the block.").assertExists()
    }
}
