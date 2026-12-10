package com.baystudio.droide.ui

import android.app.Activity
import android.app.Application
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.widget.FrameLayout
import com.baystudio.droide.core.DevicePtySessionHandle
import com.baystudio.droide.core.DeviceTerminalEmulator
import com.baystudio.droide.core.ExecResult
import com.termux.terminal.TerminalEmulator
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import java.io.ByteArrayOutputStream
import java.lang.reflect.Proxy
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29, 35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TerminalModifierRoutesTest {
    @get:org.junit.Rule val budget = com.termux.terminal.TerminalMemoryBudgetTestRule()

    private class DeviceSession(val bytes: ByteArrayOutputStream) : DevicePtySessionHandle {
        override val terminalEmulator = DeviceTerminalEmulator({ bytes.write(it) }, 80, 24)
        override val output = MutableStateFlow("")
        override val terminalTitle = terminalEmulator.title
        override val workingDirectory = terminalEmulator.workingDirectory
        override val profileLabel = "audit"
        override val status = MutableStateFlow("Ready")
        override fun start() = Unit
        override fun send(cmd: String) = Unit
        override fun writeRaw(text: String) { bytes.write(text.toByteArray()) }
        override fun sendKeyCode(keyCode: Int, modifiers: Int) {
            terminalEmulator.keySequence(keyCode, modifiers)?.let(::writeRaw)
        }
        override fun resize(columns: Int, rows: Int) = terminalEmulator.resize(columns, rows)
        override suspend fun refreshWorkspace() = Unit
        override suspend fun execOnce(cmd: String, timeoutMs: Long) = ExecResult(0, "", false)
        override suspend fun execArgv(argv: List<String>, timeoutMs: Long) = ExecResult(0, "", false)
        override fun interrupt() = Unit
        override fun clear() = terminalEmulator.resetAndClear()
        override fun destroy() = Unit
    }

    private fun install(activity: Activity, view: View) {
        val root = FrameLayout(activity)
        root.addView(view, FrameLayout.LayoutParams(560, 360))
        activity.setContentView(root)
        root.measure(View.MeasureSpec.makeMeasureSpec(560, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, 560, 360)
    }

    private fun device(block: (DeviceTerminalView, InputConnection, AccessoryModifierController, () -> String) -> Unit) {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().visible()
        val bytes = ByteArrayOutputStream()
        val view = DeviceTerminalView(activity.get())
        val modifiers = AccessoryModifierController(view::prepareAccessoryModifierChange)
        val session = DeviceSession(bytes)
        install(activity.get(), view)
        view.attachSession(session)
        view.accessoryModifiers = modifiers
        activity.windowFocusChanged(true)
        assertTrue(view.requestFocus())
        try {
            block(view, requireNotNull(view.onCreateInputConnection(EditorInfo())), modifiers) { bytes.toString("UTF-8") }
        } finally {
            view.release()
            activity.pause().stop().destroy()
        }
    }

    private fun native(block: (DroideNativeTerminalView, InputConnection, AccessoryModifierController, () -> String) -> Unit) {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().visible()
        val view = DroideNativeTerminalView(activity.get())
        val modifiers = AccessoryModifierController(view::prepareAccessoryModifierChange)
        val model = DeviceTerminalEmulator({}, 80, 24)
        val emulator = DeviceTerminalEmulator::class.java.getDeclaredField("emulator").apply { isAccessible = true }.get(model) as TerminalEmulator
        val client = Proxy.newProxyInstance(TerminalSessionClient::class.java.classLoader,
            arrayOf(TerminalSessionClient::class.java)) { _, _, _ -> null } as TerminalSessionClient
        val session = TerminalSession("unused", "/", emptyArray(), emptyArray(), 128, client)
        TerminalSession::class.java.getDeclaredField("mEmulator").apply { isAccessible = true }.set(session, emulator)
        val pid = TerminalSession::class.java.getDeclaredField("mShellPid").apply { isAccessible = true }
        val queue = TerminalSession::class.java.getDeclaredField("mTerminalToProcessIOQueue").apply { isAccessible = true }.get(session)
        val read = queue.javaClass.getDeclaredMethod("read", ByteArray::class.java, Boolean::class.javaPrimitiveType).apply { isAccessible = true }
        val bytes = ByteArrayOutputStream()
        val current = {
            val chunk = ByteArray(512)
            while (true) {
                val count = read.invoke(queue, chunk, false) as Int
                if (count <= 0) break
                bytes.write(chunk, 0, count)
            }
            bytes.toString("UTF-8")
        }
        view.setTerminalViewClient(DroideTerminalViewClient(activity.get(), { view.terminalView },
            inputViewProvider = { view }, accessoryModifiers = modifiers))
        view.setTextSize(14)
        install(activity.get(), view)
        view.attachSession(session)
        activity.windowFocusChanged(true)
        assertTrue(view.requestFocus())
        // Allow writes to the real Termux outbound queue without launching a process.
        pid.setInt(session, Int.MAX_VALUE)
        try {
            block(view, requireNotNull(view.onCreateInputConnection(EditorInfo())), modifiers, current)
        } finally {
            pid.setInt(session, 0)
            view.release()
            activity.pause().stop().destroy()
        }
    }

    private fun hardware(key: Int, meta: Int = 0, action: Int = KeyEvent.ACTION_DOWN): KeyEvent =
        KeyEvent(100L, 100L, action, key, 0, meta, 7, 42, KeyEvent.FLAG_FROM_SYSTEM, InputDevice.SOURCE_KEYBOARD)

    private fun mappedKey(key: Int, meta: Int = 0, result: (Int) -> Int) =
        object : KeyEvent(100L, 100L, ACTION_DOWN, key, 0, meta, 7, 42, FLAG_FROM_SYSTEM, InputDevice.SOURCE_KEYBOARD) {
            override fun getUnicodeChar(metaState: Int): Int = result(metaState)
        }

    @Test fun deviceExtraShiftAppliesToCommittedTextThenReleases() = device { _, input, mods, bytes ->
        mods.tap(AccessoryModifier.SHIFT)
        assertTrue(input.commitText("a", 1))
        assertTrue(input.commitText("b", 1))
        assertEquals("Ab", bytes())
    }

    @Test fun nativeExtraShiftAppliesToCommittedTextThenReleases() = native { _, input, mods, bytes ->
        mods.tap(AccessoryModifier.SHIFT)
        assertTrue(input.commitText("a", 1))
        assertTrue(input.commitText("b", 1))
        assertEquals("Ab", bytes())
    }

    @Test fun deviceMustLeaveFnArrowToTheKeyboardKeyMapFallback() = device { view, _, _, bytes ->
        val fnUp = hardware(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.META_FUNCTION_ON)
        assertFalse(view.onKeyDown(fnUp.keyCode, fnUp))
        assertEquals("", bytes())
        val fallback = hardware(KeyEvent.KEYCODE_PAGE_UP)
        assertTrue(view.onKeyDown(fallback.keyCode, fallback))
        assertEquals("\u001b[5~", bytes())
    }

    @Test fun nativeLeavesFnArrowToTheKeyboardKeyMapFallback() = native { view, _, _, bytes ->
        val fnUp = hardware(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.META_FUNCTION_ON)
        assertFalse(view.onKeyDown(fnUp.keyCode, fnUp))
        assertEquals("", bytes())
    }

    @Test fun nativeDoesNotDropAnAccentWhenTheNextCharacterCannotCombine() = native { view, _, _, bytes ->
        val dead = mappedKey(KeyEvent.KEYCODE_APOSTROPHE) {
            KeyCharacterMap.COMBINING_ACCENT or '´'.code
        }
        view.onKeyDown(dead.keyCode, dead)
        val digit = mappedKey(KeyEvent.KEYCODE_5) { '5'.code }
        view.onKeyDown(digit.keyCode, digit)
        assertEquals("´5", bytes())
    }

    @Test fun deviceKeepsAnAccentWhenTheNextCharacterCannotCombine() = device { view, _, _, bytes ->
        val dead = mappedKey(KeyEvent.KEYCODE_APOSTROPHE) {
            KeyCharacterMap.COMBINING_ACCENT or '´'.code
        }
        view.onKeyDown(dead.keyCode, dead)
        val digit = mappedKey(KeyEvent.KEYCODE_5) { '5'.code }
        view.onKeyDown(digit.keyCode, digit)
        assertEquals("´5", bytes())
    }

    @Test fun nativeBackspaceCancelsUncommittedDeadAccentWithoutDeletingShellText() = native { view, _, _, bytes ->
        val dead = mappedKey(KeyEvent.KEYCODE_APOSTROPHE) {
            KeyCharacterMap.COMBINING_ACCENT or '´'.code
        }
        view.onKeyDown(dead.keyCode, dead)
        val backspace = hardware(KeyEvent.KEYCODE_DEL)
        view.onKeyDown(backspace.keyCode, backspace)
        val next = mappedKey(KeyEvent.KEYCODE_E) { 'e'.code }
        view.onKeyDown(next.keyCode, next)
        assertEquals("e", bytes())
    }

    @Test fun nativePhysicalModifierUpDoesNotConsumeArmedCtrlWithoutInput() = native { view, input, mods, bytes ->
        mods.tap(AccessoryModifier.CTRL)
        val shiftUp = hardware(KeyEvent.KEYCODE_SHIFT_LEFT, action = KeyEvent.ACTION_UP)
        view.onKeyUp(shiftUp.keyCode, shiftUp)
        assertTrue(input.commitText("c", 1))
        assertEquals("\u0003", bytes())
    }

    @Test fun nativeAltGrStillProducesAUnicodeCharacter() = native { view, _, _, bytes ->
        val state = KeyEvent.META_ALT_ON or KeyEvent.META_ALT_RIGHT_ON
        val altGr = mappedKey(KeyEvent.KEYCODE_E, state) { meta ->
            if (meta and KeyEvent.META_ALT_RIGHT_ON != 0) '€'.code else 'e'.code
        }
        assertTrue(view.onKeyDown(altGr.keyCode, altGr))
        assertEquals("€", bytes())
    }

    @Test fun deviceAltGrStillProducesAUnicodeCharacter() = device { view, _, _, bytes ->
        val state = KeyEvent.META_ALT_ON or KeyEvent.META_ALT_RIGHT_ON
        val altGr = mappedKey(KeyEvent.KEYCODE_E, state) { meta ->
            if (meta and KeyEvent.META_ALT_RIGHT_ON != 0) '€'.code else 'e'.code
        }
        assertTrue(view.onKeyDown(altGr.keyCode, altGr))
        assertEquals("€", bytes())
    }

    @Test fun deviceAltAppliesOnlyToTheNextKeyUnlessLocked() = device { _, input, mods, bytes ->
        mods.tap(AccessoryModifier.ALT)
        assertTrue(input.commitText("ab", 1))
        mods.lock(AccessoryModifier.ALT)
        assertTrue(input.commitText("cd", 1))
        assertEquals("\u001bab\u001bc\u001bd", bytes())
    }

    @Test fun nativeCommittedCrLfSendsOneReturn() = native { _, input, _, bytes ->
        assertTrue(input.commitText("a\r\nb", 1))
        assertEquals("a\rb", bytes())
    }

    @Test fun deviceModifierChangeSettlesPriorDraftAndRejectsLateReplay() = device { view, input, mods, bytes ->
        assertTrue(input.setComposingText("abc", 1))
        mods.tap(AccessoryModifier.CTRL)
        assertFalse(input.commitText("abc", 1))
        view.sendAccessoryKey(KeyEvent.KEYCODE_C)
        assertEquals("abc\u0003", bytes())
    }

    @Test fun nativeModifierChangeSettlesPriorDraftAndRejectsLateReplay() = native { view, input, mods, bytes ->
        assertTrue(input.setComposingText("abc", 1))
        mods.tap(AccessoryModifier.CTRL)
        assertFalse(input.commitText("abc", 1))
        dispatchAccessoryKey(view, KeyEvent.KEYCODE_C)
        assertEquals("abc\u0003", bytes())
    }

    @Test fun nativeModifierChangeRetiresAReclaimedWordWithNoUnsentSuffix() = native { view, input, mods, bytes ->
        assertTrue(input.commitText("pwd", 1))
        assertTrue(input.setComposingRegion(0, 3))
        assertTrue(input.setComposingText("pwd", 1))
        mods.tap(AccessoryModifier.CTRL)
        assertFalse(input.commitText("pwd ", 1))
        dispatchAccessoryKey(view, KeyEvent.KEYCODE_C)
        assertEquals("pwd\u0003", bytes())
    }

    @Test fun deviceExtraKeySamplesModifierAfterCommittingTheDraft() = device { view, input, mods, bytes ->
        mods.tap(AccessoryModifier.CTRL)
        assertTrue(input.setComposingText("a", 1))
        view.sendAccessoryKey(KeyEvent.KEYCODE_DPAD_UP)
        assertEquals("\u0001\u001b[A", bytes())
    }

    @Test fun nativeExtraKeySamplesModifierAfterCommittingTheDraft() = native { view, input, mods, bytes ->
        mods.tap(AccessoryModifier.CTRL)
        assertTrue(input.setComposingText("a", 1))
        dispatchAccessoryKey(view, KeyEvent.KEYCODE_DPAD_UP)
        assertEquals("\u0001\u001b[A", bytes())
    }

    @Test fun nativeExtraLiteralSamplesModifierAfterCommittingTheDraft() = native { view, input, mods, bytes ->
        mods.tap(AccessoryModifier.CTRL)
        assertTrue(input.setComposingText("a", 1))
        view.inputCodePoint('/'.code)
        assertEquals("\u0001/", bytes())
    }

    @Test fun deviceExtraLiteralRejectsAnOldCommitAfterInsertion() = device { view, input, _, bytes ->
        assertTrue(input.setComposingText("abc", 1))
        view.sendAccessoryText("/")
        val replayAccepted = input.commitText("abc", 1)
        assertEquals("abc/", bytes())
        assertFalse(replayAccepted)
    }

    @Test fun nativeExtraLiteralRejectsAnOldCommitAfterInsertion() = native { view, input, _, bytes ->
        assertTrue(input.setComposingText("abc", 1))
        view.inputCodePoint('/'.code)
        val replayAccepted = input.commitText("abc", 1)
        assertEquals("abc/", bytes())
        assertFalse(replayAccepted)

        assertTrue(view.dispatchKeyEvent(mappedKey(KeyEvent.KEYCODE_K) { 'k'.code }))
        assertEquals("abc/k", bytes())
        val current = requireNotNull(view.onCreateInputConnection(EditorInfo()))
        assertTrue(current.commitText("xyz", 1))
        assertEquals("abc/kxyz", bytes())
    }

    @Test fun deviceAccessoryBackspaceEditsDraftBeforeEnterSubmits() = device { view, input, _, bytes ->
        assertTrue(input.setComposingText("abc", 1))
        view.sendAccessoryKey(KeyEvent.KEYCODE_DEL)
        assertEquals("", bytes())
        view.sendAccessoryKey(KeyEvent.KEYCODE_ENTER)
        assertEquals("ab\r", bytes())
    }

    @Test fun nativeAccessoryBackspaceEditsDraftBeforeEnterSubmits() = native { view, input, _, bytes ->
        assertTrue(input.setComposingText("abc", 1))
        dispatchAccessoryKey(view, KeyEvent.KEYCODE_DEL)
        assertEquals("", bytes())
        dispatchAccessoryKey(view, KeyEvent.KEYCODE_ENTER)
        assertEquals("ab\r", bytes())
    }
}
