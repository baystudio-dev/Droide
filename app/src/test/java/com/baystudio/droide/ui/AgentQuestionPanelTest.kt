package com.baystudio.droide.ui

import android.app.Application
import android.os.Looper
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.AbstractComposeView
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.baystudio.droide.core.*
import java.nio.file.Files
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w360dp-h640dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AgentQuestionPanelTest {
    @get:Rule val compose = createComposeRule()
    private val sent = mutableListOf<String>()

    @Before fun openUserSession() {
        ApplicationWorkAdmission.initialize(RuntimeEnvironment.getApplication())
        ApplicationWorkAdmission.reopenFromUser()
    }

    private val asked = AgentQuestionTool.fields(Json.parseToJsonElement("""{"questions":[
        {"question":"Where should the user data be stored?","detail":"${"This project has no database yet. ".repeat(12)}","options":[
          {"label":"SQLite","description":"One file inside the project."},{"label":"PostgreSQL","description":"A separate server."},{"label":"JSON file"}]},
        {"question":"Which sign-in methods?","multiple":true,"options":[{"label":"Email"},{"label":"Google"}]},
        {"question":"Anything I should avoid?"}]}""").jsonObject)

    private fun show(fields: List<AgentQuestionField>, message: String? = null, width: Int = 360, height: Int = 460, wide: Boolean = false): AgentQuestionPanelState {
        val state = AgentQuestionPanelState(fields, collapsed = false)
        val view = AgentQuestionView("k", if (message == null) "Droide" else "Claude Agent", message, fields,
            { sent += it.toString() }, { sent += "decline" }, { sent += "cancel" })
        compose.setContent { DroideTheme { Box(Modifier.size(width.dp, height.dp)) { AgentQuestionPanel(view, state, height.dp, wide, {}) } } }
        return state
    }

    @Test fun everyWordAndChoiceIsReachableWhileTheButtonsStayInPlace() {
        show(asked)
        compose.onNodeWithText("1 of 3").assertIsDisplayed()
        compose.onNodeWithText("Next").assertIsDisplayed().assertIsNotEnabled()
        compose.onNodeWithText("Skip").assertIsDisplayed()
        for (text in listOf("Where should the user data be stored?", "One file inside the project.", "A separate server.", "JSON file", "Write my own answer")) {
            compose.onNodeWithText(text, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Next").assertIsDisplayed()
        }
        compose.onNodeWithText("Back").assertDoesNotExist()
    }

    @Test fun stepsCollectChoicesSeveralPicksAndOwnWords() {
        show(asked)
        compose.onNodeWithText("SQLite").performScrollTo().performClick()
        compose.onNodeWithText("SQLite").assertIsSelected()
        compose.onNodeWithText("Next").assertIsEnabled().performClick()
        compose.onNodeWithText("2 of 3").assertIsDisplayed()
        compose.onNodeWithText("Google").performScrollTo().performClick()
        compose.onNodeWithText("Email").performScrollTo().performClick()
        compose.onNodeWithText("Next").performClick()
        compose.onNodeWithText("Back").performClick()
        compose.onNodeWithText("Google").assertIsOn()
        compose.onNodeWithText("Next").performClick()
        compose.onNodeWithText("Send").assertIsEnabled()
        compose.onNode(hasSetTextAction()).performTextInput("Keep index.html")
        compose.onNodeWithText("Send").performClick()
        assertEquals(listOf("""{"1":"SQLite","2":["Email","Google"],"3":"Keep index.html"}"""), sent)
    }

    @Test fun ownAnswerOpensAFieldAndSkipLeavesItsQuestionOut() {
        show(asked)
        compose.onNodeWithText("SQLite").performScrollTo().performClick()
        compose.onNodeWithText("Write my own answer").performScrollTo().performClick()
        compose.onNodeWithText("SQLite").assertIsNotSelected()
        compose.onNodeWithText("Next").assertIsNotEnabled()
        compose.onNode(hasSetTextAction()).performScrollTo().performTextInput("MariaDB")
        compose.onNodeWithText("Next").performClick()
        compose.onNodeWithText("Email").performScrollTo().performClick()
        compose.onNodeWithText("Skip").performClick()
        compose.onNodeWithText("Skip").performClick()
        assertEquals(listOf("""{"1.own":"MariaDB"}"""), sent)
    }

    @Test @Config(qualifiers = "w800dp-h360dp-land")
    fun landscapeShowsQuestionAndChoicesSideBySide() {
        show(asked, width = 780, height = 300, wide = true)
        val title = compose.onNodeWithText("Where should the user data be stored?").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val option = compose.onNodeWithText("SQLite").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("$title $option", title.right <= option.left)
        compose.onNodeWithText("Next").assertIsDisplayed()
        compose.onNodeWithText("Write my own answer").performScrollTo().assertIsDisplayed()
    }

    private val form = AcpElicitation.parse(Json.parseToJsonElement("""{"mode":"form","sessionId":"s","message":"How should I run the tests again?",
        "requestedSchema":{"type":"object","required":["port"],"properties":{
          "way":{"type":"string","title":"Port conflict","oneOf":[{"const":"other","title":"Use another port","description":"The old process keeps running."},{"const":"stop","title":"Stop the process"}]},
          "port":{"type":"integer","title":"Replacement port","minimum":1024,"maximum":65535},
          "log":{"type":"boolean","title":"Keep the full log","default":true}}}}""").jsonObject)

    @Test fun cliFormShowsTheAgentChecksLimitsAndSendsTypedValues() {
        show(form.fields, form.message, height = 600)
        compose.onNodeWithText("Claude Agent asks through the CLI").assertIsDisplayed()
        compose.onNodeWithText("How should I run the tests again?").assertIsDisplayed()
        compose.onNodeWithText("Send").assertIsNotEnabled()
        compose.onNodeWithText("Use another port").performScrollTo().performClick()
        val port = compose.onNode(hasSetTextAction())
        port.performScrollTo().performTextInput("80")
        compose.onNodeWithText("Send").assertIsNotEnabled()
        compose.onNodeWithText("A number from 1024 to 65535").performScrollTo().assertIsDisplayed()
        port.performTextInput("90")
        compose.onNodeWithText("Send").assertIsEnabled()
        compose.onNodeWithText("Keep the full log").performScrollTo().performClick()
        compose.onNodeWithText("Send").performClick()
        assertEquals(listOf("""{"way":"other","port":8090,"log":false}"""), sent)
    }

    @Test fun cliFormCanBeDeclinedOrCancelled() {
        show(form.fields, form.message, height = 420)
        compose.onNodeWithText("Decline").assertIsDisplayed().performClick()
        compose.onNodeWithText("Cancel").assertIsDisplayed().performClick()
        assertEquals(listOf("decline", "cancel"), sent)
    }

    @Test @Config(qualifiers = "w288dp-h560dp")
    fun narrowPaneKeepsEveryButton() {
        show(asked, width = 288, height = 360).next()
        compose.waitForIdle()
        for (label in listOf("Skip", "Back", "Next")) {
            val bounds = compose.onNodeWithText(label).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue("$label $bounds", bounds.left >= 0 && bounds.width > 0)
        }
    }

    private class DeniedTerminal : ITerminalSession {
        override val output = MutableStateFlow("")
        override fun start(): Unit = error("Terminal start is forbidden")
        override fun send(cmd: String): Unit = error("Terminal input is forbidden")
        override suspend fun execOnce(cmd: String, timeoutMs: Long): ExecResult = error("Process execution is forbidden")
        override suspend fun execArgv(argv: List<String>, timeoutMs: Long): ExecResult = error("Process execution is forbidden")
        override fun interrupt() = Unit
        override fun clear() = Unit
        override fun destroy() = Unit
    }

    private val root = Files.createTempDirectory("question-pane-").toFile()
    private val owner = SupervisorJob()
    private val scope = CoroutineScope(owner + Dispatchers.Main.immediate)
    private var composition: AbstractComposeView? = null
    private val closing = mutableListOf<() -> Unit>()

    @After fun cleanup() {
        compose.runOnUiThread { composition?.disposeComposition() }
        closing.asReversed().forEach { it() }
        scope.cancel()
        val deadline = System.nanoTime() + 3_000_000_000L
        while (!owner.isCompleted && System.nanoTime() < deadline) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(5) }
        PathSecurity.deleteTreeNoFollow(root)
    }

    @Test(timeout = 40_000) fun paneShowsEachQuestionOnlyInItsOwnChat() {
        val app = RuntimeEnvironment.getApplication()
        val ui = AgentWorkspaceUiState(scope).also { closing += it::close }
        val bridge = DeviceBridgeManager(app, scope, DeviceBridgeDependencies(configureIdentity = {}, create = { error("No device") },
            pair = { _, _, _ -> error("No device") }, discovery = { error("No device") }, resetIdentity = { error("No device") })).also { closing += it::close }
        val connections = ProviderConnectionBackend(app)
        val agent = AgentService(FileRepository(root), DeniedTerminal(), GitManager(root), maxSubagentDepth = 0, runtimeScope = scope).also { closing += it::shutdown }
        val spec = WorkspaceAgentPluginCatalog.entries.first { it.id == "codex" }
        val peer = AgentPaneCliPeer(root, spec, scope).also { closing += it::close }
        compose.setContent {
            val view = LocalView.current
            SideEffect { composition = generateSequence(view as View?) { it.parent as? View }.filterIsInstance<AbstractComposeView>().firstOrNull() }
            DroideTheme { Box(Modifier.size(360.dp, 640.dp)) {
                AgentPane(agent, ui, connections, LocalLlamaAgentModelController(app, bridge, connections, LocalLlamaServerManager(app, bridge, providerBackend = connections)), peer.host)
            } }
        }
        val own = scope.async { agent.questions.askAll("", asked) }
        val cli = scope.async { peer.host.questions.ask("codex", form.message, form.fields) }
        compose.onNodeWithText("Droide asks").assertIsDisplayed()
        compose.onNodeWithText("How should I run the tests again?").assertDoesNotExist()
        compose.onNodeWithText("SQLite").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Fold the question").performClick()
        compose.onNodeWithText("Droide is waiting for your answer").assertIsDisplayed().performClick()
        compose.onNodeWithText("SQLite").assertIsSelected()

        compose.runOnIdle { ui.backendId.value = "codex" }
        compose.onNodeWithText("Codex asks through the CLI").assertIsDisplayed()
        compose.onNodeWithText("Droide asks").assertDoesNotExist()
        compose.onNodeWithText("Decline").performClick()
        compose.waitForIdle()
        assertEquals(ExternalAgentQuestions.Reply.Decline, runBlocking { withTimeout(2_000) { cli.await() } })
        compose.onNodeWithText("Codex asks through the CLI").assertDoesNotExist()

        compose.runOnIdle { ui.backendId.value = "droide" }
        compose.onNodeWithText("SQLite").assertIsSelected()
        repeat(3) { compose.onNodeWithText(if (it == 0) "Next" else "Skip").performClick() }
        compose.waitForIdle()
        assertEquals("""{"1":"SQLite"}""", runBlocking { withTimeout(2_000) { own.await() } }.toString())
        compose.onNodeWithText("Droide asks").assertDoesNotExist()
    }
}
