package com.baystudio.droide.core

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

/** Real host, project repository and retained CLI copy; publication runs through Review files, so no CLI starts. */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [35])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class WorkspaceAgentFolderPublicationTest {
    private class Fixture(val project: File, val host: WorkspaceAgentPluginHost, val local: LocalAgentWorkspaceProcessHost,
                          val approvals: ApprovalManager) {
        val cli get() = File(local.selectedWorkingPath)
        val notice get() = host.workspaceSyncState.value.notice.orEmpty()
        suspend fun review() = host.reviewWorkspaceChanges("opencode")
        fun rename(from: String, to: String) { Files.move(File(cli, from).toPath(), File(cli, to).toPath()) }
        fun tree(root: File = project) = root.walkTopDown().filter { it != root }
            .map { it.relativeTo(root).path + if (it.isDirectory) "/" else "" }.sorted().toList()
    }

    @Before fun openApplication() {
        ApplicationWorkAdmission.initialize(RuntimeEnvironment.getApplication())
        ApplicationWorkAdmission.reopenFromUser()
    }

    private fun fixture(
        effect: PermEffect = PermEffect.ALLOW,
        initial: Map<String, String> = mapOf("src/main.kt" to "main", "src/ui/view.kt" to "view"),
        block: suspend CoroutineScope.(Fixture) -> Unit,
    ) = runBlocking {
        val root = Files.createTempDirectory("droide-folder-publication-").toFile()
        val owned = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val project = File(root, "project").apply { mkdir() }
        initial.forEach { (path, text) -> File(project, path).apply { parentFile!!.mkdirs(); writeText(text) } }
        val cache = File(root, "cache").apply { mkdir() }
        val local = LocalAgentWorkspaceProcessHost.forWorkspace(project, cache, owned, File(root, "copies"))
        val approvals = ApprovalManager()
        val host = WorkspaceAgentPluginHost(project, cache, FileRepository(project, newFilePublisher = NewProjectFilePublisher.native()),
            local, approvals, PermissionEngine(listOf(PermRule("*", "*", effect))), owned, local.workspaceIo)
        try {
            local.workspaceIo.refresh()
            withTimeout(30_000) { block(Fixture(project, host, local, approvals)) }
        } finally {
            host.close()
            withTimeout(3_000) { owned.coroutineContext.job.cancelAndJoin() }
            PathSecurity.deleteTreeNoFollow(root)
        }
    }

    @Test(timeout = 45_000) fun aRenamedFolderReplacesTheOldOne() = fixture { f ->
        f.rename("src", "app")
        val result = f.review()
        assertEquals(listOf("app/", "app/main.kt", "app/ui/", "app/ui/view.kt"), f.tree())
        assertEquals(setOf("app/main.kt", "app/ui/view.kt", "src/main.kt", "src/ui/view.kt", "src"), result.changedFiles.toSet())
        assertTrue(result.pendingFiles.isEmpty())
        assertEquals(f.tree(), f.tree(f.cli))
        assertEquals(emptyList<String>(), f.review().changedFiles)
    }

    @Test(timeout = 45_000) fun aFolderNameTheCliRemovedAcceptsNewProjectFiles() = fixture { f ->
        PathSecurity.deleteTreeNoFollow(File(f.cli, "src"))
        f.review()
        assertEquals(emptyList<String>(), f.tree())
        File(f.project, "src/later.txt").apply { parentFile!!.mkdir(); writeText("from the user") }
        f.review()
        assertEquals("from the user", File(f.cli, "src/later.txt").readText())
    }

    @Test(timeout = 45_000) fun aFolderLeftBehindByAnEarlierVersionStillReachesTheCli() = fixture { f ->
        f.rename("src", "app")
        for (path in listOf("app/main.kt", "app/ui/view.kt")) File(f.project, path).apply { parentFile!!.mkdirs(); writeText(File(f.cli, path).readText()) }
        File(f.project, "src/main.kt").delete(); File(f.project, "src/ui/view.kt").delete()
        File(f.project, "src/later.txt").writeText("from the user")
        f.review()
        assertEquals("from the user", File(f.cli, "src/later.txt").readText())
        assertFalse(f.notice.contains("Unpublished CLI deletion"))
    }

    @Test(timeout = 45_000) fun emptyFoldersFollowTheCliInBothDirections() = fixture(initial = mapOf("a.txt" to "a")) { f ->
        File(f.cli, "assets/icons").mkdirs()
        assertEquals(listOf("assets/icons"), f.review().changedFiles)
        assertEquals(listOf("a.txt", "assets/", "assets/icons/"), f.tree())
        f.rename("assets", "media")
        assertEquals(setOf("media/icons", "assets"), f.review().changedFiles.toSet())
        assertEquals(listOf("a.txt", "media/", "media/icons/"), f.tree())
    }

    @Test(timeout = 45_000) fun aFolderWithAnythingElseInsideIsKept() = fixture(
        initial = mapOf("src/main.kt" to "main", "src/ui/view.kt" to "view", "src/.env" to "KEY=1", "src/node_modules/x.js" to "x"),
    ) { f ->
        f.rename("src", "app")
        val result = f.review()
        assertEquals("KEY=1", File(f.project, "src/.env").readText())
        assertEquals("x", File(f.project, "src/node_modules/x.js").readText())
        assertFalse(File(f.project, "src/ui").exists())
        assertTrue(result.pendingFiles.isEmpty())
        assertEquals("A folder that has to stay is not proposed again", emptyList<String>(), f.review().changedFiles)
    }

    @Test(timeout = 45_000) fun aNewFolderNeverPassesThroughAProjectLink() = fixture(initial = mapOf("a.txt" to "a")) { f ->
        File(f.project, ".git").mkdir()
        Files.createSymbolicLink(File(f.project, "link").toPath(), File(f.project, ".git").toPath())
        File(f.cli, "link/new").mkdirs()
        val result = f.review()
        assertEquals(emptyList<String>(), File(f.project, ".git").list()!!.toList())
        assertEquals(listOf("link/new"), result.pendingFiles)
        assertTrue(Files.isSymbolicLink(File(f.project, "link").toPath()))
    }

    @Test(timeout = 45_000) fun aFileEditedInTheProjectKeepsItsFolder() = fixture { f ->
        f.rename("src", "app")
        File(f.project, "src/main.kt").writeText("newer project text")
        val result = f.review()
        assertEquals("newer project text", File(f.project, "src/main.kt").readText())
        assertFalse(File(f.project, "src/ui").exists())
        assertTrue("src/main.kt" in result.pendingFiles)
    }

    @Test(timeout = 45_000) fun aFolderInUseByATerminalLeavesOnceItIsFree() = fixture { f ->
        f.rename("src", "app")
        val terminal = ProcessBuilder("sleep", "30").directory(File(f.project, "src")).start()
        try {
            val result = f.review()
            assertTrue(File(f.project, "src").isDirectory)
            assertTrue("Nothing is left to review", result.pendingFiles.isEmpty())
            assertEquals(WorkspaceAgentSyncPhase.SYNCED, f.host.workspaceSyncState.value.phase)
            assertTrue(f.notice, "Empty folder kept for now: src." in f.notice)
        } finally { terminal.destroyForcibly().waitFor() }
        assertEquals(listOf("src"), f.review().changedFiles)
        assertEquals(listOf("app/", "app/main.kt", "app/ui/", "app/ui/view.kt"), f.tree())
    }

    @Test(timeout = 45_000) fun folderChangesWaitForTheSameApprovalAsFiles() = fixture(effect = PermEffect.ASK) { f ->
        suspend fun answer(resolution: ApprovalResolution) = coroutineScope {
            val review = async { f.review() }
            val request = withTimeout(5_000) { f.approvals.pending.filterNotNull().first() }
            assertTrue(request.detail, "delete folder src" in request.detail && "create folder empty" in request.detail)
            assertTrue(f.approvals.resolve(request.id, resolution))
            review.await()
        }
        f.rename("src", "app"); File(f.cli, "empty").mkdir()
        val before = f.tree()
        assertTrue(answer(ApprovalResolution.DENY).pendingFiles.containsAll(listOf("src", "empty")))
        assertEquals(before, f.tree())
        answer(ApprovalResolution.ALLOW_ONCE)
        assertEquals(listOf("app/", "app/main.kt", "app/ui/", "app/ui/view.kt", "empty/"), f.tree())
    }
}
