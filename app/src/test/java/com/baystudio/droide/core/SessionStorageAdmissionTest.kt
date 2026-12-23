package com.baystudio.droide.core

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Storage folders are admitted once per save and per open, however long the conversation is. */
class SessionStorageAdmissionTest {
    private class CountedFile(path: String) : File(path) {
        var resolved = 0
        override fun getCanonicalFile(): File { resolved++; return super.getCanonicalFile() }
    }

    private fun fixture(body: suspend (File) -> Unit) = runBlocking {
        val base = Files.createTempDirectory("session-admission-").toRealPath().toFile()
        try { body(base) } finally { PathSecurity.deleteTreeNoFollow(base) }
    }

    private fun answer(sessions: SessionManager, session: String, index: Int): AgentMessage {
        val value = sessions.publicContentArchive(session).begin("run", "item$index").use {
            it.append("Answer $index"); it.finishAfterProviderCompletion()
        }
        return AgentMessage("assistant", value.preview, publicContent = value.reference)
    }

    @Test fun longConversationResolvesTheWorkspaceNoMoreOftenThanAShortOne() = fixture { base ->
        val workspace = CountedFile(File(base, "projects/app").apply { mkdirs() }.path)
        val sessions = SessionManager(workspace)
        fun counted(block: suspend () -> Unit): Int { workspace.resolved = 0; runBlocking { block() }; return workspace.resolved }
        fun cost(count: Int): List<Int> {
            val session = runBlocking { sessions.create("chat $count") }
            val messages = (0 until count).map { if (it % 5 == 0) answer(sessions, session.id, it) else AgentMessage("user", "Question $it") }
            val state = session.copy(messages = messages)
            val first = counted { sessions.save(state) }
            val again = counted { sessions.save(state.copy(title = "renamed")) }
            val open = counted { assertEquals(messages.map { it.content }, requireNotNull(sessions.get(session.id)).messages.map { it.content }) }
            return listOf(first, again, open)
        }
        val short = cost(10)
        assertTrue("The counter must observe the storage checks: $short", short.all { it > 0 })
        assertEquals(short, cost(200))
    }

    @Test fun everySaveChecksTheRecordFolderAgain() = fixture { base ->
        val folder = File(base, "registry"); val registry = AgentPublicContentRegistry(folder)
        val sessions = SessionManager(File(base, "projects/app").apply { mkdirs() })
        val messages = List(3) { answer(sessions, "s", it) }
        val stored = registry.publish("s", messages)
        assertEquals(messages.map { it.publicContent }, registry.restore("s", stored.map { it.copy(publicContent = null) }).map { it.publicContent })

        val moved = File(base, "moved"); assertTrue(folder.renameTo(moved))
        Files.createSymbolicLink(folder.toPath(), moved.toPath())
        assertThrows(IllegalArgumentException::class.java) { registry.publish("s", messages) }
        assertThrows(IllegalArgumentException::class.java) { registry.restore("s", stored.map { it.copy(publicContent = null) }) }
    }

    @Test fun everyRecordInAnAcceptedFolderIsStillCheckedByItself() = fixture { base ->
        val folder = File(base, "registry"); val registry = AgentPublicContentRegistry(folder)
        val sessions = SessionManager(File(base, "projects/app").apply { mkdirs() })
        val messages = List(3) { answer(sessions, "s", it) }
        val stored = registry.publish("s", messages)
        val record = File(folder, "${stored.last().publicContentId}.json"); val outside = File(base, "outside.json")
        assertTrue(record.renameTo(outside)); Files.createSymbolicLink(record.toPath(), outside.toPath())
        assertThrows(IllegalArgumentException::class.java) { registry.publish("s", messages) }
        assertThrows(IllegalArgumentException::class.java) { registry.restore("s", stored.map { it.copy(publicContent = null) }) }
        assertThrows(IllegalArgumentException::class.java) {
            registry.restore("s", listOf(stored.first().copy(publicContent = null), stored[1].copy(publicContent = null, content = "forged")))
        }
    }

    @Test fun conversationsBeyondTheOldAdmissionLimitAreNotVerifiedAgainOnEverySave() {
        val cache = AgentPublicContentAdmissionCache(); var verified = 0
        val messages = (1..AgentService.MAX_UI_MESSAGES).map {
            val handle = "orc1.00000000-0000-0000-0000-%012d.".format(it) + "a".repeat(43)
            AgentMessage("assistant", "answer $it", publicContent = AgentPublicContentRef(opaqueHandle = handle, runId = "run",
                itemId = "item$it", bytes = 7, utf16Chars = 7, sha256 = "a".repeat(64), complete = true))
        }
        repeat(3) { cache.verify("s", messages, {}) { verified++ } }
        assertEquals(messages.size, verified)
    }
}
