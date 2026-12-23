package com.baystudio.droide.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.baystudio.droide.core.*
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.SQLiteMode

/** Header title switcher: separate Droide/plugin sections, confirmed deletes, and busy-state locking. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class AgentPaneHeaderSwitcherTest {
    // Effects run on a standard test dispatcher so loads resume on the UI thread as they do on a device; the default
    // unconfined dispatcher resumes them on the IO thread, and Robolectric then never shows the loaded rows in the popup.
    @get:Rule val compose = createComposeRule(effectContext = StandardTestDispatcher())
    private val root = Files.createTempDirectory("header-switcher-ui-").toFile()
    private val manager by lazy { SessionManager(root) }
    private val history by lazy { SqlitePluginConversationHistory(root) }
    private var selectionEnabled by mutableStateOf(true)
    private val picked = mutableListOf<String>()
    private val deleted = mutableListOf<String>()
    private var allHistory = 0
    private var closed = 0

    @After fun cleanup() {
        runBlocking { history.close() }
        assertTrue(PathSecurity.deleteTreeNoFollow(root))
    }

    private fun seed(agentId: String, title: String, finished: Boolean = true): String = runBlocking {
        val entry = history.beginTurn(null, agentId, title, WorkspaceAgentMode.EDIT, "remote-$agentId")
        if (finished) history.finish(entry.summary.id, "Saved answer", emptyList(), PluginHistoryStatus.COMPLETED).summary.id
        else entry.summary.id
    }

    private fun mount(status: AgentHeaderStatus = AgentHeaderStatus.READY, currentDroide: String? = null) {
        val actions = AgentHistoryActions(
            pickDroide = { picked += "droide:${it.id}" },
            pickPlugin = { picked += "${it.agentId}:${it.id}" },
            droideDeleted = { deleted += "droide:$it" },
            pluginDeleted = { deleted += "${it.agentId}:${it.id}" },
        )
        compose.setContent { DroideTheme { Surface { Box(Modifier.width(360.dp).height(780.dp)) {
            var open by remember { mutableStateOf(false) }
            AgentPaneHeader(
                title = "Fix the db", subtitle = "droide-app · No messages yet",
                subtitleBusy = status == AgentHeaderStatus.WORKING, status = status,
                pluginId = null, onTitleClick = { open = true }, onClose = { closed++ },
                titleMenu = {
                    AgentSessionSwitcherMenu(open, { open = false }, manager, history, currentDroide, null, selectionEnabled, actions,
                        onAllHistory = { allHistory++ })
                },
            )
        } } } }
    }

    private fun waitUntilUi(condition: () -> Boolean) = compose.waitUntil(5_000, condition)
    private fun shown(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    private fun waitFor(text: String) = waitUntilUi { shown(text) }
    private fun waitGone(text: String) = waitUntilUi { !shown(text) }

    private fun openSwitcher() {
        compose.onNodeWithText("Fix the db").performClick()
        waitFor("Droide sessions")
    }

    @Test fun headerShowsStatusAndSwitcherKeepsDroideAndPluginSessionsApart() {
        val builtin = runBlocking { manager.create("Builtin conversation") }
        val plugin = seed("codex", "Codex conversation")
        mount()
        compose.onNodeWithContentDescription("Agent ready").assertExists()
        compose.onNodeWithContentDescription("Close Fix the db").assertHasClickAction().performClick()
        assertEquals(1, closed)

        openSwitcher()
        waitFor("Builtin conversation")
        waitFor("Codex conversation")
        val droideTop = compose.onNodeWithText("Builtin conversation").fetchSemanticsNode().boundsInRoot.top
        val pluginHeaderTop = compose.onNodeWithText("Plugin sessions").fetchSemanticsNode().boundsInRoot.top
        val pluginTop = compose.onNodeWithText("Codex conversation").fetchSemanticsNode().boundsInRoot.top
        assertTrue("Droide rows sit above the plugin section", droideTop < pluginHeaderTop && pluginHeaderTop < pluginTop)

        compose.onNodeWithText("Codex conversation").performClick()
        assertEquals(listOf("codex:$plugin"), picked)
        waitGone("Plugin sessions")

        openSwitcher()
        waitFor("Builtin conversation")
        compose.onNodeWithText("Builtin conversation").performClick()
        waitUntilUi { picked.size == 2 }
        assertEquals("droide:${builtin.id}", picked.last())

        openSwitcher()
        compose.onNodeWithText("All session history…").performClick()
        assertEquals(1, allHistory)
    }

    @Test fun deletingAsksFirstAndUsesTheSharedDeletePath() {
        val keep = runBlocking { manager.create("Keep me") }
        val remove = runBlocking { manager.create("Remove me") }
        val oldPlugin = seed("codex", "Old codex run")
        seed("opencode", "Live opencode run", finished = false)
        mount()
        openSwitcher()
        waitFor("Remove me")
        waitFor("Old codex run")
        compose.onNodeWithContentDescription("Delete plugin conversation Live opencode run").assertIsNotEnabled()

        compose.onNodeWithContentDescription("Delete session Remove me").performClick()
        waitFor("Delete this session?")
        compose.onNodeWithText("Cancel").performClick()
        waitGone("Delete this session?")
        assertNotNull(runBlocking { manager.get(remove.id) })
        assertTrue(deleted.isEmpty())

        compose.onNodeWithContentDescription("Delete session Remove me").performClick()
        waitFor("Delete this session?")
        compose.onNodeWithText("Delete").performClick()
        waitUntilUi { deleted == listOf("droide:${remove.id}") }
        assertNull(runBlocking { manager.get(remove.id) })
        assertNotNull(runBlocking { manager.get(keep.id) })
        waitGone("Remove me")

        compose.onNodeWithContentDescription("Delete plugin conversation Old codex run").performClick()
        waitFor("Delete saved conversation?")
        compose.onNodeWithText("Delete").performClick()
        waitUntilUi { deleted.size == 2 }
        assertEquals("codex:$oldPlugin", deleted.last())
        assertTrue(runBlocking { history.listPage().entries.none { it.id == oldPlugin } })
        waitGone("Old codex run")
        assertTrue(picked.isEmpty())
    }

    @Test fun runningWorkKeepsTheListBrowsableButLocksSwitchingAndDeleting() {
        runBlocking { manager.create("Builtin conversation") }
        seed("codex", "Codex conversation")
        selectionEnabled = false
        mount(status = AgentHeaderStatus.WORKING)
        compose.onNodeWithContentDescription("Agent working").assertExists()
        compose.onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)).assertDoesNotExist()
        openSwitcher()
        waitFor("Builtin conversation")
        waitFor("Codex conversation")
        compose.onNodeWithText("Finish or stop the active task to switch or delete sessions.").assertExists()
        compose.onNodeWithText("Builtin conversation").assertIsNotEnabled()
        compose.onNodeWithText("Codex conversation").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Delete session Builtin conversation").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Delete plugin conversation Codex conversation").assertIsNotEnabled()
        compose.onNodeWithText("All session history…").assertIsEnabled()
        assertTrue(picked.isEmpty() && deleted.isEmpty())
    }
}
