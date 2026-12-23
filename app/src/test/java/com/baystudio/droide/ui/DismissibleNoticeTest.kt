package com.baystudio.droide.ui

import android.app.Application
import androidx.compose.ui.platform.LocalContext
import com.baystudio.droide.core.ProviderConnectionBackend
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DismissibleNoticeTest {
    @get:Rule val compose = createComposeRule()

    @Test fun aNextStepForTheUserIsNotDrawnAsAnError() {
        var message by mutableStateOf(CliNextStep.QUEUE_FULL)
        compose.setContent { DroideTheme { ExternalAgentConnectionNotice(message, "Read-only preview") } }
        for (step in listOf(CliNextStep.QUEUE_FULL, CliNextStep.INPUTS_PAUSED, CliNextStep.NOT_RESUMABLE, "Read-only preview")) {
            compose.runOnIdle { message = step }
            compose.onNodeWithText(step).assertTextColor(DroideColors.Warning)
        }
        compose.runOnIdle { message = "Sign in is required" }
        compose.onNodeWithText("Sign in is required").assertTextColor(DroideColors.Error)
    }

    @Test fun dismissalSurvivesStateRestoreButChangedMessageAndOwnerReappear() {
        var message by mutableStateOf("First failure")
        var owner by mutableStateOf("project-one")
        val restoration = StateRestorationTester(compose)
        restoration.setContent { DroideTheme { DismissibleNotice(message, ownerKey = owner) } }
        compose.onNodeWithContentDescription("Dismiss message").assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performTouchInput { click(center) }
        compose.onNodeWithText("First failure").assertDoesNotExist()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("First failure").assertDoesNotExist()
        compose.runOnIdle { message = "Second failure" }
        compose.onNodeWithText("Second failure").assertExists()
        compose.onNodeWithContentDescription("Dismiss message").performClick()
        compose.runOnIdle { owner = "project-two" }
        compose.onNodeWithText("Second failure").assertExists()
    }

    @Test fun separateNoticesDoNotDismissEachOtherOrInvokeActions() {
        var retries = 0
        compose.setContent { DroideTheme { Column {
            DismissibleNotice("First failure", actions = { TextButton(onClick = { retries++ }) { Text("Retry") } })
            DismissibleNotice("Second failure")
        } } }
        compose.onAllNodesWithContentDescription("Dismiss message")[0].performClick()
        compose.onNodeWithText("First failure").assertDoesNotExist()
        compose.onNodeWithText("Second failure").assertExists()
        assertEquals(0, retries)
        compose.onNodeWithText("Retry").performClick()
        assertEquals(1, retries)
    }

    @Test fun closedNoticeSurvivesLeavingThePageAndRestoringWhileAway() {
        val restore = StateRestorationTester(compose)
        var project by mutableStateOf("one")
        var page by mutableStateOf("agent")
        var owner by mutableStateOf("first-session")
        var message by mutableStateOf<String?>("Request failed")
        var retries = 0
        restore.setContent { WorkspaceNoticeHost(project) { Column {
            when (page) {
                "agent" -> WorkspaceNotice("agent.connection", message, owner = owner,
                    actions = { TextButton(onClick = { retries++ }) { Text("Retry") } })
                "extensions" -> WorkspaceNotice("extensions.refresh", "Request failed")
            }
        } } }
        compose.onNodeWithContentDescription("Dismiss message").performClick()
        compose.runOnIdle { page = "extensions" }
        compose.onNodeWithText("Request failed").assertExists()
        restore.emulateSavedInstanceStateRestore()
        compose.runOnIdle { page = "agent" }
        compose.onNodeWithText("Request failed").assertDoesNotExist()
        compose.onNodeWithText("Retry").performClick()
        assertEquals(1, retries)
        compose.runOnIdle { owner = "another-session" }
        compose.onNodeWithText("Request failed").assertExists()
        compose.runOnIdle { owner = "first-session" }
        compose.onNodeWithText("Request failed").assertDoesNotExist()
        compose.runOnIdle { message = "New failure" }
        compose.onNodeWithText("New failure").assertExists()
        compose.runOnIdle { message = "Request failed" }
        compose.onNodeWithText("Request failed").assertExists()
        compose.onNodeWithContentDescription("Dismiss message").performClick()
        compose.runOnIdle { message = null }
        compose.waitForIdle()
        compose.runOnIdle { message = "Request failed" }
        compose.onNodeWithText("Request failed").assertExists()
        compose.onNodeWithContentDescription("Dismiss message").performClick()
        compose.runOnIdle { project = "two" }
        compose.onNodeWithText("Request failed").assertExists()
    }

    @Test fun closingModelPickerNoticeKeepsConnectAvailableOnReturn() {
        var visible by mutableStateOf(true)
        var connects = 0
        compose.setContent { WorkspaceNoticeHost("project") {
            val context = LocalContext.current
            val backend = remember { ProviderConnectionBackend(context) }
            if (visible) ModelPickerSheet("openai", backend, {}, { connects++ }, {})
        } }
        compose.onNodeWithContentDescription("Dismiss message").performClick()
        compose.runOnIdle { visible = false }
        compose.waitForIdle()
        compose.runOnIdle { visible = true }
        compose.onNodeWithContentDescription("Dismiss message").assertDoesNotExist()
        compose.onNodeWithText("Connect", ignoreCase = true).performClick()
        assertEquals(1, connects)
    }

    @Test fun matchingChatHintsBelongToTheirMessageAndFullConnectionError() {
        var item by mutableStateOf("response-1")
        var inMenu by mutableStateOf(false)
        val prefix = "x".repeat(2_000)
        var error by mutableStateOf(prefix + " first")
        compose.setContent { WorkspaceNoticeHost("project") {
            AgentPublicTextInteractionHost(AgentChatConversationKey("codex", "session")) {
                if (inMenu) ExternalAgentConnectionNotice(error)
                else Column {
                    AgentMarkdownPreviewNotice(DroideColors.Muted, item)
                    ExternalAgentConnectionNotice(error)
                }
            }
        } }
        compose.onAllNodesWithContentDescription("Dismiss message")[0].performClick()
        compose.onNodeWithContentDescription("Dismiss message").performClick()
        compose.runOnIdle { inMenu = true }
        compose.onNodeWithText(prefix).assertDoesNotExist()
        compose.runOnIdle { error = prefix + " second" }
        compose.onNodeWithText(prefix).assertExists()
        compose.runOnIdle { inMenu = false }
        compose.onNodeWithText("Response preview shortened.", substring = true).assertDoesNotExist()
        compose.runOnIdle { item = "response-2" }
        compose.onNodeWithText("Response preview shortened.", substring = true).assertExists()
    }

    @Test fun snackbarDismissIsNotTheConnectActionAndNextMessageCanAppear() {
        val host = SnackbarHostState()
        val results = mutableListOf<SnackbarResult>()
        compose.setContent { DroideTheme {
            LaunchedEffect(Unit) {
                results += host.showSnackbar("Connect a device", "Connect", duration = SnackbarDuration.Indefinite)
                results += host.showSnackbar("Second message", duration = SnackbarDuration.Indefinite)
            }
            DismissibleSnackbarHost(host)
        } }
        compose.onNodeWithContentDescription("Dismiss message").performClick()
        compose.onNodeWithText("Second message").assertIsDisplayed()
        assertEquals(listOf(SnackbarResult.Dismissed), results)
        compose.onNodeWithContentDescription("Dismiss message").performClick()
        compose.runOnIdle { assertEquals(listOf(SnackbarResult.Dismissed, SnackbarResult.Dismissed), results) }
    }

    @Test fun snackbarConnectActionKeepsItsOwnResult() {
        val host = SnackbarHostState()
        var result: SnackbarResult? = null
        compose.setContent { DroideTheme {
            LaunchedEffect(Unit) { result = host.showSnackbar("Connect a device", "Connect", duration = SnackbarDuration.Indefinite) }
            DismissibleSnackbarHost(host)
        } }
        compose.onNodeWithText("Connect").performClick()
        compose.runOnIdle { assertEquals(SnackbarResult.ActionPerformed, result) }
    }
}
