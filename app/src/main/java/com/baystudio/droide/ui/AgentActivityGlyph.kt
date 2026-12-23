package com.baystudio.droide.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.withInfiniteAnimationFrameMillis
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** Pictures for the activity row. Kinds that mean the same to the user share one, so they never swap needlessly. */
internal enum class AgentActivityGlyphShape(val moves: Boolean = true) {
    DOTS, LINES, PAGE, SEARCH, GLOBE, PENCIL, PROMPT, WRENCH, LINK, RETRY, COMPACT,
    SHIELD(false), BUBBLE(false), CHECK(false), STOP(false), ERROR(false),
}

internal val AgentActivityKind.glyph: AgentActivityGlyphShape
    get() = when (this) {
        AgentActivityKind.WORKING, AgentActivityKind.THINKING, AgentActivityKind.PREPARING -> AgentActivityGlyphShape.DOTS
        AgentActivityKind.CONNECTING -> AgentActivityGlyphShape.LINK
        AgentActivityKind.RESPONDING -> AgentActivityGlyphShape.LINES
        AgentActivityKind.READING -> AgentActivityGlyphShape.PAGE
        AgentActivityKind.SEARCHING -> AgentActivityGlyphShape.SEARCH
        AgentActivityKind.WEB_SEARCH, AgentActivityKind.WEB_PAGE -> AgentActivityGlyphShape.GLOBE
        AgentActivityKind.EDITING -> AgentActivityGlyphShape.PENCIL
        AgentActivityKind.COMMAND -> AgentActivityGlyphShape.PROMPT
        AgentActivityKind.TOOL -> AgentActivityGlyphShape.WRENCH
        AgentActivityKind.RETRYING -> AgentActivityGlyphShape.RETRY
        AgentActivityKind.COMPACTING -> AgentActivityGlyphShape.COMPACT
        AgentActivityKind.APPROVAL -> AgentActivityGlyphShape.SHIELD
        AgentActivityKind.INPUT -> AgentActivityGlyphShape.BUBBLE
        AgentActivityKind.COMPLETED -> AgentActivityGlyphShape.CHECK
        AgentActivityKind.STOPPED -> AgentActivityGlyphShape.STOP
        AgentActivityKind.FAILED -> AgentActivityGlyphShape.ERROR
    }

/** At these sizes a step moves about a pixel, so 30 pictures a second look the same as the display rate. */
private const val PictureGapMillis = 30L
private const val PictureRestMillis = 20L
private const val Still = -1L

// Shared by every indicator, so a status row, tool rows and the composer redraw in the same frame.
private val pictureTime = mutableLongStateOf(0L)

@Composable
private fun RunPictureClock(running: Boolean) {
    LaunchedEffect(running) { if (running) runPictureClock(pictureTime) }
}

/** Rest only after a picture, so 60, 90 and 120 Hz displays all land on the same steady gap. */
internal suspend fun runPictureClock(shown: MutableLongState): Nothing {
    while (true) {
        val current = withInfiniteAnimationFrameMillis { now ->
            if (now - shown.longValue !in 0 until PictureGapMillis) shown.longValue = now
            now == shown.longValue
        }
        if (current) delay(PictureRestMillis)
    }
}

/** A quiet mark for work already described elsewhere, such as a tool row or the composer. */
@Composable
internal fun AgentActivityPulse(color: Color, moving: Boolean, modifier: Modifier = Modifier) {
    RunPictureClock(moving)
    // Its own layer keeps neighbouring text and icons from being recorded again on every step.
    Canvas(modifier.graphicsLayer()) {
        val level = wave(if (moving) pictureTime.longValue else Still, 2_400L, rest = 1f)
        drawCircle(color.fade(.4f + .6f * level), 3.dp.toPx())
    }
}

