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
