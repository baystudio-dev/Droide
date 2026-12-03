package com.baystudio.droide.ui

import android.app.Application
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.baystudio.droide.core.*
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w420dp-h860dp")
class WorkspaceNoticeDismissalTest {
    @get:Rule val compose = createComposeRule()
    private val root = Files.createTempDirectory("notice-preservation-").toFile()
    @After fun cleanup() { root.deleteRecursively() }

    @Test fun preferenceDismissalDoesNotRetryOrClearTheReadFailure() {
        var retries = 0
        val failed = mutableStateOf(true)
        compose.setContent { DroideTheme { PreferenceReadFailureRow("Preferences", failed.value) { retries++ } } }
        compose.onNodeWithContentDescription("Dismiss message").performClick()
        compose.onNodeWithText("Preferences could not be read. Stored data was kept.").assertDoesNotExist()
        assertTrue(failed.value)
        assertEquals(0, retries)
        compose.onNodeWithText("Retry").assertIsDisplayed().performClick()
        assertEquals(1, retries)
    }

    @Test fun browserNoticeCanCloseWithoutClosingBrowserAndNewDialogIsVisible() {
        var opened = 0
        var dialog by mutableStateOf(false)
        var visible by mutableStateOf(true)
        compose.setContent { WorkspaceNoticeHost(root.path) { DroideTheme {
            if (visible) BrowserRetentionNotice(true, dialog) { opened++ }
        } } }
        compose.onNodeWithContentDescription("Dismiss message").performClick()
        compose.onNodeWithText("Browser kept active · uses RAM").assertDoesNotExist()
        assertEquals(0, opened)
        compose.runOnIdle { visible = false }
        compose.waitForIdle()
        compose.runOnIdle { visible = true }
        compose.onNodeWithText("Browser kept active · uses RAM").assertDoesNotExist()
        compose.onNodeWithText("View browser").performClick()
        assertEquals(1, opened)
        compose.runOnIdle { dialog = true }
        compose.onNodeWithText("Browser needs a response").assertIsDisplayed()
    }

    @Test fun explorerNoticeDismissalPreservesFilesAndUnderlyingRecoveryMessage() {
        val file = root.resolve("work.txt").apply { writeText("work to preserve") }
        val files = FileRepository(root)
        val state = ExplorerWorkspaceState().apply { importNotice = "Import needs review; original files retained" }
        var visible by mutableStateOf(true)
        compose.setContent { WorkspaceNoticeHost(root.path) { DroideTheme { Box(Modifier.size(420.dp, 800.dp)) {
            if (visible) compose.TestFileExplorer(files, state, onOpen = {})
        } } } }
        compose.waitUntil(5_000) { state.children[""]?.isNotEmpty() == true }
        compose.onNodeWithContentDescription("Dismiss message").performClick()
        compose.onNodeWithText("Import needs review; original files retained").assertDoesNotExist()
        compose.runOnIdle { visible = false }
        compose.waitForIdle()
        compose.runOnIdle { visible = true }
        compose.onNodeWithText("Import needs review; original files retained").assertDoesNotExist()
        assertEquals("Import needs review; original files retained", state.importNotice)
        assertEquals("work to preserve", file.readText())
        compose.onNodeWithText("work.txt").assertExists()
    }

    @Test fun resolvedSearchLimitIsShownIfTheSameQueryHitsItAgain() {
        val files = FileRepository(root)
        val state = ExplorerWorkspaceState().apply { query = "needle" }
        val matches = (0..200).map { root.resolve("needle-$it") }
        matches.forEach { it.createNewFile() }
        val warning = "Showing first 200 files; narrow the name for more."
        var visible by mutableStateOf(true)
        compose.setContent { WorkspaceNoticeHost(root.path) { DroideTheme {
            if (visible) compose.TestFileExplorer(files, state, onOpen = {})
        } } }
        fun awaitResult(count: Int, message: String?) = compose.waitUntil(10_000) {
            compose.runOnIdle { state.searchResults.size == count && state.searchNotice == message }
        }
        awaitResult(200, warning)
        compose.onNodeWithContentDescription("Dismiss message").performClick()
        compose.runOnIdle { visible = false }
        compose.waitForIdle()
        compose.runOnIdle { visible = true }
        compose.onNodeWithText(warning).assertDoesNotExist()

        val extra = matches.takeLast(2)
        extra.forEach { assertTrue(it.delete()) }
        compose.runOnIdle { state.requestRefresh() }
        awaitResult(199, null)
        extra.forEach { assertTrue(it.createNewFile()) }
        compose.runOnIdle { state.requestRefresh() }
        awaitResult(200, warning)
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        compose.onNodeWithText(warning).assertIsDisplayed()
        compose.runOnIdle { visible = false }
        compose.waitForIdle()
        compose.runOnIdle { visible = true }
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        compose.onNodeWithText(warning).assertIsDisplayed()
    }

    @Test fun inspectingPendingSyncFilesDoesNotPublishAndReviewRemainsAvailable() {
        val state = WorkspaceAgentSyncState(phase = WorkspaceAgentSyncPhase.PENDING, sourceRoot = root.path,
            executionRoot = "persistent-cli-copy", pendingPaths = listOf("work.txt"), pendingCount = 1)
        var reviews = 0
        compose.setContent { DroideTheme { AgentWorkspaceSyncNotice(state, false) { reviews++ } } }
        compose.onNodeWithText(state.label).assertDoesNotExist()
        compose.onNodeWithText("Files (1)").performClick()
        compose.onNodeWithText("work.txt").assertExists()
        assertEquals(0, reviews)
        assertEquals(1, state.pendingCount)
        compose.onNodeWithText("Review files").performClick()
        assertEquals(1, reviews)
    }

    @Test fun largeFileDismissalPreservesBufferLimitsAndRedisplaysIncreasedSeverity() {
        val original = root.resolve("large.txt").apply { writeText("saved original") }
        val files = FileRepository(root)
        val document = EditorDocument("large.txt")
        runBlocking { document.ensureLoaded(files) }
        document.applyWorkspaceText("x".repeat(EditorLargeFilePolicy.FULL_INTELLIGENCE_MAX_BYTES.toInt() + 1), "test")
        compose.setContent { DroideTheme { EditorLargeFileStatusBar(document) } }
        compose.onNodeWithContentDescription("Dismiss large file message").performClick()
        compose.onNodeWithText("Performance mode · code intelligence and wrap are reduced.").assertDoesNotExist()
        assertTrue(document.dirty)
        assertTrue(document.largeFileOptimized)
        val oversized = "x".repeat(EditorLargeFilePolicy.MAX_EDITABLE_BYTES.toInt() + 1)
        compose.runOnIdle { document.capture(oversized) }
        compose.onNodeWithText("Editor stays active. Reduce below 20 MiB to save.").assertIsDisplayed()
        compose.onNodeWithContentDescription("Dismiss large file message").performClick()
        val failure = runBlocking { document.save(files) }.exceptionOrNull()
        assertTrue(failure?.message.orEmpty().contains("20 MiB"))
        assertEquals("saved original", original.readText())
        assertEquals(oversized, document.content)
        assertTrue(document.dirty)
    }
}
