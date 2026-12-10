package com.baystudio.droide.ui

import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.inputmethod.CompletionInfo
import android.view.inputmethod.CorrectionInfo
import android.view.inputmethod.ExtractedText
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.InputContentInfo
import android.view.inputmethod.TextAttribute
import androidx.annotation.RequiresApi
import io.github.rosemoe.sora.widget.soraComposingRange

/** External IME gate only. In particular, reject keys before BaseInputConnection can route them through IMM to
 * another focused ViewRoot. Keys already forwarded before admission cannot be recalled. */
internal fun editorHandoffInputConnection(
    editor: DroideCodeEditor,
    delegate: InputConnection,
): InputConnection = when {
    Build.VERSION.SDK_INT >= 34 -> EditorHandoffInputConnection34(editor, delegate)
    Build.VERSION.SDK_INT >= 33 -> EditorHandoffInputConnection33(editor, delegate)
    Build.VERSION.SDK_INT >= 31 -> EditorHandoffInputConnection31(editor, delegate)
    else -> EditorHandoffInputConnection(editor, delegate)
}

private open class EditorHandoffInputConnection(
    protected val editor: DroideCodeEditor,
    delegate: InputConnection,
) : InputConnectionWrapper(delegate, false) {
    protected val composing = delegate.soraComposingRange()

    override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean =
        commitImeText(text, newCursorPosition, synchronousReplacement = false)

    protected fun commitImeText(text: CharSequence?, newCursorPosition: Int, synchronousReplacement: Boolean): Boolean {
        if (!editor.acceptsMutations) return false
        val range = composing ?: return super.commitText(text, newCursorPosition)
        if (text == null) return false
        val start = if (range.isComposing) range.startIndex else editor.cursor.left
        if (range.isComposing && (editor.cursor.left != range.endIndex || editor.cursor.isSelected) &&
            !super.setSelection(range.endIndex, range.endIndex)) return false
        if ((synchronousReplacement || newCursorPosition != 1) && text.contentEquals("\n")) {
            // Sora posts an Enter key for "\n". Apply this replacement synchronously
            // when a range or caret must be settled before the next edit.
            super.beginBatchEdit()
            try {
                if (!super.commitText("", 1)) return false
                editor.commitText(text, true)
            } finally {
                super.endBatchEdit()
            }
        } else if (!super.commitText(text, newCursorPosition)) return false
        if (newCursorPosition == 1) return true
        return placeImeCursor(start, editor.cursor.right, newCursorPosition)
    }

    override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
        if (!editor.acceptsMutations || text == null) return false
        val range = composing ?: return super.setComposingText(text, newCursorPosition)
        val start = if (range.isComposing) range.startIndex else editor.cursor.left
        if (!super.setComposingText(text, newCursorPosition)) return false
        val end = if (range.isComposing) range.endIndex else editor.cursor.right
        return placeImeCursor(start, end, newCursorPosition)
    }

    private fun placeImeCursor(start: Int, end: Int, relative: Int): Boolean {
        val offset = if (relative <= 0) start.toLong() + relative else end.toLong() + relative - 1
        val cursor = offset.coerceIn(0, editor.text.length.toLong()).toInt()
        if (editor.cursor.left == cursor && editor.cursor.right == cursor) return true
        return super.setSelection(cursor, cursor)
    }

    override fun setComposingRegion(start: Int, end: Int): Boolean {
        if (!editor.acceptsMutations) return false
        if (composing == null) return super.setComposingRegion(start, end)
        if (start == end) return finishComposingText()
        val replacing = editor.hasComposingText()
        if (!super.setComposingRegion(start, end)) return false
        // Sora begins a batch for each accepted range. One composition owns one batch,
        // even when the keyboard repeatedly moves or resubmits that range.
        if (replacing) super.endBatchEdit()
        return true
    }

    override fun finishComposingText(): Boolean {
        if (!editor.acceptsMutations) return false
        if (composing != null && !editor.hasComposingText()) return editor.isEditable
        return super.finishComposingText()
    }

    override fun setSelection(start: Int, end: Int): Boolean =
        editor.acceptsMutations && super.setSelection(start, end)

    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean =
        editor.acceptsMutations && super.deleteSurroundingText(beforeLength, afterLength)

    override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean {
        if (!editor.acceptsMutations || beforeLength < 0 || afterLength < 0) return false
        val range = composing ?: return super.deleteSurroundingTextInCodePoints(beforeLength, afterLength)
        val left = editor.cursor.left
        val right = editor.cursor.right
        // A no-op selection checks Sora's own connection validity and edit policy.
        if (!super.setSelection(left, right)) return false
        val before = if (range.startIndex >= 0) minOf(left, range.startIndex) else left
        val after = maxOf(right, range.endIndex)
        val content = editor.text
        val start = content.imeCodePointBoundary(before, beforeLength, forward = false)
        val end = content.imeCodePointBoundary(after, afterLength, forward = true)
        // Android requires an atomic no-op if either requested range contains an invalid pair.
        if (start < 0 || end < 0 || (start == before && after == end)) return true
        super.beginBatchEdit()
        try {
            if (after < end) content.delete(after, end)
            if (start < before) content.delete(start, before)
        } finally {
            super.endBatchEdit()
        }
        return true
    }

    override fun commitCompletion(text: CompletionInfo?): Boolean =
        editor.acceptsMutations && super.commitCompletion(text)

    override fun commitCorrection(correctionInfo: CorrectionInfo?): Boolean =
        editor.acceptsMutations && super.commitCorrection(correctionInfo)

    override fun commitContent(inputContentInfo: InputContentInfo, flags: Int, opts: Bundle?): Boolean =
        editor.acceptsMutations && super.commitContent(inputContentInfo, flags, opts)

    override fun beginBatchEdit(): Boolean = editor.acceptsMutations && super.beginBatchEdit()

    override fun endBatchEdit(): Boolean = editor.acceptsMutations && super.endBatchEdit()

    override fun sendKeyEvent(event: KeyEvent?): Boolean =
        editor.acceptsMutations && super.sendKeyEvent(event)

    override fun performEditorAction(editorAction: Int): Boolean =
        editor.acceptsMutations && super.performEditorAction(editorAction)

    override fun performContextMenuAction(id: Int): Boolean =
        editor.acceptsMutations && super.performContextMenuAction(id)

    override fun performPrivateCommand(action: String?, data: Bundle?): Boolean =
        editor.acceptsMutations && super.performPrivateCommand(action, data)

    override fun clearMetaKeyStates(states: Int): Boolean =
        editor.acceptsMutations && super.clearMetaKeyStates(states)

    override fun requestCursorUpdates(cursorUpdateMode: Int): Boolean =
        editor.acceptsFeatureUpdates && super.requestCursorUpdates(cursorUpdateMode)

    override fun getExtractedText(request: ExtractedTextRequest?, flags: Int): ExtractedText? =
        if (editor.acceptsFeatureUpdates) super.getExtractedText(request, flags) else null

    override fun closeConnection() {
        // Admission already finished composition and refused undrained batches. A late
        // close must not reset the real delegate while the exact lease is tentative.
        if (editor.acceptsMutations) super.closeConnection()
    }
}

