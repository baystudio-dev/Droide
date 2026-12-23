package com.baystudio.droide.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.text.TextLayoutResult
import org.junit.Assert.assertEquals

/** The colour the reader actually sees, after the theme and any surrounding button have applied theirs. */
internal fun SemanticsNodeInteraction.textColor(): Color {
    val layouts = mutableListOf<TextLayoutResult>()
    fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
    return layouts.single().layoutInput.style.color
}

internal fun SemanticsNodeInteraction.assertTextColor(expected: Color) = assertEquals(expected, textColor())
