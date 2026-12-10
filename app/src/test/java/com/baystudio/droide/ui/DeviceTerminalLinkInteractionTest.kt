package com.baystudio.droide.ui

import android.app.Activity
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.KeyEvent
import android.view.KeyCharacterMap
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import com.baystudio.droide.core.*
import java.time.Duration
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceTerminalLinkInteractionTest {
    @get:org.junit.Rule val terminalMemoryBudget = com.termux.terminal.TerminalMemoryBudgetTestRule()

    private class Session : DevicePtySessionHandle {
        val input = mutableListOf<String>()
        override val terminalEmulator = DeviceTerminalEmulator({ bytes -> input += bytes.decodeToString() }, 40, 24)
        override val output = MutableStateFlow("")
        override val terminalTitle = terminalEmulator.title
        override val workingDirectory = terminalEmulator.workingDirectory
        override val profileLabel = "test PTY"
        override val status = MutableStateFlow("Ready")
        var destroyed = 0
        override fun start() = Unit
        override fun send(cmd: String) { input += cmd }
        override fun writeRaw(text: String) { input += text }
        override fun sendKeyCode(keyCode: Int, modifiers: Int) = Unit
        override fun resize(columns: Int, rows: Int) { terminalEmulator.resize(columns, rows) }
        override suspend fun refreshWorkspace() = Unit
        override suspend fun execOnce(cmd: String, timeoutMs: Long) = ExecResult(0, "", false)
        override suspend fun execArgv(argv: List<String>, timeoutMs: Long) = ExecResult(0, "", false)
        override fun interrupt() = Unit
        override fun clear() = terminalEmulator.resetAndClear()
        override fun destroy() { destroyed++ }
    }

    private fun mount(container: FrameLayout, session: Session): DeviceTerminalView {
        val view = DeviceTerminalView(container.context)
        container.addView(view, FrameLayout.LayoutParams(480, 300))
        view.attachSession(session)
        view.measure(View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, 480, 300)
        return view
    }

    @Test @Config(sdk = [29, 35])
    fun dedicatedPasteOrdersPendingCompositionAndDeliversOneClipboardItem() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup().visible()
        val root = FrameLayout(controller.get()).also { controller.get().setContentView(it) }
        val session = Session()
        val view = mount(root, session)
        controller.windowFocusChanged(true)
        try {
            assertTrue(view.requestFocus())
            val clipboard = view.context.getSystemService(ClipboardManager::class.java)
            clipboard.setPrimaryClip(ClipData.newPlainText("directory", " /tmp"))
            val down = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_PASTE)
            val up = KeyEvent.changeAction(down, KeyEvent.ACTION_UP)
            val input = requireNotNull(view.onCreateInputConnection(EditorInfo()))
            assertTrue(input.setComposingText("cd", 1))
            assertTrue(input.sendKeyEvent(down))
            input.sendKeyEvent(up)
            assertFalse(input.commitText("cd", 1))
            assertEquals("cd /tmp", session.input.joinToString(""))

            session.input.clear()
            assertTrue(view.dispatchKeyEvent(down))
            assertTrue(view.dispatchKeyEvent(KeyEvent.changeTimeRepeat(down, down.eventTime + 10, 1)))
            assertTrue(view.dispatchKeyEvent(up))
            assertEquals(" /tmp", session.input.joinToString(""))

            for (action in listOf(android.R.id.paste, android.R.id.pasteAsPlainText)) {
                session.input.clear()
                val active = requireNotNull(view.onCreateInputConnection(EditorInfo()))
                assertTrue(active.setComposingText("cd", 1))
                assertTrue(active.performContextMenuAction(action))
                assertFalse(active.performContextMenuAction(action))
                assertEquals("cd /tmp", session.input.joinToString(""))
            }
        } finally {
            view.release()
            root.removeAllViews()
            controller.pause().stop().destroy()
        }
    }

    private fun tapUrl(view: DeviceTerminalView, session: Session, inTopMargin: Boolean = false) {
        val x = (view.width.toFloat() / session.terminalEmulator.columns()) * 8.5f
        val y = if (inTopMargin) 0f else (view.height.toFloat() / session.terminalEmulator.rows()) * 0.7f
        val now = SystemClock.uptimeMillis()
        for ((action, delta) in listOf(MotionEvent.ACTION_DOWN to 0L, MotionEvent.ACTION_UP to 20L)) {
            val event = MotionEvent.obtain(now, now + delta, action, x, y, 0)
            try { view.onTouchEvent(event) } finally { event.recycle() }
        }
    }

    @Test fun browserRoundTripAndViewReplacementKeepPendingInputInTheSameSession() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup().visible()
        val container = FrameLayout(controller.get()).also { controller.get().setContentView(it) }
        val session = Session()
        var view = mount(container, session)
        val url = "https://accounts.example.test/auth?state=A%2BB&redirect_uri=http%3A%2F%2Flocalhost%2F"
        try {
            session.terminalEmulator.appendFromWorker("$url\r\nEnter authorization code:")
            tapUrl(view, session)
            assertEquals(url, shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity.dataString)
            assertTrue(session.input.isEmpty())
            controller.pause().stop()
            view.release(); container.removeView(view)
            controller.start().resume().visible().windowFocusChanged(true)
            view = mount(container, session)
            assertTrue(view.requestFocus())
            requireNotNull(view.onCreateInputConnection(EditorInfo())).commitText("sample-auth-code\n", 1)
            assertEquals("sample-auth-code\r", session.input.joinToString(""))
            assertEquals(0, session.destroyed)
            assertTrue(session.terminalEmulator.snapshotText().contains("Enter authorization code:"))
        } finally { view.release(); container.removeView(view); controller.pause().stop().destroy() }
    }

    @Test fun mouseOwnedTuiCannotAccidentallyOpenItsPrintedUrl() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup().visible()
        val container = FrameLayout(controller.get()).also { controller.get().setContentView(it) }
        val session = Session()
        val view = mount(container, session)
        try {
            session.terminalEmulator.appendFromWorker("https://example.test/\u001b[?1000h")
            tapUrl(view, session)
            assertNull(shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity)
            assertEquals("TUI must receive one press and one release", 2, session.input.size)
            assertTrue(session.input.all { it.startsWith("\u001b[M") })
            assertEquals(0, session.destroyed)
        } finally { view.release(); container.removeView(view); controller.pause().stop().destroy() }
    }

    @Test fun topMarginAndHiddenOrDetachedViewCannotOpenBrowser() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup().visible()
        val container = FrameLayout(controller.get()).also { controller.get().setContentView(it) }
        val session = Session()
        val view = mount(container, session)
        try {
            session.terminalEmulator.appendFromWorker("https://example.test/")
            tapUrl(view, session, inTopMargin = true)
            assertNull(shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity)
            view.visibility = View.INVISIBLE
            tapUrl(view, session)
            assertNull(shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity)
            view.visibility = View.VISIBLE
            container.removeView(view)
            tapUrl(view, session)
            assertNull(shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity)
            assertTrue(session.input.isEmpty())
        } finally { view.release(); controller.pause().stop().destroy() }
    }

    private class ClickProbe(view: View) : View.AccessibilityDelegate() {
        var listeners = 0
        var events = 0
        init {
            view.setOnClickListener { listeners++ }
            view.accessibilityDelegate = this
        }
        override fun sendAccessibilityEvent(host: View, eventType: Int) {
            if (eventType == AccessibilityEvent.TYPE_VIEW_CLICKED) events++
            super.sendAccessibilityEvent(host, eventType)
        }
    }

    private fun withTerminal(
        beforeActivation: (ActivityController<Activity>) -> Unit = {},
        block: (FrameLayout, DeviceTerminalView, Session, InputMethodManager) -> Unit,
    ) {
        val controller = Robolectric.buildActivity(Activity::class.java).setup().visible().windowFocusChanged(true)
        val container = FrameLayout(controller.get()).also {
            it.isFocusableInTouchMode = true
            controller.get().setContentView(it)
        }
        val session = Session()
        val view = mount(container, session)
        val ime = controller.get().getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        try {
            shadowOf(Looper.getMainLooper()).idle()
            container.requestFocus()
            ime.hideSoftInputFromWindow(view.windowToken, 0)
            assertFalse(shadowOf(ime).isSoftInputVisible)
            beforeActivation(controller)
            block(container, view, session, ime)
        } finally {
            view.release()
            container.removeView(view)
            controller.pause().stop().destroy()
        }
    }

    @Test @Config(sdk = [29, 30, 34, 35])
    fun terminalTextProfilesAcceptDirectTypingAndComposition() = withTerminal { _, view, session, _ ->
        assertTrue(view.requestFocus())
        val textModes = CodingKeyboardMode.values().filterNot { it.requestsRawInput() }
        for (mode in textModes) {
            view.applyKeyboardMode(mode)
            val info = EditorInfo()
            val input = requireNotNull(view.onCreateInputConnection(info))
            assertEquals(mode.name, InputType.TYPE_CLASS_TEXT, info.inputType and InputType.TYPE_MASK_CLASS)
            assertEquals(0, info.initialSelStart)
            assertEquals(0, info.initialSelEnd)
            val correctionsOn = mode == CodingKeyboardMode.NORMAL
            val variation = if (correctionsOn) InputType.TYPE_TEXT_VARIATION_NORMAL else InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT
            assertEquals(variation, info.inputType and InputType.TYPE_MASK_VARIATION)
            assertEquals(0, info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING)
            assertEquals(!correctionsOn, info.inputType and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS != 0)
            assertEquals(correctionsOn, info.inputType and InputType.TYPE_TEXT_FLAG_AUTO_CORRECT != 0)
            for (letter in "ls -la | wc -l") {
                val before = session.input.joinToString("")
                assertTrue(input.commitText(letter.toString(), 1))
                assertEquals(before + letter, session.input.joinToString(""))
            }
            assertTrue(input.setComposingText("kon", 1))
            assertTrue(input.setComposingText("こん", 1))
            assertTrue(input.commitText("こんにちは🚀", 1))
            assertTrue(input.finishComposingText())
        }
        assertEquals("ls -la | wc -lこんにちは🚀".repeat(textModes.size), session.input.joinToString(""))
    }

    @Test @Config(sdk = [29, 35])
    fun classicTerminalAcceptsRawKeysAndCanSwitchBackToTextComposition() = withTerminal { _, view, session, _ ->
        assertTrue(view.requestFocus())
        view.applyKeyboardMode(CodingKeyboardMode.CLASSIC)
        val info = EditorInfo()
        val input = requireNotNull(view.onCreateInputConnection(info))
        assertEquals(InputType.TYPE_NULL, info.inputType)
        assertEquals(0, info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING)
        for (code in listOf(KeyEvent.KEYCODE_L, KeyEvent.KEYCODE_S, KeyEvent.KEYCODE_SPACE)) {
            assertTrue(input.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code)))
            input.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        }
        assertEquals("ls ", session.input.joinToString(""))

        view.applyKeyboardMode(CodingKeyboardMode.COMPACT)
        val textInfo = EditorInfo()
        val textInput = requireNotNull(view.onCreateInputConnection(textInfo))
        assertEquals(InputType.TYPE_CLASS_TEXT, textInfo.inputType and InputType.TYPE_MASK_CLASS)
        assertTrue(textInput.setComposingText("ni", 1))
        assertTrue(textInput.commitText("に", 1))
        assertEquals("ls に", session.input.joinToString(""))
    }

    @Test fun terminalPreservesAnExplicitNoLearningRequest() = withTerminal { _, view, _, _ ->
        assertTrue(view.requestFocus())
        val info = EditorInfo().apply { imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING }
        assertNotNull(view.onCreateInputConnection(info))
        assertTrue(info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0)
    }

    @Test fun activationWhileTheWindowIsRegainingFocusStillOpensTheKeyboard() {
        lateinit var restoreWindowFocus: () -> Unit
        withTerminal(beforeActivation = { activity ->
            activity.windowFocusChanged(false)
            restoreWindowFocus = { activity.windowFocusChanged(true) }
        }) { _, view, _, ime ->
            assertFalse(view.hasWindowFocus())
            assertTrue(view.performClick())
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(64))
            assertFalse(shadowOf(ime).isSoftInputVisible)
            restoreWindowFocus()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))
            assertTrue(view.isFocused)
            assertTrue(shadowOf(ime).isSoftInputVisible)
        }
    }

    @Test fun aHiddenTerminalDropsItsWaitingKeyboardActivation() {
        lateinit var restoreWindowFocus: () -> Unit
        withTerminal(beforeActivation = { activity ->
            activity.windowFocusChanged(false)
            restoreWindowFocus = { activity.windowFocusChanged(true) }
        }) { _, view, _, ime ->
            val gate = WorkspaceNativePresentationGate()
            assertTrue(view.performClick())
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(64))
            gate.update(view, presented = false)
            gate.update(view, presented = true)
            assertTrue(view.requestFocus())
            restoreWindowFocus()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))
            assertFalse(shadowOf(ime).isSoftInputVisible)
        }
    }

    @Test @Config(sdk = [29, 30, 34, 35])
    fun replacingSessionCannotOpenKeyboardOrStealFocus() = withTerminal { container, view, _, ime ->
        view.attachSession(Session())
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(shadowOf(ime).isSoftInputVisible)
        assertTrue(container.isFocused)
    }

    @Test @Config(sdk = [29, 30, 34, 35])
    fun abandonedComposingKeyboardCannotWriteToNextTerminal() = withTerminal { _, view, original, _ ->
        assertTrue(view.requestFocus())
        val old = requireNotNull(view.onCreateInputConnection(EditorInfo()))
        assertTrue(old.setComposingText("old command", 1))
        val next = Session()
        view.attachSession(next)
        val current = requireNotNull(view.onCreateInputConnection(EditorInfo()))
        assertFalse(old.commitText("late", 1))
        old.closeConnection()
        assertTrue(current.commitText("new", 1))
        assertTrue(original.input.isEmpty())
        assertEquals(listOf("new"), next.input)
    }

    @Test @Config(sdk = [29, 30, 34, 35])
    fun composingDeleteAndImeActionDeliverOnlyFinalCommand() = withTerminal { _, view, session, _ ->
        assertTrue(view.requestFocus())
        val input = requireNotNull(view.onCreateInputConnection(EditorInfo()))
        assertTrue(input.setComposingText("ni", 1))
        assertTrue(input.deleteSurroundingTextInCodePoints(1, 0))
        assertTrue("Editing a candidate must not erase shell input", session.input.isEmpty())
        assertTrue(input.setComposingText("日本", 1))
        assertTrue(input.performEditorAction(EditorInfo.IME_ACTION_DONE))
        assertEquals("日本\r", session.input.joinToString(""))
    }

    @Suppress("DEPRECATION")
    @Test @Config(sdk = [29, 35])
    fun physicalAndAccessoryInputFollowPendingKeyboardText() = withTerminal { _, view, session, _ ->
        assertTrue(view.requestFocus())
        val previous = requireNotNull(view.onCreateInputConnection(EditorInfo()))
        assertTrue(previous.setComposingText("目录", 1))
        view.sendAccessoryText("/")
        assertFalse(previous.commitText("目录", 1))
        val physicalKey = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_K)
        assertTrue(view.rootView.dispatchKeyEvent(physicalKey))
        view.rootView.dispatchKeyEvent(KeyEvent.changeAction(physicalKey, KeyEvent.ACTION_UP))
        assertEquals("目录/k", session.input.joinToString(""))

        val input = requireNotNull(view.onCreateInputConnection(EditorInfo()))
        assertTrue(input.setComposingText("file", 1))
        assertTrue(view.dispatchKeyEvent(KeyEvent(SystemClock.uptimeMillis(), "-name", -1, 0)))
        assertTrue(input.setComposingText("123", 1))
        view.sendAccessoryKey(KeyEvent.KEYCODE_TAB)
        assertTrue(input.finishComposingText())
        assertEquals("目录/kfile-name123\t", session.input.joinToString(""))
    }

    @Test @Config(sdk = [29, 35])
    fun accessoryTextAndTerminalTouchesEndTheImeReplayCandidate() = withTerminal { _, view, session, _ ->
        assertTrue(view.requestFocus())
        val previous = requireNotNull(view.onCreateInputConnection(EditorInfo()))
        assertTrue(previous.commitText("a", 1))
        assertTrue(previous.setComposingRegion(0, 1))
        view.sendAccessoryText("/")
        assertFalse(previous.setComposingRegion(0, 1))
        assertFalse(previous.commitText("a ", 1))
        assertEquals("a/", session.input.joinToString(""))

        val input = requireNotNull(view.onCreateInputConnection(EditorInfo()))
        assertTrue(input.commitText("next ", 1))
        assertTrue(input.commitText("b", 1))
        assertTrue(input.setComposingRegion(0, 1))
        val now = SystemClock.uptimeMillis()
        val touch = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 8f, 8f, 0)
        try { assertTrue(view.onTouchEvent(touch)) } finally { touch.recycle() }
        assertFalse(input.setComposingRegion(0, 1))
        assertTrue(input.commitText("b ", 1))
        assertEquals("a/next bb ", session.input.joinToString(""))
    }

    @Test fun aControlModifiedCommitIsNotReclaimedAsPreviouslySentLiteralText() = withTerminal { _, view, session, _ ->
        assertTrue(view.requestFocus())
        val modifiers = AccessoryModifierController()
        view.accessoryModifiers = modifiers
        val input = requireNotNull(view.onCreateInputConnection(EditorInfo()))
        modifiers.tap(AccessoryModifier.CTRL)
        assertTrue(input.commitText("c", 1))
        assertFalse(input.setComposingRegion(0, 1))
        assertTrue(input.commitText("c ", 1))
        assertEquals("\u0003c ", session.input.joinToString(""))
    }

    @Suppress("DEPRECATION")
    @Test @Config(sdk = [29, 30, 34, 35])
    fun hardwareStyleKeyboardCanSendMultipleCharacters() = withTerminal { _, view, session, _ ->
        assertTrue(view.requestFocus())
        val input = requireNotNull(view.onCreateInputConnection(EditorInfo()))
        assertTrue(input.sendKeyEvent(KeyEvent(SystemClock.uptimeMillis(), "aé😀", -1, 0)))
        assertTrue(input.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER)))
        assertTrue(input.deleteSurroundingText(1, 1))
        val ctrlC = KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_C, 0, KeyEvent.META_CTRL_ON)
        assertTrue(view.dispatchKeyEvent(ctrlC))
        assertEquals("aé😀\r\u007f\u001b[3~\u0003", session.input.joinToString(""))
    }

    @Test fun accessibilityClickFocusesTerminalWithoutInventingTuiCoordinatesOrOpeningUrl() = withTerminal { _, view, session, ime ->
        session.terminalEmulator.appendFromWorker("https://example.test/\u001b[?1000h")
        val info = view.createAccessibilityNodeInfo()
        try {
            assertTrue(info.isClickable)
            assertTrue(info.actionList.contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK))
        } finally { info.recycle() }
        val clicks = ClickProbe(view)
        assertTrue(view.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, clicks.listeners)
        assertEquals(1, clicks.events)
        assertTrue(view.isFocused)
        assertTrue(shadowOf(ime).isSoftInputVisible)
        assertTrue("Activation has no cell coordinates and must not write TUI input", session.input.isEmpty())
        assertNull(shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity)
    }

    @Test fun touchTuiClickNotifiesOnceWithoutAddingKeyboardOrAnotherPressRelease() = withTerminal { _, view, session, ime ->
        session.terminalEmulator.appendFromWorker("https://example.test/\u001b[?1000h")
        val clicks = ClickProbe(view)
        tapUrl(view, session)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, clicks.listeners)
        assertEquals(1, clicks.events)
        assertEquals(2, session.input.size)
        assertEquals("\u001b[M", session.input[0].take(3))
        assertEquals(' '.code, session.input[0][3].code)
        assertEquals('#'.code, session.input[1][3].code)
        assertFalse(shadowOf(ime).isSoftInputVisible)
        assertNull(shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity)
    }

    @Test fun urlTapNotifiesOnceWithoutSummoningKeyboard() = withTerminal { _, view, session, ime ->
        val url = "https://example.test/"
        session.terminalEmulator.appendFromWorker(url)
        val clicks = ClickProbe(view)
        tapUrl(view, session)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, clicks.listeners)
        assertEquals(1, clicks.events)
        assertEquals(url, shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity.dataString)
        assertNull(shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity)
        assertFalse(shadowOf(ime).isSoftInputVisible)
        assertTrue(session.input.isEmpty())
    }

    @Test fun ordinaryTerminalTapNotifiesOnceAndShowsKeyboard() = withTerminal { _, view, session, ime ->
        val clicks = ClickProbe(view)
        tapUrl(view, session, inTopMargin = true)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, clicks.listeners)
        assertEquals(1, clicks.events)
        assertTrue(view.isFocused)
        assertTrue(shadowOf(ime).isSoftInputVisible)
        assertTrue(session.input.isEmpty())
    }

    @Test fun osc8AuthenticationLabelOpensWithoutWritingToTerminal() = withTerminal { _, view, session, ime ->
        val url = "https://accounts.example.test/auth?state=original%2Bstate%3D"
        session.terminalEmulator.appendFromWorker("\u001b]8;;$url\u0007Click here to authenticate\u001b]8;;\u0007")
        tapUrl(view, session)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(url, shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity.dataString)
        assertFalse(shadowOf(ime).isSoftInputVisible)
        assertTrue(session.input.isEmpty())
    }

    @Test fun selectedLoginFragmentResolvesToWholeUrlWithoutChangingTextSelection() = withTerminal { _, _, session, _ ->
        val url = "https://accounts.example.test/auth?state=" + "a%2Bb%3D".repeat(25)
        val model = session.terminalEmulator
        model.appendFromWorker("\u001b[4;34m" + url.chunked(model.columns()).joinToString("\r\n") + "\u001b[0m")
        val selection = DeviceTerminalEmulator.Selection(2, 1, 8, 1)
        assertEquals(url, model.selectedLink(selection))
        assertEquals(7, model.selectedText(selection).length)
        assertTrue(session.input.isEmpty())
    }

    @Test fun hiddenDetachedDisabledAndReleasedTerminalsRejectActivation() = withTerminal { container, view, session, ime ->
        session.terminalEmulator.appendFromWorker("https://example.test/\u001b[?1000h")
        val clicks = ClickProbe(view)
        fun assertRejected() {
            assertFalse(view.performClick())
            assertFalse(view.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
            tapUrl(view, session)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(0, clicks.listeners)
            assertEquals(0, clicks.events)
            assertFalse(shadowOf(ime).isSoftInputVisible)
            assertTrue(session.input.isEmpty())
            assertNull(shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity)
        }
        view.visibility = View.INVISIBLE
        assertRejected()
        view.visibility = View.VISIBLE
        view.isEnabled = false
        assertRejected()
        view.isEnabled = true
        container.removeView(view)
        assertRejected()
        container.addView(view)
        view.release()
        assertRejected()
    }

    @Test fun queuedTerminalActivationCannotReopenKeyboardAfterHideDetachOrRelease() = withTerminal { container, view, _, ime ->
        assertTrue(view.performClick())
        view.visibility = View.INVISIBLE
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(shadowOf(ime).isSoftInputVisible)
        view.visibility = View.VISIBLE
        assertTrue(view.performClick())
        container.removeView(view)
        container.addView(view)
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse("Detach invalidates even a quick reattach", shadowOf(ime).isSoftInputVisible)
        assertTrue(view.performClick())
        view.release()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(shadowOf(ime).isSoftInputVisible)
    }

    @Test fun terminalDragAndCancelDoNotPublishClicksOrOpenKeyboard() = withTerminal { _, view, session, ime ->
        val clicks = ClickProbe(view)
        val now = SystemClock.uptimeMillis()
        for ((action, x, delta) in listOf(
            Triple(MotionEvent.ACTION_DOWN, 200f, 0L),
            Triple(MotionEvent.ACTION_MOVE, 80f, 40L),
            Triple(MotionEvent.ACTION_UP, 80f, 80L),
        )) {
            val event = MotionEvent.obtain(now, now + delta, action, x, 80f, 0)
            try { view.onTouchEvent(event) } finally { event.recycle() }
        }
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_CANCEL)) {
            val event = MotionEvent.obtain(now + 600, now + 600 + action * 10L, action, 80f, 80f, 0)
            try { view.onTouchEvent(event) } finally { event.recycle() }
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, clicks.listeners)
        assertEquals(0, clicks.events)
        assertFalse(shadowOf(ime).isSoftInputVisible)
        assertTrue(session.input.isEmpty())
    }

    @Test fun physicalMouseKeepsItsOwnPressReleasePath() = withTerminal { _, view, session, ime ->
        session.terminalEmulator.appendFromWorker("https://example.test/\u001b[?1000h")
        val clicks = ClickProbe(view)
        val now = SystemClock.uptimeMillis()
        val pointer = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE }
        val coords = MotionEvent.PointerCoords().apply { x = 20f; y = 20f; pressure = 1f; size = 1f }
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(now, now + action * 20L, action, 1, arrayOf(pointer), arrayOf(coords),
                0, if (action == MotionEvent.ACTION_DOWN) MotionEvent.BUTTON_PRIMARY else 0,
                1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0)
            try { assertTrue(view.onTouchEvent(event)) } finally { event.recycle() }
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(2, session.input.size)
        assertTrue(view.hasFocus())
        val key = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_K)
        view.rootView.dispatchKeyEvent(key)
        view.rootView.dispatchKeyEvent(KeyEvent.changeAction(key, KeyEvent.ACTION_UP))
        assertEquals("k", session.input.last())
        assertEquals(0, clicks.listeners)
        assertEquals(0, clicks.events)
        assertFalse(shadowOf(ime).isSoftInputVisible)
        assertNull(shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity)
    }

    @Test @Config(qualifiers = "w800dp-h720dp-land-mdpi-keysexposed-qwerty")
    fun mouseFocusesTheShellWithoutOpeningTheScreenKeyboard() = withTerminal { _, view, _, ime ->
        val now = SystemClock.uptimeMillis()
        mouse(MotionEvent.ACTION_DOWN, MotionEvent.BUTTON_PRIMARY, down = now, body = view::dispatchTouchEvent)
        mouse(MotionEvent.ACTION_UP, 0, down = now, body = view::dispatchTouchEvent)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(500))
        assertTrue(view.hasFocus())
        assertFalse(shadowOf(ime).isSoftInputVisible)
    }

    @Test fun physicalMouseReportsItsActualButtonAndWheelAxis() = withTerminal { _, view, session, _ ->
        session.terminalEmulator.appendFromWorker("\u001b[?1000h\u001b[?1006h")
        mouse(MotionEvent.ACTION_DOWN, MotionEvent.BUTTON_SECONDARY, body = view::dispatchTouchEvent)
        mouse(MotionEvent.ACTION_UP, 0, body = view::dispatchTouchEvent)
        hardwareMouse(MotionEvent.ACTION_SCROLL, 0, horizontal = -1f, body = view::dispatchGenericMotionEvent)
        hardwareMouse(MotionEvent.ACTION_SCROLL, 0, horizontal = 1f, body = view::dispatchGenericMotionEvent)
        val cell = session.input.first().substringAfter(';').dropLast(1)
        assertEquals(listOf("\u001b[<2;${cell}M", "\u001b[<2;${cell}m", "\u001b[<66;${cell}M", "\u001b[<67;${cell}M"), session.input)
        mouse(MotionEvent.ACTION_UP, 0, body = view::dispatchTouchEvent)
        assertEquals(4, session.input.size)
    }

    @Test @Config(sdk = [29, 30, 34, 35])
    fun movingKeyboardFocusPreservesTheMouseReleaseAndRevokesTheOldIme() = withTerminal { container, view, session, _ ->
        session.terminalEmulator.appendFromWorker("\u001b[?1000h\u001b[?1006h")
        assertTrue(view.requestFocus())
        mouse(MotionEvent.ACTION_DOWN, MotionEvent.BUTTON_PRIMARY, body = view::dispatchTouchEvent)
        assertTrue(view.isFocused)
        val previousIme = requireNotNull(view.onCreateInputConnection(EditorInfo()))
        assertTrue(container.requestFocus())
        previousIme.commitText("stale", 1)
        mouse(MotionEvent.ACTION_UP, 0, body = view::dispatchTouchEvent)
        val down = session.input.first()
        assertTrue(down.startsWith("\u001b[<0;") && down.endsWith('M'))
        assertEquals(listOf(down, down.dropLast(1) + "m"), session.input)
        assertTrue(container.isFocused)
    }

    @Test @Config(sdk = [29, 30, 34, 35])
    fun hidingATerminalEndsTheDragAtItsLastCellOnlyOnce() = withTerminal { _, view, session, _ ->
        session.terminalEmulator.appendFromWorker("\u001b[?1002h\u001b[?1006h")
        mouse(MotionEvent.ACTION_DOWN, MotionEvent.BUTTON_PRIMARY, body = view::dispatchTouchEvent)
        hardwareMouse(MotionEvent.ACTION_MOVE, MotionEvent.BUTTON_PRIMARY, x = 120f, y = 30f, body = view::dispatchTouchEvent)
        val drag = session.input.last()
        assertTrue(drag.startsWith("\u001b[<32;"))
        view.visibility = View.INVISIBLE
        view.visibility = View.VISIBLE
        mouse(MotionEvent.ACTION_UP, 0, body = view::dispatchTouchEvent)
        assertEquals(3, session.input.size)
        assertEquals("\u001b[<0;" + drag.substringAfter(';').dropLast(1) + "m", session.input.last())
    }

    @Test @Config(sdk = [29, 30, 34, 35])
    fun switchingSessionsFinishesOnlyTheOldMouseGesture() = withTerminal { _, view, first, _ ->
        val replacement = Session()
        val tracking = "\u001b[?1000h\u001b[?1006h"
        first.terminalEmulator.appendFromWorker(tracking)
        replacement.terminalEmulator.appendFromWorker(tracking)
        mouse(MotionEvent.ACTION_DOWN, MotionEvent.BUTTON_SECONDARY, down = 1, body = view::dispatchTouchEvent)
        val down = first.input.single()
        view.attachSession(replacement)
        assertEquals(listOf(down, down.dropLast(1) + "m"), first.input)
        mouse(MotionEvent.ACTION_DOWN, MotionEvent.BUTTON_PRIMARY, down = 2, body = view::dispatchTouchEvent)
        val nextDown = replacement.input.single()
        mouse(MotionEvent.ACTION_UP, 0, down = 1, body = view::dispatchTouchEvent)
        assertEquals(listOf(nextDown), replacement.input)
        mouse(MotionEvent.ACTION_CANCEL, 0, down = 2, body = view::dispatchTouchEvent)
        view.release()
        assertEquals(listOf(nextDown, nextDown.dropLast(1) + "m"), replacement.input)
    }

    @Test fun physicalDeadKeyComposesAndCannotLeakIntoAnotherSession() = withTerminal { _, view, session, _ ->
        view.requestFocus()
        val grave = object : KeyEvent(ACTION_DOWN, KEYCODE_GRAVE) {
            override fun getUnicodeChar(metaState: Int) = KeyCharacterMap.COMBINING_ACCENT or 0x02CB
        }
        fun key(code: Int) { view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code)) }
        view.dispatchKeyEvent(grave)
        key(KeyEvent.KEYCODE_A)
        assertEquals(listOf("à"), session.input)
        view.dispatchKeyEvent(grave)
        key(KeyEvent.KEYCODE_DEL)
        key(KeyEvent.KEYCODE_A)
        assertEquals(listOf("à", "a"), session.input)
        view.dispatchKeyEvent(grave)
        view.dispatchKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_C, 0, KeyEvent.META_CTRL_ON))
        assertEquals("\u0003", session.input.last())
        view.dispatchKeyEvent(grave)
        val next = Session()
        view.attachSession(next)
        key(KeyEvent.KEYCODE_A)
        assertEquals(listOf("a"), next.input)
    }

}

/** Test fixture only: production PTY readers decode off the Android Looper. */
private fun com.baystudio.droide.core.DeviceTerminalEmulator.appendFromWorker(text: String) =
    kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.Default) { appendText(text) }
