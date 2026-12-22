package com.baystudio.droide.core

import com.baystudio.droide.ui.EditorWorkspaceDocumentAuthority
import com.baystudio.droide.ui.EditorWorkspaceState
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Open documents and agents follow files that another program changed. */
class OpenDocumentFreshnessTest {
    private class Fixture : AutoCloseable {
        val root: File = Files.createTempDirectory("open-document-").toFile()
        val files = FileRepository(root)
        val state = EditorWorkspaceState()
        var invalidations = 0
        val bridge = WorkspaceDocumentAuthorityBridge { invalidations++ }
        private val binding = bridge.bind(EditorWorkspaceDocumentAuthority(state, Dispatchers.Unconfined, files))
        val revision get() = bridge.persistedRevision.value
        suspend fun open(path: String, text: String) = root.resolve(path).writeText(text).let {
            state.document(path).also { document -> document.ensureLoaded(files) }
        }
        override fun close() { binding.close(); PathSecurity.deleteTreeNoFollow(root) }
    }

    @Test fun lookingAtUnchangedDocumentsNeverReportsAWorkspaceChange() = runBlocking {
        Fixture().use { f ->
            f.open("a.kt", "a"); f.open("b.kt", "b")
            repeat(20) { f.bridge.observeDocument(if (it % 2 == 0) "a.kt" else "b.kt") }
            assertEquals(0L, f.revision)
            assertEquals(0, f.invalidations)
        }
    }

    @Test fun aRealOutsideChangeOrDeletionIsReportedExactlyOnce() = runBlocking {
        Fixture().use { f ->
            val document = f.open("a.kt", "before"); f.open("gone.kt", "gone")
            f.root.resolve("a.kt").writeText("terminal")
            repeat(3) { f.bridge.observeDocument("a.kt") }
            assertEquals("terminal", document.content)
            assertEquals(1L to 1, f.revision to f.invalidations)
            assertTrue(f.root.resolve("gone.kt").delete())
            repeat(3) { f.bridge.observeDocument("gone.kt") }
            assertNull(f.state.peek("gone.kt"))
            assertEquals(2L to 2, f.revision to f.invalidations)
        }
    }

    @Test fun aConflictKeepsBothVersionsAndRepeatedChecksStaySilent() = runBlocking {
        Fixture().use { f ->
            val document = f.open("a.kt", "before"); document.capture("typing")
            f.root.resolve("a.kt").writeText("terminal")
            repeat(3) {
                val failure = runCatching { f.bridge.observeDocument("a.kt") }.exceptionOrNull()
                assertTrue(failure.toString(), failure is WorkspaceDocumentConflictException)
            }
            assertEquals("typing", document.content); assertTrue(document.dirty)
            assertEquals("terminal", f.root.resolve("a.kt").readText())
            assertEquals(0L to 0, f.revision to f.invalidations)
        }
    }

    @Test fun agentReadsAndEditsTheCurrentFileBehindACleanTab() = runBlocking {
        Fixture().use { f ->
            f.open("a.kt", "val version = 1")
            f.root.resolve("a.kt").writeText("val version = 2 // terminal")
            assertTrue(AgentWorkspaceReader(f.files, f.bridge).read("a.kt").contains("version = 2 // terminal"))
            f.root.resolve("a.kt").writeText("val version = 3")
            val mutation = AgentWorkspaceMutation(f.files, f.bridge)
            val target = mutation.inspect("a.kt") as AgentWorkspaceMutation.Target.Live
            assertEquals("val version = 3", target.content)
            assertTrue(mutation.replaceLive(target, target.snapshot.version, "val version = 4", "edit") is WorkspaceDocumentMutationResult.Applied)
            val report = f.bridge.saveDocuments(listOf(WorkspaceDocumentSaveRequest("a.kt", requireNotNull(f.bridge.snapshot("a.kt")).version)))
            assertEquals(report.toString(), "val version = 4", f.root.resolve("a.kt").readText())
        }
    }

    @Test fun unsavedTextWinsOverAnOutsideChangeForAgents() = runBlocking {
        Fixture().use { f ->
            val document = f.open("a.kt", "before"); document.capture("user is typing")
            f.root.resolve("a.kt").writeText("terminal")
            assertTrue(AgentWorkspaceReader(f.files, f.bridge).read("a.kt").contains("user is typing"))
            assertEquals("user is typing", (AgentWorkspaceMutation(f.files, f.bridge).inspect("a.kt") as AgentWorkspaceMutation.Target.Live).content)
            assertEquals("user is typing", document.content)
            assertEquals("terminal", f.root.resolve("a.kt").readText())
        }
    }

    @Test fun aPatchIsReviewedAgainstTheCurrentFile() = runBlocking {
        Fixture().use { f ->
            f.open("a.kt", "one\ntwo\n")
            f.root.resolve("a.kt").writeText("one\ntwo\nthree\n")
            val ops = PatchTool.parse("*** Begin Patch\n*** Update File: a.kt\n@@\n two\n-three\n+THREE\n*** End Patch")
            val review = PatchTool.reviewWorkspaceSnapshot(ops, f.files, f.bridge)
            assertEquals("one\ntwo\nthree\n", review.before["a.kt"])
        }
    }
}
