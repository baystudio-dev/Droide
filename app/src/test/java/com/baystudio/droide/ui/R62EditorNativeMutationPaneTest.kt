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
import org.junit.runners.model.FrameworkMethod
import org.robolectric.RobolectricTestRunner
import org.robolectric.internal.bytecode.InstrumentationConfiguration
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** JVM native libraries belong to a class loader. Share only the Android-free JNI
 * entry points so every SDK sandbox performs the real filesystem operation. */
class EditorFilePublicationTestRunner(test: Class<*>) : RobolectricTestRunner(test) {
    override fun createClassLoaderConfig(method: FrameworkMethod): InstrumentationConfiguration =
        InstrumentationConfiguration.Builder(super.createClassLoaderConfig(method))
            .doNotAcquireClass(NativeFilePublication::class.java.name)
            .build()
}

/** Actual EditorPane/Sora/authority wiring. */
@RunWith(EditorFilePublicationTestRunner::class)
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

    @Test fun explicitProjectDiscardAlsoUpdatesTheMountedSoraBufferInReviewMode() {
        mount()
        compose.runOnIdle {
            editor.text.insert(0, 3, " typed")
            document.setReviewMode(true)
            editor.applyReviewMode(true)
            val saves = EditorSaveCoordinator(state, FileRepository(sourceFile.parentFile!!), bridge)
            val decision = ProjectCreationEdits(state, bridge, saves, { true }, { error("unexpected save") },
                { bridge.captureForSave() }, { error("existing file closed") })
            val shown = decision.review()
            assertEquals(listOf("a.txt"), shown.map { it.path })
            runBlocking { decision.resolve(shown, false) }
            assertEquals("abc", editor.text.toString())
            assertTrue(decision.review().isEmpty())
            assertEquals("abc", sourceFile.readText())
            assertTrue(document.reviewMode)
        }
    }

    @Test @Config(sdk = [29, 35])
    fun repeatedImeRegionBalancesOnlyItsOwnBatchAndLeavesFileUsable() {
        mount()
        compose.runOnIdle {
            editor.setSelectionOffsets(3)
            val input = requireNotNull(editor.onCreateInputConnection(EditorInfo()))
            assertTrue(input.commitText("!", 1))
            assertTrue(input.beginBatchEdit())
            assertTrue(input.setComposingRegion(0, 3))
            assertTrue(input.setComposingRegion(3, 0))
            assertTrue(input.finishComposingText())
            assertTrue(input.finishComposingText())
            assertTrue(editor.text.isInBatchEdit)
            input.endBatchEdit()
            assertFalse(editor.text.isInBatchEdit)
            val saves = EditorSaveCoordinator(state, FileRepository(sourceFile.parentFile!!), bridge)
            val report = runBlocking { saves.saveDocument(document) }
            report.continuationFailure()?.let { (path, cause) -> throw AssertionError("Save failed for $path", cause) }
            assertEquals(listOf("a.txt"), report.savedPaths)
            assertEquals("abc!", sourceFile.readText())
            assertTrue(replace(snapshot().version, "agent") is WorkspaceDocumentMutationResult.Applied)
            assertEquals("agent", document.content)
        }
    }

    @Test @Config(sdk = [29, 35])
    fun imeDeletesWholeCodePointsOutsideTheSelectionAndComposition() {
        mount()
        compose.runOnIdle {
            editor.setSelectionOffsets(0, 3)
            val input = requireNotNull(editor.onCreateInputConnection(EditorInfo()))
            assertTrue(input.commitText("A🙂文x🚀B", 1))
            editor.setSelectionOffsets(4, 5)
            assertTrue(input.setComposingRegion(3, 5))
            assertTrue(input.deleteSurroundingTextInCodePoints(1, 1))
            assertEquals("A文xB", document.content)
            assertEquals("x", input.getSelectedText(0).toString())
            assertTrue(editor.hasComposingText())
            assertTrue(input.commitText("語", 1))
            assertEquals("A語B", document.content)
            assertFalse(editor.text.isInBatchEdit)
            assertFalse(input.deleteSurroundingTextInCodePoints(-1, 0))

            editor.setSelectionOffsets(0, editor.text.length)
            assertTrue(input.commitText("e\u0301", 1))
            assertTrue(input.deleteSurroundingTextInCodePoints(1, 0))
            assertEquals("e", editor.text.toString())
            editor.setSelectionOffsets(0, editor.text.length)
            assertTrue(input.commitText("a\uDE42b", 1))
            editor.setSelectionOffsets(2)
            assertTrue(input.deleteSurroundingTextInCodePoints(1, 1))
            assertEquals("a\uDE42b", editor.text.toString())
        }
    }

    @Test @Config(sdk = [29, 35])
    fun imeCommitPositionsAreRelativeToTheReplacement() {
        mount()
        compose.runOnIdle {
            val input = requireNotNull(editor.onCreateInputConnection(EditorInfo()))
            editor.setSelectionOffsets(1, 2)
            assertTrue(input.commitText("語", 0))
            assertEquals(1, editor.cursor.left)
            assertTrue(input.commitText("X", 1))
            assertEquals("aX語c", document.content)
            assertTrue(input.setComposingRegion(1, 3))
            assertTrue(input.setSelection(4, 4))
            assertTrue(input.commitText("文", 2))
            assertEquals("a文c", document.content)
            assertEquals(3, editor.cursor.left)
            assertTrue(input.commitText("\n", 0))
            assertTrue(input.commitText("!", 1))
            assertEquals("a文c!\n", document.content)
            assertTrue(input.commitText("z", Int.MIN_VALUE))
            assertEquals(0, editor.cursor.left)
            assertTrue(input.setComposingText("ni", 0))
            assertEquals(0, editor.cursor.left)
            assertTrue(input.setComposingText("日本", 1))
            assertEquals(2, editor.cursor.left)
            assertTrue(input.setComposingText("", 0))
            assertEquals(0, editor.cursor.left)
            assertFalse(editor.hasComposingText())
        }
    }

    @Test @Config(sdk = [34, 35])
    fun attributedRegionAndReplacementUseTheSameCaretAndBatchRules() {
        mount()
        compose.runOnIdle {
            val input = requireNotNull(editor.onCreateInputConnection(EditorInfo()))
            input.beginBatchEdit()
            assertTrue(input.setComposingRegion(0, 1, null))
            assertTrue(input.setComposingRegion(1, 3, null))
            assertTrue(input.replaceText(0, 1, "文", 0, null))
            assertTrue(editor.text.isInBatchEdit)
            input.endBatchEdit()
            assertFalse(editor.text.isInBatchEdit)
            assertEquals(0, editor.cursor.left)
            assertTrue(input.commitText("語", 0, null))
            assertEquals("語文bc", document.content)
            assertEquals(0, editor.cursor.left)
            assertTrue(input.replaceText(Int.MAX_VALUE, 1, "X", 1, null))
            assertEquals("語X", document.content)
            assertFalse(input.replaceText(-1, 1, "late", 1, null))
            assertTrue(input.replaceText(1, 2, "\n", 1, null))
            assertTrue(input.commitText("!", 1))
            assertEquals("語\n!", document.content)
        }
    }

    @Test @Config(sdk = [29, 35])
    @Suppress("DEPRECATION")
    fun classicMultipleCharacterKeyReplacesTheSelectionOnce() {
        mount()
        compose.runOnIdle {
            editor.applyKeyboardMode(CodingKeyboardMode.CLASSIC)
            editor.requestFocus()
            assertNotNull(editor.onCreateInputConnection(EditorInfo()))
            editor.setSelectionOffsets(0, 3)
            val key = KeyEvent(123L, "東京🙂", android.view.KeyCharacterMap.VIRTUAL_KEYBOARD, KeyEvent.FLAG_SOFT_KEYBOARD)
            assertTrue(editor.rootView.dispatchKeyEvent(key))
            assertEquals("東京🙂", document.content)
            editor.undo()
            assertEquals("abc", document.content)
        }
    }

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
