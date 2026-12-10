package com.baystudio.droide.ui

import android.view.KeyEvent
import android.view.View

/** Null leaves workbench shortcuts in charge. A native PTY receives its own keys
 * when preview returns false. Compose command fields need unsupported printable
 * chords consumed or the text field inserts the letter without its modifier. */
internal fun View.terminalShortcutPreview(event: KeyEvent, accessoryTarget: AccessoryInputTarget): Boolean? {
    val code = event.keyCode
    if (!event.isCtrlPressed && !event.isAltPressed && code !in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12) return null
    val focused = findFocus() ?: return null
    val ctrl = event.hasModifiers(KeyEvent.META_CTRL_ON)
    if (focused === this && accessoryTarget == AccessoryInputTarget.TERMINAL_FALLBACK) {
        return if (ctrl && code == KeyEvent.KEYCODE_W) true else null
    }
    if (focused !is DeviceTerminalView && focused !is DroideNativeTerminalView && focused.parent !is DroideNativeTerminalView) return null

    // Single Ctrl letters, Alt navigation and function keys are input to shells and TUIs.
    // The terminal toggle and explicit workbench command chords remain available here.
    if (ctrl && code == KeyEvent.KEYCODE_GRAVE) return null
    if (event.hasModifiers(KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON)) {
        when (code) {
            KeyEvent.KEYCODE_P, KeyEvent.KEYCODE_F, KeyEvent.KEYCODE_M, KeyEvent.KEYCODE_S -> return null
        }
    }
    return false
}
