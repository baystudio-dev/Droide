package com.baystudio.droide.ui

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import com.baystudio.droide.core.CodeStyleProfile
import com.baystudio.droide.core.IndentStyle
import io.github.rosemoe.sora.event.SelectionChangeEvent
import java.time.Duration
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29, 35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class EditorHardwareInputTest {
    private fun withEditor(keyboardType: Int = Configuration.KEYBOARD_QWERTY, body: (DroideCodeEditor) -> Unit) {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().visible()
        val context = activity.get()
        val configured = context.createConfigurationContext(Configuration(context.resources.configuration).apply {
            keyboard = keyboardType
            hardKeyboardHidden = if (keyboardType == Configuration.KEYBOARD_NOKEYS)
                Configuration.HARDKEYBOARDHIDDEN_YES else Configuration.HARDKEYBOARDHIDDEN_NO
        })
        val root = FrameLayout(context)
        val editor = DroideCodeEditor(configured, "plaintext", codeStyle = CodeStyleProfile(IndentStyle.SPACES, 4, 4, 8, "test"))
        editor.setText("recovered draft")
        root.addView(editor, FrameLayout.LayoutParams(320, 220))
        context.setContentView(root)
        activity.windowFocusChanged(true)
        try {
            settle()
            assertTrue(editor.requestFocus())
            body(editor)
        } finally {
            root.removeAllViews()
            editor.release()
            activity.pause().stop().destroy()
        }
    }

    private fun settle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))

    private fun click(editor: DroideCodeEditor, column: Int, meta: Int = 0) {
        val x = editor.getCharOffsetX(0, column) + 0.25f
        val y = editor.getCharOffsetY(0, column) - editor.rowHeight / 2f
        val time = SystemClock.uptimeMillis()
        hardwareMouse(MotionEvent.ACTION_DOWN, MotionEvent.BUTTON_PRIMARY, down = time, x = x, y = y, meta = meta, body = editor::dispatchTouchEvent)
        hardwareMouse(MotionEvent.ACTION_UP, 0, down = time, x = x, y = y, meta = meta, body = editor::dispatchTouchEvent)
    }

    private fun type(editor: DroideCodeEditor, key: Int) {
        // Sora lays out setText() on a worker. Advancing the simulated UI clock
        // alone cannot make the native view editable on a busy test host.
        val deadline = System.nanoTime() + Duration.ofSeconds(3).toNanos()
        while (!editor.isEditable && System.nanoTime() < deadline) {
            Thread.sleep(5)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
        }
        assertTrue("Layout must be ready for a hardware key", editor.isEditable)
        assertTrue(editor.hasFocus())
        val now = SystemClock.uptimeMillis()
        val down = KeyEvent(now, now, KeyEvent.ACTION_DOWN, key, 0, 0, 27, 0, 0, InputDevice.SOURCE_KEYBOARD)
        editor.rootView.dispatchKeyEvent(down)
        editor.rootView.dispatchKeyEvent(KeyEvent.changeAction(down, KeyEvent.ACTION_UP))
    }

    @Test fun mouseAloneCanOpenTheScreenKeyboard() = withEditor(Configuration.KEYBOARD_NOKEYS) { editor ->
        val ime = editor.context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        ime.hideSoftInputFromWindow(editor.windowToken, 0)
        settle()
        assertFalse(shadowOf(ime).isSoftInputVisible)
        click(editor, 3)
        settle()
        assertTrue(shadowOf(ime).isSoftInputVisible)
    }

    @Test fun shiftClickPreservesTheAnchorInBothDirectionsAndReplacementCanBeUndone() = withEditor { editor ->
        click(editor, 2)
        click(editor, 8, KeyEvent.META_SHIFT_ON)
        assertEquals(2 to 8, editor.cursor.left to editor.cursor.right)
        click(editor, 1, KeyEvent.META_SHIFT_ON)
        assertEquals(1 to 2, editor.cursor.left to editor.cursor.right)
        type(editor, KeyEvent.KEYCODE_B)
        assertEquals("rbcovered draft", editor.text.toString())
        editor.undo()
        assertEquals("recovered draft", editor.text.toString())
    }

    @Test fun onlyAnAccentSelectedByTheKeyboardComposesWithTheNextKey() = withEditor { editor ->
        editor.setText("´")
        settle()
        editor.setSelectionOffsets(0, 1)
        type(editor, KeyEvent.KEYCODE_E)
        assertEquals("e", editor.text.toString())
        editor.setText("´")
        settle()
        editor.setSelectionRegion(0, 0, 0, 1, SelectionChangeEvent.CAUSE_DEAD_KEYS)
        type(editor, KeyEvent.KEYCODE_E)
        assertEquals("é", editor.text.toString())
        editor.setText("´")
        settle()
        editor.setSelectionRegion(0, 0, 0, 1, SelectionChangeEvent.CAUSE_DEAD_KEYS)
        type(editor, KeyEvent.KEYCODE_1)
        assertEquals("´1", editor.text.toString())
    }

    @Test fun mouseRespectsThePhysicalKeyboardPreferenceAndFingerTapStillActivatesTheIme() = withEditor { editor ->
        val resolver = editor.context.contentResolver
        val name = "show_ime_with_hard_keyboard"
        val original = Settings.Secure.getString(resolver, name)
        val ime = editor.context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        try {
            Settings.Secure.putInt(resolver, name, 0)
            ime.hideSoftInputFromWindow(editor.windowToken, 0)
            settle()
            click(editor, 3)
            settle()
            assertFalse(shadowOf(ime).isSoftInputVisible)
            val now = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val tap = MotionEvent.obtain(now, now + action * 16L, action, 80f, 12f, 0)
                try { editor.dispatchTouchEvent(tap) } finally { tap.recycle() }
            }
            settle()
            assertTrue(shadowOf(ime).isSoftInputVisible)
            ime.hideSoftInputFromWindow(editor.windowToken, 0)
            settle()
            Settings.Secure.putInt(resolver, name, 1)
            click(editor, 4)
            settle()
            assertTrue(shadowOf(ime).isSoftInputVisible)
        } finally { Settings.Secure.putString(resolver, name, original) }
    }
}
