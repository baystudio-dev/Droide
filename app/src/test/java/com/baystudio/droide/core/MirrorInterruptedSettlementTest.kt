package com.baystudio.droide.core

import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

/** Stopping, failing or killing a synchronization must never lock an external CLI out of its project. */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [35])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class MirrorInterruptedSettlementTest {
    @get:Rule val admission: TestRule = ApplicationWorkAdmissionFixture()

    private class Killed : Error("injected process death")
    private class Fixture(val root: File) {
        val source = File(root, "source").apply { mkdir() }
        val working = File(root, "working")
        val metadata = File(root, ".working-sync-authority")
        val authority get() = MirrorMetadataAuthority(metadata, source, working)
        fun host(path: String, text: String) = File(source, path).apply { parentFile!!.mkdirs(); writeText(text) }
        suspend fun reopen() = LocalAgentWorkspaceMirror.prepareRetained(source, working)
        fun files(base: File) = base.walkTopDown().filter { it.isFile }.associate { it.relativeTo(base).path to it.readText() }
        fun staged() = File(metadata, "prepared").list()!!.toList()
        fun retained() = File(metadata, "retained").list()!!.toList()
        suspend fun apply(proposals: List<MirrorMetadataAuthority.Proposal>, hook: (String, MirrorMetadataAuthority.Intent) -> Unit) =
            WorkspaceFileMutationLocks.withRoot(working) { guard ->
                MirrorWorkingCopyMutations(source, working, authority, hook).apply(guard, authority.load().revision, proposals)
            }
        suspend fun kill(proposal: MirrorMetadataAuthority.Proposal, boundary: String) {
            val failure = runCatching { apply(listOf(proposal)) { step, _ -> if (step == boundary) throw Killed() } }.exceptionOrNull()
            assertTrue("$boundary: $failure", failure is Killed)
        }
        suspend fun assertSynchronized(label: String) {
            val mirror = reopen()
            assertEquals(label, files(source), files(working))
            assertEquals(label, emptySet<String>(), mirror.retainedConflictPaths())
            assertTrue(label, authority.pendingOperations().isEmpty())
            assertEquals(label, emptyList<String>(), staged())
        }
    }

    private fun fixture(body: suspend Fixture.() -> Unit) = runBlocking {
        val root = Files.createTempDirectory("mirror-settlement-").toRealPath().toFile()
        try { withTimeout(120_000) { Fixture(root).body() } } finally { PathSecurity.deleteTreeNoFollow(root) }
    }
    private fun file(text: String) = MirrorMetadataAuthority.Node.file(WorkspaceSyncManifest.Entry(
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it.toInt() and 255) }, 420))
    private val absent = MirrorMetadataAuthority.Node.absent
    private val EMPTY_FOLDER = MirrorMetadataAuthority.Node.directory(MessageDigest.getInstance("SHA-256").digest().joinToString("") { "%02x".format(it.toInt() and 255) })
    private fun change(path: String, kind: String, before: MirrorMetadataAuthority.Node, after: MirrorMetadataAuthority.Node) =
        MirrorMetadataAuthority.Proposal(path, kind, before, after)

    @Test fun stoppingALargeCopyLeavesNothingOpenAndTheNextRefreshFinishesIt() = fixture {
        host("main.kt", "main"); val mirror = reopen()
        repeat(600) { host("cache/a${it % 7}/f$it.py", "value = $it") }
        val refresh = CoroutineScope(Dispatchers.IO).launch { mirror.refresh() }
        while (File(working, "cache").walkTopDown().count { it.isFile } < 40) { yield(); check(refresh.isActive) { "The copy finished before it was stopped" } }
        refresh.cancelAndJoin()

        assertTrue(files(working).size < files(source).size)
        assertTrue(authority.pendingOperations().isEmpty()); assertEquals(emptyList<String>(), staged())
        assertEquals(files(working).keys, mirror.inventory().keys)
        mirror.refresh()
        assertEquals(files(source), files(working)); assertTrue(mirror.retainedConflictPaths().isEmpty())
    }

    @Test fun aProcessKilledAtAnyStepReopensSynchronizedWithoutAsking() {
        for (step in listOf("prepared", "staged", "published")) fixture {
            host("kept", "kept"); reopen(); host("new", "new")
            kill(change("new", "create", absent, file("new")), step)
            assertSynchronized("create $step")
        }
        for (step in listOf("prepared", "staged", "retired", "snapshot", "published")) fixture {
            host("file", "old"); reopen(); host("file", "new")
            kill(change("file", "replace", file("old"), file("new")), step)
            assertSynchronized("replace $step")
        }
        for (step in listOf("prepared", "staged", "retired", "snapshot", "published")) fixture {
            host("file", "old"); host("kept", "kept"); reopen(); File(source, "file").delete()
            kill(change("file", "delete", file("old"), absent), step)
            assertSynchronized("delete $step")
        }
        for (step in listOf("prepared", "staged", "retired", "snapshot", "published")) fixture {
            host("folder/a", "a"); host("folder/b/c", "c"); reopen()
            PathSecurity.deleteTreeNoFollow(File(source, "folder")); host("folder", "now a file")
            val before = MirrorWorkingCopyMutations.directoryNode(File(working, "folder"), currentCoroutineContext())
            kill(change("folder", "directory", before, file("now a file")), step)
            assertSynchronized("folder $step")
        }
    }

    @Test fun aCliEditCaughtInsideTheInterruptedStepIsReturnedToItsPlace() = fixture {
        host("file", "old"); reopen(); host("file", "new")
        kill(change("file", "replace", file("old"), file("new")), "retired")
        assertFalse(File(working, "file").exists())
        File(metadata, "retained/${authority.pendingOperations().single().retainedName}").writeText("edited by the CLI")

        val mirror = reopen()
        assertEquals("edited by the CLI", File(working, "file").readText())
        assertEquals("new", File(source, "file").readText())
        assertEquals(setOf("file"), mirror.retainedConflictPaths())
        assertTrue(authority.pendingOperations().isEmpty())
    }

    @Test fun aFileTheCliCreatedMeanwhileIsKeptAndOnlyThatPathNeedsReview() = fixture {
        host("file", "old"); host("other", "old"); reopen(); host("file", "new"); host("other", "new")
        kill(change("file", "replace", file("old"), file("new")), "snapshot")
        File(working, "file").writeText("written by the CLI")

        val mirror = reopen()
        assertEquals("written by the CLI", File(working, "file").readText())
        assertEquals("new", File(working, "other").readText())
        assertEquals(setOf("file"), mirror.retainedConflictPaths())
        val record = MirrorRetainedRecovery(source, working).list().items.first { it.operation.path == "file" }.operation
        assertEquals("old", File(metadata, "retained/${record.retainedName}").readText())
        assertEquals("written by the CLI", mirror.run { refresh(); File(working, "file").readText() })
    }

    @Test fun aFolderTheCliRemovedMeanwhileNeverBlocksTheRestOfTheProject() {
        for (step in listOf("retired", "published")) fixture {
            host("folder/file", "old"); host("other", "old"); reopen(); host("folder/file", "new"); host("other", "new")
            kill(change("folder/file", "replace", file("old"), file("new")), step)
            PathSecurity.deleteTreeNoFollow(File(working, "folder"))

            val mirror = reopen()
            assertEquals(step, "new", File(working, "other").readText())
            assertFalse("A CLI deletion is not undone: $step", File(working, "folder/file").exists())
            assertTrue(step, authority.pendingOperations().isEmpty())
            assertEquals(step, "new", File(source, "folder/file").readText())
            assertTrue(step, retained().any { File(metadata, "retained/$it").readText() == "old" })
            assertEquals(step, setOf("other"), mirror.inventory().keys)
        }
    }

    @Test fun aLateWriteToTheReplacedFileStaysProtectedAfterSettling() = fixture {
        host("file", "old"); reopen(); host("file", "new")
        kill(change("file", "replace", file("old"), file("new")), "published")
        File(metadata, "retained/${authority.pendingOperations().single().retainedName}").writeText("late CLI write")
        assertEquals(setOf("file"), reopen().retainedConflictPaths())
        assertEquals("new", File(working, "file").readText())
        assertTrue(retained().map { File(metadata, "retained/$it").readText() }.containsAll(listOf("late CLI write", "old")))
    }

    @Test fun aProjectFileThatChangesWhileItIsCopiedOnlyPostponesItself() = fixture {
        host("main.kt", "main"); val mirror = reopen()
        listOf("a", "log", "gone", "z").forEach { host(it, it) }
        val results = apply(listOf("a", "log", "gone", "z").map { change(it, "create", absent, file(it)) }) { step, intent ->
            if (step == "prepared" && intent.path == "log") host("log", "still being written")
            if (step == "prepared" && intent.path == "gone") File(source, "gone").delete()
        }
        assertEquals(listOf("log", "gone"), results.filter { it.postponed }.map { it.path })
        assertEquals(listOf("a", "z"), results.filter { it.applied }.map { it.path })
        assertTrue(authority.pendingOperations().isEmpty()); assertEquals(emptyList<String>(), staged())
        assertEquals(setOf("main.kt", "a", "z"), files(working).keys)
        mirror.refresh()
        assertEquals(files(source), files(working)); assertTrue(mirror.retainedConflictPaths().isEmpty())
    }

    @Test fun aFileSavedDuringTheCopyArrivesInTheSameRefreshAndAConstantWriterDoesNotHoldItUp() = fixture {
        host("main.kt", "main"); val mirror = reopen()
        host("saved", "draft"); host("log", "0"); host("z", "z")
        var writes = 0
        mirror.refreshCheckpoint = { step, intent -> if (step == "prepared") when (intent.path) {
            "saved" -> host("saved", "final version")
            "log" -> host("log", "line ${++writes} ".repeat(writes))
        } }
        mirror.refresh()
        assertEquals("final version", File(working, "saved").readText())
        assertEquals("z", File(working, "z").readText())
        assertEquals("The writer is followed twice, not forever", 2, writes)
        assertTrue(mirror.synchronizationNotice().orEmpty().contains("log")); assertFalse(File(working, "log").exists())
        assertTrue(mirror.retainedConflictPaths().isEmpty())

        mirror.refreshCheckpoint = { _, _ -> }; mirror.refresh()
        assertEquals(files(source), files(working)); assertNull(mirror.synchronizationNotice())
    }

    @Test fun aFailureUnrelatedToTheProjectStillStopsButCanBeRetried() = fixture {
        host("main.kt", "main"); reopen(); host("a", "a"); host("b", "b")
        val failure = runCatching { apply(listOf("a", "b").map { change(it, "create", absent, file(it)) }) { step, intent ->
            if (step == "staged" && intent.path == "b") throw java.io.IOException("storage failed")
        } }.exceptionOrNull()
        assertEquals("storage failed", failure?.message)
        assertTrue(authority.pendingOperations().isEmpty())
        assertEquals(setOf("main.kt", "a"), files(working).keys)
        assertSynchronized("retry")
    }

    @Test fun aQueueLeftByAnEarlierVersionIsClearedWhenTheCliReconnects() = fixture {
        host("main.kt", "main"); reopen()
        repeat(1_300) { host("cache/f$it", "$it") }
        authority.prepareBatch(authority.load().revision, (0 until 1_300).map { change("cache/f$it", "create", absent, file("$it")) })
        assertNotNull(runCatching { LocalAgentWorkspaceMirror.openRetained(source, working) }.exceptionOrNull())
        WorkspaceFileMutationLocks.withRoot(working) { MirrorWorkingCopyMutations(source, working, authority).settleInterrupted(it) }
        assertTrue(authority.pendingOperations().isEmpty())
        assertTrue(authority.operations().none { it.path.startsWith("cache/f") })
        LocalAgentWorkspaceMirror.openRetained(source, working).refresh()
        assertEquals(files(source), files(working))
    }

    @Test fun aFolderTheCliMovesOrRemovesDuringTheCopyDoesNotStopTheOtherFiles() {
        for (removed in listOf(false, true)) fixture {
            reopen()
            val moved = List(6) { "a/f$it" }; val others = List(6) { "b/f$it" }
            (moved + others).forEach { host(it, it) }
            apply(listOf("a", "b").map { change(it, "create", absent, EMPTY_FOLDER) }) { _, _ -> }

            val results = apply((moved + others).map { change(it, "create", absent, file(it)) }) { step, intent ->
                if (step == "published" && intent.path == moved.last()) {
                    if (removed) PathSecurity.deleteTreeNoFollow(File(working, "a"))
                    else assertTrue(File(working, "a").renameTo(File(working, "renamed")))
                }
            }

            assertEquals(moved.dropLast(1) + others, results.filter { it.applied }.map { it.path })
            val kept = if (removed) emptyMap() else moved.associate { it.replace("a/", "renamed/") to it }
            assertEquals(kept + others.associateWith { it }, files(working))
            assertTrue(authority.pendingOperations().isEmpty()); assertEquals(emptyList<String>(), staged())
        }
    }

    /** A conflict adds one receipt and a new file two, so an odd total must not push a commit past its limit. */
    @Test fun oneCliEditDoesNotOverfillTheCommitOfTheNewFilesAroundIt() = fixture {
        host("edited", "old"); reopen(); host("edited", "new")
        val folders = listOf("new") + List(5) { "new/m$it" }
        val created = List(255) { "new/m${it % 5}/f$it" }.onEach { host(it, it) }
        apply(folders.map { change(it, "create", absent, EMPTY_FOLDER) }) { _, _ -> }

        val results = apply(listOf(change("edited", "replace", file("old"), file("new"))) + created.map { change(it, "create", absent, file(it)) }) { step, intent ->
            if (step == "prepared" && intent.path == "edited") File(working, "edited").writeText("CLI edit")
        }

        assertEquals(created, results.filter { it.applied }.map { it.path })
        assertEquals(created.associateWith { it } + ("edited" to "CLI edit"), files(working))
        assertEquals(setOf("edited"), authority.load().conflicts); assertTrue(authority.pendingOperations().isEmpty())
        assertEquals(created.toSet(), authority.load().baseline.keys - "edited")
    }

    @Test fun oneInterruptionNeverOpensMoreThanOneGroup() = fixture {
        host("main.kt", "main"); reopen(); repeat(700) { host("f$it", "$it") }
        val failure = runCatching { apply((0 until 700).map { change("f$it", "create", absent, file("$it")) }) { step, intent ->
            if (step == "prepared" && intent.path == "f300") throw Killed()
        } }.exceptionOrNull()
        assertTrue(failure is Killed)
        assertTrue(authority.pendingOperations().size in 1..256)
        assertSynchronized("group")
    }

    @Test fun everyExternalCliReconnectsThroughItsHostAfterAnInterruption() = fixture {
        val cache = File(root, "cache").apply { mkdir() }; val store = File(root, "store").apply { mkdir() }
        host("main.kt", "main")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val first = LocalAgentWorkspaceProcessHost.forWorkspace(source, cache, scope, store)
            val copy = File(first.pathMapper().remoteRoot)
            val journal = MirrorMetadataAuthority(File(copy.parentFile, ".${copy.name}-sync-authority"), source, copy)
            host("later.kt", "later")
            journal.prepareBatch(journal.load().revision, listOf(change("later.kt", "create", absent, file("later"))))

            val reconnected = LocalAgentWorkspaceProcessHost.forWorkspace(source, cache, scope, store)
            assertEquals(copy.path, reconnected.pathMapper().remoteRoot)
            assertEquals("later", File(copy, "later.kt").readText())
            assertTrue(journal.pendingOperations().isEmpty())
        } finally { scope.coroutineContext.job.cancelAndJoin() }
    }
}
