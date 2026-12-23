package com.baystudio.droide.core

import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

/** Saving reads each stored history entry once; opening and sending still read all of them. */
class TypedChatAdmissionTest {
    private val target = TypedChatTarget("openai", "model", "endpoint-sha256:" + "a".repeat(64))

    private inner class Fixture(val base: File) {
        val sessions = SessionManager(File(base, "projects/app").apply { mkdirs() })
        val resources = sessions.typedChatResources()
        var opened = 0
        init { sessions.typedChatResourcesFactory = { check -> opened++; AgentTypedChatStores.forWorkspace(File(base, "projects/app"), check) } }
        fun manifest(id: String) = File(base, "projects/app/.droide/sessions/$id.json").readBytes()

        /** One assistant answer with a tool call and its result. */
        fun step(session: String, index: Int): List<TypedChatEntry> {
            val owner = OwnedResponseContentStore.Owner(session, "run$index", "response$index")
            val result = OwnedChatStreamAccumulator(resources.owned.authorize(owner),
                { resources.owned.authorize(owner.copy(callId = it)) }, target.runtime()).use { stream ->
                stream.accept(buildJsonObject { put("choices", buildJsonArray { add(buildJsonObject {
                    put("delta", buildJsonObject {
                        put("reasoning_content", "thinking $index ".repeat(400))
                        put("tool_calls", buildJsonArray { add(buildJsonObject {
                            put("index", 0); put("id", "call$index")
                            put("function", buildJsonObject { put("name", "read_file"); put("arguments", "{}") })
                        }) })
                    }); put("finish_reason", "tool_calls")
                }) }) }.toString())
                stream.accept("[DONE]")
                stream.finishAtTransportEnd(OwnedChatStreamAccumulator.TransportEnd.DONE_MARKER)
            }
            return listOf(TypedChatEntry.OwnedAssistant(resources.nativeAssistants.recordAccepted(result, owner), owner.runId, owner.callId, listOf("call$index")),
                TypedChatEntry.Legacy(buildJsonObject { put("role", "tool"); put("tool_call_id", "call$index"); put("content", "result $index") }))
        }
        fun checkpoint(entries: List<TypedChatEntry>) = TypedChatCheckpoint(target = target, live = entries, exact = entries)
        fun save(session: DroideSession, checkpoint: TypedChatCheckpoint) = runBlocking { sessions.save(session.copy(typedChat = checkpoint)) }
        fun blobs() = base.walkTopDown().filter { it.isFile && it.extension == "blob" }.toSet()
        fun damage(blob: File) = RandomAccessFile(blob, "rw").use { val first = it.read(); it.seek(0); it.write(first xor 1) }
        fun refused(block: () -> Unit) = assertNotNull(runCatching(block).exceptionOrNull())
    }

    private fun fixture(body: Fixture.() -> Unit) {
        val base = Files.createTempDirectory("typed-admission-").toRealPath().toFile()
        try { Fixture(base).body() } finally { PathSecurity.deleteTreeNoFollow(base) }
    }

    @Test fun repeatedSavesReadOnlyNewHistory() = fixture {
        val session = runBlocking { sessions.create("steps") }
        val first = (0 until 4).flatMap { step(session.id, it) }; val old = blobs()
        save(session, checkpoint(first)); assertEquals(1, opened)
        repeat(3) { save(session.copy(title = "title $it"), checkpoint(first)) }
        assertEquals("Unchanged history is not read again", 1, opened)

        old.forEach(::damage)
        val next = checkpoint(first + step(session.id, 4))
        save(session, next); assertEquals("Only the added answer is read", 2, opened)
        refused { runBlocking { sessions.get(session.id) } }
        refused { resources.history.validateCompleteRequest(next, session.id, target.runtime()) }
        refused { runBlocking { SessionManager(File(base, "projects/app")).save(session.copy(typedChat = next)) } }
    }

    @Test fun openingAndSendingReadEachAnswerOnlyOnce() = fixture {
        val session = runBlocking { sessions.create("reads") }
        val history = checkpoint((0 until 3).flatMap { step(session.id, it) })
        fun checks(block: (TypedChatHistory) -> Unit): Int {
            var count = 0
            block(AgentTypedChatStores.forWorkspace(File(base, "projects/app")) { count++ }.history)
            return count
        }
        val once = checks { it.verify(history, session.id) }
        assertTrue("The counter must observe content reads: $once", once > 3)
        assertEquals(once, checks { assertEquals(6, it.live(history, session.id, target.runtime()).size) })
        assertEquals(once, checks { assertEquals(history, it.reconcileSettledSources(history, session.id)) })
        blobs().forEach(::damage)
        refused { resources.history.live(history, session.id, target.runtime()) }
        refused { resources.history.reconcileSettledSources(history, session.id) }
    }

    @Test fun damagedNewAnswerIsNeverSavedOverGoodHistory() = fixture {
        val session = runBlocking { sessions.create("damage") }
        val good = step(session.id, 0); save(session, checkpoint(good))
        val before = manifest(session.id); val known = blobs()
        val bad = step(session.id, 1); (blobs() - known).forEach(::damage)
        repeat(2) { refused { save(session, checkpoint(good + bad)) } }
        assertArrayEquals(before, manifest(session.id))
        save(session, checkpoint(good))
    }

    @Test fun admissionBelongsToOneConversationProviderAndExactEntry() = fixture {
        val session = runBlocking { sessions.create("owner") }; val other = runBlocking { sessions.create("other") }
        val entries = step(session.id, 0); save(session, checkpoint(entries))
        val entry = entries.first() as TypedChatEntry.OwnedAssistant
        refused { save(other, checkpoint(entries)) }
        refused { save(session, checkpoint(entries).copy(target = target.copy(modelId = "another"))) }
        refused { save(session, checkpoint(listOf(entry.copy(callIds = listOf("forged"))))) }
        refused { save(session, checkpoint(listOf(entry.copy(runId = "forged")))) }
        refused { save(session, TypedChatCheckpoint(target = target, live = entries, exact = entries.drop(1))) }
        save(session, checkpoint(entries))
    }

    @Test fun deletingAConversationForgetsWhatWasAdmitted() = fixture {
        val session = runBlocking { sessions.create("kept") }; val gone = runBlocking { sessions.create("gone") }
        val entries = step(session.id, 0); save(session, checkpoint(entries)); val before = opened
        runBlocking { sessions.delete(gone.id) }
        save(session, checkpoint(entries)); assertEquals(before + 1, opened)
    }
}
