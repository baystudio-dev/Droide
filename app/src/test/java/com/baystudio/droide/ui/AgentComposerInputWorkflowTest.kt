package com.baystudio.droide.ui

import android.app.Application
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.TextRange
import com.baystudio.droide.core.AgentMentionTarget
import com.baystudio.droide.core.PathEntry
import com.baystudio.droide.core.QuickOpenMatcher
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w320dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AgentComposerInputWorkflowTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private lateinit var host: View
    private val generation = mutableLongStateOf(0L)
    private val reset = mutableLongStateOf(0L)
    private val draft = mutableStateOf("")
    private var loads = 0
    private var commandCalls = 0
    private var selected: AgentComposerCommand? = null

    @Before fun before() {
    }

    private fun mount(limit: Int = 64_000, paths: AgentComposerPaths? = null) {
        compose.setContent {
            host = LocalView.current
            DroideTheme { Surface(color = MaterialTheme.colorScheme.background) {
                Box(Modifier.fillMaxSize().padding(12.dp), contentAlignment = Alignment.BottomCenter) {
                    AgentComposerInput(
                        value = draft.value, catalogKey = "workspace", commands = AgentComposerCommand.entries,
                        loadMentions = { loads++; listOf(AgentMentionTarget("@plugin/github", "GitHub", "Installed plugin"), AgentMentionTarget("@skill/review-code", "Review code", "Skill")) },
                        onValueChange = { text -> if (text.length > limit) false else { draft.value = text; true } },
                        onCommandSelected = { selected = AgentComposerShortcuts.command(draft.value, false); commandCalls++; draft.value = "" },
                        onFocusChanged = {}, placeholder = "Ask Droide…", maxHeight = 96.dp, dense = true,
                        trailingControl = {}, draftGeneration = generation, textReset = reset, paths = paths,
                    )
                }
            } }
        }
    }

    /** A small project in memory; it records every folder read and project search. */
    private class FakeProject : AgentComposerPaths {
        val listed = mutableListOf<String>()
        val searched = mutableListOf<String>()
        private val folders = mapOf(
            "" to listOf(PathEntry("src", true), PathEntry("My Folder", true), PathEntry("README.md", false),
                PathEntry(".github", true), PathEntry(".env", false)),
            "src" to listOf(PathEntry("main.kt", false), PathEntry("ui", true)),
            "My Folder" to listOf(PathEntry("notes.txt", false)),
        )
        private val files = listOf("README.md", "src/main.kt", "src/ui/MainScreen.kt", "My Folder/notes.txt")
        override suspend fun list(directory: String): List<PathEntry> {
            listed += directory
            return folders[directory] ?: throw java.io.FileNotFoundException(directory)
        }
        override suspend fun find(query: String): List<String> {
            searched += query
            return QuickOpenMatcher.rank(query, files, 20)
        }
    }

    private fun waitForText(text: String) = compose.waitUntil(5_000) {
        compose.onAllNodesWithText(text, substring = false).fetchSemanticsNodes().isNotEmpty()
    }

    @Test fun atListsProjectFilesAndAFolderOpensItsContentsWithOneReadEach() {
        val project = FakeProject()
        mount(paths = project)
        val field = compose.onNode(hasSetTextAction())
        field.performTextInput("@")
        waitForText("src/")
        compose.onNodeWithText("README.md", substring = false).assertExists()
        compose.onNodeWithText("GitHub", substring = false).assertExists()
        compose.onNodeWithText(".env", substring = false).assertDoesNotExist()
        compose.onNodeWithText(".github/", substring = false).assertDoesNotExist()
        // Keystrokes inside one folder filter its single read.
        field.performTextInput("s")
        compose.onNodeWithText("README.md", substring = false).assertDoesNotExist()
        compose.onNodeWithText("src/", substring = false).performClick()
        waitForText("main.kt")
        compose.onNodeWithText("ui/", substring = false).assertExists()
        compose.runOnIdle { assertEquals("@src/", draft.value) }
        compose.onNodeWithText("main.kt", substring = false).performClick()
        field.assertIsFocused()
        compose.runOnIdle {
            assertEquals("@src/main.kt ", draft.value)
            assertEquals(listOf("", "src"), project.listed)
            assertEquals(0, commandCalls)
            assertEquals(1, loads)
        }
        compose.onNodeWithText("ui/", substring = false).assertDoesNotExist()
    }

    @Test fun bareNameSearchesTheProjectAndPathsWithSpacesAreQuoted() {
        val project = FakeProject()
        mount(paths = project)
        val field = compose.onNode(hasSetTextAction())
        field.performTextInput("@mainsc")
        waitForText("MainScreen.kt")
        compose.onNodeWithText("src/ui", substring = false).assertExists()
        compose.onNodeWithText("MainScreen.kt", substring = false).performClick()
        compose.runOnIdle {
            assertEquals("@src/ui/MainScreen.kt ", draft.value)
            assertEquals(listOf("mainsc"), project.searched)
        }
        field.performTextInput("and @My")
        waitForText("My Folder/")
        compose.onNodeWithText("My Folder/", substring = false).performClick()
        waitForText("notes.txt")
        compose.runOnIdle { assertEquals("@src/ui/MainScreen.kt and @\"My Folder/\"", draft.value) }
        compose.onNodeWithText("notes.txt", substring = false).performClick()
        field.assertIsFocused()
        compose.runOnIdle {
            assertEquals("@src/ui/MainScreen.kt and @\"My Folder/notes.txt\" ", draft.value)
            assertEquals(0, commandCalls)
        }
        compose.onNodeWithText("notes.txt", substring = false).assertDoesNotExist()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun finishedMentionInsideTheDraftClosesAndAMissingFolderIsJustEmpty() {
        draft.value = "Fix  now"
        val project = FakeProject()
        mount(paths = project)
        val field = compose.onNode(hasSetTextAction())
        field.performTextInputSelection(TextRange(4))
        field.performTextInput("@READ")
        waitForText("README.md")
        compose.onNodeWithText("README.md", substring = false).performClick()
        field.assertIsFocused()
        compose.runOnIdle { assertEquals("Fix @README.md now", draft.value) }
        compose.onNodeWithText("Project root", substring = false).assertDoesNotExist()
        compose.onNodeWithText("README.md", substring = false).assertDoesNotExist()

        field.performTextInputSelection(TextRange(draft.value.length))
        field.performTextInput(" @nope/")
        waitForText("No matching file, folder, skill, plugin or MCP server.")
        compose.runOnIdle { assertEquals("Fix @README.md now @nope/", draft.value); assertEquals(0, commandCalls) }
    }

    @Test fun slashOpensFeatureWithOneMetadataRead() {
        mount()
        compose.onNodeWithText("/mcp").assertDoesNotExist()
        compose.onNode(hasSetTextAction()).performTextInput("/mc")
        compose.onNodeWithText("/mcp").performClick()
        compose.runOnIdle {
            assertEquals(AgentComposerCommand.MCP, selected)
            assertEquals(1, commandCalls)
            assertEquals(1, loads)
            assertEquals("", draft.value)
        }
        compose.onNodeWithText("/mcp").assertDoesNotExist()
    }

    @Test fun mentionPreservesDraftAndKeyboardFocusWithoutSubmitting() {
        draft.value = "Use "
        mount()
        compose.onNode(hasSetTextAction()).performTextInput("@git")
        compose.waitUntil(5_000) { compose.onAllNodesWithText("GitHub", substring = false).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("GitHub", substring = false).performClick()
        compose.onNode(hasSetTextAction()).assertIsFocused()
        compose.runOnIdle {
            assertEquals("Use @plugin/github ", draft.value)
            assertEquals(0, commandCalls)
            assertEquals(1, loads)
        }
    }

    @Test fun rejectedCompletionPreservesTheOriginalDraft() {
        mount(limit = 5)
        compose.onNode(hasSetTextAction()).performTextInput("@git")
        compose.waitUntil(5_000) { compose.onAllNodesWithText("GitHub", substring = false).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("GitHub", substring = false).performClick()
        compose.runOnIdle { assertEquals("@git", draft.value); assertEquals(0, commandCalls) }
    }
    @Test fun selectingSlashSkillKeepsFocusAndNeverSendsTheMessage() {
        mount()
        compose.onNode(hasSetTextAction()).performTextInput("/rev")
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Review code", substring = false).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Review code", substring = false).performClick()
        compose.onNode(hasSetTextAction()).assertIsFocused()
        compose.runOnIdle { assertEquals("/skill/review-code ", draft.value); assertEquals(0, commandCalls); assertEquals(1, loads) }
    }
    @Test fun acceptedSendRetiresThePreviousKeyboardAndKeepsTheComposerFocused() {
        mount()
        val field = compose.onNode(hasSetTextAction())
        field.performClick()
        lateinit var old: InputConnection
        compose.runOnIdle {
            old = requireNotNull(host.onCreateInputConnection(EditorInfo()))
            assertTrue(old.setComposingText("draft", 1))
        }
        compose.runOnIdle {
            assertEquals("draft", draft.value)
            reset.longValue++
            draft.value = ""
            old.finishComposingText()
        }
        field.assertIsFocused()
        compose.runOnIdle {
            assertEquals("", draft.value)
            old.commitText("old text", 1)
        }
        compose.runOnIdle {
            assertEquals("", draft.value)
            val next = requireNotNull(host.onCreateInputConnection(EditorInfo()))
            assertTrue(next.commitText("next instruction", 1))
        }
        compose.runOnIdle { assertEquals("next instruction", draft.value) }
    }

    private fun switchWhileComposing(nextDraft: String) {
        mount()
        compose.onNode(hasSetTextAction()).performClick()
        lateinit var previous: InputConnection
        compose.runOnIdle {
            previous = requireNotNull(host.onCreateInputConnection(EditorInfo()))
            assertTrue(previous.setComposingText("draft", 1))
        }
        compose.runOnIdle {
            assertEquals("draft", draft.value)
            generation.longValue++
            draft.value = nextDraft
        }
        compose.runOnIdle {
            assertEquals(nextDraft, draft.value)
            assertFalse(previous.commitText("old keyboard", 1))
        }
        compose.runOnIdle { assertEquals(nextDraft, draft.value) }
    }

    @Test fun emptyConversationRejectsThePreviousKeyboardsLastCommit() = switchWhileComposing("")

    @Test fun identicalDraftsInDifferentConversationsOwnDifferentInputConnections() = switchWhileComposing("draft")

}
