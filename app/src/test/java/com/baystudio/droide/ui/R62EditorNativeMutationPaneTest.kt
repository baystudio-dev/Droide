package com.baystudio.droide.ui

import android.app.Application
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.createComposeRule
import com.baystudio.droide.core.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Actual EditorPane/Sora/authority wiring. Authored; requires restored Android test dependencies. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class R62EditorNativeMutationPaneTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val temp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var state: EditorWorkspaceState
    private lateinit var document: EditorDocument
    private lateinit var bridge: ActiveEditorBridge
    private lateinit var authority: EditorWorkspaceDocumentAuthority
    private lateinit var editor: DroideCodeEditor
    private lateinit var sourceFile: java.io.File
    private var terminal: TerminalManager? = null
    private var visible by mutableStateOf(true)
    private val lsp = object : LspManager {
        override val diagnostics = MutableStateFlow<Map<String, List<LspDiagnostic>>>(emptyMap())
        override suspend fun diagnose(relPath: String) = ""
        override suspend fun lsp(op: String, path: String, line: Int, col: Int) = ""
    }
    private fun editors(view: View): List<DroideCodeEditor> = when (view) {
        is DroideCodeEditor -> listOf(view)
        is ViewGroup -> (0 until view.childCount).flatMap { editors(view.getChildAt(it)) }
        else -> emptyList()
    }
    private fun mount() {
        val root = temp.newFolder()
        sourceFile = root.resolve("a.txt").apply { writeText("abc") }
        val files = FileRepository(root)
        state = EditorWorkspaceState()
        document = state.document("a.txt")
        runBlocking { document.ensureLoaded(files) }
        bridge = ActiveEditorBridge()
        authority = EditorWorkspaceDocumentAuthority(state, Dispatchers.Unconfined)
        val terminals = TerminalManager(scope, root,
            linuxLaunchSpecFactory = { _, _ -> error("No Linux launch permitted in this fixture") },
            localSessionFactory = { _, _, _ -> error("No terminal creation permitted in this fixture") },
        ).also { terminal = it }
        val formatter = FormatterManager(root, terminals)
        val theme = ThemeManager(root).snapshot()
        lateinit var rootView: View
        compose.setContent {
            rootView = LocalView.current
            DroideTheme { if (visible) EditorPane(files, "a.txt", document, bridge,
                lsp = lsp, formatter = formatter, theme = theme,
                accessoryInputFocus = remember { AccessoryInputFocusController() },
                accessoryKeysExpanded = false, onAccessoryKeysExpandedChange = {}) }
        }
        compose.runOnIdle { editor = editors(rootView).single() }
    }
    private fun snapshot() = runBlocking { checkNotNull(authority.snapshot("a.txt")) }
    private fun replace(expected: WorkspaceDocumentVersion, text: String) = runBlocking {
        authority.replaceText("a.txt", expected, text, "Agent edit")
    }
    @After fun cleanUp() { scope.cancel(); terminal?.dispose(false) }

    @Test fun appliedReturnsWithNativeModelAndImmediateCaptureSynchronized() {
        mount()
        compose.runOnIdle {
            val before = snapshot()
            assertTrue(replace(before.version, "XYZ") is WorkspaceDocumentMutationResult.Applied)
            assertEquals("XYZ", editor.text.toString())
            assertEquals("XYZ", document.content)
            assertTrue(bridge.capture()) // Before a new Compose frame can reconcile anything.
            assertEquals("XYZ", document.content)
            assertEquals("abc", sourceFile.readText())
            editor.text.insert(0, 3, "!")
            assertEquals("XYZ!", document.content)
        }
    }
    @Test fun currentCaretIsClampedWithoutRejectingReviewedVersion() {
        mount()
        compose.runOnIdle {
            val before = snapshot()
            editor.setSelectionOffsets(2, 3)
            val applied = replace(before.version, "x") as WorkspaceDocumentMutationResult.Applied
            assertEquals(1, applied.after.selectionStart)
            assertEquals(1, applied.after.selectionEnd)
            assertEquals(1, editor.cursor.left)
            assertEquals(1, editor.cursor.right)
            val input = requireNotNull(editor.onCreateInputConnection(EditorInfo()))
            assertTrue(input.commitText("é語", 1))
            assertEquals("xé語", document.content)
            assertEquals(document.content, editor.text.toString())
        }
    }
    @Test fun replacementPublishesTheSameCaretThatTheKeyboardUsesNextToAnEmoji() {
        mount()
        compose.runOnIdle {
            editor.setSelectionOffsets(1)
            val applied = replace(snapshot().version, "🙂x") as WorkspaceDocumentMutationResult.Applied
            assertEquals(2, editor.cursor.left)
            assertEquals(editor.cursor.left, applied.after.selectionStart)
            assertEquals(editor.cursor.right, applied.after.selectionEnd)
            val info = EditorInfo()
            val input = requireNotNull(editor.onCreateInputConnection(info))
            assertEquals(applied.after.selectionStart, info.initialSelStart)
            assertTrue(input.commitText("é", 1))
            assertEquals("🙂éx", document.content)
        }
    }

    @Test @Config(sdk = [29, 30, 34, 35])
    fun textProfilesAllowComposingOverAnEditorSelection() {
        mount()
        compose.runOnIdle {
            assertEquals(InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT, editor.inputType and InputType.TYPE_MASK_VARIATION)
            for (mode in CodingKeyboardMode.values().filterNot { it.requestsRawInput() }) {
                editor.applyKeyboardMode(mode)
                editor.setSelectionOffsets(1, editor.text.length)
                val info = EditorInfo()
                val input = requireNotNull(editor.onCreateInputConnection(info))
                // A text-only IME chooses whether it can type from the advertised class.
                assertEquals(mode.name, InputType.TYPE_CLASS_TEXT, info.inputType and InputType.TYPE_MASK_CLASS)
                assertTrue(info.inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE != 0)
                if (mode == CodingKeyboardMode.COMPACT) {
                    assertTrue(info.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0)
                }
                assertEquals(1, info.initialSelStart)
                assertEquals(editor.text.length, info.initialSelEnd)
                val correctionsOn = mode == CodingKeyboardMode.NORMAL
                val variation = if (correctionsOn) InputType.TYPE_TEXT_VARIATION_NORMAL else InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT
                assertEquals(variation, info.inputType and InputType.TYPE_MASK_VARIATION)
                assertEquals(0, info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING)
                assertEquals(!correctionsOn, info.inputType and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS != 0)
                assertEquals(correctionsOn, info.inputType and InputType.TYPE_TEXT_FLAG_AUTO_CORRECT != 0)
                assertTrue(input.setComposingText("ni", 1))
                assertTrue(input.setComposingText("に", 1))
                assertTrue(input.commitText("日本🙂", 1))
                assertTrue(input.finishComposingText())
                assertEquals("a日本🙂", editor.text.toString())
                assertEquals(editor.text.toString(), document.content)
            }
        }
    }

    @Test @Config(sdk = [29, 35])
    fun classicEditorAcceptsRawKeysAndCanSwitchBackToTextComposition() {
        mount()
        compose.runOnIdle {
            editor.applyKeyboardMode(CodingKeyboardMode.CLASSIC)
            editor.setSelectionOffsets(3)
            val info = EditorInfo()
            assertNotNull(editor.onCreateInputConnection(info))
            assertEquals(InputType.TYPE_NULL, info.inputType)
            assertEquals(0, info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING)
            assertTrue(editor.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_Z)))
            editor.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_Z))
            assertEquals("abcz", document.content)

            editor.applyKeyboardMode(CodingKeyboardMode.COMPACT)
            val textInfo = EditorInfo()
            val textInput = requireNotNull(editor.onCreateInputConnection(textInfo))
            assertEquals(InputType.TYPE_CLASS_TEXT, textInfo.inputType and InputType.TYPE_MASK_CLASS)
            assertTrue(textInput.setComposingText("ni", 1))
            assertTrue(textInput.commitText("に", 1))
            assertEquals("abczに", document.content)
        }
    }

    @Test fun typingAfterAWindowsLineEndDoesNotSplitTheLineBreak() {
        mount()
        compose.runOnIdle {
            editor.setSelectionOffsets(2)
            val applied = replace(snapshot().version, "a\r\nb") as WorkspaceDocumentMutationResult.Applied
            assertEquals(3, applied.after.selectionStart)
            assertEquals(3, editor.cursor.right)
            val input = requireNotNull(editor.onCreateInputConnection(EditorInfo()))
            assertTrue(input.commitText("x", 1))
            assertEquals("a\r\nxb", document.content)
        }
    }

    @Test fun hardwareKeysStillWorkWhenTheSoftKeyboardIsDisabledAndReviewHasNoConnection() {
        mount()
        compose.runOnIdle {
            editor.applyKeyboardMode(CodingKeyboardMode.NORMAL)
            editor.setSelectionOffsets(3)
            editor.setSoftKeyboardEnabled(false)
            val info = EditorInfo()
            assertNotNull(editor.onCreateInputConnection(info))
            assertEquals(InputType.TYPE_NULL, info.inputType)
            assertTrue(editor.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_Z)))
            editor.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_Z))
            assertEquals("abcz", document.content)
            editor.applyReviewMode(true)
            assertNull(editor.onCreateInputConnection(EditorInfo()))
        }
    }

    @Test fun userTypingAfterReviewRemainsConflictAndIsNotOverwritten() {
        mount()
        compose.runOnIdle {
            val before = snapshot()
            editor.text.insert(0, 3, " user")
            assertTrue(replace(before.version, "XYZ") is WorkspaceDocumentMutationResult.Conflict)
            assertEquals("abc user", editor.text.toString())
            assertEquals("abc user", document.content)
        }
    }
    @Test fun existingUndoHistoryAndAgentReplacementAreSeparateUndoSteps() {
        mount()
        compose.runOnIdle {
            editor.text.insert(0, 3, "!")
            assertTrue(replace(snapshot().version, "XYZ") is WorkspaceDocumentMutationResult.Applied)
            editor.undo()
            assertEquals("abc!", editor.text.toString())
            assertEquals("abc!", document.content)
            editor.undo()
            assertEquals("abc", editor.text.toString())
            editor.redo()
            editor.redo()
            assertEquals("XYZ", editor.text.toString())
            assertEquals("XYZ", document.content)
        }
    }
    @Test fun retainedCompositionSettlesBeforeFinalVersionCheck() {
        mount()
        compose.runOnIdle {
            val before = snapshot()
            editor.setSelectionOffsets(3, 3)
            val connection = checkNotNull(editor.onCreateInputConnection(EditorInfo()))
            assertTrue(connection.setComposingText(" typed", 1))
            assertTrue(replace(before.version, "XYZ") is WorkspaceDocumentMutationResult.Conflict)
            assertFalse(editor.hasComposingText())
            assertEquals("abc typed", editor.text.toString())
            assertEquals("abc typed", document.content)
        }
    }
    @Test fun unfinishedBatchFailsWithoutReplacingTextAndCanRecover() {
        mount()
        compose.runOnIdle {
            val before = snapshot()
            editor.text.beginBatchEdit()
            try { assertTrue(runCatching { replace(before.version, "XYZ") }.isFailure) }
            finally { editor.text.endBatchEdit() }
            assertEquals("abc", editor.text.toString())
            assertTrue(replace(before.version, "XYZ") is WorkspaceDocumentMutationResult.Applied)
        }
    }
    @Test fun focusYieldDoesNotReleaseEditorOrMakeItReadOnly() {
        mount()
        compose.runOnIdle {
            editor.requestFocus()
            assertTrue(bridge.yieldToAgentComposer())
            assertFalse(editor.hasFocus())
            assertFalse(editor.isReleased)
            assertTrue(document.canEdit)
            assertTrue(replace(snapshot().version, "XYZ") is WorkspaceDocumentMutationResult.Applied)
        }
    }
    @Test fun detachedBindingCannotPublishOrClearReplacementFocus() {
        mount()
        lateinit var oldBinding: EditorNativeMutationBinding
        var oldYield: (() -> Unit)? = null
        compose.runOnIdle { oldBinding = checkNotNull(document.nativeMutationBinding); oldYield = bridge.yieldInputFocus; visible = false }
        compose.runOnIdle { assertNull(document.nativeMutationBinding); visible = true }
        compose.runOnIdle {
            val current = checkNotNull(document.nativeMutationBinding)
            assertNotSame(oldBinding, current)
            val replacement = current.owner as DroideCodeEditor
            replacement.requestFocus()
            oldYield?.invoke()
            assertTrue(replacement.hasFocus())
            assertTrue(runCatching { oldBinding.prepare() }.isFailure)
        }
    }
}
