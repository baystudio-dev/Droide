package com.baystudio.droide.core

import java.io.File
import java.nio.file.Files
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

/** A running program may append to its log for as long as it likes; only that file waits. */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [35])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class ChangingWorkspaceFileSyncTest {
    private class Fixture(val root: File) {
        val source = File(root, "source").apply { mkdir() }
        val copy = File(root, "working")
        val log = "output/render_run.out"
        /** The file that grows whenever it is read, and how many more times it does. */
        var writer: File? = null
        var writes = Int.MAX_VALUE
        var reads = 0
        val cache = WorkspaceFileFingerprintCache(onHashRead = { path, _ ->
            val file = writer
            if (file != null && path == file.toPath().toAbsolutePath().normalize()) {
                reads++
                if (writes-- > 0) file.appendText("frame\n")
            }
        })
        val state get() = MirrorMetadataAuthority(File(root, ".working-sync-authority"), source, copy).let { it.load() to it.pendingOperations() }
        suspend fun open() = LocalAgentWorkspaceMirror.prepareRetained(source, copy, cache)
        fun host(path: String, text: String) = File(source, path).apply { parentFile!!.mkdirs(); writeText(text) }
        fun cli(path: String, text: String) = File(copy, path).apply { parentFile!!.mkdirs(); writeText(text) }
        fun working(path: String) = File(copy, path)
    }

    private fun fixture(block: suspend Fixture.() -> Unit) = runBlocking {
        val root = Files.createTempDirectory("droide-changing-file-").toFile()
        try { Fixture(root).block() } finally { PathSecurity.deleteTreeNoFollow(root) }
    }

    @Test fun projectLogBeingWrittenWaitsWhileEveryOtherFileIsSynchronized() = fixture {
        host("main.kt", "one"); writer = host(log, "start\n")
        val mirror = open()
        assertEquals("one", working("main.kt").readText())
        assertFalse(working(log).exists())
        assertTrue(mirror.synchronizationNotice(), mirror.synchronizationNotice()!!.contains("Still being written") &&
            mirror.synchronizationNotice()!!.contains(log))
        host("main.kt", "two"); host("added.kt", "new")
        mirror.refresh()
        assertEquals("two", working("main.kt").readText()); assertEquals("new", working("added.kt").readText())
        writer = null
        mirror.refresh()
        assertEquals(File(source, log).readText(), working(log).readText())
        assertNull(mirror.synchronizationNotice())
        assertTrue(state.first.conflicts.isEmpty()); assertTrue(state.second.isEmpty())
    }

    @Test fun fileSavedOnceDuringTheScanStillArrivesInTheSameSynchronization() = fixture {
        host("main.kt", "one"); writer = host(log, "start\n"); writes = 1
        val mirror = open()
        assertEquals("start\nframe\n", working(log).readText())
        assertNull(mirror.synchronizationNotice())
    }

    @Test fun logThatGrowsBetweenTheScanAndItsCopyWaitsWithoutStoppingTheRest() = fixture {
        val growing = host(log, "x".repeat(200_000)); host("main.kt", "one")
        val mirror = open()
        growing.appendText("y"); host("main.kt", "two")
        // The scan reads it in peace; from the copy on, every reader sees it grow.
        val writer = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            while (isActive) growing.appendText("frame\n")
        }
        try { mirror.refreshCheckpoint = { phase, _ -> if (phase == "prepared") Thread.sleep(20) }; repeat(10) { mirror.refresh() } }
        finally { writer.cancelAndJoin() }
        assertEquals("two", working("main.kt").readText())
        mirror.refresh()
        assertEquals(growing.readText(), working(log).readText())
        assertTrue(state.first.conflicts.isEmpty()); assertTrue(state.second.isEmpty())
    }

    @Test fun largeLogIsReadOncePerSynchronization() = fixture {
        writer = host(log, "x".repeat(5 * 1024 * 1024)); host("main.kt", "one")
        open()
        val blocks = 5 * 1024 * 1024 / (64 * 1024)
        assertTrue("reads=$reads", reads in 1..blocks + 1)
    }

    @Test fun cliLogBeingWrittenIsNeverReportedAsDeletedOrPublishedHalfway() = fixture {
        host(log, "start\n"); host("main.kt", "one")
        val mirror = open()
        val agreed = mirror.baseline()
        writer = working(log).apply { appendText("cli\n") }
        cli("result.kt", "done"); cli("fresh/other.out", "x")
        val seen = mirror.inventoryEntries()
        assertEquals("a file still being written must look unchanged", agreed[log], seen[log])
        assertTrue("result.kt" in seen); assertTrue("fresh/other.out" in seen)
        assertEquals(agreed[log]!!.sha256, mirror.inventory()[log])
        assertTrue(mirror.synchronizationNotice()!!.contains(log))
        mirror.refresh()
        assertTrue(working(log).readText().startsWith("start\ncli\n"))
        writer = null
        assertNotEquals(agreed[log], mirror.inventoryEntries()[log])
        assertTrue(state.first.conflicts.isEmpty())
    }

    @Test fun removedProjectFolderWaitsForTheWriterInItsCliCopy() = fixture {
        host(log, "start\n"); host("output/old.txt", "old"); host("main.kt", "one")
        val mirror = open()
        writer = working(log)
        PathSecurity.deleteTreeNoFollow(File(source, "output")); host("main.kt", "two")
        mirror.refresh()
        assertEquals("two", working("main.kt").readText())
        assertTrue(working(log).exists()); assertTrue(working("output/old.txt").exists())
        assertTrue(state.second.isEmpty())
    }

    @Test fun recoveryScansStillRefuseAFileThatChanges() = fixture {
        writer = host(log, "start\n")
        val failure = runCatching { AnchoredWorkspaceTree.snapshot(source, cache, EmptyCoroutineContext) }.exceptionOrNull()
        assertTrue("$failure", failure is WorkspaceFileChangingException)
        val postponed = AnchoredWorkspaceTree.snapshot(source, cache, EmptyCoroutineContext, postponeChanging = true)
        assertEquals(setOf(log), postponed.changing); assertEquals(setOf(log), postponed.opaque)
        assertTrue(postponed.files.isEmpty()); assertTrue(postponed.excluded().isEmpty())
    }
}
