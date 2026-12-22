package com.baystudio.droide

import android.app.Application
import android.os.Process
import org.robolectric.shadows.ShadowProcess
import org.junit.Before
import org.junit.After
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.baystudio.droide.core.*
import com.baystudio.droide.ui.ExtensionsPane
import com.baystudio.droide.ui.workspaceAgentPluginsForStartup
import com.baystudio.droide.ui.rememberWorkspaceAgentAvailability
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class WorkspaceStartupRecoveryUiTest {
    private var previousPid = 0
    @Before fun prepareAndroidProcessIdentity() {
        previousPid = Process.myPid()
        ShadowProcess.setPid(4242)
    }
    @After fun restoreAndroidProcessIdentity() { ShadowProcess.setPid(previousPid) }

    @get:Rule val compose = createComposeRule()

    @Test fun failureOffersTwoExplicitActionsAndExplainsTemporaryLimitations() {
        var normal = 0; var builtins = 0
        compose.setContent { MaterialTheme {
            WorkspaceStartupFailureContent("Extension verification failed", { normal++ }, { builtins++ })
        } }
        compose.runOnIdle { assertEquals(0, normal); assertEquals(0, builtins) }
        compose.onNodeWithText("Extension verification failed").assertIsDisplayed()
        compose.onNodeWithText("Installed extensions, language servers and automatic tool setup", substring = true).assertIsDisplayed()
        compose.onNodeWithText("will not be deleted", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Restart", substring = true, ignoreCase = true).assertIsDisplayed()
        compose.onNodeWithText("Retry normal startup").performClick()
        compose.runOnIdle { assertEquals(1, normal); assertEquals(0, builtins) }
        compose.onNodeWithText("Open temporarily with built-ins").performClick()
        compose.runOnIdle { assertEquals(1, normal); assertEquals(1, builtins) }
    }

    @Test fun missingFoldersAreNamedAndOnlyLeaveTheListWhenAsked() {
        var removals = 0
        val project = DroideProject("p-gone", "Gone", "/projects/p-gone")
        val default = DroideProject("default", "Default", "/projects/default")
        var missing by mutableStateOf(listOf(project))
        compose.setContent { MaterialTheme {
            WorkspaceStartupFailureContent("Saved workspace is unavailable", {}, {}, missingProjects = missing, onRemoveMissing = { removals++ })
        } }
        compose.onNodeWithText("no longer exist: Gone", substring = true).assertExists()
        compose.onNodeWithText("Stored projects", substring = true).assertExists()
        compose.runOnIdle { assertEquals(0, removals) }
        compose.onNodeWithText("Remove from list and open Droide").performClick()
        compose.runOnIdle { assertEquals(1, removals); missing = listOf(default) }
        compose.onNodeWithText("Remove from list and open Droide").assertDoesNotExist()
        compose.onNodeWithText("Create an empty Default and open Droide").performClick()
        compose.runOnIdle { assertEquals(2, removals); missing = listOf(default, project) }
        compose.onNodeWithText("no longer exist: Default, Gone", substring = true).assertExists()
        compose.onNodeWithText("Remove from list and open Droide").assertExists()
        compose.runOnIdle { missing = emptyList() }
        compose.onNodeWithText("Remove from list and open Droide").assertDoesNotExist()
        compose.onNodeWithText("Retry normal startup").assertExists()
    }

    @Test fun folderSyncQuestionAnswersOnceFromItsButtons() {
        val question = WorkspaceProjectChanges.FolderSyncQuestion("Notes", "The folder is offline")
        compose.setContent { MaterialTheme { FolderSyncQuestionDialog(question) } }
        compose.onNodeWithText("Leave Notes with folder sync pending?").assertExists()
        compose.onNodeWithText("The folder is offline").assertExists()
        compose.onNodeWithText("Switch project").performClick()
        compose.runOnIdle { assertTrue(runBlocking { question.decision.await() }) }
    }

    @Test fun openingWithoutSyncIsAskedInItsOwnWords() {
        val question = WorkspaceProjectChanges.FolderSyncQuestion("Notes", "Both sides changed notes.txt", opening = true)
        compose.setContent { MaterialTheme { FolderSyncQuestionDialog(question) } }
        compose.onNodeWithText("Open Notes without syncing its folder?").assertExists()
        compose.onNodeWithText("Both sides changed notes.txt").assertExists()
        compose.onNodeWithText("Switch project").assertDoesNotExist()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle { assertFalse(runBlocking { question.decision.await() }) }
    }

    @Test fun recoveryPaneExplainsReasonWithoutMarketplaceOrLifecycleRefreshAccess() {
        val root = Files.createTempDirectory("recovery-pane-").toFile()
        val context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = root
        }
        val project = File(root, "projects/fixture").apply { mkdirs() }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        var ownedBridge: DeviceBridgeManager? = null
        var ownedCapabilities: UniversalCapabilityRegistry? = null
        var ownedManager: DevelopmentExtensionsManager? = null
        try {
            val bridge = DeviceBridgeManager(context, scope, DeviceBridgeDependencies(
                configureIdentity = {}, create = { error("No transport") }, pair = { _, _, _ -> error("No pairing") },
                discovery = { error("No discovery") },
            ))
            ownedBridge = bridge
            val development = AndroidDevelopmentManager(context, project, bridge)
            val capabilities = UniversalCapabilityRegistry("fixture", project)
            ownedCapabilities = capabilities
            var starts = 0; var refreshes = 0
            val manager = DevelopmentExtensionsManager(context, project, development, bridge, capabilities,
                ManagedPackageRegistry(context), false, { _, _, _ -> starts++ }, { refreshes++ })
            ownedManager = manager
            compose.setContent { MaterialTheme { ExtensionsPane(manager, development, bridge, "a.kt") } }
            compose.onNodeWithText(TEMPORARY_COMPONENTS_UNAVAILABLE, substring = true).assertIsDisplayed()
            compose.runOnIdle { assertEquals(0, starts); assertEquals(0, refreshes) }
        } finally {
            try { ownedManager?.close(); ownedCapabilities?.close(); ownedBridge?.close() }
            finally { scope.cancel(); PathSecurity.deleteTreeNoFollow(root) }
        }
    }
    @Test fun agentPaneHostSelectionSkipsAutomaticCliProbeInRecoveryAndKeepsNormalProbe() {
        val root = Files.createTempDirectory("recovery-agent-pane-").toFile()
        val context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = root
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        var ownedBridge: DeviceBridgeManager? = null
        var ownedHost: WorkspaceAgentPluginHost? = null
        try {
            val project = File(root, "projects/fixture").apply { mkdirs() }
            val bridge = DeviceBridgeManager(context, scope, DeviceBridgeDependencies(
                configureIdentity = {}, create = { error("No transport") }, pair = { _, _, _ -> error("No pairing") },
                discovery = { error("No discovery") },
            ))
            ownedBridge = bridge
            val resolved = mutableListOf<String>()
            val expected = WorkspaceAgentPluginCatalog.entries.flatMap { listOf(it.command, it.cliCommand).distinct() }
            var starts = 0
            val processHost = object : StdioProcessHost {
                override val executionScope = ProcessExecutionScope.LOCAL_LINUX_ARM64
                override suspend fun resolveExecutable(command: String): String? {
                    resolved += command
                    return "/fixture/bin/$command"
                }
                override suspend fun start(argv: List<String>, environment: Map<String, String>, resourceLimits: ProcessResourceLimits?): HostedStdioProcess {
                    starts++; error("No processes permitted")
                }
            }
            val host = WorkspaceAgentPluginHost(project, context.cacheDir, FileRepository(project), processHost,
                AndroidDevelopmentManager(context, project, bridge), bridge, ApprovalManager(), PermissionEngine(), scope)
            ownedHost = host
            assertSame(host, workspaceAgentPluginsForStartup(true, host))
            assertNull(workspaceAgentPluginsForStartup(false, host))
            var enabled by mutableStateOf(false)
            var expanded by mutableStateOf(false)
            compose.setContent {
                val selected = workspaceAgentPluginsForStartup(enabled, host)
                // Same nullable host and lifecycle observer used by the actual AgentPane callsite.
                val availability = rememberWorkspaceAgentAvailability(selected, expanded, externalSelected = false) { selected?.availability().orEmpty() }
                androidx.compose.material3.Text("${availability.orEmpty().size} available Agent entries")
            }
            compose.runOnIdle { assertTrue(resolved.isEmpty()); assertEquals(0, starts); expanded = true }
            compose.runOnIdle { assertTrue(resolved.isEmpty()); assertEquals(0, starts); enabled = true }
            compose.runOnIdle { assertEquals(expected, resolved); assertEquals(0, starts); expanded = false }
            compose.runOnIdle { assertEquals(expected, resolved); enabled = false }
            compose.runOnIdle { assertEquals(expected, resolved); expanded = true }
            compose.runOnIdle { assertEquals(expected, resolved); assertEquals(0, starts) }
        } finally {
            try { ownedHost?.close(); ownedBridge?.close() }
            finally { scope.cancel(); PathSecurity.deleteTreeNoFollow(root) }
        }
    }

}
