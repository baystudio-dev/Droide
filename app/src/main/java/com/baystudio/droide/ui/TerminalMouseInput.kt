package com.baystudio.droide.ui

import android.view.InputDevice
import android.view.MotionEvent
import com.termux.terminal.TerminalEmulator

// Xterm mouse button numbers that the bundled emulator accepts in both SGR and legacy mode.
private const val RIGHT_BUTTON = 2
private const val WHEEL_LEFT = 66
private const val WHEEL_RIGHT = 67

/** ACTION_UP has an empty buttonState. Match it to the press sent by this device and gesture. */
internal class TerminalMousePress {
    private var deviceId = 0
    private var downTime = 0L
    private var button: Int? = null

    fun clear() { button = null }

    fun takeButton(): Int? = button.also { clear() }

    fun buttonFor(event: MotionEvent, tracking: Boolean): Int? {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            deviceId = event.deviceId
            downTime = event.downTime
            button = when {
                !tracking -> null
                event.isButtonPressed(MotionEvent.BUTTON_SECONDARY) -> RIGHT_BUTTON
                event.isButtonPressed(MotionEvent.BUTTON_TERTIARY) -> null
                event.isButtonPressed(MotionEvent.BUTTON_PRIMARY) -> TerminalEmulator.MOUSE_LEFT_BUTTON
                else -> null
            }
        }
        if (event.deviceId != deviceId || event.downTime != downTime) return null
        val pressed = button
        if (!tracking || event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) clear()
        return if (tracking) pressed else null
    }
}

/** The existing terminal views handle vertical scrolling as three rows per wheel step. */
internal inline fun MotionEvent.consumeHorizontalTerminalWheel(report: (Int) -> Unit): Boolean {
    if (actionMasked != MotionEvent.ACTION_SCROLL || !isFromSource(InputDevice.SOURCE_MOUSE) ||
        getAxisValue(MotionEvent.AXIS_VSCROLL) != 0f) return false
    val horizontal = getAxisValue(MotionEvent.AXIS_HSCROLL)
    if (horizontal < 0f) report(WHEEL_LEFT)
    if (horizontal > 0f) report(WHEEL_RIGHT)
    return true
}
