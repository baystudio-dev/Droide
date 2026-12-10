package com.baystudio.droide.ui

import android.app.Activity
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.ActionMode
import android.view.KeyEvent
import android.view.Menu
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import com.baystudio.droide.core.DeviceTerminalEmulator
import com.baystudio.droide.core.NativePtyTerminalSession
import com.termux.terminal.TerminalEmulator
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import com.termux.view.DroideSelectionText
import com.termux.view.TerminalViewClient
import java.lang.reflect.Proxy
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Exercises the pinned selection controller and app container without a terminal process. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29, 35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeTerminalSelectionR67Test {
    @get:org.junit.Rule val terminalMemoryBudget = com.termux.terminal.TerminalMemoryBudgetTestRule()

    @Test fun nativeTerminalOffersTextInputAndRetiresItWhenSelectionTakesFocus() = surface { s ->
        assertTrue(s.view.requestFocus())
        val info = EditorInfo()
        val input = requireNotNull(s.view.onCreateInputConnection(info))
        assertEquals(InputType.TYPE_CLASS_TEXT, info.inputType and InputType.TYPE_MASK_CLASS)
        assertEquals(InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT, info.inputType and InputType.TYPE_MASK_VARIATION)
        assertEquals(0, info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING)
        assertTrue(info.inputType and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS != 0)
        assertEquals(0, info.initialSelStart)
        assertEquals(0, info.initialSelEnd)
        assertTrue(input.setComposingText("é語", 1))
        assertTrue(s.view.terminalView.requestFocus())
        assertFalse(input.commitText("stale", 1))
        assertTrue(s.view.requestFocus())
        val active = requireNotNull(s.view.onCreateInputConnection(EditorInfo()))
        assertTrue(active.commitText("é語", 1))
        assertFalse(input.finishComposingText())
    }

    @Test fun reTappingTheNativeTerminalKeepsItsPendingComposition() = surface { s ->
        assertTrue(s.view.requestFocus())
        val input = requireNotNull(s.view.onCreateInputConnection(EditorInfo()))
        assertTrue(input.setComposingText("pending", 1))
        tapTerminal(s.view)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(350))
        assertTrue(s.view.isFocused)
        assertNotNull(s.view.imeOwner.insertPendingText)
        assertEquals("pending", input.getTextBeforeCursor(7, 0)?.toString())
    }

    @Test fun nativeTapCanWaitUntilTheWindowHasInputFocus() = surface { s ->
        val ime = s.view.context.getSystemService(InputMethodManager::class.java)
        s.activity.windowFocusChanged(false)
        tapTerminal(s.view)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(320))
        assertFalse(shadowOf(ime).isSoftInputVisible)
        s.activity.windowFocusChanged(true)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))
        assertTrue(s.view.isFocused)
        assertTrue(shadowOf(ime).isSoftInputVisible)
    }

    private fun tapTerminal(view: DroideNativeTerminalView) {
        val now = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(now, now, action, 8f, 8f, 0)
            try { assertTrue(view.dispatchTouchEvent(event)) } finally { event.recycle() }
        }
    }

    @Suppress("DEPRECATION")
    @Test fun nativeTerminalOrdersTextAccessoryAndPhysicalInputOnTheActiveSession() = surface { s ->
        val seen = StringBuilder()
        val client = DroideTerminalViewClient(s.view.context, { s.view.terminalView }, inputViewProvider = { s.view })
        s.view.setTerminalViewClient(object : TerminalViewClient by client {
            override fun onCodePoint(codePoint: Int, ctrlDown: Boolean, session: TerminalSession): Boolean {
                assertSame(s.session, session)
                seen.appendCodePoint(codePoint)
                return true
            }
            override fun onKeyDown(keyCode: Int, e: KeyEvent, session: TerminalSession): Boolean {
                if (e.action != KeyEvent.ACTION_MULTIPLE) return client.onKeyDown(keyCode, e, session)
                assertSame(s.session, session)
                seen.append(e.characters)
                return true
            }
        })
        assertTrue(s.view.requestFocus())
        val previous = requireNotNull(s.view.onCreateInputConnection(EditorInfo()))
        assertTrue(previous.setComposingText("δοκιμή", 1))
        s.view.inputCodePoint('/'.code, false, false)
        assertFalse(previous.commitText("δοκιμή", 1))
        val physicalKey = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_K)
        assertTrue(s.view.dispatchKeyEvent(physicalKey))
        s.view.dispatchKeyEvent(KeyEvent.changeAction(physicalKey, KeyEvent.ACTION_UP))
        assertEquals("δοκιμή/k", seen.toString())

        val input = requireNotNull(s.view.onCreateInputConnection(EditorInfo()))
        assertTrue(input.setComposingText("日本", 1))
        assertTrue(s.view.dispatchKeyEvent(KeyEvent(SystemClock.uptimeMillis(), "-v2🚀", -1, 0)))
        assertTrue(input.finishComposingText())
        assertEquals("δοκιμή/k日本-v2🚀", seen.toString())

        assertTrue(input.commitText("a", 1))
        assertTrue(input.setComposingRegion(0, 1))
        s.view.inputCodePoint('/'.code, false, false)
        assertFalse(input.setComposingRegion(0, 1))
        assertFalse(input.commitText("a ", 1))
        val current = requireNotNull(s.view.onCreateInputConnection(EditorInfo()))
        assertTrue(current.commitText("next ", 1))
        assertEquals("δοκιμή/k日本-v2🚀a/next ", seen.toString())
    }

    @Test fun nativeCopyUsesRenderedCoordinatesWithoutTheMenusExtraTrim() = surface { s ->
        runBlocking(Dispatchers.Default) { s.model.appendText("  \u03bb\uD83D\uDE00\r\n\r\nend  ") }
        s.select(0, 0, 5, 2)
        val expected = s.emulator.getSelectedText(0, 0, 5, 2)
        assertTrue(expected.startsWith("  "))
        assertEquals(expected, DroideSelectionText.getSelectedText(s.view.terminalView))
        s.click(1)
        assertEquals(listOf(s.session to expected), s.copied)
        assertFalse(s.view.terminalView.isSelectingText)
        // Selection reads rendered TerminalBuffer text. Trailing row spaces remain an upstream limit.
    }

    @Test fun copyLinkFromMiddleRowCopiesTheWholeLoginUrl() = surface { s ->
        val url = "https://accounts.example.test/auth?state=" + "a%2Bb%2Fc_".repeat(25)
        runBlocking(Dispatchers.Default) { s.model.appendText("\u001b[4;34m" +
            url.chunked(s.emulator.mColumns).joinToString("\r\n") + "\u001b[0m") }
        s.select(2, 1, 8, 1)
        val mode = s.root.mode!!
        s.root.callback!!.onPrepareActionMode(mode, mode.menu)
        assertTrue(mode.menu.findItem(NativeTerminalSelectionCallback.ACTION_COPY_LINK).isVisible)
        s.click(NativeTerminalSelectionCallback.ACTION_COPY_LINK)
        assertEquals(listOf(s.session to url), s.copied)
        assertFalse(s.view.terminalView.isSelectingText)
    }

    @Test fun copyLinkFromOsc8LabelKeepsExactTargetAndAllowsRetry() = surface { s ->
        val url = "https://accounts.example.test/auth?state=a%2Bb%3D"
        runBlocking(Dispatchers.Default) { s.model.appendText("\u001b]8;;$url\u0007Click here\u001b]8;;\u0007") }
        s.select(0, 0, 4, 0)
        s.root.callback!!.onPrepareActionMode(s.root.mode!!, s.root.mode!!.menu)
        s.acceptCopy = false
        s.click(NativeTerminalSelectionCallback.ACTION_COPY_LINK)
        assertTrue(s.view.terminalView.isSelectingText)
        s.acceptCopy = true
        s.click(NativeTerminalSelectionCallback.ACTION_COPY_LINK)
        assertEquals(listOf(s.session to url, s.session to url), s.copied)
    }

    @Test fun changedLinkOrRetiredSelectionCannotCopyAnotherTarget() = surface { s ->
        runBlocking(Dispatchers.Default) { s.model.appendText("\u001b]8;;https://example.test/first\u0007link\u001b]8;;\u0007") }
        s.select(0, 0, 3, 0)
        val mode = s.root.mode!!
        val callback = s.root.callback!!
        callback.onPrepareActionMode(mode, mode.menu)
        runBlocking(Dispatchers.Default) { s.model.appendText("\u001b[1;1H\u001b]8;;https://example.test/second\u0007link\u001b]8;;\u0007") }
        s.click(NativeTerminalSelectionCallback.ACTION_COPY_LINK)
        assertTrue(s.copied.isEmpty())
        s.view.attachSession(s.newSession())
        callback.onActionItemClicked(mode, mode.menu.findItem(NativeTerminalSelectionCallback.ACTION_COPY_LINK))
        assertTrue(s.copied.isEmpty())
    }

    @Test fun openLinkFromSelectionUsesFullTargetAndEndsSelection() = surface { s ->
        val url = "https://accounts.example.test/auth?state=a%2Bb%3D"
        runBlocking(Dispatchers.Default) { s.model.appendText("\u001b]8;;$url\u0007Click here\u001b]8;;\u0007") }
        s.select(0, 0, 4, 0)
        s.root.callback!!.onPrepareActionMode(s.root.mode!!, s.root.mode!!.menu)
        s.click(NativeTerminalSelectionCallback.ACTION_OPEN_LINK)
        val intent = org.robolectric.Shadows.shadowOf(s.view.context as Activity).nextStartedActivity
        assertEquals(url, intent.dataString)
        assertFalse(s.view.terminalView.isSelectingText)
        assertTrue(s.copied.isEmpty())
    }

    @Test fun failedCopyKeepsNativeHandlesAndRetrySucceeds() = surface { s ->
        runBlocking(Dispatchers.Default) { s.model.appendText("  text") }
        s.acceptCopy = false
        s.select(0, 0, 5, 0)
        s.click(1)
        assertTrue(s.view.terminalView.isSelectingText)
        assertEquals(1, s.copied.size)
        s.acceptCopy = true
        s.click(1)
        assertEquals(2, s.copied.size)
        assertFalse(s.view.terminalView.isSelectingText)
    }

    @Test fun oldMenuCannotCopyOrPasteAfterSessionSwitchAndReturn() = surface { s ->
        s.select(0, 0, 1, 0)
        val callback = s.root.callback!!
        val mode = s.root.mode!!
        val replacement = s.newSession()
        s.view.attachSession(replacement)
        s.view.attachSession(s.session)
        callback.onActionItemClicked(mode, mode.menu.findItem(1))
        callback.onActionItemClicked(mode, mode.menu.findItem(2))
        assertTrue(s.copied.isEmpty())
        assertTrue(s.pasted.isEmpty())
    }

    @Test fun oldMenuCannotCopyAfterCallbackReplacementHideDetachOrRelease() = surface { s ->
        s.select(0, 0, 1, 0)
        val callback = s.root.callback!!
        val mode = s.root.mode!!
        s.view.copySelection = { _, _ -> fail("Replacement must not receive old menu"); false }
        callback.onActionItemClicked(mode, mode.menu.findItem(1))
        s.view.visibility = View.GONE
        s.view.visibility = View.VISIBLE
        callback.onActionItemClicked(mode, mode.menu.findItem(2))
        s.root.removeView(s.view)
        callback.onActionItemClicked(mode, mode.menu.findItem(1))
        s.view.release()
        callback.onActionItemClicked(mode, mode.menu.findItem(2))
        assertTrue(s.copied.isEmpty())
        assertTrue(s.pasted.isEmpty())
    }

    @Test fun nativeMenuPasteKeepsOwnerCallbackAndNormalSelectionLifecycle() = surface { s ->
        s.select(0, 0, 1, 0)
        // Upstream may disable Paste when no clipboard is present; invoke callback as a dispatch test.
        s.click(2)
        assertEquals(listOf(s.session), s.pasted)
        assertFalse(s.view.terminalView.isSelectingText)
        assertTrue(s.copied.isEmpty())
    }

    @Test fun middleMouseReroutesOnceAndCannotReplayIntoReplacementSession() = surface { s ->
        mouse(MotionEvent.ACTION_DOWN, MotionEvent.BUTTON_TERTIARY) { assertTrue(s.view.dispatchTouchEvent(it)) }
        assertEquals(listOf(s.session), s.pasted)
        s.view.attachSession(s.newSession())
        mouse(MotionEvent.ACTION_BUTTON_PRESS, MotionEvent.BUTTON_TERTIARY, MotionEvent.BUTTON_TERTIARY) {
            assertTrue(s.view.dispatchGenericMotionEvent(it))
        }
        repeat(4) {
            mouse(MotionEvent.ACTION_MOVE, MotionEvent.BUTTON_TERTIARY) { assertTrue(s.view.dispatchTouchEvent(it)) }
        }
        mouse(MotionEvent.ACTION_UP, 0) { assertTrue(s.view.dispatchTouchEvent(it)) }
        assertEquals(listOf(s.session), s.pasted)
        s.root.removeView(s.view)
        mouse(MotionEvent.ACTION_DOWN, MotionEvent.BUTTON_TERTIARY, down = 2) { s.view.dispatchTouchEvent(it) }
        assertEquals(listOf(s.session), s.pasted)
    }

    @Test fun pasteRoutesFlushTheWordBeforeTheOwnerPastes() = surface { s ->
        val events = mutableListOf<String>()
        s.beforePaste = { events += "paste" }
        val clipboard = s.view.context.getSystemService(ClipboardManager::class.java)
        clipboard.setPrimaryClip(ClipData.newPlainText("test", "paste"))
        val client = DroideTerminalViewClient(s.view.context, { s.view.terminalView }, inputViewProvider = { s.view })
        s.view.setTerminalViewClient(object : TerminalViewClient by client {
            override fun onCodePoint(codePoint: Int, ctrlDown: Boolean, session: TerminalSession): Boolean {
                events += String(Character.toChars(codePoint))
                return true
            }
        })
        assertTrue(s.view.requestFocus())
        val down = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_PASTE)
        val up = KeyEvent.changeAction(down, KeyEvent.ACTION_UP)
        val routes: List<(InputConnection) -> Unit> = listOf(
            {
                mouse(MotionEvent.ACTION_DOWN, MotionEvent.BUTTON_TERTIARY, body = s.view::dispatchTouchEvent)
                mouse(MotionEvent.ACTION_UP, 0, body = s.view::dispatchTouchEvent)
            },
            {
                assertTrue(s.view.dispatchKeyEvent(down))
                assertTrue(s.view.dispatchKeyEvent(KeyEvent.changeTimeRepeat(down, down.eventTime + 10, 1)))
                assertTrue(s.view.dispatchKeyEvent(up))
            },
            { input ->
                assertTrue(input.sendKeyEvent(down))
                input.sendKeyEvent(up)
            },
            { input -> assertTrue(input.performContextMenuAction(android.R.id.paste)) },
            { input -> assertTrue(input.performContextMenuAction(android.R.id.pasteAsPlainText)) },
            {
                longPressTerminal(s.view)
                assertTrue(s.view.terminalView.isSelectingText)
                s.click(2)
            },
        )
        for (paste in routes) {
            val input = requireNotNull(s.view.onCreateInputConnection(EditorInfo()))
            assertTrue(input.setComposingText("cd", 1))
            paste(input)
            assertFalse(input.commitText("cd", 1))
            assertFalse(input.performContextMenuAction(android.R.id.paste))
            assertEquals(listOf("c", "d", "paste"), events)
            events.clear()
        }
    }

    @Test fun longPressThatStartedOnAnotherSessionKeepsTheCurrentWordInTheKeyboard() = surface { s ->
        val replacement = s.newSession()
        lateinit var input: InputConnection
        longPressTerminal(s.view) {
            s.view.attachSession(replacement)
            assertTrue(s.view.requestFocus())
            input = requireNotNull(s.view.onCreateInputConnection(EditorInfo()))
            assertTrue(input.setComposingText("current", 1))
        }
        assertFalse(s.view.terminalView.isSelectingText)
        assertEquals("current", input.getTextBeforeCursor(7, 0)?.toString())
    }

    @Test fun emptyNativeClipboardKeepsPendingCompositionEditable() = surface { s ->
        val context = s.view.context
        val job = SupervisorJob()
        val owner = NativePtyTerminalSession(context, context.cacheDir, CoroutineScope(job))
        try {
            // Supply an existing emulator so the owner never spawns a shell for this test.
            TerminalSession::class.java.getDeclaredField("mEmulator").apply { isAccessible = true }
                .set(owner.nativePtySession, s.emulator)
            s.view.attachSession(owner.nativePtySession)
            s.view.pasteClipboard = owner::pasteFromClipboard
            val clipboard = context.getSystemService(ClipboardManager::class.java)
            clipboard.clearPrimaryClip()
            assertTrue(s.view.requestFocus())
            val input = requireNotNull(s.view.onCreateInputConnection(EditorInfo()))
            assertTrue(input.setComposingText("cd", 1))
            assertTrue(input.performContextMenuAction(android.R.id.paste))
            assertEquals("cd", input.getTextBeforeCursor(2, 0)?.toString())
            clipboard.setPrimaryClip(ClipData.newPlainText("empty", ""))
            assertTrue(input.performContextMenuAction(android.R.id.paste))
            assertTrue(input.setComposingText("pwd", 1))
            assertEquals("pwd", input.getTextBeforeCursor(3, 0)?.toString())
        } finally {
            owner.destroy()
            job.cancel()
        }
    }

    private fun longPressTerminal(view: View, afterDown: () -> Unit = {}) {
        val downTime = SystemClock.uptimeMillis()
        fun touch(action: Int) {
            val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, 15f, 19f, 0)
            try { view.dispatchTouchEvent(event) } finally { event.recycle() }
        }
        touch(MotionEvent.ACTION_DOWN)
        afterDown()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1300))
        touch(MotionEvent.ACTION_UP)
    }

    private class CapturingRoot(context: android.content.Context) : FrameLayout(context) {
        var callback: ActionMode.Callback? = null
        var mode: TestMode? = null
        override fun startActionModeForChild(originalView: View, callback: ActionMode.Callback, type: Int): ActionMode? {
            assertEquals(ActionMode.TYPE_FLOATING, type)
            this.callback = callback
            val mode = TestMode(context)
            this.mode = mode
            return mode.takeIf { callback.onCreateActionMode(it, it.menu) }
        }
    }

    @Test @Config(qualifiers = "w800dp-h720dp-land-mdpi-keysexposed-qwerty")
    fun mouseFocusesTheLocalShellWithoutOpeningTheScreenKeyboard() = surface { s ->
        val ime = s.view.context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
        val clock = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        ime.hideSoftInputFromWindow(s.view.windowToken, 0)
        clock.idleFor(java.time.Duration.ofMillis(500))
        val now = SystemClock.uptimeMillis()
        mouse(MotionEvent.ACTION_DOWN, MotionEvent.BUTTON_PRIMARY, down = now, body = s.view::dispatchTouchEvent)
        mouse(MotionEvent.ACTION_UP, 0, down = now, body = s.view::dispatchTouchEvent)
        clock.idleFor(java.time.Duration.ofMillis(500))
        assertTrue(s.view.hasFocus())
        assertFalse(org.robolectric.Shadows.shadowOf(ime).isSoftInputVisible)
    }

    @Test fun horizontalWheelReachesTheProgramAndContextClickDoesNotReleaseTheLeftButton() = surface { s ->
        runBlocking(Dispatchers.Default) { s.model.appendText("\u001b[?1000h\u001b[?1006h") }
        mouse(MotionEvent.ACTION_DOWN, MotionEvent.BUTTON_SECONDARY, body = s.view::dispatchTouchEvent)
        mouse(MotionEvent.ACTION_UP, 0, body = s.view::dispatchTouchEvent)
        assertTrue(s.reports.isEmpty())
        hardwareMouse(MotionEvent.ACTION_SCROLL, 0, horizontal = 1f, body = s.view::dispatchGenericMotionEvent)
        assertTrue(s.reports.single().startsWith("\u001b[<67;"))
        hardwareMouse(MotionEvent.ACTION_SCROLL, 0, vertical = 1f, body = s.view::dispatchGenericMotionEvent)
        assertEquals(3, s.reports.count { it.startsWith("\u001b[<64;") })
    }

    private class Surface(val view: DroideNativeTerminalView, val root: CapturingRoot, val activity: ActivityController<Activity>,
        val model: DeviceTerminalEmulator, val emulator: TerminalEmulator, val reports: List<String>) {
        val copied = mutableListOf<Pair<TerminalSession, String>>()
        val pasted = mutableListOf<TerminalSession>()
        var beforePaste: () -> Unit = {}
        var acceptCopy = true
        val session = newSession()
        fun newSession(): TerminalSession {
            val delegate = Proxy.newProxyInstance(TerminalSessionClient::class.java.classLoader,
                arrayOf(TerminalSessionClient::class.java)) { _, method, args ->
                if (method.name == "onPasteTextFromClipboard") {
                    beforePaste()
                    pasted += args!![0] as TerminalSession
                }
                null
            } as TerminalSessionClient
            val session = TerminalSession("unused", "/", emptyArray(), emptyArray(), 100, delegate)
            TerminalSession::class.java.getDeclaredField("mEmulator").apply { isAccessible = true }.set(session, emulator)
            return session
        }
        fun select(x1: Int, y1: Int, x2: Int, y2: Int) {
            assertTrue(view.terminalView.requestFocus())
            val now = SystemClock.uptimeMillis()
            val event = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 4f, 4f, 0)
            try { view.terminalView.startTextSelectionMode(event) } finally { event.recycle() }
            assertTrue(view.terminalView.isSelectingText)
            // Fixture-only reflection positions real handles exactly; production bridge uses package API.
            val controller = view.terminalView.javaClass.getDeclaredMethod("getTextSelectionCursorController")
                .apply { isAccessible = true }.invoke(view.terminalView)
            for ((name, value) in mapOf("mSelX1" to x1, "mSelY1" to y1, "mSelX2" to x2, "mSelY2" to y2)) {
                controller.javaClass.getDeclaredField(name).apply { isAccessible = true }.setInt(controller, value)
            }
            controller.javaClass.getDeclaredField("mShowStartTime").apply { isAccessible = true }
                .setLong(controller, System.currentTimeMillis() - 1_000)
        }
        fun click(id: Int) {
            val mode = root.mode!!
            assertTrue(root.callback!!.onActionItemClicked(mode, mode.menu.findItem(id)))
        }
    }

    private fun surface(body: (Surface) -> Unit) {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().visible()
        val view = DroideNativeTerminalView(activity.get())
        val reports = mutableListOf<String>()
        val model = DeviceTerminalEmulator({ reports += it.decodeToString() }, 80, 24)
        val emulator = DeviceTerminalEmulator::class.java.getDeclaredField("emulator")
            .apply { isAccessible = true }.get(model) as TerminalEmulator
        val root = CapturingRoot(activity.get())
        val s = Surface(view, root, activity, model, emulator, reports)
        view.setTerminalViewClient(DroideTerminalViewClient(activity.get(), { view.terminalView }, inputViewProvider = { view }))
        view.setTextSize(14)
        view.copySelection = { session, text -> s.copied += session to text; s.acceptCopy }
        view.pasteClipboard = { session, prepare -> if (prepare()) session.onPasteTextFromClipboard() }
        root.addView(view, FrameLayout.LayoutParams(320, 480))
        activity.get().setContentView(root)
        root.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, 320, 480)
        view.attachSession(s.session)
        activity.windowFocusChanged(true)
        try { body(s) } finally {
            view.terminalView.stopTextSelectionMode()
            view.release()
            root.removeAllViews()
            activity.pause().stop().destroy()
        }
    }
}
