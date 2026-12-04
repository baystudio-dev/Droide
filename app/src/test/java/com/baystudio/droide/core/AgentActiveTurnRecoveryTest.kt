package com.baystudio.droide.core

import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AgentActiveTurnRecoveryTest {
    @Before fun openUserSession() {
        ApplicationWorkAdmission.initialize(org.robolectric.RuntimeEnvironment.getApplication())
        ApplicationWorkAdmission.reopenFromUser()
    }

    @Test(timeout = 30_000) fun unavailableSessionFileStopsAtTheLastDurableBoundary() {
        val root = Files.createTempDirectory("droide-checkpoint-failure-").toFile()
        try {
            withProviderStreamFixture(ProviderWireProtocol.OPENAI_CHAT_COMPLETIONS) { http ->
                val agent = AgentService(FileRepository(root), AgentWorkflowTerminal(), GitManager(root),
                    perms = PermissionEngine(listOf(PermRule("*", "*", PermEffect.ALLOW))), maxSubagentDepth = 0)
                try {
                    val session = runBlocking { agent.sessions.create("Storage failure fixture") }
                    val manifest = root.resolve(".droide/sessions/${session.id}.json")
                    val parked = root.resolve("saved-session.json")
                    fun blockWrites() {
                        check(manifest.renameTo(parked))
                        check(manifest.mkdir())
                    }
                    fun restoreFile() {
                        check(manifest.delete())
                        check(parked.renameTo(manifest))
                    }
                    runBlocking { agent.loadSession(session) }
                    blockWrites()
                    runBlocking { agent.chat("Read notes.txt", http.config, maxTurns = 2) }
                    assertTrue(http.requests.isEmpty())
                    assertNotNull(agent.persistenceError.value)
                    restoreFile()
                    runBlocking { agent.loadSession(checkNotNull(agent.sessions.get(session.id))) }
                    root.resolve("notes.txt").writeText("Original notes")
                    http.response = { _, _, _ ->
                        blockWrites()
                        val delta = """{"tool_calls":[{"index":0,"id":"read-notes","type":"function","function":{"name":"read_file","arguments":"{\"path\":\"notes.txt\"}"}}]}"""
                        http.event("""{"choices":[{"index":0,"delta":$delta,"finish_reason":"tool_calls"}]}""") + "data: [DONE]\n\n"
                    }
                    runBlocking { agent.chat("Read notes.txt", http.config, maxTurns = 3) }
                    assertEquals(1, http.requests.size)
                    assertNotNull(agent.persistenceError.value)
                    assertTrue(agent.messages.value.any { it.content.contains("Tool results could not be saved") })
                    restoreFile()
                    val saved = runBlocking { checkNotNull(agent.sessions.get(session.id)) }
                    assertTrue(saved.turnInProgress)
                    assertEquals(1, saved.messages.count { it.role == "user" && it.content == "Read notes.txt" })
                    assertFalse(saved.apiHistory.any { it.containsKey("tool_call_id") })
                    assertEquals("Original notes", root.resolve("notes.txt").readText())
                } finally { agent.shutdown() }
            }
        } finally { PathSecurity.deleteTreeNoFollow(root) }
    }

    @Test(timeout = 45_000) fun diskCheckpointsBoundEffectsAndRestoreWithoutReplayingTools() {
        val root = Files.createTempDirectory("droide-active-turn-").toFile()
        try {
            withProviderStreamFixture(ProviderWireProtocol.OPENAI_CHAT_COMPLETIONS) { http ->
                val disk = SessionManager(root)
                val session = runBlocking { disk.create("Recovery fixture") }
                fun readDisk() = runBlocking { checkNotNull(disk.get(session.id)) }
                val prompt = "Write first.txt and second.txt."
                val followUp = "Review the saved changes."
                lateinit var beforeTools: DroideSession
                lateinit var betweenWrites: DroideSession
                lateinit var afterTools: DroideSession
                val sessionWrites = AtomicInteger()
                var writesAtFirstRequest = -1
                var writesAtSecondRequest = -1
                val writes = mutableListOf<String>()
                val files = FileRepository(root, beforeMutation = { mutation ->
                    if (mutation is FileRepository.Mutation.Write) {
                        if (mutation.path == "second.txt") {
                            check(root.resolve("first.txt").readText() == "first")
                            betweenWrites = readDisk()
                        }
                        writes.add(mutation.path)
                    }
                })
                fun service() = AgentService(files, AgentWorkflowTerminal(), GitManager(root),
                    perms = PermissionEngine(listOf(PermRule("*", "*", PermEffect.ALLOW))), maxSubagentDepth = 0)
                val done = http.event("""{"choices":[{"index":0,"delta":{"content":"Checked."},"finish_reason":"stop"}]}""") + "data: [DONE]\n\n"
                http.response = { _, request, _ ->
                    val last = request.getValue("messages").jsonArray.last().jsonObject
                    when {
                        last["role"] == JsonPrimitive("tool") -> {
                            writesAtSecondRequest = sessionWrites.get()
                            afterTools = readDisk()
                            done
                        }
                        last["content"]?.jsonPrimitive?.content?.startsWith(prompt) == true -> {
                            writesAtFirstRequest = sessionWrites.get()
                            beforeTools = readDisk()
                            val calls = buildJsonArray {
                                listOf("first", "second").forEachIndexed { index, name -> add(buildJsonObject {
                                    put("index", index); put("id", name); put("type", "function")
                                    put("function", buildJsonObject {
                                        put("name", "write_file")
                                        put("arguments", buildJsonObject { put("path", "$name.txt"); put("content", name) }.toString())
                                    })
                                }) }
                            }
                            http.event("""{"choices":[{"index":0,"delta":{"tool_calls":$calls},"finish_reason":"tool_calls"}]}""") + "data: [DONE]\n\n"
                        }
                        else -> done
                    }
                }
                val first = service()
                first.sessions.textEditIoProbe = { event, _ -> if (event == TextEditIo.SESSION_WRITE) sessionWrites.incrementAndGet() }
                try {
                    runBlocking { first.loadSession(session); first.chat(prompt, http.config, maxTurns = 3) }
                    assertNull(first.persistenceError.value)
                } finally { first.shutdown() }

                for (saved in listOf(beforeTools, betweenWrites, afterTools)) {
                    assertTrue(saved.turnInProgress)
                    assertEquals(1, saved.messages.count { it.role == "user" && it.content == prompt })
                    assertEquals(1, saved.apiHistory.count { it["content"] == JsonPrimitive(prompt) })
                    AgentHistory.requireCompleteGroups(saved.apiHistory)
                }
                assertFalse(betweenWrites.apiHistory.any { it.containsKey("tool_calls") || it.containsKey("tool_call_id") })
                assertEquals("One session write covers both tool results", 1, writesAtSecondRequest - writesAtFirstRequest)
                assertEquals(listOf("first", "second"), afterTools.apiHistory.mapNotNull { it["tool_call_id"]?.jsonPrimitive?.content })
                assertEquals(2, afterTools.messages.count { it.content.startsWith("TOOL|write_file|") })
                assertFalse(readDisk().turnInProgress)
                val resumed = service()
                try {
                    for (snapshot in listOf(betweenWrites, afterTools, afterTools)) {
                        runBlocking { resumed.loadSession(snapshot, requireIdle = true) }
                        assertEquals(1, resumed.messages.value.count { it.streamPart?.title == "Agent turn interrupted" })
                        assertFalse(resumed.busy.value)
                        assertEquals(2, http.conversationRequests.size)
                    }
                    runBlocking { resumed.chat(followUp, http.config, maxTurns = 2) }
                    val messages = http.conversationRequests.last().getValue("messages").jsonArray
                    assertTrue(messages.first().jsonObject.getValue("content").jsonPrimitive.content.contains("[Session recovery]"))
                    assertEquals(listOf("first", "second"), messages.mapNotNull { it.jsonObject["tool_call_id"]?.jsonPrimitive?.content })
                    val settled = readDisk()
                    assertFalse(settled.turnInProgress)
                    runBlocking { resumed.loadSession(settled); resumed.chat("How many files were reviewed?", http.config, maxTurns = 2) }
                    assertFalse(http.conversationRequests.last().getValue("messages").jsonArray.first()
                        .jsonObject.getValue("content").jsonPrimitive.content.contains("[Session recovery]"))
                    assertEquals(listOf("first.txt", "second.txt"), writes)
                    assertEquals("second", root.resolve("second.txt").readText())
                } finally { resumed.shutdown() }
            }
        } finally { PathSecurity.deleteTreeNoFollow(root) }
    }
}
