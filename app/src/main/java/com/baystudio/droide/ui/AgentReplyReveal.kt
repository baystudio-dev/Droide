package com.baystudio.droide.ui

import android.icu.text.BreakIterator
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.Locale

// A newly inserted row may reveal its first burst. An already open or restored transcript starts in place.
internal val LocalNewAgentReply = compositionLocalOf { false }

private const val STEP_MS = 32L
private const val BURST_STEP_MS = 16L
private const val BURST_MIN_CHARS = 96
private const val BURST_WINDOW_MS = 128L
private const val LARGE_BURST_CHARS = 4096

private fun String.liveEnd() = if (lastOrNull()?.isHighSurrogate() == true) lastIndex else length

/** The renderer holds one bounded preview target. Persistence, selection and copy use the source directly. */
internal class AgentReplyReveal(initial: String, newReply: Boolean) {
    var target = initial
        private set
    private var limit = initial.liveEnd()
    private val breaks by lazy(LazyThreadSafetyMode.NONE) { BreakIterator.getCharacterInstance(Locale.ROOT) }
    private var segmented: String? = null
    var visible by mutableStateOf(initial.take(
        if (newReply && limit < LARGE_BURST_CHARS) boundary(minOf(8, limit)) else limit
    ))
        private set
    val pending: Boolean get() = visible.length < limit
    private var frames: Job? = null
    private var nextStep = 0L
    private var stepMs = STEP_MS
    private var deadline: Long? = null

    fun accept(source: String, extendsTarget: Boolean) {
        if (source === target) return
        target = source
        limit = source.liveEnd()
        if (!extendsTarget || limit - visible.length >= LARGE_BURST_CHARS) {
            publish(limit)
        }
    }

    fun schedule(scope: CoroutineScope) {
        if (pending && frames?.isActive != true) {
            frames = scope.launch { while (pending) withFrameMillis(::advance) }
        }
    }

    fun advance(frameMs: Long) {
        if (!pending || frameMs < nextStep) return
        val remaining = limit - visible.length
        // Split a short burst across more frames without extending the catch-up
        // window. Small token deltas and expensive long previews stay coalesced.
        if (deadline == null) {
            stepMs = if (remaining >= BURST_MIN_CHARS && limit < LARGE_BURST_CHARS) BURST_STEP_MS else STEP_MS
        }
        val endTime = deadline ?: (frameMs + BURST_WINDOW_MS - stepMs).also { deadline = it }
        // A frame arriving a millisecond late should not skip a whole reveal step.
        val steps = 1 + (((endTime - frameMs).coerceAtLeast(0) + stepMs - 1) / stepMs).toInt()
        val count = maxOf(8, (remaining + steps - 1) / steps)
        publish(boundary(minOf(limit, visible.length + count)))
        // Keep cadence on displays whose refresh period does not divide the step.
        nextStep = if (frameMs - nextStep < stepMs) nextStep + stepMs else frameMs + stepMs
    }

    private fun publish(end: Int) {
        visible = target.take(end)
        if (end == limit) deadline = null
    }

    private fun boundary(desired: Int): Int {
        if (desired >= limit) return limit
        var end = desired
        // Prefer a nearby whole word. Code and scripts without spaces must also make progress.
        for (index in desired until minOf(limit, desired + 8)) {
            if (target[index].isWhitespace()) { end = index + 1; break }
        }
        // Avoid temporarily rendering part of a Markdown fence as ordinary text.
        val delimiter = target[end - 1]
        if (delimiter == '`' || delimiter == '~') {
            while (end < limit && target[end] == delimiter) end++
        }
        if (end == limit) return limit
        val before = target[end - 1]
        val after = target[end]
        if (before.code < 128 && after.code < 128) {
            return if (before == '\r' && after == '\n') end + 1 else end
        }
        if (segmented !== target) { breaks.setText(target); segmented = target }
        return if (breaks.isBoundary(end)) end else breaks.following(end).coerceAtMost(limit)
    }
}

@Composable
internal fun rememberAgentReplyText(source: String, streamId: String, completed: Boolean): String {
    if (completed) return source
    val seen = rememberSaveable(streamId) { mutableStateOf(false) }
    val newReply = LocalNewAgentReply.current
    SideEffect { seen.value = true }
    if (!rememberDroideMotionEnabled()) return source.take(source.liveEnd())

    return key(streamId) {
        val scope = rememberCoroutineScope()
        val reveal = remember { AgentReplyReveal(source, newReply && !seen.value) }
        // Compare once per incoming snapshot, independently of the display clock.
        val extendsTarget = remember(source) { source.startsWith(reveal.target) }
        SideEffect {
            reveal.accept(source, extendsTarget)
            reveal.schedule(scope)
        }
        // A corrected snapshot replaces the visible prefix in this same composition.
        if (extendsTarget) reveal.visible else source.take(source.liveEnd())
    }
}
