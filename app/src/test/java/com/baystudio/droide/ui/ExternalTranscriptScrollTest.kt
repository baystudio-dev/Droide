package com.baystudio.droide.ui

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.baystudio.droide.DroideApplication
import com.baystudio.droide.core.*
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = DroideApplication::class, qualifiers = "w360dp-h640dp",
    instrumentedPackages = ["androidx.compose.foundation.lazy.layout"])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ExternalTranscriptScrollTest {
    @get:Rule val compose = createComposeRule()
    private val app get() = RuntimeEnvironment.getApplication() as DroideApplication
    private val root = Files.createTempDirectory("external-transcript-").toFile()
    private val history by lazy { SqlitePluginConversationHistory(root) }
    private val reads = mutableListOf<Long>()
    private var failNextRead = false
    private val ui by lazy {
        val source = object : PluginConversationHistory by history {
            override val transcriptReader = object : PluginTranscriptReader {
                override suspend fun readTranscriptBlock(id: String, start: Long, archiveEnd: Long, includeLive: Boolean): List<AgentMessage> {
                    reads += start
                    if (failNextRead) {
                        failNextRead = false
                        throw java.io.IOException("Test storage read failed")
                    }
                    return history.readTranscriptBlock(id, start, archiveEnd, includeLive)
                }
            }
        }
        AgentWorkspaceUiState(app.workspaceHost.runtimeScope, app, history = source)
    }
    private val agent by lazy { AgentService(FileRepository(root), AgentWorkflowTerminal(), GitManager(root),
        maxSubagentDepth = 0, appContext = app, runtimeScope = app.workspaceHost.runtimeScope) }

    @Suppress("UNCHECKED_CAST")
    private val states get() = ExternalAgentSessionController::class.java.getDeclaredField("states")
        .apply { isAccessible = true }.get(ui.externalController) as MutableMap<String, ExternalAgentConversationState>
    @Suppress("UNCHECKED_CAST")
    private val activeRun get() = ExternalAgentSessionController::class.java.getDeclaredField("activeRun\$delegate")
        .apply { isAccessible = true }.get(ui.externalController) as MutableState<ExternalAgentActiveRun?>

    @Before fun openSession() { ApplicationWorkAdmission.initialize(app); ApplicationWorkAdmission.reopenFromUser() }
    @After fun cleanup() { agent.shutdown(); ui.close(); app.workspaceHost.close(); PathSecurity.deleteTreeNoFollow(root) }

    private fun mount() {
        compose.setContent { DroideTheme { Box(Modifier.width(360.dp).height(640.dp)) {
            AgentPane(agent, ui, app.workspaceHost.coordinator.providerConnections, app.workspaceHost.coordinator.localLlamaAgentModels)
        } } }
        compose.waitForIdle()
    }

    @Test fun savedCliConversationScrollsThroughOldAndNewMessagesWhileOutputArrives() {
        val saved = runBlocking {
            var id: String? = null
            repeat(58) { turn ->
                id = history.beginTurn(id, "codex", "CLI question $turn", WorkspaceAgentMode.EDIT, "native-chat").summary.id
                history.finish(checkNotNull(id), "CLI answer $turn", emptyList(), PluginHistoryStatus.COMPLETED)
            }
            checkNotNull(history.load(checkNotNull(id)))
        }
        assertTrue(saved.hasEarlier)
        assertTrue(ui.externalController.openSaved(saved))
        ui.backendId.value = "codex"
        mount()
        val transcript = compose.onNodeWithContentDescription("Agent conversation")
        val inTranscript = hasAnyAncestor(hasContentDescription("Agent conversation"))
        fun row(label: String) = hasText(label) and inTranscript
        fun awaitVisible(label: String) = compose.waitUntil(10_000) {
            compose.mainClock.advanceTimeByFrame()
            compose.onAllNodes(row(label)).fetchSemanticsNodes().isNotEmpty()
        }
        awaitVisible("CLI answer 57")
        compose.onNodeWithText("Earlier messages").assertDoesNotExist()
        compose.onNodeWithText("Latest messages").assertDoesNotExist()
        compose.runOnIdle { assertTrue("Restoring the tail read archived rows: $reads", reads.isEmpty()); failNextRead = true }
        transcript.performScrollToIndex(0)
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Couldn’t load these messages. Retry").fetchSemanticsNodes().isNotEmpty() }
        assertNull(ui.externalController["codex"].persistenceError)
        assertFalse(ui.externalController.busy)
        compose.onNodeWithText("Couldn’t load these messages. Retry").performClick()
        awaitVisible("CLI question 0")
        compose.onNode(row("CLI question 0")).assertIsDisplayed()
        val key = AgentChatConversationKey("codex", saved.summary.id)
        compose.waitUntil(5_000) { ui.chatPosition(key)?.following == false }
        val anchor = checkNotNull(ui.chatPosition(key))
        assertEquals(0, anchor.unread)

        compose.runOnIdle {
            activeRun.value = ExternalAgentActiveRun(9, "codex", "native-chat")
            states["codex"] = states.getValue("codex").copy(liveText = "Current CLI output",
                streamParts = listOf(AgentStreamPart("live-test", 1, AgentStreamPartKind.TEXT,
                    AgentStreamPartState.RUNNING, text = "Current CLI output")))
        }
        compose.waitForIdle()
        compose.onNode(row("CLI question 0")).assertIsDisplayed()
        assertEquals(anchor.anchorKey, ui.chatPosition(key)?.anchorKey)
        assertEquals(anchor.offset, ui.chatPosition(key)?.offset)
        compose.onNodeWithContentDescription("Scroll to latest activity").performClick()
        awaitVisible("Current CLI output")
        assertEquals(saved.summary.id, ui.externalController["codex"].historyId)
    }

}
