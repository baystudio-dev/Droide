package io.github.rosemoe.sora.widget

import android.view.inputmethod.InputConnection
import io.github.rosemoe.sora.text.ComposingText

// Sora 0.24.6 keeps its absolute UTF-16 range on a package-private connection.
// Read that existing range without copying a document or tracking a second range.
internal fun InputConnection.soraComposingRange(): ComposingText? =
    (this as? EditorInputConnection)?.composingText
