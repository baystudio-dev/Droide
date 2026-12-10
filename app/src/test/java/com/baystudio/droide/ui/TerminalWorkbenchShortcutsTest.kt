package com.baystudio.droide.ui

import android.app.Application
import android.view.InputDevice
import android.view.KeyEvent
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.viewinterop.AndroidView
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class TerminalWorkbenchShortcutsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun physicalKeysReachTheFocusedTerminalAndWorkbenchCommandsRemainAvailable() {
        lateinit var terminal: DeviceTerminalView
        val workbench = mutableListOf<Int>()
        val delivered = mutableListOf<Int>()
        compose.setContent {
            val root = LocalView.current
            Box(Modifier.fillMaxSize().onPreviewKeyEvent {
                val event = it.nativeKeyEvent
                if (event.action != KeyEvent.ACTION_DOWN) return@onPreviewKeyEvent false
                root.terminalShortcutPreview(event, AccessoryInputTarget.NONE) ?: run {
                    workbench += event.keyCode
                    true
                }
            }) {
                AndroidView(factory = { context ->
                    DeviceTerminalView(context).apply {
                        terminal = this
                        setOnKeyListener { _, code, event ->
                            if (event.action == KeyEvent.ACTION_DOWN) delivered += code
                            true
                        }
                    }
                }, modifier = Modifier.fillMaxSize())
            }
        }
        compose.runOnIdle { assertTrue(terminal.requestFocus()) }
        compose.runOnIdle {
            fun press(code: Int, modifiers: Int) {
                val down = key(code, modifiers)
                compose.activity.dispatchKeyEvent(down)
                compose.activity.dispatchKeyEvent(KeyEvent.changeAction(down, KeyEvent.ACTION_UP))
            }
            press(KeyEvent.KEYCODE_W, KeyEvent.META_CTRL_ON)
            press(KeyEvent.KEYCODE_P, KeyEvent.META_CTRL_ON)
            press(KeyEvent.KEYCODE_F5, 0)
            press(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.META_ALT_ON)
            press(KeyEvent.KEYCODE_P, KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON)
            press(KeyEvent.KEYCODE_GRAVE, KeyEvent.META_CTRL_ON)
            assertEquals(listOf(KeyEvent.KEYCODE_W, KeyEvent.KEYCODE_P, KeyEvent.KEYCODE_F5, KeyEvent.KEYCODE_DPAD_LEFT), delivered)
            assertEquals(listOf(KeyEvent.KEYCODE_P, KeyEvent.KEYCODE_GRAVE), workbench)
        }
    }

    @Test fun fallbackCommandFocusOwnsCtrlWAndLeavesOtherWorkspaceChordsAvailable() {
        lateinit var root: View
        val draft = mutableStateOf("echo")
        var closeFile = false
        compose.setContent {
            val current = LocalView.current
            SideEffect { root = current }
            Box(Modifier.fillMaxSize().onPreviewKeyEvent {
                val event = it.nativeKeyEvent
                if (event.action != KeyEvent.ACTION_DOWN) return@onPreviewKeyEvent false
                current.terminalShortcutPreview(event, AccessoryInputTarget.TERMINAL_FALLBACK) ?: run {
                    closeFile = event.keyCode == KeyEvent.KEYCODE_W
                    closeFile
                }
            }) { BasicTextField(value = draft.value, onValueChange = { draft.value = it }, singleLine = true) }
        }
        compose.onNode(hasSetTextAction()).performClick()
        compose.runOnIdle {
            val ctrlW = key(KeyEvent.KEYCODE_W, KeyEvent.META_CTRL_ON)
            compose.activity.dispatchKeyEvent(ctrlW)
            compose.activity.dispatchKeyEvent(KeyEvent.changeAction(ctrlW, KeyEvent.ACTION_UP))
            assertFalse(closeFile)
            assertEquals("echo", draft.value)
            assertEquals(true, root.terminalShortcutPreview(ctrlW, AccessoryInputTarget.TERMINAL_FALLBACK))
            assertNull(root.terminalShortcutPreview(ctrlW, AccessoryInputTarget.NONE))
            assertNull(root.terminalShortcutPreview(key(KeyEvent.KEYCODE_P, KeyEvent.META_CTRL_ON), AccessoryInputTarget.TERMINAL_FALLBACK))
        }
    }

    private fun key(code: Int, modifiers: Int) = KeyEvent(10L, 10L, KeyEvent.ACTION_DOWN, code, 0,
        modifiers, 7, 0, KeyEvent.FLAG_FROM_SYSTEM, InputDevice.SOURCE_KEYBOARD)
}
