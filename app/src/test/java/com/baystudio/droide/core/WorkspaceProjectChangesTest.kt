package com.baystudio.droide.core

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import android.os.Looper
import android.os.Process
import com.baystudio.droide.R
import com.baystudio.droide.WorkspaceProjectChanges
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import org.junit.AfterClass
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowProcess

/** Real coordinator and catalog; the screen that asks for a change is only a scope that can go away. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class WorkspaceProjectChangesTest {
    companion object {
        // Local execution binds one application root per process.
        private val app = Files.createTempDirectory("project-changes-").toFile().canonicalFile
        @JvmStatic @AfterClass fun clean() { PathSecurity.deleteTreeNoFollow(app) }
    }

    /** Runs [duringOpening] once, while the next workspace is being prepared. */
    private class FixtureContext : ContextWrapper(RuntimeEnvironment.getApplication()) {
        @Volatile var duringOpening: (() -> Unit)? = null
        override fun getApplicationContext(): Context = this
        override fun getCacheDir() = File(app, "cache").apply { mkdirs() }
        override fun getFilesDir(): File {
            val action = duringOpening
            if (action != null && Thread.currentThread().stackTrace.any {
                    it.className.startsWith("com.baystudio.droide.core.WorkspaceCoordinator\$buildRuntime") }) {
                duringOpening = null
                action()
            }
            return app
        }
    }

    private class Fixture(val context: FixtureContext, val coordinator: WorkspaceCoordinator, val changes: WorkspaceProjectChanges) {
        val projects get() = coordinator.projects
        val screen = CoroutineScope(Job() + Dispatchers.Main.immediate)
        fun names() = projects.projects.value.map { it.name }
        fun recent() = projects.recentProjects.value.map { it.name }
    }

    private suspend fun eventually(condition: () -> Boolean) = withTimeout(10_000) { while (!condition()) delay(5) }

    private fun fixture(defaultFolder: Uri? = null, block: suspend (Fixture) -> Unit) {
        val previousPid = Process.myPid()
        ShadowProcess.setPid(4242)
        app.listFiles()?.forEach { PathSecurity.deleteTreeNoFollow(it) }
        val context = FixtureContext()
        ApplicationWorkAdmission.initialize(context)
        ApplicationWorkAdmission.reopenFromUser()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val root = File(app, "projects/default").apply { mkdirs() }
        var failure: Throwable? = null
        val job = scope.launch {
            val store = FileProjectStore(app)
            store.save(listOf(DroideProject("default", "Default", root.path, defaultFolder?.toString())))
            store.saveActiveId("default")
            val bridge = DeviceBridgeManager(context, scope, DeviceBridgeDependencies(configureIdentity = {},
                create = { error("No transport") }, pair = { _, _, _ -> error("No pairing") }, discovery = { error("No discovery") }))
            val coordinator = WorkspaceCoordinator(context, scope, ProjectManager(app), deviceBridge = bridge,
                processReconciliation = { error("Built-ins only") }, initialUbuntuPreparation = { error("No setup") })
            try {
                runCatching { coordinator.init() }
                coordinator.init(WorkspaceStartupMode.TEMPORARY_BUILTINS)
                withTimeout(20_000) { block(Fixture(context, coordinator, WorkspaceProjectChanges(scope, coordinator))) }
            } catch (thrown: Throwable) { failure = thrown }
            finally { coordinator.close(); bridge.close() }
        }
        try {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
            while (!job.isCompleted && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idleFor(5, TimeUnit.MILLISECONDS)
                Thread.sleep(5)
            }
            failure?.let { throw it }
            assertTrue("Fixture did not finish", job.isCompleted)
        } finally { scope.cancel(); ShadowProcess.setPid(previousPid) }
    }

    @Test fun aProjectIsRecentEvenWhenPublishingItDisposesTheScreenThatAsked() = fixture { f ->
        val before = f.coordinator.runtime.value
        val disposal = f.screen.launch { f.coordinator.runtime.collect { if (it !== before) f.screen.cancel() } }
        f.screen.launch { f.coordinator.createProjectFromTemplateAndSwitch("New", "python") }.join()
        disposal.join()
        assertEquals("New", f.projects.active()?.name)
        assertEquals(listOf("Default", "New"), f.recent())
        assertTrue(f.projects.otherProjects.value.isEmpty())
    }

    @Test fun aCreationFinishesAfterItsPanelCloses() = fixture { f ->
        f.context.duringOpening = { f.screen.cancel() }
        f.screen.launch { f.changes.create("New", "python") }.join()
        eventually { f.projects.active()?.name == "New" && "New" in f.recent() }
        assertEquals(listOf("Default", "New"), f.names())
        assertNull(f.changes.notice.value)
    }

    @Test fun aProjectThatCannotOpenIsNamedAndKeptOnce() = fixture { f ->
        f.context.duringOpening = { error("Folder is busy") }
        val failure = runCatching { f.changes.create("New", "python") }.exceptionOrNull() as ProjectNotOpenedException
        assertTrue(failure.message.orEmpty().contains("New was created but could not be opened"))
        assertTrue(failure.message.orEmpty().contains("Folder is busy"))
        assertEquals("Default", f.projects.active()?.name)
        assertEquals(listOf("Default", "New"), f.recent())
        f.changes.switch(failure.project.id)
        eventually { f.projects.activeId.value == failure.project.id }
        assertEquals(listOf("Default", "New"), f.names())
    }

    @Test fun aRequestRejectedBeforeRegistrationKeepsItsOwnError() = fixture { f ->
        val failure = runCatching { f.changes.create("New", "no-such-template") }.exceptionOrNull()
        assertFalse(failure is ProjectNotOpenedException)
        assertTrue(failure?.message.orEmpty().contains("no-such-template"))
        assertEquals(listOf("Default"), f.names())
        assertNull(f.changes.notice.value)
    }

    @Test fun aFailureNobodyWaitsForIsReportedOnce() = fixture { f ->
        f.context.duringOpening = { f.screen.cancel(); error("Folder is busy") }
        f.screen.launch { f.changes.create("New", "python") }.join()
        eventually { f.changes.notice.value != null }
        val notice = checkNotNull(f.changes.notice.value)
        assertEquals(R.string.project_create_result, notice.message)
        assertTrue(notice.detail.contains("Folder is busy"))
        f.changes.consume(notice)
        assertNull(f.changes.notice.value)
        assertEquals(listOf("Default", "New"), f.names())
    }

    @Test fun aSwitchOutlivesItsScreenAndReportsItsFailure() = fixture { f ->
        val second = f.projects.add("Second")
        f.context.duringOpening = { f.screen.cancel() }
        f.screen.launch { f.changes.switch(second.id) }.join()
        eventually { f.projects.activeId.value == second.id }
        assertTrue(f.screen.coroutineContext.job.isCancelled)
        f.changes.switch("missing")
        eventually { f.changes.notice.value?.message == R.string.project_switch_failed }
        assertEquals(second.id, f.projects.activeId.value)
    }

    @Test fun theFolderSyncQuestionWaitsForAnAnswerAndLeavesNoProjectBehind() =
        fixture(Uri.parse("content://offline.example/tree/root")) { f ->
            val second = f.projects.add("Second")
            f.changes.switch(second.id)
            eventually { f.changes.folderSyncQuestion.value != null }
            val first = checkNotNull(f.changes.folderSyncQuestion.value)
            assertEquals("Default", first.project)
            first.answer(false)
            eventually { f.changes.notice.value != null && f.changes.folderSyncQuestion.value == null }
            assertEquals("default", f.projects.activeId.value)
            f.changes.switch(second.id)
            eventually { f.changes.folderSyncQuestion.value != null }
            checkNotNull(f.changes.folderSyncQuestion.value).answer(true)
            eventually { f.projects.activeId.value == second.id }
            assertNull(f.changes.folderSyncQuestion.value)
        }

    @Test fun aProjectLeftWithPendingSyncCanBeOpenedAgainFromItsSavedCopy() =
        fixture(Uri.parse("content://offline.example/tree/root")) { f ->
            val second = f.projects.add("Second")
            val root = File(checkNotNull(f.coordinator.runtime.value).project.rootPath)
            File(root, "work.txt").writeText("saved work")
            val manifest = File(root, ".droide/saf_manifest.json").apply { parentFile!!.mkdirs(); writeText("{}") }
            suspend fun leave() {
                f.changes.switch(second.id)
                eventually { f.changes.folderSyncQuestion.value != null }
                checkNotNull(f.changes.folderSyncQuestion.value).also { assertFalse(it.opening) }.answer(true)
                eventually { f.projects.activeId.value == second.id && f.changes.folderSyncQuestion.value == null }
            }
            leave()
            f.changes.switch("default")
            eventually { f.changes.folderSyncQuestion.value != null }
            checkNotNull(f.changes.folderSyncQuestion.value).also { assertTrue(it.opening) }.answer(false)
            eventually { f.changes.notice.value?.message == R.string.project_switch_failed }
            assertEquals(second.id, f.projects.activeId.value)
            f.changes.consume(checkNotNull(f.changes.notice.value))
            f.changes.switch("default")
            eventually { f.changes.folderSyncQuestion.value != null }
            checkNotNull(f.changes.folderSyncQuestion.value).answer(true)
            eventually { f.projects.activeId.value == "default" }
            assertEquals("saved work", File(root, "work.txt").readText())

            // An interrupted folder swap may be incomplete here, so only leaving is offered.
            File(root, ".droide/saf_activation_pending.json").writeText("{")
            leave()
            f.changes.switch("default")
            eventually { f.changes.notice.value != null }
            assertNull(f.changes.folderSyncQuestion.value)
            assertEquals(second.id, f.projects.activeId.value)
            assertTrue(manifest.isFile)
            assertEquals("saved work", File(root, "work.txt").readText())
        }

    @Test fun exitStopsAWaitingChangeAndRefusesNewOnes() =
        fixture(Uri.parse("content://offline.example/tree/root")) { f ->
            val second = f.projects.add("Second")
            f.changes.switch(second.id)
            eventually { f.changes.folderSyncQuestion.value != null }
            ApplicationWorkAdmission.closeForExit()
            f.changes.cancelForExit()
            f.changes.joinForExit()
            assertNull(f.changes.folderSyncQuestion.value)
            assertNull(f.changes.notice.value)
            assertEquals("default", f.projects.activeId.value)
            f.changes.switch(second.id)
            f.changes.joinForExit()
            assertEquals("default", f.projects.activeId.value)
            assertNotNull(f.coordinator.freezeTransitionsForExit())
        }

    /** Serves one repository for an HTTPS address without a network. */
    private class OfflineRemote(private val bundle: File) : org.eclipse.jgit.transport.TransportProtocol() {
        override fun getName() = "offline fixture"
        override fun canHandle(uri: org.eclipse.jgit.transport.URIish, local: org.eclipse.jgit.lib.Repository?, remote: String?) =
            uri.scheme == "https" && uri.host == "offline.example"
        override fun open(uri: org.eclipse.jgit.transport.URIish, local: org.eclipse.jgit.lib.Repository, remote: String?) =
            org.eclipse.jgit.transport.TransportBundleStream(local, uri, bundle.inputStream())
    }

    private suspend fun offlineRemote(block: suspend (String) -> Unit) {
        val directory = Files.createTempDirectory("clone-remote-").toFile()
        val bundle = File(directory, "remote.bundle")
        org.eclipse.jgit.api.Git.init().setDirectory(File(directory, "source")).setInitialBranch("main").call().use { git ->
            File(directory, "source/README.md").writeText("cloned")
            git.add().addFilepattern(".").call()
            git.commit().setMessage("first").setSign(false).setAuthor("Test", "test@example.invalid").setCommitter("Test", "test@example.invalid").call()
            val writer = org.eclipse.jgit.transport.BundleWriter(git.repository)
            writer.include(git.repository.exactRef("refs/heads/main"))
            writer.include("HEAD", git.repository.resolve("HEAD"))
            bundle.outputStream().use { writer.writeBundle(org.eclipse.jgit.lib.NullProgressMonitor.INSTANCE, it) }
        }
        val protocol = OfflineRemote(bundle)
        org.eclipse.jgit.transport.Transport.register(protocol)
        try { block("https://offline.example/team/tool.git") }
        finally { org.eclipse.jgit.transport.Transport.unregister(protocol); PathSecurity.deleteTreeNoFollow(directory) }
    }

    @Test fun aCloneIsReturnedToTheScreenThatStillWaits() = fixture { f ->
        offlineRemote { url ->
            val project = f.changes.clone("", url, null)
            assertEquals("tool", project.name)
            assertEquals("cloned", File(project.rootPath, "README.md").readText())
            assertEquals(listOf("Default", "tool"), f.names())
            assertNull(f.changes.notice.value)
        }
    }

    @Test fun aCloneOutlivesItsScreenAndWaitsInTheProjectList() = fixture { f ->
        offlineRemote { url ->
            val clone = f.screen.launch(start = CoroutineStart.UNDISPATCHED) { f.changes.clone("Tool", url, null) }
            f.screen.cancel(); clone.join()
            eventually { f.changes.notice.value?.message == R.string.project_clone_ready }
            assertEquals("Tool", f.changes.notice.value?.detail)
            assertEquals("Default", f.projects.active()?.name)
            assertEquals(listOf("Default", "Tool"), f.names())
            assertTrue("Tool" in f.recent())
            assertEquals("cloned", File(f.projects.projects.value.last().rootPath, "README.md").readText())
        }
    }

    @Test fun anAbandonedCloneReportsThatItContinuesAndWhyItFailed() = fixture { f ->
        val asked = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        f.projects.bindGitHubCredentialResolver { asked.complete(Unit); release.await(); throw java.io.IOException("Sign-in expired") }
        val clone = f.screen.launch { f.changes.clone("", "https://github.com/droide-fixture/tool.git", null) }
        asked.await()
        f.screen.cancel(); clone.join()
        assertEquals(R.string.project_clone_continues, f.changes.notice.value?.message)
        assertEquals("tool", f.changes.notice.value?.detail)
        release.complete(Unit)
        eventually { f.changes.notice.value?.message == R.string.project_clone_result }
        assertTrue(f.changes.notice.value?.detail.orEmpty().contains("Sign-in expired"))
        assertEquals(listOf("Default"), f.names())
    }
}
