package com.baystudio.droide.core

import android.app.Application
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29, 35], application = Application::class)
class ServerAccessTest {
    @Test fun visibleTabsShareTheirExistingPanelControllerAndNeverCrossProjectOrSessionIdentity() {
        val app = RuntimeEnvironment.getApplication()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val project = app.filesDir.resolve("project").apply { mkdirs() }
        val other = app.filesDir.resolve("other").apply { mkdirs() }
        val current = TerminalSession(project, scope)
        val foreign = TerminalSession(other, scope)
        val replacement = TerminalSession(project, scope)
        try {
            val local = TerminalManager.Tab("a", current, "Ubuntu", TerminalManager.Profile.LOCAL_LINUX_ARM64)
            var snapshot = TerminalManager.Snapshot(listOf(local,
                local.copy(id = "b", session = foreign),
                local.copy(id = "c", profile = TerminalManager.Profile.LOCAL)), "a")
            val access = ServerAccess.forWorkspace(app, project) { snapshot }
            val original = access.tabs().single()
            assertEquals("a", original.id)
            assertTrue(original.selected && original.current())
            assertSame(current.servers(app), original.manager)
            assertEquals(TerminalServers.Phase.IDLE, original.manager.state.value.phase)
            assertTrue(current.output.value.isEmpty())
            snapshot = TerminalManager.Snapshot(listOf(local.copy(session = replacement)), "a")
            assertFalse(original.current())
            assertSame(replacement.servers(app), access.tabs().single().manager)
            assertNotSame(original.manager, access.tabs().single().manager)
            replacement.destroy()
            assertTrue(access.tabs().isEmpty())
        } finally {
            current.destroy(); foreign.destroy(); replacement.destroy(); scope.cancel()
        }
    }
}
