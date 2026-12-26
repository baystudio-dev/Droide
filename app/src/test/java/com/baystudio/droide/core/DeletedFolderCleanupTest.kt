package com.baystudio.droide.core

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class DeletedFolderCleanupTest {
    private lateinit var root: File
    private lateinit var files: FileRepository
    private val home get() = root.resolve(LocalDirectoryDeleteCustody.HOME)

    @Before fun setUp() { root = Files.createTempDirectory("ddf").toFile(); files = FileRepository(root) }
    @After fun tearDown() { PathSecurity.deleteTreeNoFollow(root) }

    private fun folder(path: String, bytes: Int = 1_000) = root.resolve(path).apply { mkdirs(); resolve("data.bin").writeBytes(ByteArray(bytes)) }

    @Test fun onlyTheChosenFolderIsFreedAndANewFolderWithItsNameStays() = runBlocking {
        val cleanup = files.deletedFolders
        assertFalse(cleanup.any()); assertTrue(cleanup.list().isEmpty())
        folder("node_modules/a", 50_000); folder("src/old", 700)
        files.delete("node_modules"); files.delete("src/old")
        folder("node_modules/b", 10)

        assertTrue(cleanup.any())
        val items = cleanup.list().associateBy { it.source }
        assertEquals(setOf("node_modules", "src/old"), items.keys)
        assertEquals(50_000L, cleanup.size(items.getValue("node_modules")))

        assertEquals(DeletedFolderCleanup.Result(1, 50_000L, 0),
            cleanup.delete(listOf(items.getValue("node_modules"))))
        assertEquals(listOf("src/old"), cleanup.list().map { it.source })
        assertTrue(root.resolve("node_modules/b/data.bin").isFile)
        assertTrue(root.resolve(LocalDirectoryDeleteCustody.LEAVING).list()!!.isEmpty())
    }

    @Test fun linksAndReadOnlyFoldersAreRemovedWithoutTouchingWhatLinksPointTo() = runBlocking {
        val outside = Files.createTempDirectory("ddo").toFile()
        try {
            val target = outside.resolve("keep.txt").apply { writeText("keep") }
            val source = folder("cache/mod")
            Files.createSymbolicLink(source.resolve("folder-link").toPath(), outside.toPath())
            Files.createSymbolicLink(source.resolve("file-link").toPath(), target.toPath())
            assertTrue(source.setWritable(false))
            files.delete("cache")
            val item = files.deletedFolders.list().single()
            assertEquals(1, files.deletedFolders.delete(listOf(item)).folders)
            assertEquals("keep", target.readText())
            assertTrue(home.list()!!.isEmpty())
        } finally { PathSecurity.deleteTreeNoFollow(outside) }
    }

    @Test fun anInterruptedDeletionNeedsFreshConfirmationAndNeverSweepsSiblings() = runBlocking {
        folder("build", 5_000)
        files.delete("build")
        val item = files.deletedFolders.list().single()
        val leaving = root.resolve(".droide/local-delete-leaving").apply { mkdirs() }
        Files.move(home.resolve(item.id).toPath(), leaving.resolve(item.id).toPath())

        assertTrue(files.deletedFolders.any())
        val other = leaving.resolve("keep.txt").apply { writeText("unrelated") }
        val pending = files.deletedFolders.list().single()
        assertTrue(pending.leaving)
        assertEquals("build", pending.source)
        assertEquals(1, files.deletedFolders.delete(listOf(item)).kept)
        assertTrue(leaving.resolve(item.id + "/original/data.bin").isFile)
        assertEquals(1, files.deletedFolders.delete(listOf(pending)).folders)
        assertFalse(leaving.resolve(item.id).exists())
        assertFalse(files.deletedFolders.any())
        assertEquals("unrelated", other.readText())
    }

    @Test fun aFolderThatAnAgentIsReadingIsKept() = runBlocking {
        folder("work")
        files.delete("work")
        val cleanup = files.deletedFolders
        val item = cleanup.list().single()
        val custody = LocalDirectoryDeleteCustody(root)
        val token = checkNotNull(custody.inspect(item.id).token)
        val lease = WorkspaceFileMutationLocks.withRoot(root) { custody.acquireRecovery(token, it) }
        lease.use { assertEquals(DeletedFolderCleanup.Result(0, 0, 1), cleanup.delete(listOf(item))) }
        assertEquals(listOf("work"), cleanup.list().map { it.source })
        assertEquals(1, cleanup.delete(listOf(item)).folders)
    }

    @Test fun aDamagedRecordIsPreservedAndForeignEntriesAreIgnored() = runBlocking {
        folder("one"); files.delete("one")
        val item = files.deletedFolders.list().single()
        home.resolve("${item.id}/prepared.json").writeText("{")
        home.resolve("notes").mkdirs(); home.resolve("notes/original").mkdirs()
        val listed = files.deletedFolders.list()
        assertEquals(listOf(item.copy(source = null, token = null)), listed)
        assertEquals(1, files.deletedFolders.delete(listed).kept)
        assertTrue(home.resolve("notes/original").isDirectory)
        assertEquals(1, files.deletedFolders.delete(listOf(item)).kept)
        assertTrue(home.resolve(item.id + "/original/data.bin").isFile)
        for (bad in listOf("notes", "../x", "")) assertTrue(runCatching { files.deletedFolders.delete(listOf(item.copy(id = bad))) }.isFailure)
    }

    /** Rewrites the records of [id] as a boot with another device number would have written them. */
    private fun writtenBeforeRestart(id: String, change: (String) -> String = { it }) {
        val slot = home.resolve(id)
        fun sha(file: File) = java.security.MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
        val prepared = slot.resolve("prepared.json")
        val before = sha(prepared)
        prepared.writeText(change(prepared.readText().replace(Regex("dev=[0-9a-f]+,"), "dev=dead,")))
        for (name in listOf("retained.json", "observer-attempt.json", "observer-outcome.json")) slot.resolve(name).takeIf { it.isFile }
            ?.let { it.writeText(it.readText().replace(before, sha(prepared))) }
    }

    @Test fun aRestartThatRenumbersTheStorageKeepsFoldersNamedAndDeletable() = runBlocking {
        for (name in listOf("node_modules", "src/old", "copied")) { folder(name, 5_000); files.delete(name) }
        val ids = files.deletedFolders.list().associate { it.source to it.id }
        writtenBeforeRestart(ids.getValue("node_modules")); writtenBeforeRestart(ids.getValue("src/old"))
        // A copied project has other inodes, so its records still prove nothing.
        writtenBeforeRestart(ids.getValue("copied")) { it.replace("ino=", "ino=9") }

        val listed = files.deletedFolders.list()
        assertEquals(setOf("node_modules", "src/old", null), listed.map { it.source }.toSet())
        assertEquals(LocalDirectoryDeleteCustody.State.RETAINED, LocalDirectoryDeleteCustody(root).inspect(ids.getValue("src/old")).state)
        val verified = listed.filter { it.token != null }
        assertEquals(DeletedFolderCleanup.Result(2, 10_000L, 0), files.deletedFolders.delete(verified))
        assertEquals(listOf(ids.getValue("copied")), files.deletedFolders.list().map { it.id })
    }

    @Test fun anUnverifiedFolderIsFreedOnlyOnItsOwnAndOnlyAsListed() = runBlocking {
        folder("one", 4_000); files.delete("one")
        val cleanup = files.deletedFolders
        val verified = cleanup.list().single()
        assertTrue(runCatching { cleanup.deleteUnverified(verified) }.isFailure)
        val slot = home.resolve(verified.id)
        slot.resolve("prepared.json").writeText("{")
        val note = slot.resolve("note.txt").apply { writeText("unrelated") }
        val item = cleanup.list().single()
        assertNull(item.token)

        val listedFolder = root.resolve("moved")
        Files.move(slot.resolve("original").toPath(), listedFolder.toPath())
        folder(".droide/local-delete-custody/${item.id}/original", 10)
        assertEquals(DeletedFolderCleanup.Result(0, 0, 1), cleanup.deleteUnverified(item))
        assertTrue(slot.resolve("original/data.bin").isFile)

        PathSecurity.deleteTreeNoFollow(slot.resolve("original"))
        Files.move(listedFolder.toPath(), slot.resolve("original").toPath())
        AnchoredWorkspaceFiles(root).use { anchor ->
            val busy = WorkspaceFileMutationLocks.withRoot(root) { LocalDirectoryDeleteCustody(root).lockUnverified(anchor, item.path, it) }
            busy.use { assertEquals(1, cleanup.deleteUnverified(item).kept) }
        }
        assertEquals(DeletedFolderCleanup.Result(1, 4_000L, 0), cleanup.deleteUnverified(item))
        assertTrue(cleanup.list().isEmpty())
        assertEquals("unrelated", note.readText())
        assertEquals(listOf("note.txt"), slot.list()!!.toList())
    }

    @Test fun aLinkedInternalFolderIsNeverFollowed() = runBlocking {
        val outside = Files.createTempDirectory("ddo").toFile()
        try {
            outside.resolve("local-delete-leaving/x").mkdirs()
            Files.createSymbolicLink(root.resolve(".droide").toPath(), outside.toPath())
            assertFalse(files.deletedFolders.any())
            runCatching { files.deletedFolders.list() }
            assertTrue(Files.isDirectory(outside.resolve("local-delete-leaving/x").toPath(), NOFOLLOW_LINKS))
        } finally { PathSecurity.deleteTreeNoFollow(outside) }
    }
}
