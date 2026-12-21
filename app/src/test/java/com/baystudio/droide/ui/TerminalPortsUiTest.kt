package com.baystudio.droide.ui

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.baystudio.droide.core.TerminalManager
import com.baystudio.droide.core.TerminalSession
import kotlinx.coroutines.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w360dp-h640dp-port")
class TerminalPortsUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun openingPanelDoesNotStartAnythingOrTouchShell() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val session = TerminalSession(RuntimeEnvironment.getApplication().filesDir, scope)
        try {
            compose.setContent { MaterialTheme {
                TerminalSessionHeader(session, TerminalManager.Profile.LOCAL_LINUX_ARM64, false, null)
            } }
            compose.onNodeWithText("Commands").performClick()
            compose.onNodeWithText("Ports & servers").performScrollTo().performClick()
            compose.onNodeWithTag("terminal-ports").assertIsDisplayed()
            compose.onNodeWithText("Check port").assertIsNotEnabled()
            compose.onNodeWithText("Start managed server").performScrollTo().performClick()
            compose.onNodeWithText("Start").assertIsNotEnabled()
            compose.onNodeWithText("Python").performScrollTo().performClick()
            compose.onNodeWithText("Start").assertIsEnabled()
            compose.onNodeWithText("Back").performClick()
            compose.onNodeWithText("Check port").assertExists()
            compose.onNodeWithContentDescription("Close").performClick()
            compose.onNodeWithTag("terminal-ports").assertDoesNotExist()
            compose.runOnIdle {
                check(session.output.value.isEmpty())
                check(session.servers(RuntimeEnvironment.getApplication())?.state?.value?.busy == false)
            }
        } finally { session.destroy(); scope.cancel() }
    }

    @Test @Config(qualifiers = "w640dp-h320dp-land")
    fun controlsReachableInShortLandscapeDialog() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val session = TerminalSession(RuntimeEnvironment.getApplication().filesDir, scope)
        try {
            compose.setContent { MaterialTheme { TerminalPortsDialog(session) {} } }
            compose.onNodeWithText("Start managed server").performScrollTo().assertIsDisplayed().performClick()
            compose.onNodeWithText("Start").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Back").assertIsDisplayed()
        } finally { session.destroy(); scope.cancel() }
    }

    @Test fun rejectedStartReturnsToTheCurrentServerState() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val session = TerminalSession(RuntimeEnvironment.getApplication().filesDir, scope)
        try {
            compose.setContent { MaterialTheme { TerminalPortsDialog(session) {} } }
            compose.onNodeWithText("Start managed server").performScrollTo().performClick()
            compose.onNodeWithText("Python").performScrollTo().performClick()
            compose.runOnIdle { session.servers(RuntimeEnvironment.getApplication())!!.close() }
            compose.onNodeWithText("Start").performScrollTo().performClick()
            compose.onNodeWithText("Check port").assertExists()
        } finally { session.destroy(); scope.cancel() }
    }
}