/** One node draws both the arriving and the leaving picture. A burst waits for the running change, then shows the latest. */
@Composable
internal fun AgentActivityGlyph(kind: AgentActivityKind, motionEnabled: Boolean, modifier: Modifier = Modifier) {
    val target by rememberUpdatedState(kind.glyph)
    val change = remember { GlyphChange(kind.glyph) }
    LaunchedEffect(motionEnabled) { snapshotFlow { target }.collect { change.show(it, motionEnabled) } }
    RunPictureClock(motionEnabled && kind.glyph.moves)
    Canvas(modifier.size(18.dp).graphicsLayer()) {
        val progress = if (motionEnabled) change.progress.value else 1f
        scale(size.minDimension / 24f, pivot = Offset.Zero) {
            if (progress < 1f) change.previous?.let { drawPicture(it, leave(progress), 1f - .45f * leave(progress), 1f, motionEnabled) }
            drawPicture(if (motionEnabled) change.current else target, 1f - arrive(progress, 240f), .5f + .5f * Settle.transform(arrive(progress, 380f)),
                ((progress - .4f) / .6f).coerceIn(0f, 1f), motionEnabled)
        }
    }
}

private class GlyphChange(initial: AgentActivityGlyphShape) {
    var current by mutableStateOf(initial)
        private set
    var previous by mutableStateOf<AgentActivityGlyphShape?>(null)
        private set
    val progress = Animatable(1f)

    suspend fun show(next: AgentActivityGlyphShape, animate: Boolean) {
        if (next != current) {
            if (animate) progress.snapTo(0f)
            previous = current.takeIf { animate }
            current = next
        }
        if (animate) progress.animateTo(1f, tween(AgentActivityMotion.GlyphMillis, easing = LinearEasing)) else progress.snapTo(1f)
        previous = null
    }
}

private val Settle = CubicBezierEasing(.3f, 1.4f, .45f, 1f)

private fun leave(progress: Float): Float =
    (progress * AgentActivityMotion.GlyphMillis / 200f).coerceAtMost(1f).let { it * it }

private fun arrive(progress: Float, millis: Float): Float =
    ((progress * AgentActivityMotion.GlyphMillis - 100f) / millis).coerceIn(0f, 1f)

private fun Color.fade(level: Float): Color = copy(alpha = alpha * level.coerceIn(0f, 1f))

/** Position in a repeating cycle, 0 to 1. */
private fun cycle(time: Long, period: Long, late: Long = 0L, rest: Float = .5f): Float =
    if (time == Still) rest else Math.floorMod(time - late, period).toFloat() / period

/** Smooth back and forth, 0 to 1 to 0. */
private fun wave(time: Long, period: Long, late: Long = 0L, rest: Float = .5f): Float =
    if (time == Still) rest else .5f - .5f * cos(2f * PI.toFloat() * cycle(time, period, late))

private fun smooth(fraction: Float): Float = .5f - .5f * cos(PI.toFloat() * fraction.coerceIn(0f, 1f))

private fun outline(width: Float) = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round)
private val Outline = outline(1.9f)
private val ThinOutline = outline(1.6f)
private val PencilOutline = outline(2.45f)

private fun shape(data: String) = lazy(LazyThreadSafetyMode.NONE) { PathParser().parsePathString(data).toPath() }
private val Pencil by shape("M3 21l1.3-5.2L15.9 4.2a2.76 2.76 0 0 1 3.9 3.9L8.2 19.7zM13.6 6.5l3.9 3.9")
private val Page by shape("M14 2.8H7a2 2 0 0 0-2 2v14.4a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2V7.8zM14 2.8v5h5")
private val Wrench by shape("M10.96 10.36A5.3 5.3 0 0 1 18.15 3.45L15.24 6.36 17.64 8.76 20.55 5.85" +
    "A5.3 5.3 0 0 1 13.64 13.04L7.24 19.44A1.9 1.9 0 0 1 4.56 16.76z")
private val Shield by shape("M12 2.8l7.4 2.8v5.6c0 4.8-3.2 8.3-7.4 10-4.2-1.7-7.4-5.2-7.4-10V5.6z")
private val Bubble by shape("M5 4.6h14a2 2 0 0 1 2 2v8.2a2 2 0 0 1-2 2h-6.6L8 20.4v-3.6H5a2 2 0 0 1-2-2V6.6a2 2 0 0 1 2-2z")

private fun DrawScope.line(color: Color, x1: Float, y1: Float, x2: Float, y2: Float, width: Float) =
    drawLine(color, Offset(x1, y1), Offset(x2, y2), width, StrokeCap.Round)

