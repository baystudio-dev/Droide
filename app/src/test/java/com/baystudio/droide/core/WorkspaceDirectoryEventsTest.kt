package com.baystudio.droide.core

import android.os.FileObserver
import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [35])
class WorkspaceDirectoryEventsTest {
    private fun registrations(): List<FileObserver> {
        val field = WorkspaceDirectoryEvents::class.java.getDeclaredField("entries").apply { isAccessible = true }
        return (field.get(WorkspaceDirectoryEvents) as Map<*, *>).values.map { it as FileObserver }
    }

    /** A folder made after a deletion may carry the same inode number, which is the key of the shared registration. */
    @Test fun aDeletedFolderNeverLendsItsEndedWatchToTheNextOne() {
        val folder = Files.createTempDirectory("droide-directory-events-").toFile()
        val before = registrations().toSet()
        val first = mutableListOf<Int>(); val second = mutableListOf<Int>()
        val kept = WorkspaceDirectoryEvents.subscribe(folder) { event, _ -> first += event }!!
        val ended = registrations().single { it !in before }
        try {
            ended.onEvent(FileObserver.DELETE_SELF, null)
            assertEquals("Existing consumers still learn that the folder went away", listOf(FileObserver.DELETE_SELF), first)
            val later = WorkspaceDirectoryEvents.subscribe(folder) { event, _ -> second += event }!!
            val renewed = registrations().single { it !in before }
            assertNotSame(ended, renewed)
            kept.close(); kept.close()
            assertSame("Closing the old consumer leaves the new watch alone", renewed, registrations().single { it !in before })
            renewed.onEvent(FileObserver.CREATE, "file")
            assertEquals(listOf(FileObserver.CREATE), second)
            assertEquals(1, first.size)
            later.close()
            assertTrue(registrations().none { it !in before })
        } finally { File(folder.path).deleteRecursively() }
    }

    @Test fun consumersOfOneFolderShareTheRegistrationUntilTheLastCloses() {
        val folder = Files.createTempDirectory("droide-directory-events-").toFile()
        val before = registrations().toSet()
        try {
            val one = WorkspaceDirectoryEvents.subscribe(folder) { _, _ -> }!!
            val shared = registrations().single { it !in before }
            val two = WorkspaceDirectoryEvents.subscribe(folder) { _, _ -> }!!
            one.close(); one.close()
            assertSame(shared, registrations().single { it !in before })
            two.close()
            assertTrue(registrations().none { it !in before })
        } finally { folder.deleteRecursively() }
    }
}