@RequiresApi(31)
private open class EditorHandoffInputConnection31(
    editor: DroideCodeEditor,
    delegate: InputConnection,
) : EditorHandoffInputConnection(editor, delegate) {
    override fun setImeConsumesInput(imeConsumesInput: Boolean): Boolean =
        editor.acceptsFeatureUpdates && super.setImeConsumesInput(imeConsumesInput)

    override fun performSpellCheck(): Boolean =
        editor.acceptsFeatureUpdates && super.performSpellCheck()
}

// New parameter types stay out of the minSdk29 class. InputConnectionWrapper forwards
// these overloads directly to its target, bypassing our old-method overrides.
@RequiresApi(33)
private open class EditorHandoffInputConnection33(
    editor: DroideCodeEditor,
    delegate: InputConnection,
) : EditorHandoffInputConnection31(editor, delegate) {
    override fun commitText(text: CharSequence, newCursorPosition: Int, textAttribute: TextAttribute?): Boolean =
        if (composing != null) commitText(text, newCursorPosition)
        else editor.acceptsMutations && super.commitText(text, newCursorPosition, textAttribute)

    override fun setComposingText(text: CharSequence, newCursorPosition: Int, textAttribute: TextAttribute?): Boolean =
        if (composing != null) setComposingText(text, newCursorPosition)
        else editor.acceptsMutations && super.setComposingText(text, newCursorPosition, textAttribute)

    override fun setComposingRegion(start: Int, end: Int, textAttribute: TextAttribute?): Boolean =
        if (composing != null) setComposingRegion(start, end)
        else editor.acceptsMutations && super.setComposingRegion(start, end, textAttribute)

    override fun requestCursorUpdates(cursorUpdateMode: Int, cursorUpdateFilter: Int): Boolean =
        editor.acceptsFeatureUpdates && super.requestCursorUpdates(cursorUpdateMode, cursorUpdateFilter)
}

private fun CharSequence.imeCodePointBoundary(from: Int, count: Int, forward: Boolean): Int {
    if (from !in 0..length) return -1
    val limit = if (forward) length else 0
    val step = if (forward) 1 else -1
    var offset = from
    var remaining = count
    while (offset != limit && remaining > 0) {
        val first = this[if (forward) offset else offset - 1]
        offset += step
        if (first.isSurrogate()) {
            if (offset == limit || first.isHighSurrogate() != forward) return -1
            val second = this[if (forward) offset else offset - 1]
            if (forward && !second.isLowSurrogate() || !forward && !second.isHighSurrogate()) return -1
            offset += step
        }
        remaining--
    }
    return offset
}

@RequiresApi(34)
private class EditorHandoffInputConnection34(
    editor: DroideCodeEditor,
    delegate: InputConnection,
) : EditorHandoffInputConnection33(editor, delegate) {
    override fun replaceText(
        start: Int,
        end: Int,
        text: CharSequence,
        newCursorPosition: Int,
        textAttribute: TextAttribute?,
    ): Boolean {
        if (!editor.acceptsMutations) return false
        if (composing == null) return super.replaceText(start, end, text, newCursorPosition, textAttribute)
        if (start < 0 || end < 0) return false
        beginBatchEdit()
        return try {
            finishComposingText() && setSelection(start, end) &&
                commitImeText(text, newCursorPosition, synchronousReplacement = true)
        } finally {
            endBatchEdit()
        }
    }

    // Pinned Sora 0.24.6 and BaseInputConnection do not implement handwriting or text-bounds operations.
    // Reads/snapshots remain delegated. This gate is not a contract for arbitrary delegates or retained raw Content.
}
