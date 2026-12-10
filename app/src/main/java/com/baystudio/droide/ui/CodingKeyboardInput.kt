package com.baystudio.droide.ui

import android.content.Context
import android.content.res.Configuration
import android.os.IBinder
import android.provider.Settings
import android.text.InputType
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.baystudio.droide.core.CodingKeyboardMode


// Match a WebView code editor with completion disabled. Password variations can
// select a secure keyboard with an extra number row on some devices.
internal const val CodingTextInputType = InputType.TYPE_CLASS_TEXT or
    InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS

private fun applyCodingKeyboardMetadata(
    info: EditorInfo,
    mode: CodingKeyboardMode,
    multiline: Boolean,
) {
    val type = if (mode.allowsWordCorrections()) {
        InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_NORMAL or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
    } else {
        info.initialCapsMode = 0
        CodingTextInputType
    }
    info.inputType = type or (if (multiline) InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0)
    if (multiline && mode == CodingKeyboardMode.COMPACT) {
        info.imeOptions = info.imeOptions or EditorInfo.IME_FLAG_NO_ENTER_ACTION
    }
    // Keep the host's action and privacy policy. A coding surface only requests an inline IME.
    info.imeOptions = info.imeOptions or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
}

// Restart an active IME once per preference change, never per keystroke/recomposition.
internal class CodingKeyboardController(private val terminal: Boolean = false) {
    var mode: CodingKeyboardMode = CodingKeyboardMode.DEFAULT
        private set
    private var connection: InputConnection? = null

    fun handlePendingTerminalKey(event: KeyEvent): Boolean? =
        (connection as? NativeTerminalInputConnection)?.handlePendingKey(event)

    fun forgetTerminalReplay() {
        (connection as? NativeTerminalInputConnection)?.forgetSentWord()
    }

    fun prepareTerminalExternalInput(): Boolean =
        (connection as? NativeTerminalInputConnection)?.prepareForExternalInput() ?: true

    fun applyMode(view: View, selected: CodingKeyboardMode) {
        if (mode == selected) return
        mode = selected
        if (!view.isAttachedToWindow || !view.isFocused) return
        val manager = view.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            ?: return
        if (!manager.isActive(view)) return
        // Terminal connections flush pending composed text here before being replaced.
        connection?.finishComposingText()
        manager.restartInput(view)
    }

    fun configure(connection: InputConnection, info: EditorInfo, multiline: Boolean) {
        this.connection = connection
        // A PTY starts with an empty composing buffer. Its transcript is never editable by the IME.
        if (terminal) {
            (connection as? NativeTerminalInputConnection)?.acceptUnmarkedRawReplay = mode.requestsRawInput()
            info.initialSelStart = 0
            info.initialSelEnd = 0
        } else if (info.inputType == InputType.TYPE_NULL) {
            // Sora intentionally returns a key-only connection when its soft keyboard is disabled.
            return
        }
        applyCodingKeyboardMetadata(info, mode, multiline)
        // Classic restores the v1.03.7 keyboard layout on views that accept raw key events.
        // The pipe terminal's Compose command field continues to use its text input connection.
        if (mode.requestsRawInput()) info.inputType = InputType.TYPE_NULL
    }
}


internal fun View.mouseUsesPhysicalKeyboardOnly(event: MotionEvent): Boolean {
    if (!event.isFromSource(InputDevice.SOURCE_MOUSE)) return false
    val config = resources.configuration
    if (config.hardKeyboardHidden == Configuration.HARDKEYBOARDHIDDEN_YES ||
        (config.keyboard != Configuration.KEYBOARD_QWERTY && config.keyboard != Configuration.KEYBOARD_12KEY)) return false
    return try {
        Settings.Secure.getInt(context.contentResolver, "show_ime_with_hard_keyboard", 0) == 0
    } catch (_: SecurityException) {
        true
    }
}

/** An explicit tap may arrive while the window is regaining focus. Keep it bounded to that input owner. */
internal class TerminalKeyboardActivation : ViewTreeObserver.OnWindowFocusChangeListener,
    ViewTreeObserver.OnGlobalFocusChangeListener, View.OnAttachStateChangeListener {
    private data class Request(
        val view: View,
        val window: IBinder,
        val observer: ViewTreeObserver,
        val isCurrent: () -> Boolean,
    ) {
        fun isPresented() = view.isAttachedToWindow && view.isEnabled && view.isShown &&
            view.isFocusable && view.windowVisibility == View.VISIBLE && view.windowToken === window && isCurrent()
    }

    private var request: Request? = null
    private val show = Runnable { showKeyboard(retry = false) }
    private val retry = Runnable { showKeyboard(retry = true) }
    private val expire = Runnable { cancel() }

    fun activate(view: View, pointer: MotionEvent? = null, isCurrent: () -> Boolean) {
        cancel()
        val window = view.windowToken ?: return
        val pending = Request(view, window, view.viewTreeObserver, isCurrent)
        if (!pending.isPresented() || !view.requestFocus()) return
        if (pointer != null && view.mouseUsesPhysicalKeyboardOnly(pointer)) return
        if (!view.onCheckIsTextEditor() || !pending.observer.isAlive) return
        request = pending
        pending.observer.addOnWindowFocusChangeListener(this)
        pending.observer.addOnGlobalFocusChangeListener(this)
        view.addOnAttachStateChangeListener(this)
        view.post(show)
        view.postDelayed(expire, 500L)
    }

    private fun showKeyboard(retry: Boolean) {
        val pending = request ?: return
        val view = pending.view
        if (!pending.isPresented() || !view.isFocused || !view.onCheckIsTextEditor()) {
            cancel()
            return
        }
        if (!view.hasWindowFocus()) return
        val manager = view.context.getSystemService(InputMethodManager::class.java)
        if (manager == null || manager.showSoftInput(view, 0)) {
            cancel()
        } else if (retry) {
            if (manager.isActive(view)) ViewCompat.getWindowInsetsController(view)?.show(WindowInsetsCompat.Type.ime())
            cancel()
        } else {
            view.postOnAnimation(this.retry)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        val view = request?.view ?: return
        view.removeCallbacks(show)
        view.removeCallbacks(retry)
        if (hasFocus) view.post(show)
    }

    override fun onGlobalFocusChanged(oldFocus: View?, newFocus: View?) {
        val view = request?.view ?: return
        if (oldFocus === view && newFocus !== view) cancel()
    }

    override fun onViewAttachedToWindow(view: View) = Unit
    override fun onViewDetachedFromWindow(view: View) = cancel()

    fun cancel() {
        val pending = request ?: return
        request = null
        pending.view.removeCallbacks(show)
        pending.view.removeCallbacks(retry)
        pending.view.removeCallbacks(expire)
        pending.view.removeOnAttachStateChangeListener(this)
        if (pending.observer.isAlive) {
            pending.observer.removeOnWindowFocusChangeListener(this)
            pending.observer.removeOnGlobalFocusChangeListener(this)
        }
    }
}


@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun TerminalCommandKeyboardInput(
    mode: CodingKeyboardMode,
    content: @Composable () -> Unit,
) {
    val interceptor = remember(mode) {
        PlatformTextInputInterceptor { request, nextHandler ->
            val configuredRequest = object : PlatformTextInputMethodRequest {
                override fun createInputConnection(outAttributes: EditorInfo): InputConnection {
                    val connection = request.createInputConnection(outAttributes)
                    applyCodingKeyboardMetadata(outAttributes, mode, multiline = false)
                    return connection
                }
            }
            nextHandler.startInputMethod(configuredRequest)
        }
    }
    InterceptPlatformTextInput(interceptor = interceptor, content = content)
}
