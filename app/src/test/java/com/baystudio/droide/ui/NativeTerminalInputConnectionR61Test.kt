package com.baystudio.droide.ui

import android.app.Activity
import android.app.Application
import android.text.Editable
import android.text.Selection
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

/** Exercises BaseInputConnection and the production adapter with recording sinks.
 * No PTY or physical-device keyboard is started. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29, 35], application = Application::class)
class NativeTerminalInputConnectionR61Test {
    private lateinit var activity: ActivityController<Activity>
    private lateinit var target: View
    private val owner = TerminalImeOwner()
    private val session = Any()
    private lateinit var connection: NativeTerminalInputConnection
    private val commits = mutableListOf<CharSequence>()
    private val keys = mutableListOf<KeyEvent>()
    private val deliveryOrder = mutableListOf<String>()

    @Before
    fun setUp() {
        activity = Robolectric.buildActivity(Activity::class.java).setup()
        target = View(activity.get())
        activity.get().setContentView(target)
        connection = connect()
    }

    @After
    fun tearDown() {
        connection.closeConnection()
        activity.pause().stop().destroy()
    }

    private fun connect(): NativeTerminalInputConnection = NativeTerminalInputConnection.create(
        target = target,
        lease = owner.connect(session, currentSession = { session }, eligible = { true }),
        commitToTerminal = { text ->
            commits.add(text)
            deliveryOrder.add("text:$text")
            true
        },
        dispatchToTerminal = { event ->
            keys.add(event)
            deliveryOrder.add("key:${event.action}:${event.keyCode}")
            true
        },
    )

    private fun editable(): Editable = checkNotNull(connection.editable)

    @Test @Config(sdk = [34, 35])
    fun finalReplacementReachesThePtyOnceAndCannotChangeShellHistory() {
        assertTrue(connection.replaceText(0, 0, "pwd", 1, null))
        assertFalse(connection.replaceText(0, 3, "old", 1, null))
        assertTrue(connection.setComposingText("kafe", 1))
        assertTrue(connection.replaceText(2, 4, "fé", 1, null))
        assertTrue(connection.finishComposingText())
        connection.closeConnection()
        assertFalse(connection.replaceText(0, 0, "late", 1, null))
        assertCommits("pwd", "kafé")
    }

    private fun assertLocalText(expected: String) {
        assertEquals(expected, editable().toString())
        assertTrue("local editing must not send terminal text", commits.isEmpty())
        assertTrue("local editing must not synthesize terminal keys", keys.isEmpty())
    }

    private fun assertCommits(vararg expected: String) {
        assertEquals(expected.toList(), commits.map { it.toString() })
    }

    private fun tapSoftKey(keyCode: Int) {
        val down = KeyEvent(10L, 10L, KeyEvent.ACTION_DOWN, keyCode, 0, 0,
            KeyCharacterMap.VIRTUAL_KEYBOARD, 0, KeyEvent.FLAG_SOFT_KEYBOARD)
        assertTrue(connection.sendKeyEvent(down))
        assertTrue(connection.sendKeyEvent(KeyEvent.changeAction(down, KeyEvent.ACTION_UP)))
    }

    private fun typeSoftApt() {
        tapSoftKey(KeyEvent.KEYCODE_A)
        tapSoftKey(KeyEvent.KEYCODE_P)
        tapSoftKey(KeyEvent.KEYCODE_T)
    }

    private fun reclaimAptWithPendingI() {
        assertTrue(connection.commitText("apt", 1))
        assertTrue(connection.setComposingRegion(0, 3))
        assertTrue(connection.setComposingText("apti", 1))
        assertEquals("i", editable().toString())
    }

    /** Keep an uncommitted buffer while testing BaseInputConnection's non-composing selection. */
    private fun pendingTextWithoutComposition(text: String) {
        assertTrue(connection.setComposingText(text, 1))
        BaseInputConnection.removeComposingSpans(editable())
        assertEquals(-1, BaseInputConnection.getComposingSpanStart(editable()))
    }

    private fun assertPairs(vararg expectedKeyCodes: Int) {
        assertEquals("one DOWN/UP pair per requested key", expectedKeyCodes.size * 2, keys.size)
        expectedKeyCodes.forEachIndexed { index, keyCode ->
            val down = keys[index * 2]
            val up = keys[index * 2 + 1]
            assertEquals(KeyEvent.ACTION_DOWN, down.action)
            assertEquals(KeyEvent.ACTION_UP, up.action)
            assertEquals(keyCode, down.keyCode)
            assertEquals(keyCode, up.keyCode)
            assertEquals(0, down.repeatCount)
            assertEquals(0, up.repeatCount)
            assertEquals(0, down.metaState)
            assertEquals(0, up.metaState)
            assertEquals(KeyCharacterMap.VIRTUAL_KEYBOARD, down.deviceId)
            assertEquals(down.deviceId, up.deviceId)
            assertTrue(down.flags and KeyEvent.FLAG_SOFT_KEYBOARD != 0)
            assertEquals(down.flags, up.flags)
            assertEquals(down.downTime, up.downTime)
            assertEquals(down.eventTime, up.eventTime)
        }
    }

    @Test
    fun composingUpdatesReplaceRatherThanAppendAndFinalCommitEmitsOnlyFinalText() {
        assertTrue(connection.setComposingText("k", 1))
        assertLocalText("k")
        assertTrue(connection.setComposingText("ka", 1))
        assertLocalText("ka")
        assertTrue(connection.setComposingText("\u304b", 1))
        assertLocalText("\u304b")
        assertEquals(0, BaseInputConnection.getComposingSpanStart(editable()))
        assertEquals(1, BaseInputConnection.getComposingSpanEnd(editable()))

        assertTrue(connection.commitText("\u304b\u306a", 1))
        assertCommits("\u304b\u306a")
        assertEquals("", editable().toString())
        assertTrue(connection.finishComposingText())
        assertCommits("\u304b\u306a")
        assertTrue(keys.isEmpty())
    }

    @Test
    fun finishCompositionFlushesExactlyOnceAndLaterCompositionStartsFresh() {
        assertTrue(connection.setComposingText("caf\u00e9\uD83D\uDE42", 1))
        assertLocalText("caf\u00e9\uD83D\uDE42")
        assertTrue(connection.finishComposingText())
        assertTrue(connection.finishComposingText())
        assertTrue(connection.finishComposingText())
        assertCommits("caf\u00e9\uD83D\uDE42")
        assertEquals("", editable().toString())
        assertEquals(-1, BaseInputConnection.getComposingSpanStart(editable()))

        assertTrue(connection.setComposingText("next", 1))
        assertTrue(connection.finishComposingText())
        assertCommits("caf\u00e9\uD83D\uDE42", "next")
        assertTrue(keys.isEmpty())
    }

    @Test
    fun nestedImeBatchesNeitherFlushCompositionNorDuplicateCommits() {
        assertTrue(connection.beginBatchEdit())
        assertTrue(connection.beginBatchEdit())
        assertTrue(connection.setComposingText("dr", 1))
        assertTrue(connection.setComposingText("draft", 1))
        assertTrue(connection.endBatchEdit())
        assertLocalText("draft")

        assertTrue(connection.commitText("final", 1))
        assertCommits("final")
        assertFalse(connection.endBatchEdit())
        assertTrue(connection.finishComposingText())
        assertFalse(connection.endBatchEdit())
        assertCommits("final")
        assertTrue(keys.isEmpty())
    }

    @Test
    fun insertActionIsBoundToItsDraftSessionAndNeverSendsAnEnter() {
        assertNull(owner.insertPendingText)
        assertTrue(connection.setComposingText("old", 1))
        val cancelled = requireNotNull(owner.insertPendingText)
        assertTrue(connection.setComposingText("", 1))
        assertTrue(connection.setComposingText("new", 1))
        assertFalse(cancelled())
        val stale = requireNotNull(owner.insertPendingText)
        val previous = connection
        connection = connect()
        assertNull(owner.insertPendingText)
        assertTrue(connection.setComposingText("λ", 1))
        val active = requireNotNull(owner.insertPendingText)
        assertFalse(stale())
        previous.closeConnection()
        assertSame(active, owner.insertPendingText)
        assertTrue(active())
        assertNull(owner.insertPendingText)
        assertFalse(active())
        assertFalse(connection.commitText("λ", 1))
        assertCommits("λ")
        assertTrue(keys.isEmpty())
    }

    @Test
    fun textKeyboardCanReadItsActiveDraftButNeverACommandAlreadySentToTheShell() {
        val request = ExtractedTextRequest().apply { token = 23 }
        fun snapshot() = requireNotNull(connection.getExtractedText(request, InputConnection.GET_EXTRACTED_TEXT_MONITOR))
        assertEquals("", snapshot().text.toString())
        assertTrue(connection.commitText("echo previous command", 1))
        assertTrue(connection.setComposingText("naïve語", 1))
        assertTrue(connection.setSelection(2, 4))
        val active = snapshot()
        assertEquals("naïve語", active.text.toString())
        assertEquals(2, active.selectionStart)
        assertEquals(4, active.selectionEnd)
        assertTrue(connection.finishComposingText())
        assertEquals("", snapshot().text.toString())
        assertEquals(0, snapshot().selectionStart)
        assertCommits("echo previous command", "naïve語")
        connection.closeConnection()
        assertNull(connection.getExtractedText(request, 0))
        assertFalse(connection.beginBatchEdit())
    }

    @Test
    fun commitPreservesExactUnicodeNewlineCarriageReturnTabAndControlCharacters() {
        val text: CharSequence = "\u03bb\uD83D\uDE42\n\r\t\u0003\u001b"
        assertTrue(connection.commitText(text, 1))
        assertEquals(1, commits.size)
        assertEquals(text.length, commits.single().length)
        text.indices.forEach { index -> assertEquals(text[index], commits.single()[index]) }
        assertTrue("the upstream sink owns text-to-terminal conversion", keys.isEmpty())
        assertEquals("", editable().toString())
    }

    @Test
    fun composingRegionReplacesOnlyItsRangeBeforeOneFullBufferFlush() {
        assertTrue(connection.setComposingText("abXXcd", 1))
        assertTrue(connection.setComposingRegion(2, 4))
        assertTrue(connection.setComposingText("\u03bb", 1))
        assertLocalText("ab\u03bbcd")
        assertEquals(2, BaseInputConnection.getComposingSpanStart(editable()))
        assertEquals(3, BaseInputConnection.getComposingSpanEnd(editable()))
        assertEquals(3, Selection.getSelectionStart(editable()))
        assertTrue(connection.finishComposingText())
        assertCommits("ab\u03bbcd")
    }

    @Test
    fun forwardAndReversedSelectionsAreReplacedUsingBaseEditableSemantics() {
        for ((start, end) in listOf(2 to 4, 4 to 2)) {
            pendingTextWithoutComposition("abXXcd")
            assertTrue(connection.setSelection(start, end))
            assertEquals("ab", connection.getTextBeforeCursor(10, 0).toString())
            assertEquals("XX", connection.getSelectedText(0).toString())
            assertEquals("cd", connection.getTextAfterCursor(10, 0).toString())
            assertTrue(connection.commitText("\u03bb", 1))
        }
        assertCommits("ab\u03bbcd", "ab\u03bbcd")
        assertTrue(keys.isEmpty())
    }

    @Test
    fun localCodeUnitDeleteHonorsSelectionAndDoesNotSendTerminalKeys() {
        pendingTextWithoutComposition("abXYcd")
        assertTrue(connection.setSelection(2, 4))
        assertTrue(connection.deleteSurroundingText(1, 1))
        assertLocalText("aXYd")
        assertEquals("XY", connection.getSelectedText(0).toString())
        assertEquals(1, Selection.getSelectionStart(editable()))
        assertEquals(3, Selection.getSelectionEnd(editable()))
        assertTrue(connection.finishComposingText())
        assertCommits("aXYd")
    }

    @Test
    fun localDeletePreservesActiveComposingRegionAndDeletesOnlyOutsideIt() {
        assertTrue(connection.setComposingText("aXYb", 1))
        assertTrue(connection.setComposingRegion(1, 3))
        assertTrue(connection.setSelection(2, 2))
        assertTrue(connection.deleteSurroundingText(1, 1))
        assertLocalText("XY")
        assertEquals(0, BaseInputConnection.getComposingSpanStart(editable()))
        assertEquals(2, BaseInputConnection.getComposingSpanEnd(editable()))
        assertTrue(connection.finishComposingText())
        assertCommits("XY")
    }

    @Test
    fun codePointDeleteRemovesWholeSupplementaryCharactersOnBothSides() {
        pendingTextWithoutComposition("A\uD83D\uDE42\uD83D\uDE80B")
        assertTrue(connection.setSelection(3, 3))
        assertTrue(connection.deleteSurroundingTextInCodePoints(1, 1))
        assertLocalText("AB")
        assertEquals(1, Selection.getSelectionStart(editable()))
        assertTrue(connection.finishComposingText())
        assertCommits("AB")
    }

    @Test
    fun codeUnitDeleteUsesUtf16LengthsRatherThanCodePointLengths() {
        pendingTextWithoutComposition("A\uD83D\uDE42B")
        assertTrue(connection.setSelection(3, 3))
        assertTrue(connection.deleteSurroundingText(2, 0))
        assertLocalText("AB")
        assertTrue(connection.finishComposingText())
        assertCommits("AB")
    }

    @Test
    fun invalidSurrogateCodePointDeleteLeavesBothSidesUntouched() {
        // A low surrogate without a preceding high surrogate invalidates the whole operation.
        pendingTextWithoutComposition("A\uDE42B")
        assertTrue(connection.setSelection(2, 2))
        connection.deleteSurroundingTextInCodePoints(1, 1)
        assertLocalText("A\uDE42B")
        assertEquals(2, Selection.getSelectionStart(editable()))
    }

    @Test
    fun negativeLengthsAreRejectedBeforeAnyLocalOrTerminalMutation() {
        val invalidLengths = listOf(-1 to 0, 0 to -1, -1 to -1, Int.MIN_VALUE to 1)
        for ((before, after) in invalidLengths) {
            assertFalse(connection.deleteSurroundingText(before, after))
            assertFalse(connection.deleteSurroundingTextInCodePoints(before, after))
        }
        assertLocalText("")
        pendingTextWithoutComposition("abc")
        assertTrue(connection.setSelection(1, 1))
        for ((before, after) in invalidLengths) {
            assertFalse(connection.deleteSurroundingText(before, after))
            assertFalse(connection.deleteSurroundingTextInCodePoints(before, after))
            assertLocalText("abc")
            assertEquals(1, Selection.getSelectionStart(editable()))
        }
    }

    @Test
    fun emptyBufferDeletionSendsBackspaceThenForwardDeleteDownUpPairs() {
        assertTrue(connection.deleteSurroundingText(2, 1))
        assertPairs(KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_FORWARD_DEL)
        assertTrue(commits.isEmpty())
        assertEquals("", editable().toString())
    }

    @Test
    fun emptyBufferCodePointDeletionUsesTheSameOrderedKeyPairs() {
        assertTrue(connection.deleteSurroundingTextInCodePoints(1, 2))
        assertPairs(KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_FORWARD_DEL, KeyEvent.KEYCODE_FORWARD_DEL)
        assertTrue(commits.isEmpty())
    }

    @Test
    fun zeroLengthDeletionDoesNotEmitTextOrKeys() {
        assertTrue(connection.deleteSurroundingText(0, 0))
        assertTrue(connection.deleteSurroundingTextInCodePoints(0, 0))
        assertLocalText("")
        pendingTextWithoutComposition("abc")
        assertTrue(connection.setSelection(1, 1))
        assertTrue(connection.deleteSurroundingText(0, 0))
        assertTrue(connection.deleteSurroundingTextInCodePoints(0, 0))
        assertLocalText("abc")
    }

    @Test
    fun editorActionFlushesCompositionBeforeOneEnterPairWithoutTextualNewline() {
        assertTrue(connection.setComposingText("echo hello", 1))
        assertTrue(connection.performEditorAction(EditorInfo.IME_ACTION_DONE))
        assertCommits("echo hello")
        assertPairs(KeyEvent.KEYCODE_ENTER)
        assertEquals(listOf(
            "text:echo hello",
            "key:${KeyEvent.ACTION_DOWN}:${KeyEvent.KEYCODE_ENTER}",
            "key:${KeyEvent.ACTION_UP}:${KeyEvent.KEYCODE_ENTER}",
        ), deliveryOrder)
        assertTrue(connection.finishComposingText())
        assertCommits("echo hello")
        assertPairs(KeyEvent.KEYCODE_ENTER)
    }

    @Test
    fun emptyEditorActionStillSendsOnlyOneEnterPair() {
        assertTrue(connection.performEditorAction(EditorInfo.IME_ACTION_GO))
        assertPairs(KeyEvent.KEYCODE_ENTER)
        assertTrue(commits.isEmpty())
    }

    @Test
    fun directEnterDownFlushesCompositionBeforeExactEventAndUpDoesNotRepeat() {
        assertTrue(connection.setComposingText("echo composed", 1))
        val down = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER)
        val up = KeyEvent.changeAction(down, KeyEvent.ACTION_UP)
        assertTrue(connection.sendKeyEvent(down))
        assertTrue(connection.sendKeyEvent(up))
        assertCommits("echo composed")
        assertEquals(2, keys.size)
        assertSame(down, keys[0])
        assertSame(up, keys[1])
        assertEquals(listOf("text:echo composed", "key:0:66", "key:1:66"), deliveryOrder)
    }

    @Test
    fun mixedTextAndKeyInputDeliversTheWordBeforeItsSeparatorExactlyOnce() {
        for (key in listOf(KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_TAB, KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_X, KeyEvent.KEYCODE_F5, KeyEvent.KEYCODE_ESCAPE)) {
            deliveryOrder.clear()
            assertTrue(connection.setComposingText("ap", 1))
            assertTrue(connection.setComposingText("apt", 1))
            val down = KeyEvent(KeyEvent.ACTION_DOWN, key)
            assertTrue(connection.sendKeyEvent(down))
            assertTrue(connection.sendKeyEvent(KeyEvent.changeAction(down, KeyEvent.ACTION_UP)))
            assertTrue(connection.finishComposingText())
            assertEquals(listOf("text:apt", "key:0:$key", "key:1:$key"), deliveryOrder)
        }
    }

    @Test
    fun classicRawWordFinalizationKeepsItsSpaceAndPreservesAnIntentionalRepeat() {
        connection.acceptUnmarkedRawReplay = true
        tapSoftKey(KeyEvent.KEYCODE_A)
        assertPairs(KeyEvent.KEYCODE_A) // A raw keyboard also serves single-key terminal programs.
        assertCommits()
        tapSoftKey(KeyEvent.KEYCODE_P)
        tapSoftKey(KeyEvent.KEYCODE_T)
        assertTrue(connection.commitText("apt ", 1))
        assertCommits(" ")

        assertTrue(connection.commitText("apt ", 1))
        tapSoftKey(KeyEvent.KEYCODE_SPACE)
        assertCommits(" ", "apt ")
        assertPairs(KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_P, KeyEvent.KEYCODE_T, KeyEvent.KEYCODE_SPACE)
    }

    @Test
    fun textProfilePreservesMatchingClipboardTextAfterUnbatchedSoftKeys() {
        typeSoftApt()
        assertTrue(connection.commitText("apt ", 1))
        assertCommits("apt ")
        assertPairs(KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_P, KeyEvent.KEYCODE_T)
    }

    @Test
    fun textProfileReconcilesRawKeysFinalizedWithinTheSameInputBatch() {
        assertTrue(connection.beginBatchEdit())
        typeSoftApt()
        assertTrue(connection.commitText("apt ", 1))
        assertFalse(connection.endBatchEdit())
        assertTrue(connection.commitText("apt ", 1))

        assertCommits(" ", "apt ")
        assertPairs(KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_P, KeyEvent.KEYCODE_T)
    }

    @Test
    fun textProfileKeepsTextualEnterWithoutReplayingRawKeysInTheSameBatch() {
        for (enter in listOf("\n", "\r", "\r\n")) {
            assertTrue(connection.beginBatchEdit())
            typeSoftApt()
            assertTrue(connection.commitText("apt$enter", 1))
            assertFalse(connection.endBatchEdit())

            assertCommits(enter)
            assertPairs(KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_P, KeyEvent.KEYCODE_T)
            commits.clear()
            keys.clear()
        }
    }

    @Test
    fun classicProfilePreservesLiteralPastedEnterOutsideTheRawKeyBatch() {
        connection.acceptUnmarkedRawReplay = true
        typeSoftApt()
        assertTrue(connection.commitText("apt\n", 1))

        assertCommits("apt\n")
        assertPairs(KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_P, KeyEvent.KEYCODE_T)
    }

    @Test
    fun textProfilePreservesPastedTextWhenTheRawKeysBelongedToAnEarlierBatch() {
        assertTrue(connection.beginBatchEdit())
        typeSoftApt()
        assertFalse(connection.endBatchEdit())
        assertTrue(connection.beginBatchEdit())
        assertTrue(connection.commitText("apt ", 1))
        assertFalse(connection.endBatchEdit())

        assertCommits("apt ")
        assertPairs(KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_P, KeyEvent.KEYCODE_T)
    }

    @Test
    fun textProfilePreservesPastedTextWhenTheRawKeysPrecededTheBatch() {
        typeSoftApt()
        assertTrue(connection.beginBatchEdit())
        assertTrue(connection.commitText("apt ", 1))
        assertFalse(connection.endBatchEdit())

        assertCommits("apt ")
        assertPairs(KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_P, KeyEvent.KEYCODE_T)
    }

    @Test
    fun explicitReplacementOfCommittedLettersInsertsOnlyTheNewCompositionSuffix() {
        for (letter in "apt") assertTrue(connection.commitText(letter.toString(), 1))
        assertTrue(connection.setComposingRegion(0, 3))
        assertTrue(connection.setComposingText("apt", 1))
        assertEquals("", editable().toString())
        assertTrue(connection.setComposingText("apti", 1))
        assertEquals("i", editable().toString())
        assertCommits("a", "p", "t")

        assertTrue(connection.commitText("aptitude ", 1))
        assertCommits("a", "p", "t", "itude ")
        assertTrue(keys.isEmpty())
    }

    @Test
    fun explicitReplacementCanCommitTheWordAndSpaceInSeparateCalls() {
        for (letter in "apt") assertTrue(connection.commitText(letter.toString(), 1))
        assertTrue(connection.setComposingRegion(0, 3))
        assertTrue(connection.commitText("apt", 1))
        assertTrue(connection.commitText(" ", 1))

        assertCommits("a", "p", "t", " ")
        assertTrue(keys.isEmpty())
    }

    @Test
    fun finishingAnExplicitRegionLetsTheNextMatchingPasteThrough() {
        for (letter in "apt") assertTrue(connection.commitText(letter.toString(), 1))
        assertTrue(connection.setComposingRegion(0, 3))
        assertTrue(connection.finishComposingText())
        assertTrue(connection.commitText("apt ", 1))

        assertCommits("a", "p", "t", "apt ")
        assertTrue(keys.isEmpty())
    }

    @Test
    fun cancellingAnExplicitCompositionDiscardsTheUnsentSuffix() {
        assertTrue(connection.commitText("apt", 1))
        assertTrue(connection.setComposingRegion(0, 3))
        assertTrue(connection.setComposingText("aptitude", 1))
        assertEquals("itude", editable().toString())

        assertTrue(connection.setComposingText("", 1))
        assertTrue(connection.finishComposingText())
        assertEquals("", editable().toString())
        assertCommits("apt")
        assertTrue(keys.isEmpty())
    }

    @Test
    fun shellPunctuationAndUnicodeChunksCanBeReclaimedAsOneToken() {
        val first = "./bin-"
        val second = "café🙂"
        val word = first + second
        assertTrue(connection.commitText(first, 1))
        assertTrue(connection.commitText(second, 1))
        assertTrue(connection.setComposingRegion(0, word.length))
        assertTrue(connection.commitText("$word --version ", 1))

        assertCommits(first, second, " --version ")
        assertTrue(keys.isEmpty())
    }

    @Test
    fun longTokensPassThroughAfterTheRecentInputBufferFills() {
        val first = "a".repeat(67)
        val second = "π".repeat(70)
        val word = first + second
        assertTrue(connection.commitText(first, 1))
        assertTrue(connection.commitText(second, 1))
        assertFalse(connection.setComposingRegion(0, word.length))
        assertTrue(connection.commitText("$word ", 1))

        assertCommits(first, second, "$word ")
        assertTrue(keys.isEmpty())
    }

    @Test
    fun anExplicitRegionCannotReplaceTextThatAlreadyReachedTheTerminal() {
        for (letter in "apt") assertTrue(connection.commitText(letter.toString(), 1))
        assertTrue(connection.setComposingRegion(0, 3))
        assertFalse(connection.commitText("get ", 1))

        assertCommits("a", "p", "t")
        assertTrue(keys.isEmpty())
    }

    @Test
    fun aNewRawKeyEndsTheClaimBeforeIndependentTextArrives() {
        typeSoftApt()
        assertTrue(connection.setComposingRegion(0, 3))
        tapSoftKey(KeyEvent.KEYCODE_U)
        assertTrue(connection.commitText("new text ", 1))

        assertCommits("new text ")
        assertPairs(KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_P, KeyEvent.KEYCODE_T, KeyEvent.KEYCODE_U)
    }

    @Test @Config(sdk = [34, 35])
    fun rangeReplacementCanAppendToAnUnchangedWordSentByThisConnection() {
        for (letter in "apt") assertTrue(connection.commitText(letter.toString(), 1))
        assertTrue(connection.replaceText(0, 3, "apt ", 1, null))
        assertFalse(connection.replaceText(0, 3, "get ", 1, null))

        assertCommits("a", "p", "t", " ")
        assertTrue(keys.isEmpty())
    }

    @Test @Config(sdk = [34, 35])
    fun wholeRangeReplacementCanEditOnlyTheSuffixOfAReclaimedWord() {
        reclaimAptWithPendingI()
        assertTrue(connection.replaceText(0, 4, "aptitude ", 1, null))
        assertFalse(connection.replaceText(0, 8, "changed ", 1, null))

        assertCommits("apt", "itude ")
        assertTrue(keys.isEmpty())
    }

    @Test
    fun localAndRejectedImeEditsDoNotLoseTheReclaimedPrefix() {
        val edits = listOf<() -> Unit>(
            { assertTrue(connection.setSelection(1, 1)) },
            { assertTrue(connection.deleteSurroundingText(0, 0)) },
            { assertTrue(connection.deleteSurroundingTextInCodePoints(0, 0)) },
            { assertFalse(connection.setComposingRegion(8, 9)) },
        )
        for (edit in edits) {
            reclaimAptWithPendingI()
            edit()
            assertTrue(connection.commitText("apti ", 1))
            assertCommits("apt", "i ")
            commits.clear()
        }
        assertTrue(keys.isEmpty())
    }

    @Test
    fun backspaceRemovesOnlyTheUnsentSuffixOfAReclaimedWord() {
        reclaimAptWithPendingI()
        tapSoftKey(KeyEvent.KEYCODE_DEL)
        assertEquals("", editable().toString())
        assertTrue(connection.commitText("apt ", 1))

        assertCommits("apt", " ")
        assertTrue(keys.isEmpty())
    }

    @Test
    fun reclaimedDraftFinalizationRecognizesItsFullWordAfterSoftSpaceOrEnter() {
        for ((key, separator) in listOf(KeyEvent.KEYCODE_SPACE to " ", KeyEvent.KEYCODE_ENTER to "\n",
            KeyEvent.KEYCODE_NUMPAD_ENTER to "\r\n")) {
            assertTrue(connection.beginBatchEdit())
            reclaimAptWithPendingI()
            tapSoftKey(key)
            assertTrue(connection.commitText("apti$separator", 1))
            assertFalse(connection.endBatchEdit())

            assertCommits("apt", "i")
            assertPairs(key)
            commits.clear()
            keys.clear()
        }
    }

    @Test
    fun lateTextAfterAnEditorActionDoesNotSubmitTheCommandAgain() {
        assertTrue(connection.beginBatchEdit())
        assertTrue(connection.setComposingText("pwd", 1))
        assertTrue(connection.performEditorAction(EditorInfo.IME_ACTION_DONE))
        assertTrue(connection.commitText("pwd\n", 1))
        assertFalse(connection.endBatchEdit())
        assertCommits("pwd")
        assertPairs(KeyEvent.KEYCODE_ENTER)

        tapSoftKey(KeyEvent.KEYCODE_ENTER)
        assertPairs(KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_ENTER)
    }

    @Test
    fun pasteKeyLetsThePasteHandlerRetireAnImeOwnedDraft() {
        reclaimAptWithPendingI()
        tapSoftKey(KeyEvent.KEYCODE_PASTE)
        assertPairs(KeyEvent.KEYCODE_PASTE)
        assertCommits("apt")
        assertTrue(connection.prepareForExternalInput())
        assertCommits("apt", "i")
        assertFalse(connection.commitText("apti", 1))
    }

    @Test
    fun pasteRetiresAReclaimedRegionEvenWithoutAnUnsentSuffix() {
        assertTrue(connection.commitText("apt", 1))
        assertTrue(connection.setComposingRegion(0, 3))
        assertEquals("", editable().toString())
        assertTrue(connection.prepareForExternalInput())
        assertFalse(connection.commitText("apt ", 1))
        assertCommits("apt")
    }

    @Test
    fun aSoftSpaceAndLateCommitFinalizeTheSameDraftOnlyOnceWithinTheBatch() {
        assertTrue(connection.beginBatchEdit())
        assertTrue(connection.setComposingText("apt", 1))
        tapSoftKey(KeyEvent.KEYCODE_SPACE)
        assertTrue(connection.commitText("apt ", 1))
        assertFalse(connection.endBatchEdit())

        assertCommits("apt")
        assertPairs(KeyEvent.KEYCODE_SPACE)
        assertEquals(listOf("text:apt", "key:0:62", "key:1:62"), deliveryOrder)
        assertTrue(connection.commitText("apt ", 1))
        assertCommits("apt", "apt ")
    }

    @Test
    fun physicalKeysAndMatchingPastedTextAreIndependentInput() {
        listOf(KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_P, KeyEvent.KEYCODE_T).forEach { key ->
            val down = KeyEvent(10L, 10L, KeyEvent.ACTION_DOWN, key, 0, 0,
                7, 0, KeyEvent.FLAG_FROM_SYSTEM, InputDevice.SOURCE_KEYBOARD)
            assertTrue(connection.sendKeyEvent(down))
            assertTrue(connection.sendKeyEvent(KeyEvent.changeAction(down, KeyEvent.ACTION_UP)))
        }
        assertTrue(connection.commitText("apt ", 1))
        assertTrue(connection.commitText("apt ", 1))
        assertCommits("apt ", "apt ")
        assertEquals(6, keys.size)
    }

    @Test
    fun aBackspaceCancelsReclaimingAnEarlierSoftWord() {
        connection.acceptUnmarkedRawReplay = true
        typeSoftApt()
        tapSoftKey(KeyEvent.KEYCODE_DEL)
        assertTrue(connection.commitText("apt ", 1))

        assertCommits("apt ")
        assertPairs(KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_P, KeyEvent.KEYCODE_T, KeyEvent.KEYCODE_DEL)
    }

    @Test
    fun aNewInputConnectionCannotReclaimTextSentByTheOldOne() {
        connection.acceptUnmarkedRawReplay = true
        typeSoftApt()
        val retired = connection
        connection = connect()
        connection.acceptUnmarkedRawReplay = true
        assertFalse(retired.commitText("apt ", 1))
        retired.closeConnection()
        assertTrue(connection.commitText("apt ", 1))

        assertCommits("apt ")
        assertPairs(KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_P, KeyEvent.KEYCODE_T)
    }

    @Test
    fun mixedCharacterEventsCommitInOrderWithoutDuplicatingOrResurrectingCancelledText() {
        assertTrue(connection.setComposingText("cancel", 1))
        assertTrue(connection.setComposingText("", 1))
        assertTrue(connection.setComposingText("文件", 1))
        @Suppress("DEPRECATION")
        val characters = KeyEvent(30L, " -- 'a b' | λ🚀", KeyCharacterMap.VIRTUAL_KEYBOARD, KeyEvent.FLAG_SOFT_KEYBOARD)
        assertTrue(connection.sendKeyEvent(characters))
        assertTrue(connection.finishComposingText())
        assertEquals(listOf("text:文件", "key:2:0"), deliveryOrder)
        assertSame(characters, keys.single())
    }

    @Test
    fun rawDeleteEditsTheLocalCandidateAndLeavesPreviouslyTypedTerminalTextAlone() {
        assertTrue(connection.commitText("keep ", 1))
        assertTrue(connection.setComposingText("a🙂b", 1))
        assertTrue(connection.setSelection(3, 3))
        fun tap(key: Int) {
            val down = KeyEvent(KeyEvent.ACTION_DOWN, key)
            assertTrue(connection.sendKeyEvent(down))
            assertTrue(connection.sendKeyEvent(KeyEvent.changeAction(down, KeyEvent.ACTION_UP)))
        }
        tap(KeyEvent.KEYCODE_DEL)
        assertEquals("ab", editable().toString())
        tap(KeyEvent.KEYCODE_FORWARD_DEL)
        assertEquals("a", editable().toString())
        assertTrue(keys.isEmpty())
        assertCommits("keep ")
        assertTrue(connection.finishComposingText())
        assertCommits("keep ", "a")
        tap(KeyEvent.KEYCODE_DEL)
        assertEquals(listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP), keys.map { it.action })
        assertTrue(keys.all { it.keyCode == KeyEvent.KEYCODE_DEL })
    }

    @Test
    fun modifierAndSystemKeysLeaveLanguageCompositionPending() {
        assertTrue(connection.setComposingText("に", 1))
        for (key in listOf(KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_BACK)) {
            val down = KeyEvent(KeyEvent.ACTION_DOWN, key)
            assertTrue(connection.sendKeyEvent(down))
            assertTrue(connection.sendKeyEvent(KeyEvent.changeAction(down, KeyEvent.ACTION_UP)))
        }
        assertTrue(commits.isEmpty())
        assertTrue(connection.commitText("日本", 1))
        assertCommits("日本")
    }

    @Test
    fun rawDownUpAndMultipleEventsPreserveIdentityModifiersRepeatsAndCharacters() {
        val modifiers = KeyEvent.META_CTRL_ON or KeyEvent.META_ALT_ON or KeyEvent.META_SHIFT_ON
        val down = KeyEvent(10L, 20L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_C, 3, modifiers,
            7, 46, KeyEvent.FLAG_FROM_SYSTEM, InputDevice.SOURCE_KEYBOARD)
        val up = KeyEvent.changeAction(down, KeyEvent.ACTION_UP)
        @Suppress("DEPRECATION")
        val multiple = KeyEvent(30L, "\u03bb\uD83D\uDE42\n", 7, KeyEvent.FLAG_SOFT_KEYBOARD)
        val events = listOf(down, up, multiple)
        events.forEach { assertTrue(connection.sendKeyEvent(it)) }

        assertEquals(3, keys.size)
        events.forEachIndexed { index, original -> assertSame(original, keys[index]) }
        assertEquals(modifiers, keys[0].metaState)
        assertEquals(3, keys[0].repeatCount)
        assertEquals(KeyEvent.ACTION_MULTIPLE, keys[2].action)
        assertEquals("\u03bb\uD83D\uDE42\n", keys[2].characters)
        assertTrue(commits.isEmpty())
        assertEquals("", editable().toString())
    }

    private fun assertRetiredConnectionRejectsWrites(retired: NativeTerminalInputConnection) {
        assertNull(retired.editable)
        assertFalse(retired.commitText("late", 1))
        assertFalse(retired.setComposingText("late", 1))
        assertFalse(retired.setComposingRegion(0, 1))
        assertFalse(retired.setSelection(0, 0))
        assertFalse(retired.finishComposingText())
        assertFalse(retired.deleteSurroundingText(1, 1))
        assertFalse(retired.deleteSurroundingTextInCodePoints(1, 1))
        assertFalse(retired.performEditorAction(EditorInfo.IME_ACTION_DONE))
        assertFalse(retired.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A)))
        assertFalse(retired.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_A)))
    }

    @Test
    fun closeDiscardsPendingCompositionAndRepeatedCloseCannotFlushOrWrite() {
        assertTrue(connection.setComposingText("must never reach terminal", 1))
        val heldEditable = editable()
        connection.closeConnection()
        assertEquals("", heldEditable.toString())
        assertRetiredConnectionRejectsWrites(connection)
        connection.closeConnection()
        assertRetiredConnectionRejectsWrites(connection)
        assertTrue(commits.isEmpty())
        assertTrue(keys.isEmpty())
    }

    @Test
    fun replacingOwnerRejectsOldCallbacksAndOldCloseDoesNotRevokeReplacement() {
        assertTrue(connection.setComposingText("stale composition", 1))
        val retired = connection
        connection = connect()
        assertRetiredConnectionRejectsWrites(retired)
        retired.closeConnection()
        assertRetiredConnectionRejectsWrites(retired)
        assertTrue(commits.isEmpty())
        assertTrue(keys.isEmpty())

        assertTrue(connection.setComposingText("current", 1))
        assertTrue(connection.commitText("current text", 1))
        assertCommits("current text")
        assertTrue(connection.deleteSurroundingText(1, 0))
        assertPairs(KeyEvent.KEYCODE_DEL)
    }

    @Test
    fun explicitOwnerInvalidationRejectsLateCompositionAndTerminalKeys() {
        assertTrue(connection.setComposingText("pending", 1))
        owner.invalidate()
        assertRetiredConnectionRejectsWrites(connection)
        connection.closeConnection()
        assertTrue(commits.isEmpty())
        assertTrue(keys.isEmpty())
    }
}
