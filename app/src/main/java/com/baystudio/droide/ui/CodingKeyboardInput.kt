package com.baystudio.droide.ui

import android.content.Context
import android.text.InputType
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import com.baystudio.droide.core.CodingKeyboardMode


private fun applyCodingKeyboardMetadata(
    info: EditorInfo,
    mode: CodingKeyboardMode,
    multiline: Boolean,
    allowRawInput: Boolean,
) {
    info.inputType = if (allowRawInput && mode.requestsRawInput()) {
        InputType.TYPE_NULL
    } else {
        InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_NORMAL or
            (if (mode.allowsWordCorrections()) InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
            else InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) or
            (if (multiline) InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0)
    }
    // Preserve the original action (Enter/Send) and prohibit fullscreen extraction.
    info.imeOptions = info.imeOptions or EditorInfo.IME_FLAG_NO_EXTRACT_UI or
        EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
}

// Restart an active IME once per preference change, never per keystroke/recomposition.
internal class CodingKeyboardController(private val terminal: Boolean = false) {
    var mode: CodingKeyboardMode = CodingKeyboardMode.DEFAULT
        private set
    private var connection: InputConnection? = null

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
            info.initialSelStart = 0
            info.initialSelEnd = 0
        }
        applyCodingKeyboardMetadata(info, mode, multiline, allowRawInput = !terminal)
    }
}


/** A tap is an explicit IME request. Let Android serve the focused editor before asking it to show. */
internal fun View.requestTerminalKeyboard(isCurrent: () -> Boolean) {
    val token = windowToken ?: return
    fun ready() = isEnabled && isShown && isFocusable && windowVisibility == View.VISIBLE &&
        hasWindowFocus() && windowToken === token && isCurrent()
    if (!ready() || !requestFocus()) return
    val manager = context.getSystemService(InputMethodManager::class.java) ?: return
    fun canShow() = isFocused && ready() && onCheckIsTextEditor()
    post {
        if (canShow() && !manager.showSoftInput(this, 0)) {
            // Focus can take another traversal when returning from selection or another pane.
            postOnAnimation { if (canShow()) manager.showSoftInput(this, 0) }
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
                    applyCodingKeyboardMetadata(outAttributes, mode, multiline = false, allowRawInput = false)
                    return connection
                }
            }
            nextHandler.startInputMethod(configuredRequest)
        }
    }
    InterceptPlatformTextInput(interceptor = interceptor, content = content)
}
