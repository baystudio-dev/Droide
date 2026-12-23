package com.baystudio.droide.core

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

/** Cleanup frees storage without touching the project, the CLI's current files or anything still under review. */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [35])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class MirrorVersionCleanupTest {
    @get:Rule val admission: TestRule = ApplicationWorkAdmissionFixture()

    private class Fixture(val root: File) {
        val source = File(root, "source").apply { mkdir() }
        val working = File(root, "working")
        val metadata = File(root, ".working-sync-authority")
        val authority get() = MirrorMetadataAuthority(metadata, source, working)
        val cleanup get() = MirrorVersionCleanup(source, working)
        fun host(path: String, text: String) = File(source, path).apply { parentFile!!.mkdirs(); writeText(text) }
        suspend fun mirror() = LocalAgentWorkspaceMirror.prepareRetained(source, working)
        fun records(): List<MirrorMetadataAuthority.Intent> = ArrayList<MirrorMetadataAuthority.Intent>().also { all -> authority.visitOperations { all += it } }
        fun files(base: File) = base.walkTopDown().filter { it.isFile }.associate { it.relativeTo(base).path to it.readText() }
        fun stored() = listOf("retained", "prepared").flatMap { File(metadata, it).list()!!.toList() }
    }

    private fun fixture(body: suspend Fixture.() -> Unit) = runBlocking {
        val root = Files.createTempDirectory("mirror-cleanup-").toRealPath().toFile()
        try { withTimeout(120_000) { Fixture(root).body() } } finally { PathSecurity.deleteTreeNoFollow(root) }
    }

    @Test fun cleaningRemovesOldVersionsAndNothingElse() = fixture {
        host("main", "first"); host("gone", "gone"); host("cache/a", "aaaa"); host("cache/deep/b", "bb"); val mirror = mirror()
        host("main", "second"); File(source, "gone").delete(); PathSecurity.deleteTreeNoFollow(File(source, "cache")); mirror.refresh()
        File(working, "cli-only").writeText("unpublished"); val current = files(working); val baseline = mirror.baseline()

        val before = cleanup.summary()
        assertEquals(MirrorVersionCleanup.Summary(3, 2L * ("first".length + "gone".length + "aaaabb".length), 0), before)
        assertEquals("Asking changes nothing", 3, records().size)
        assertEquals(before, cleanup.clean {})

        assertTrue(records().isEmpty()); assertEquals(emptyList<String>(), stored())
        assertEquals(current, files(working)); assertEquals(baseline, mirror.baseline())
        assertEquals(mapOf("main" to "second"), files(source))
        assertEquals(MirrorVersionCleanup.Summary(0, 0, 0), cleanup.summary())
        host("main", "third"); mirror.refresh()
        assertEquals("third", File(working, "main").readText()); assertEquals(1, records().size)
    }

    @Test fun conflictsAndLateCliWritesAreKept() = fixture {
        listOf("plain", "late", "conflict").forEach { host(it, "one") }; val mirror = mirror()
        listOf("plain", "late", "conflict").forEach { host(it, "two") }; mirror.refresh()
        File(working, "conflict").writeText("CLI"); host("conflict", "three"); mirror.refresh()
        assertEquals(setOf("conflict"), authority.load().conflicts)
        val late = records().single { it.path == "late" }
        File(metadata, "retained/${late.retainedName}").writeText("written after the replacement")

        assertEquals(1, cleanup.summary().kept)
        val done = cleanup.clean {}
        assertEquals(1, done.versions); assertEquals(2, done.kept)
        assertEquals(setOf("late", "conflict"), records().map { it.path }.toSet())
        assertEquals("written after the replacement", File(metadata, "retained/${late.retainedName}").readText())
        assertEquals("CLI", File(working, "conflict").readText())
        assertEquals(4, stored().size)
    }

    @Test fun anInterruptedCleanupIsFinishedByTheNextOne() = fixture {
        host("a", "old a"); host("b", "old b"); val mirror = mirror(); host("a", "a"); host("b", "b"); mirror.refresh()
        authority.release(authority.load().revision, listOf(records().first().id))
        File(metadata, "retained/notes.txt").writeText("not Droide's")
        assertEquals(5, stored().size)

        mirror.refresh()
        assertEquals(files(source), files(working))
        assertEquals(2L * ("old a".length + "old b".length), cleanup.clean {}.bytes)
        assertEquals(listOf("notes.txt"), stored())
    }

    @Test fun aRunningCliMustStopFirst() = fixture {
        host("main", "first"); val mirror = mirror(); host("main", "second"); mirror.refresh()
        val process = authority.processCustody().acquire(working).also { it.withFactory({}, {}) }
        assertNotNull(runCatching { cleanup.clean {} }.exceptionOrNull())
        assertEquals(1, records().size); assertEquals(2, stored().size)
        process.close()
        assertEquals(1, cleanup.clean {}.versions)
    }

    @Test fun theOldestVersionsOfAFileMakeRoomBeyondFifty() = fixture {
        host("main", "v0"); host("other", "o0"); val mirror = mirror()
        host("other", "o1"); mirror.refresh()
        for (version in 1..50) { host("main", "v$version"); mirror.refresh() }
        val process = authority.processCustody().acquire(working).also { it.withFactory({}, {}) }
        for (version in 51..53) { host("main", "v$version"); mirror.refresh() }
        process.close()
        mirror.refresh()
        assertEquals("Connecting without changes looks for nothing", 53, records().count { it.path == "main" })
        host("new", "n0"); mirror.refresh()

        val kept = records().filter { it.path == "main" }
        assertEquals(MirrorVersionCleanup.MAX_VERSIONS, kept.size)
        assertEquals((3..52).map { "v$it" }.toSet(), kept.map { File(metadata, "retained/${it.retainedName}").readText() }.toSet())
        assertEquals(1, records().count { it.path == "other" })
        assertEquals("Files of released versions are gone too", 2 * records().size, stored().size)
        assertEquals("v53", File(working, "main").readText())
    }

    @Test fun theLimitWaitsWhileACliProcessMayStillHoldAnOldFile() = fixture {
        host("main", "v0"); val mirror = mirror()
        for (version in 1..4) { host("main", "v$version"); mirror.refresh() }
        val process = authority.processCustody().acquire(working).also { it.withFactory({}, {}) }
        suspend fun limit() = WorkspaceFileMutationLocks.withRoot(working) { MirrorVersionCleanup(source, working).limit(it, versions = 2) }
        limit(); assertEquals(4, records().size)
        process.close(); limit()
        assertEquals(setOf("v2", "v3"), records().map { File(metadata, "retained/${it.retainedName}").readText() }.toSet())
    }

    @Test fun theProjectHostCleansTheWorkingCopyInUse() = fixture {
        val cache = File(root, "cache").apply { mkdir() }; val store = File(root, "store").apply { mkdir() }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO); host("main", "first")
        val local = LocalAgentWorkspaceProcessHost.forWorkspace(source, cache, scope, store)
        val plugins = WorkspaceAgentPluginHost(source, cache, FileRepository(source), local, ApprovalManager(),
            PermissionEngine(listOf(PermRule("*", "*", PermEffect.ALLOW))), scope, local.workspaceIo)
        try {
            local.workspaceIo.refresh(); host("main", "second"); local.workspaceIo.refresh()
            assertEquals(MirrorVersionCleanup.Summary(1, 10, 0), plugins.reviewVersionCleanup())
            assertEquals(MirrorVersionCleanup.Summary(1, 10, 0), plugins.cleanUpVersions())
            assertEquals(0, plugins.reviewVersionCleanup().versions)
            assertEquals("second", File(local.selectedWorkingPath, "main").readText())
        } finally { plugins.closeAndAwait(); scope.coroutineContext.job.cancelAndJoin() }
    }
}