private fun DrawScope.drawPicture(shape: AgentActivityGlyphShape, hidden: Float, size: Float, drawn: Float, motionEnabled: Boolean) {
    if (hidden >= 1f) return
    // Read the clock only for moving pictures; settled states stay asleep while others run.
    val time = if (motionEnabled && shape.moves) pictureTime.longValue else Still
    val tint = when (shape) {
        AgentActivityGlyphShape.SHIELD, AgentActivityGlyphShape.BUBBLE -> DroideColors.Warning
        AgentActivityGlyphShape.CHECK -> DroideColors.Success
        AgentActivityGlyphShape.STOP -> DroideColors.Muted
        AgentActivityGlyphShape.ERROR -> DroideColors.Error
        else -> DroideColors.Primary
    }.fade(1f - hidden)
    scale(size, pivot = Offset(12f, 12f)) {
        when (shape) {
            AgentActivityGlyphShape.DOTS -> repeat(3) { index ->
                val level = wave(time, 1_600L, late = 220L * index)
                drawCircle(tint.fade(.5f + .5f * level), 2.3f, Offset(4.5f + 7.5f * index, 14.4f - 5.2f * level))
            }
            AgentActivityGlyphShape.LINES -> repeat(3) { index -> drawWrittenLine(tint, time, index) }
            AgentActivityGlyphShape.PAGE -> {
                drawPath(Page, tint, style = Outline)
                line(tint.fade(.22f + .78f * wave(time, 2_100L)), 8.6f, 11f, 12.6f, 11f, 1.8f)
                line(tint.fade(.22f + .78f * wave(time, 2_100L, 300L)), 8.6f, 14.2f, 15.4f, 14.2f, 1.8f)
                line(tint.fade(.22f + .78f * wave(time, 2_100L, 600L)), 8.6f, 17.4f, 13.6f, 17.4f, 1.8f)
            }
            AgentActivityGlyphShape.SEARCH -> {
                val angle = 2f * PI.toFloat() * cycle(time, 2_800L)
                translate(1.7f * cos(angle), 1.7f * sin(angle)) {
                    drawCircle(tint, 6.2f, Offset(10.6f, 10.6f), style = Outline)
                    line(tint, 15.2f, 15.2f, 19.8f, 19.8f, 2f)
                }
            }
            AgentActivityGlyphShape.GLOBE -> {
                drawCircle(tint, 8.8f, Offset(12f, 12f), style = Outline)
                line(tint.fade(.5f), 3.4f, 12f, 20.6f, 12f, 1.6f)
                repeat(2) { index ->
                    val turn = -cos(PI.toFloat() * cycle(time, 3_600L, 1_800L * index, rest = .5f * (index + 1)))
                    val half = (8.8f * abs(turn)).coerceAtLeast(.05f)
                    drawArc(tint, -90f, if (turn < 0f) -180f else 180f, false, Offset(12f - half, 3.2f), Size(2f * half, 17.6f), style = ThinOutline)
                }
            }
            AgentActivityGlyphShape.PENCIL -> drawPencil(tint, time)
            AgentActivityGlyphShape.PROMPT -> {
                val level = wave(time, 2_400L)
                val x = 4.5f + 1.3f * level
                line(tint, x, 6f, x + 6f, 12f, 2.2f)
                line(tint, x + 6f, 12f, x, 18f, 2.2f)
                drawRoundRect(tint.fade(.6f + .4f * level), Offset(13f, 17f), Size(2.4f + 5.6f * level, 2.2f), CornerRadius(1.1f))
            }
            AgentActivityGlyphShape.WRENCH -> rotate(-9f + 22f * wave(time, 2_000L), Offset(12f, 12f)) { drawPath(Wrench, tint, style = Outline) }
            AgentActivityGlyphShape.LINK -> {
                val level = wave(time, 2_400L)
                val reach = 1.2f * abs(sin(2f * PI.toFloat() * cycle(time, 2_400L)))
                val signal = 9.6f + 4.8f * level
                drawCircle(tint.fade(1f - .6f * level), 2.6f, Offset(4.4f, 12f), style = Outline)
                drawCircle(tint.fade(.4f + .6f * level), 2.6f, Offset(19.6f, 12f), style = Outline)
                line(tint.fade(.22f), 9.6f, 12f, 14.4f, 12f, 2.2f)
                line(tint, (signal - reach).coerceAtLeast(9.6f), 12f, (signal + reach).coerceAtMost(14.4f), 12f, 2.2f)
            }
            AgentActivityGlyphShape.RETRY -> rotate(360f * smooth(cycle(time, 3_400L, rest = 0f) / .88f), Offset(12f, 12f)) {
                drawArc(tint, 20f, 300f, false, Offset(3.6f, 3.6f), Size(16.8f, 16.8f), style = Outline)
                line(tint, 18.43f, 6.6f, 18.78f, 2.6f, 1.9f)
                line(tint, 18.43f, 6.6f, 14.45f, 6.25f, 1.9f)
            }
            AgentActivityGlyphShape.COMPACT -> {
                val level = wave(time, 1_900L)
                val y = 2.6f + 2.4f * level
                line(tint, 8f, y, 12f, y + 4f, 2f)
                line(tint, 12f, y + 4f, 16f, y, 2f)
                line(tint, 8f, 24f - y, 12f, 20f - y, 2f)
                line(tint, 12f, 20f - y, 16f, 24f - y, 2f)
                line(tint.fade(.4f + .6f * level), 4.5f, 12f, 19.5f, 12f, 2f)
            }
            AgentActivityGlyphShape.SHIELD -> {
                drawPath(Shield, tint, style = Outline)
                line(tint, 12f, 8.4f, 12f, 12.4f, 2f)
                drawCircle(tint, 1f, Offset(12f, 15.8f))
            }
            AgentActivityGlyphShape.BUBBLE -> {
                drawPath(Bubble, tint, style = Outline)
                line(tint.fade(.45f), 7.6f, 10.7f, 12.2f, 10.7f, 1.8f)
                line(tint, 15.4f, 8.4f, 15.4f, 13f, 1.9f)
            }
            AgentActivityGlyphShape.CHECK -> {
                drawCircle(tint, 8.8f, Offset(12f, 12f), style = Outline)
                val down = (drawn * 3f).coerceAtMost(1f)
                val up = ((drawn - .333f) / .667f).coerceIn(0f, 1f)
                if (down > 0f) line(tint, 8f, 12.3f, 8f + 2.8f * down, 12.3f + 2.8f * down, 2.1f)
                if (up > 0f) line(tint, 10.8f, 15.1f, 10.8f + 5.4f * up, 15.1f - 5.8f * up, 2.1f)
            }
            AgentActivityGlyphShape.STOP -> {
                drawCircle(tint, 8.8f, Offset(12f, 12f), style = Outline)
                drawRoundRect(tint, Offset(9f, 9f), Size(6f, 6f), CornerRadius(1.4f))
            }
            AgentActivityGlyphShape.ERROR -> {
                drawCircle(tint, 8.8f, Offset(12f, 12f), style = Outline)
                line(tint, 12f, 7.6f, 12f, 12.6f, 2.1f)
                drawCircle(tint, 1.1f, Offset(12f, 16.2f))
            }
        }
    }
}

