package com.baystudio.droide.ui

import android.annotation.TargetApi
import android.os.Build
import android.os.SystemClock
import android.text.Editable
import android.text.Selection
import android.text.TextUtils
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.ExtractedText
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.view.inputmethod.TextAttribute

/** Owns the IME's temporary editable, never a copy of terminal screen/history. The upstream commit sink retains
 * Termux's Unicode/control/modifier conversion. */
internal open class NativeTerminalInputConnection protected constructor(
    private val target: View,
    private val lease: TerminalImeOwner.Lease,
    private val commitToTerminal: (CharSequence) -> Boolean,
    private val dispatchToTerminal: (KeyEvent) -> Boolean,
) : BaseInputConnection(target, true) {
    private var localBackspaceDown = false
    private var localForwardDeleteDown = false
    private var batchDepth = 0
    private var monitorToken: Int? = null
    private var draftGeneration = 0L
    private var insertDraft: (() -> Boolean)? = null

    companion object {
        fun create(
            target: View, lease: TerminalImeOwner.Lease,
            commitToTerminal: (CharSequence) -> Boolean, dispatchToTerminal: (KeyEvent) -> Boolean,
        ): NativeTerminalInputConnection = if (Build.VERSION.SDK_INT >= 34) {
            ReplacementConnection(target, lease, commitToTerminal, dispatchToTerminal)
        } else NativeTerminalInputConnection(target, lease, commitToTerminal, dispatchToTerminal)
    }

    @TargetApi(34)
    private class ReplacementConnection(
        target: View, lease: TerminalImeOwner.Lease,
        commit: (CharSequence) -> Boolean, dispatch: (KeyEvent) -> Boolean,
    ) : NativeTerminalInputConnection(target, lease, commit, dispatch) {
        override fun replaceText(start: Int, end: Int, text: CharSequence, newCursorPosition: Int, textAttribute: TextAttribute?): Boolean {
            val length = editable?.length ?: return false
            if (start !in 0..length || end !in 0..length) return false
            return edit { super.replaceText(start, end, text, newCursorPosition, textAttribute) && flushEditable() }
        }
    }

    // Also fences newer BaseInputConnection editing overloads against a retired owner.
    override fun getEditable(): Editable? = if (lease.isCurrent()) super.getEditable() else null

    override fun beginBatchEdit(): Boolean {
        if (!lease.isCurrent()) return false
        batchDepth++
        return true
    }

    override fun endBatchEdit(): Boolean {
        if (batchDepth == 0) return false
        batchDepth--
        if (batchDepth == 0) editable?.let(::updateImeSelection)
        return batchDepth > 0
    }

    protected inline fun edit(action: () -> Boolean): Boolean {
        if (!beginBatchEdit()) return false
        return try { action() } finally { endBatchEdit() }
    }

    override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean =
        text != null && edit { super.commitText(text, newCursorPosition) && flushEditable() }

    override fun finishComposingText(): Boolean = edit { super.finishComposingText() && flushEditable() }

    override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean =
        lease.deliver { super.setComposingText(text, newCursorPosition) }

    override fun setComposingRegion(start: Int, end: Int): Boolean =
        lease.deliver { super.setComposingRegion(start, end) }

    override fun setSelection(start: Int, end: Int): Boolean =
        edit { super.setSelection(start, end) }

    override fun getExtractedText(request: ExtractedTextRequest?, flags: Int): ExtractedText? {
        val draft = editable ?: return null
        if (flags and InputConnection.GET_EXTRACTED_TEXT_MONITOR != 0) monitorToken = request?.token
        return snapshot(draft)
    }

    private fun snapshot(draft: Editable) = ExtractedText().apply {
        text = draft.toString()
        partialStartOffset = -1
        partialEndOffset = -1
        selectionStart = Selection.getSelectionStart(draft)
        selectionEnd = Selection.getSelectionEnd(draft)
    }

    override fun performEditorAction(actionCode: Int): Boolean {
        if (!finishComposingText()) return false
        return sendPair(KeyEvent.KEYCODE_ENTER)
    }

    private fun insertWithoutEnter(): Boolean {
        if (editable.isNullOrEmpty() || !finishComposingText()) return false
        // The keyboard may still try to commit the word after this explicit insertion.
        if (lease.isCurrent()) {
            closeConnection()
            target.context.getSystemService(InputMethodManager::class.java)?.restartInput(target)
        }
        return true
    }

    override fun sendKeyEvent(event: KeyEvent): Boolean {
        if (!lease.isCurrent()) return false
        return handlePendingKey(event) ?: lease.deliver { dispatchToTerminal(event) }
    }

    // A null result lets the caller deliver the original event normally.
    fun handlePendingKey(event: KeyEvent): Boolean? {
        val draft = editable ?: return null
        val code = event.keyCode
        if (code == KeyEvent.KEYCODE_DEL || code == KeyEvent.KEYCODE_FORWARD_DEL) {
            val backward = code == KeyEvent.KEYCODE_DEL
            val wasLocal = if (backward) localBackspaceDown else localForwardDeleteDown
            val local = event.action == KeyEvent.ACTION_DOWN && event.hasNoModifiers() && draft.isNotEmpty()
            if (backward) localBackspaceDown = local else localForwardDeleteDown = local
            if (local) {
                return edit {
                    deleteFromDraft(draft, backward)
                    true
                }
            }
            if (wasLocal && event.action == KeyEvent.ACTION_UP) return true
        }
        // A keyboard can send the word as composition and its separator as a KeyEvent.
        // Preserve their order without submitting every intermediate language conversion.
        if (draft.isNotEmpty() && event.followsText() && (!finishComposingText() || !lease.isCurrent())) return false
        return null
    }

    private fun KeyEvent.followsText(): Boolean {
        if (action == KeyEvent.ACTION_MULTIPLE && !characters.isNullOrEmpty()) return true
        return (action == KeyEvent.ACTION_DOWN || action == KeyEvent.ACTION_MULTIPLE) &&
            keyCode != KeyEvent.KEYCODE_UNKNOWN && !KeyEvent.isModifierKey(keyCode) && !isSystem &&
            keyCode != KeyEvent.KEYCODE_LANGUAGE_SWITCH && keyCode != KeyEvent.KEYCODE_SWITCH_CHARSET
    }

    private fun deleteFromDraft(draft: Editable, backward: Boolean) {
        val anchor = Selection.getSelectionStart(draft)
        val cursor = Selection.getSelectionEnd(draft)
        if (anchor !in 0..draft.length || cursor !in 0..draft.length) return
        val start = minOf(anchor, cursor)
        val end = maxOf(anchor, cursor)
        when {
            start < end -> draft.delete(start, end)
            backward -> draft.delete(TextUtils.getOffsetBefore(draft, start), start)
            else -> draft.delete(end, TextUtils.getOffsetAfter(draft, end))
        }
    }

    private fun updateImeSelection(draft: Editable) {
        if (draft.isEmpty()) {
            insertDraft = null
        } else if (insertDraft == null) {
            val generation = ++draftGeneration
            insertDraft = { generation == draftGeneration && insertWithoutEnter() }
        }
        lease.offerPendingText(insertDraft)
        val manager = target.context.getSystemService(InputMethodManager::class.java) ?: return
        manager.updateSelection(target, Selection.getSelectionStart(draft), Selection.getSelectionEnd(draft),
            getComposingSpanStart(draft), getComposingSpanEnd(draft),
        )
        monitorToken?.let { manager.updateExtractedText(target, it, snapshot(draft)) }
    }

    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
        if (beforeLength < 0 || afterLength < 0 || !lease.isCurrent()) return false
        // Pending local composition belongs to Android's editable, not the PTY.
        if (!editable.isNullOrEmpty()) return super.deleteSurroundingText(beforeLength, afterLength)
        return deleteTerminalKeys(beforeLength, afterLength)
    }

    override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean {
        if (beforeLength < 0 || afterLength < 0 || !lease.isCurrent()) return false
        if (!editable.isNullOrEmpty()) return super.deleteSurroundingTextInCodePoints(beforeLength, afterLength)
        return deleteTerminalKeys(beforeLength, afterLength)
    }

    override fun closeConnection() {
        // Base close calls finishComposingText: revoke first so late cleanup cannot write.
        lease.close()
        super.getEditable()?.clear()
        super.closeConnection()
    }

    protected fun flushEditable(): Boolean {
        val text = editable?.toString().orEmpty()
        if (text.isEmpty()) return lease.isCurrent()
        val delivered = lease.deliver { commitToTerminal(text) }
        if (delivered) editable?.clear()
        return delivered
    }

    private fun deleteTerminalKeys(before: Int, after: Int): Boolean =
        lease.deleteKeys(before, after, { sendPair(KeyEvent.KEYCODE_DEL) }, { sendPair(KeyEvent.KEYCODE_FORWARD_DEL) })

    private fun sendPair(keyCode: Int): Boolean {
        val now = SystemClock.uptimeMillis()
        val down = KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, 0,
            KeyCharacterMap.VIRTUAL_KEYBOARD, 0, KeyEvent.FLAG_SOFT_KEYBOARD)
        val accepted = sendKeyEvent(down)
        // UP is cleanup/modifier release, never a second textual key press.
        if (lease.isCurrent()) sendKeyEvent(KeyEvent.changeAction(down, KeyEvent.ACTION_UP))
        return accepted
    }
}
