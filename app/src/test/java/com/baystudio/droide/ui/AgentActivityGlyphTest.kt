package com.baystudio.droide.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RenderNode
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AgentActivityGlyphTest {
    private val scale = mutableStateOf(1f)
    @get:Rule val compose = createComposeRule(effectContext = object : MotionDurationScale {
        override val scaleFactor get() = scale.value
    })
    private val kind = mutableStateOf(AgentActivityKind.WORKING)
    private lateinit var view: View
    private var neighbourDraws = 0

    private fun mount(content: @androidx.compose.runtime.Composable () -> Unit = {
        AgentActivityGlyph(kind.value, rememberDroideMotionEnabled())
    }) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            view = LocalView.current
            DroideTheme { Row(Modifier.background(Color.Black).graphicsLayer()) {
                Box(Modifier.size(18.dp).drawBehind { neighbourDraws++ })
                content()
            } }
        }
        compose.mainClock.advanceTimeBy(600)
    }

    /** The paused clock composes a change only after its snapshot is delivered. */
    private fun change(update: () -> Unit) {
        compose.runOnIdle(update)
        compose.waitForIdle()
    }

    private fun picture(): IntArray = compose.runOnIdle {
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        try {
            view.draw(Canvas(bitmap))
            IntArray(view.width * view.height).also { bitmap.getPixels(it, 0, view.width, 0, 0, view.width, view.height) }
        } finally { bitmap.recycle() }
    }

    private fun ink(picture: IntArray): Int = picture.sumOf { android.graphics.Color.red(it) + android.graphics.Color.green(it) + android.graphics.Color.blue(it) }

    private fun changesInOneSecond(): Int {
        var last = picture()
        return (1..60).count {
            compose.mainClock.advanceTimeByFrame()
            val next = picture()
            (!next.contentEquals(last)).also { last = next }
        }
    }

    @Test fun workMovesAtAboutThirtyPicturesASecondAndWaitingTakesNone() {
        mount()
        val working = changesInOneSecond()
        assertTrue("Expected a steady reduced rate, got $working", working in 20..32)
        for (settled in listOf(AgentActivityKind.APPROVAL, AgentActivityKind.INPUT, AgentActivityKind.COMPLETED,
            AgentActivityKind.STOPPED, AgentActivityKind.FAILED)) {
            change { kind.value = settled }
            compose.mainClock.advanceTimeBy(1_000)
            assertTrue("$settled must stay visible", ink(picture()) > 0)
            assertEquals("$settled must not keep drawing", 0, changesInOneSecond())
        }
    }

    @Test fun reducedMotionKeepsACompleteStillPicture() {
        scale.value = 0f
        mount()
        for (next in AgentActivityKind.entries) {
            change { kind.value = next }
            repeat(3) { compose.mainClock.advanceTimeByFrame() }
            val still = picture()
            assertTrue("$next must stay visible without motion", ink(still) > 0)
            repeat(20) { compose.mainClock.advanceTimeByFrame() }
            assertArrayEquals("$next must not move", still, picture())
        }
    }

    @Test fun indicatorsDoNotRedrawTheirNeighbours() {
        mount {
            AgentActivityGlyph(AgentActivityKind.EDITING, true)
            AgentActivityPulse(Color.White, true, Modifier.size(14.dp))
        }
        val node = RenderNode("frame").apply { setPosition(0, 0, view.width, view.height) }
        fun record() = compose.runOnIdle { try { view.draw(node.beginRecording()) } finally { node.endRecording() } }
        record()
        neighbourDraws = 0
        repeat(60) { compose.mainClock.advanceTimeByFrame(); record() }
        assertEquals(0, neighbourDraws)
    }

    @Test fun aBurstNeverBlanksThePictureAndEndsOnTheLatest() {
        mount()
        val settled = ink(picture())
        val burst = listOf(AgentActivityKind.READING, AgentActivityKind.EDITING, AgentActivityKind.COMMAND, AgentActivityKind.SEARCHING)
        var dimmest = Int.MAX_VALUE
        repeat(48) { step ->
            change { kind.value = burst[step % burst.size] }
            repeat(3) {
                compose.mainClock.advanceTimeByFrame()
                dimmest = minOf(dimmest, ink(picture()))
            }
        }
        assertTrue("The picture must stay visible, dimmest $dimmest of $settled", dimmest > settled / 12)
        change { kind.value = AgentActivityKind.STOPPED }
        compose.mainClock.advanceTimeBy(1_100)
        val latest = picture()
        change { scale.value = 0f }
        repeat(3) { compose.mainClock.advanceTimeByFrame() }
        assertArrayEquals(picture(), latest)
    }

    @Test fun everyDisplayRateGetsTheSameSteadyGap() {
        for (rate in listOf(60, 90, 120, 144)) runTest {
            val times = mutableListOf<Long>()
            val shown = object : MutableLongState by mutableLongStateOf(-1_000L) {
                override var longValue: Long = -1_000L
                    set(value) { field = value; times += value }
            }
            // Frames fall on a fixed grid, as on a real display, however late the request is made.
            val display = object : MonotonicFrameClock {
                val period = 1_000_000_000L / rate
                override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
                    val now = testScheduler.currentTime * 1_000_000L
                    val next = (now / period + 1) * period
                    delay((next - now + 999_999L) / 1_000_000L)
                    return onFrame(next)
                }
            }
            withContext(display) {
                val indicators = List(3) { launch { runPictureClock(shown) } }
                delay(3_000)
                indicators.forEach { it.cancel() }
            }
            val gaps = times.zipWithNext { a, b -> b - a }
            assertTrue("$rate Hz: $gaps", gaps.size > 80 && gaps.all { it in 32..36 })
        }
    }

    @Test fun relatedPhasesShareAPicture() {
        assertEquals(1, listOf(AgentActivityKind.WORKING, AgentActivityKind.THINKING, AgentActivityKind.PREPARING).map { it.glyph }.distinct().size)
        AgentActivityKind.entries.forEach { assertEquals("$it", it.spinning, it.glyph.moves) }
    }
}