private fun DrawScope.drawWrittenLine(tint: Color, time: Long, index: Int) {
    val y = 6.5f + 5.5f * index
    val length = if (index == 2) 9.5f else 16f
    val step = cycle(time, 2_800L, 300L * index)
    line(tint.fade(.22f), 4f, y, 4f + length, y, 2.2f)
    val level = (step / .08f).coerceAtMost(1f) * (1f - ((step - .7f) / .22f).coerceIn(0f, 1f))
    if (level > 0f) line(tint.fade(level), 4f, y, 4f + length * smooth(step / .42f), y, 2.2f)
}

private fun DrawScope.drawPencil(tint: Color, time: Long) {
    val step = cycle(time, 2_800L)
    val returning = ((step - .58f) / .42f).coerceIn(0f, 1f)
    val x = 8.4f * if (returning > 0f) 1f - smooth(returning) else smooth(step / .58f)
    line(tint.fade(.22f), 4f, 21f, 19f, 21f, 1.8f)
    val level = (step / .08f).coerceAtMost(1f) * (1f - (returning / .62f).coerceAtMost(1f))
    if (level > 0f) line(tint.fade(level), 4f, 21f, 4f + if (returning > 0f) 8.4f else x, 21f, 1.8f)
    withTransform({
        translate(1.7f + x, 2.3f - 2.4f * sin(PI.toFloat() * returning))
        scale(.78f, .78f, Offset.Zero)
        rotate(-3f + 7f * wave(time, 700L), Offset(3f, 21f))
    }) { drawPath(Pencil, tint, style = PencilOutline) }
}
