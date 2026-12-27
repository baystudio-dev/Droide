package com.baystudio.droide.core

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Invocation-local options; never shared with the next queued operation. */
internal data class BrowserActionOptions(
    val checked: Boolean? = null,
    val optionIndex: Int? = null,
    val keyStroke: String? = null,
    val endTarget: String? = null,
    val timeoutMs: Long = 4_000,
    val durationMs: Long = 350,
    val deltaX: Float? = null,
    val deltaY: Float? = null,
    val touchDrag: Boolean = false,
    val at: String? = null,
    val select: String? = null,
    val repeat: Int = 1,
    val x: Float? = null,
    val y: Float? = null,
    val holdMs: Long = 0,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<BrowserActionOptions>
    val hasOffset get() = deltaX != null || deltaY != null
    val hasPoint get() = x != null && y != null
    /** Finger direction of an offset, used to find the pane it moves. */
    val offsetDirection get() = if (kotlin.math.abs(deltaY ?: 0f) >= kotlin.math.abs(deltaX ?: 0f))
        if ((deltaY ?: 0f) > 0) "down" else "up" else if ((deltaX ?: 0f) > 0) "right" else "left"

    fun validateDrag() {
        require((endTarget != null) != hasOffset && (!hasOffset || (deltaX ?: 0f) != 0f || (deltaY ?: 0f) != 0f)) {
            "Drag needs either an end_target or a nonzero CSS pixel offset"
        }
    }

    init {
        require(listOfNotNull(deltaX, deltaY).all { it.isFinite() && it in -4096f..4096f }) { "Invalid drag offset" }
        require(timeoutMs in 100..15_000 && durationMs in 100..10_000 && holdMs in 0..10_000) { "Browser action timing is out of range" }
        require(at == null || at in setOf("all", "start", "end", "caret")) { "at must be all, start, end or caret" }
        require(select == null || select.length in 1..20_000) { "select must be text from the field" }
        require(repeat in 1..100) { "repeat must be between 1 and 100" }
        require((x == null) == (y == null) && listOfNotNull(x, y).all { it.isFinite() && it in 0f..8192f }) { "Give both x and y in CSS pixels" }
        require(optionIndex == null || optionIndex in 0..10_000) { "Invalid select option index" }
        require(keyStroke == null || keyStroke.length in 1..80) { "Invalid browser key" }
        require(endTarget == null || endTarget.length in 1..20_000) { "Invalid drag destination" }
    }
}
