package com.baystudio.droide.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.MotionDurationScale
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.math.expm1

private const val RETURN_TO_LATEST_MILLIS = 220
private const val FOLLOW_LINE_RESPONSE_MS = 42f

// Exponential damping gives the same remaining distance over equal elapsed time
// on 60/90/120 Hz screens. A single late frame need not snap an entire line.
internal fun chatFollowStep(gap: Float, elapsedMs: Long): Float {
    if (gap <= 1f) return gap.coerceAtLeast(0f)
    val fraction = -expm1(-elapsedMs.coerceAtLeast(1) / FOLLOW_LINE_RESPONSE_MS)
    return (gap * fraction).coerceIn(1f, gap)
}

/** Only a reader following a live reply owns this scroll. Measure the moving tail on each frame. */
internal suspend fun LazyListState.followChatReplyGrowth(startFrameMs: Long, following: () -> Boolean) {
    val distance = chatTailOverflow() ?: return
    if (distance <= 0f) return
    val maxTravel = (layoutInfo.viewportEndOffset - layoutInfo.viewportStartOffset) / 2f
    val motion = currentCoroutineContext()[MotionDurationScale]
    if (distance > maxTravel || (motion?.scaleFactor ?: 1f) <= 0f) {
        scrollBy(distance)
        return
    }
    scroll {
        var previous = startFrameMs
        while (following() && canScrollForward) {
            val frame = withFrameMillis { it }
            if (!following()) break
            val gap = chatTailOverflow() ?: break
            if (gap <= 0f) break
            val step = if (gap > maxTravel || (motion?.scaleFactor ?: 1f) <= 0f) gap else chatFollowStep(gap, frame - previous)
            if (scrollBy(step) <= 0f) break
            previous = frame
        }
    }
}

/** Animate the final viewport of an explicit navigation; restores remain immediate. */
internal suspend fun LazyListState.scrollToChatTail(animate: Boolean = false) {
    if (layoutInfo.totalItemsCount == 0) return
    val motionEnabled = animate && (currentCoroutineContext()[MotionDurationScale]?.scaleFactor ?: 1f) > 0f
    if (motionEnabled) {
        val info = layoutInfo
        val travelLimit = (info.viewportEndOffset.toLong() - info.viewportStartOffset)
            .coerceAtLeast(0).toFloat() * .6f
        val distance = chatTailOverflow()
        val travel = if (distance != null) {
            // A very tall visible answer already has a known end. Never visit the
            // bottom and then scroll backwards just to start the animation.
            if (distance > travelLimit) scrollBy(distance - travelLimit)
            minOf(distance, travelLimit)
        } else {
            // Long histories skip to the final screen instead of animating through every row.
            val previous = info.visibleItemsInfo.lastOrNull()
            val previousOffset = previous?.offset ?: 0
            alignChatTail()
            currentCoroutineContext().ensureActive()
            // The status alone may have been just below the visible area. In that
            // case the final screen overlaps this one. Never start above the reader.
            val overlap = previous?.let { old ->
                layoutInfo.visibleItemsInfo.firstOrNull { it.key == old.key }?.let { previousOffset - it.offset }
            }
            val remaining = overlap?.toFloat()?.coerceIn(0f, travelLimit) ?: travelLimit
            -scrollBy(-remaining)
        }
        if (travel > 0f) animateScrollBy(travel, tween(RETURN_TO_LATEST_MILLIS, easing = FastOutSlowInEasing))
    }
    currentCoroutineContext().ensureActive()
    // Streaming and keyboard resizing may have moved the tail during the gesture.
    alignChatTail()
}

private suspend fun LazyListState.alignChatTail() {
    if (layoutInfo.totalItemsCount == 0) return
    if (chatTailOverflow() == null) scrollToItem(layoutInfo.totalItemsCount - 1)
    chatTailOverflow()?.takeIf { it > 0f }?.let { scrollBy(it) }
}

private fun LazyListState.chatTailOverflow(): Float? {
    val info = layoutInfo
    val tail = info.visibleItemsInfo.lastOrNull()?.takeIf { it.index == info.totalItemsCount - 1 } ?: return null
    return (tail.offset.toLong() + tail.size + info.afterContentPadding - info.viewportEndOffset)
        .coerceAtLeast(0).toFloat()
}
