package com.baystudio.droide.core

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class AgentOpenFileEditTest {
    private class Fixture(val root: File, val documents: AgentWorkflowDocuments, val context: AgentTools.Ctx) {
        suspend fun call(tool: String, arguments: JsonObjectBuilder.() -> Unit) =
            AgentTools.execute(tool, buildJsonObject { put("path", "a.txt"); arguments() }, context)
    }
    private fun fixture(text: String = "one\ntwo\none\n", body: suspend Fixture.() -> Unit) = runBlocking {
        val root = Files.createTempDirectory("droide-open-edit-").toRealPath().toFile()
        try {
            root.resolve("a.txt").writeText(text)
            val documents = AgentWorkflowDocuments(agentWorkflowSnapshot("a.txt", text))
            Fixture(root, documents, agentWorkflowContext(root, documents = documents)).body()
        } finally { PathSecurity.deleteTreeNoFollow(root) }
    }

    @Test fun anEditNeedsOnlyTheTextItReplacesAndKeepsOtherUnsavedWork() = fixture {
        assertTrue(call("edit_file") { put("search", "two"); put("replace", "2") }.startsWith("OK: 1 replacement"))
        // The user types elsewhere before the next edit.
        documents.current = documents.current.copy(content = documents.current.content + "typed by user\n", changeVersion = documents.current.changeVersion + 1)
        assertTrue(call("edit") { put("search", "2"); put("replace", "II") }.startsWith("OK: 1 replacement"))
        assertEquals("one\nII\none\ntyped by user\n", documents.current.content)
    }

    @Test fun aWholeFileWriteUsesTheVersionThatWasReadAndNeverOverwritesNewerText() = fixture {
        assertTrue("Nothing was read yet", call("write_file") { put("content", "new") }.contains("LIVE_DOCUMENT_VERSION_REQUIRED"))
        call("read_file") {}
        assertTrue(call("write_file") { put("content", "new") }.startsWith("OK"))
        assertTrue("Its own write is known", call("write") { put("content", "newer") }.startsWith("OK"))
        documents.current = documents.current.copy(content = "typed by user", changeVersion = documents.current.changeVersion + 1)
        assertTrue(call("write_file") { put("content", "lost work") }.contains("DOCUMENT_CHANGED"))
        assertEquals("typed by user", documents.current.content)
    }

    @Test fun aVersionReadInAnotherConversationDoesNotCount() {
        val versions = AgentLiveVersions(); val version = WorkspaceDocumentVersion(1, 1, "id")
        versions.record("first", "a.txt", version)
        assertEquals(version, versions.find("first", "a.txt"))
        assertNull(versions.find("second", "a.txt"))
        versions.record("second", "b.txt", version)
        assertNull("A new conversation starts empty", versions.find("first", "a.txt"))
    }

    @Test fun replaceAllChangesEveryPlaceAndAmbiguousEditsNameTheirLines() = fixture {
        val refused = call("edit_file") { put("search", "one"); put("replace", "1") }
        assertTrue(refused, refused.startsWith("ERROR: search must match exactly once in a.txt (found 2, at lines 1, 3)") && refused.contains("replace_all=true"))
        assertEquals("one\ntwo\none\n", documents.current.content)
        assertTrue(call("edit_file") { put("search", "one"); put("replace", "1"); put("replace_all", true) }.startsWith("OK: 2 replacement"))
        assertEquals("1\ntwo\n1\n", documents.current.content)
        assertTrue(call("edit_file") { put("search", "absent"); put("replace", "x"); put("replace_all", true) }.contains("(found 0)"))
    }

    @Test fun replaceAllWorksForAFileThatIsNotOpen() = runBlocking {
        val root = Files.createTempDirectory("droide-closed-edit-").toRealPath().toFile()
        try {
            root.resolve("b.txt").writeText("\$x \$x")
            val result = AgentTools.execute("edit_file", buildJsonObject {
                put("path", "b.txt"); put("search", "\$x"); put("replace", "\$1y"); put("replace_all", true)
            }, agentWorkflowContext(root))
            assertTrue(result, result.startsWith("OK: 2 replacement"))
            assertEquals("Replacement text is literal", "\$1y \$1y", root.resolve("b.txt").readText())
        } finally { PathSecurity.deleteTreeNoFollow(root) }
    }

    @Test fun editsKeepTheLineBreaksOfAWindowsFile() = fixture("one\r\ntwo\r\nthree\r\n") {
        assertTrue(call("edit_file") { put("search", "one\ntwo"); put("replace", "1\n1b\n2") }.startsWith("OK: 1 replacement"))
        assertEquals("1\r\n1b\r\n2\r\nthree\r\n", documents.current.content)
        assertTrue(call("edit_file") { put("search", "three"); put("replace", "3\n4") }.startsWith("OK: 1 replacement"))
        assertEquals("1\r\n1b\r\n2\r\n3\r\n4\r\n", documents.current.content)

        root.resolve("b.txt").writeText("a\r\nb\r\na\r\nb\r\n")
        val edit = AgentTools.execute("edit_file", buildJsonObject {
            put("path", "b.txt"); put("search", "a\nb\n"); put("replace", "c\n"); put("replace_all", true)
        }, context)
        assertTrue(edit, edit.startsWith("OK: 2 replacement"))
        assertEquals("c\r\nc\r\n", root.resolve("b.txt").readText())
    }

    @Test fun lineBreaksAreOnlyAdaptedWhereTheFileUsesThem() {
        fun adapt(content: String, search: String, replace: String) = AgentTextMatches.withLineBreaksOf(content, search, replace)
        assertEquals("a\nb" to "c\nd", adapt("a\nb\n", "a\nb", "c\nd"))
        // A mixed file keeps the break it has at the edited place and nothing else changes.
        assertEquals("a\nb" to "c\nd", adapt("a\nb\nx\r\ny\r\n", "a\nb", "c\nd"))
        assertEquals("x\r\ny" to "c\r\nd", adapt("a\nb\nx\r\ny\r\n", "x\ny", "c\nd"))
        // Changing the line breaks themselves stays possible.
        assertEquals("a\r\n" to "a\n", adapt("a\r\nb\r\n", "a\r\n", "a\n"))
        assertEquals("missing\r\ntext" to "", adapt("a\r\n", "missing\ntext", ""))
    }
}
