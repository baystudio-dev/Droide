package com.baystudio.droide.ui

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.baystudio.droide.core.*
import com.baystudio.droide.core.BackgroundCommandManager.Outcome
import com.baystudio.droide.core.BackgroundCommandManager.State
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A command can outlive the tool call that started it. Its card must not keep saying "Running". */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AgentCommandCardTest {
    @get:Rule val compose = createComposeRule()
    @Before fun openApplicationSession() {
        ApplicationWorkAdmission.initialize(org.robolectric.RuntimeEnvironment.getApplication())
        ApplicationWorkAdmission.reopenFromUser()
    }

    private class Terminal : ITerminalSession {
        override val output = MutableStateFlow("")
        val emit = CompletableDeferred<(String) -> Unit>()
        val result = CompletableDeferred<ExecResult>()
        override fun start() = Unit
        override fun send(cmd: String) = Unit
        override suspend fun execOnce(cmd: String, timeoutMs: Long): ExecResult = result.await()
        override suspend fun execArgv(argv: List<String>, timeoutMs: Long): ExecResult = result.await()
        override suspend fun execStreaming(cmd: String, timeoutMs: Long, onOutput: (String) -> Unit): ExecResult {
            emit.complete(onOutput)
            return result.await()
        }
        override fun interrupt() = Unit
        override fun clear() = Unit
        override fun destroy() = Unit
    }

    private fun card(output: String, tool: String = "exec_command") = AgentStreamPart("tool:$tool:${output.hashCode()}", 1,
        AgentStreamPartKind.TOOL, AgentStreamPartState.COMPLETED, title = "exec command", toolName = tool,
        input = """{"command":"python3 build.py"}""", output = AgentToolResultSemantics.classify(tool, output).annotate(tool, output),
        detail = AgentToolResultSemantics.classify(tool, output).uiDetail)

    @Test fun theManagerPublishesOnlyStartsAndEnds() = runBlocking {
        val terminal = Terminal()
        val manager = BackgroundCommandManager(terminal)
        val changes = AtomicInteger()
        val watching = launch(Dispatchers.Unconfined) { manager.outcomes.collect { changes.incrementAndGet() } }
        try {
            val job = manager.start("python3 build.py")
            assertEquals(Outcome(State.RUNNING, null), manager.outcomes.value[job.id])
            val emit = withTimeout(3_000) { terminal.emit.await() }
            val before = changes.get()
            repeat(500) { emit("line $it\n") }
            assertEquals("Output must not wake the chat", before, changes.get())
            terminal.result.complete(ExecResult(3, "", false))
            val ended = withTimeout(3_000) { manager.outcomes.first { it[job.id]?.state != State.RUNNING } }
            assertEquals(Outcome(State.FAILED, 3), ended[job.id])
        } finally { watching.cancel(); manager.close() }
    }

    @Test fun closingTheWorkspaceEndsRunningCommandsInTheChatToo() = runBlocking {
        val manager = BackgroundCommandManager(Terminal())
        val job = manager.start("sleep 100")
        manager.close()
        assertEquals(State.KILLED, manager.outcomes.value[job.id]?.state)
    }

    @Test fun onlyDroidesOwnFirstLineNamesACommand() {
        val id = "bg-4051bcfb-8d9-3"
        assertEquals(id, AgentCommandSessions.leftRunning(card("COMMAND_SESSION id=$id state=running backend=pipe stdin_available=true\n{}").output))
        assertEquals(id, AgentCommandSessions.leftRunning(card("BACKGROUND_JOB_STARTED id=$id state=running timeout=none", "run_command").output))
        assertEquals(id, AgentCommandSessions.leftRunning(
            "[DROIDE_DISK_STATE unsaved]\nmain.kt\n[/DROIDE_DISK_STATE]\nCOMMAND_SESSION id=$id state=running backend=pty"))
        assertNull(AgentCommandSessions.leftRunning("exit=0\nCOMMAND_SESSION id=$id state=running"))
        assertNull(AgentCommandSessions.leftRunning("COMMAND_SESSION id=$id state=exited backend=pipe"))
    }

    @Test fun theCardFollowsItsCommandToTheEnd() {
        val id = "bg-4051bcfb-8d9-3"
        var outcomes by mutableStateOf<Map<String, Outcome>?>(mapOf(id to Outcome(State.RUNNING, null)))
        val part = card("COMMAND_SESSION id=$id state=running backend=pipe stdin_available=true\n{}")
        compose.setContent { DroideTheme { CompositionLocalProvider(LocalAgentCommandOutcomes provides outcomes) {
            Column { AgentStreamPartItem(part, false) }
        } } }
        compose.onNodeWithText("Started · Terminal").assertExists()
        compose.onNodeWithText("Running").assertExists()
        fun after(outcome: Outcome?, title: String, summary: String?) {
            compose.runOnIdle { outcomes = outcome?.let { mapOf(id to it) } ?: emptyMap() }
            compose.onNodeWithText("$title · Terminal").assertExists()
            compose.onNodeWithText("Running").assertDoesNotExist()
            if (summary != null) compose.onNodeWithText(summary).assertExists()
            compose.onNodeWithText("completion unverified", substring = true).assertDoesNotExist()
        }
        after(Outcome(State.EXITED, 0), "Succeeded", null)
        after(Outcome(State.FAILED, 3), "Failed", "Exit code 3")
        after(Outcome(State.TIMED_OUT, null), "Failed", "Time limit reached")
        after(Outcome(State.KILLED, null), "Stopped", "Cancelled before completion")
        after(null, "Started", "Result not recorded")
        // A transcript without a live command manager keeps what was recorded.
        compose.runOnIdle { outcomes = null }
        compose.onNodeWithText("Running").assertExists()
    }

    @Test fun otherResultsNeverTakeACommandsState() {
        val outcomes = mapOf("bg-4051bcfb-8d9-3" to Outcome(State.FAILED, 1))
        assertEquals(ToolUiState.SUCCEEDED, toolUiState(card("exit=0\ndone", "run_command"), outcomes))
        assertEquals(ToolUiState.FAILED, toolUiState(card("exit=2\nno", "run_command"), emptyMap()))
        val waiting = card("exit=0").copy(state = AgentStreamPartState.RUNNING, output = "", detail = "Waiting for approval")
        assertEquals(ToolUiState.WAITING_APPROVAL, toolUiState(waiting, outcomes))
        val browser = AgentStreamPart("b", 1, AgentStreamPartKind.TOOL, AgentStreamPartState.COMPLETED, toolName = "browser",
            output = AgentToolResultSemantics.classify("browser", """{"success":true,"loading":true}""").annotate("browser", "{}"))
        assertEquals("A loading page is not a command", ToolUiState.STARTED, toolUiState(browser, emptyMap()))
    }
}
