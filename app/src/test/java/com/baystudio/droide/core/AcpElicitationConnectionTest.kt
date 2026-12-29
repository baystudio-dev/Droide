package com.baystudio.droide.core

import java.io.*
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

/** Real ACP reader and writer against an in-memory agent; no CLI runs. */
class AcpElicitationConnectionTest {
    private class Peer(val root: File) {
        private val alive = AtomicBoolean(true)
        private val output = PipedOutputStream()
        private val input = PipedInputStream(output, 16_384)
        private val captured = ByteArrayOutputStream()
        val sent = Channel<JsonObject>(32)
        val process = object : HostedStdioProcess {
            override val stdin = object : OutputStream() {
                @Synchronized override fun write(value: Int) { captured.write(value) }
                @Synchronized override fun write(bytes: ByteArray, offset: Int, length: Int) { captured.write(bytes, offset, length) }
                @Synchronized override fun flush() {
                    val text = captured.toString("UTF-8"); captured.reset()
                    text.lineSequence().filter(String::isNotBlank).forEach { sent.trySend(Json.parseToJsonElement(it).jsonObject) }
                }
            }
            override val stdout = input
            override val stderr = ByteArrayInputStream(byteArrayOf())
            override val isAlive get() = alive.get()
            override val exitCode get() = if (alive.get()) null else 0
            override suspend fun awaitExit() = 0
            override fun close() { if (alive.compareAndSet(true, false)) { runCatching { output.close() }; runCatching { input.close() } } }
        }
        val mapper = WorkspacePathMapper(root, root.canonicalPath)
        val host = object : StdioProcessHost {
            override val executionScope = ProcessExecutionScope.LOCAL_LINUX_ARM64
            override suspend fun resolveExecutable(command: String): String? = "/fixture/$command"
            override suspend fun pathMapper() = mapper
            override suspend fun start(argv: List<String>, environment: Map<String, String>, resourceLimits: ProcessResourceLimits?) = process
        }
        val io = object : AgentWorkspaceIo {
            override val checksumCommand = "unused"
            override fun requirePath(path: String) = Unit
            override suspend fun refresh() = Unit
            override suspend fun shellBounded(command: String, maxOutputBytes: Int): BridgeShellResult = error("No shell permitted")
            override suspend fun pull(path: String, output: File) = error("No transfer permitted")
            override suspend fun push(input: File, path: String) = error("No transfer permitted")
        }
        fun emit(text: String) { output.write((text.replace("\n", "") + "\n").toByteArray()); output.flush() }
        suspend fun next(match: (JsonObject) -> Boolean): JsonObject = withTimeout(5_000) { while (true) { val value = sent.receive(); if (match(value)) return@withTimeout value }; error("") }
        suspend fun reply(id: String) = next { (it["id"] as? JsonPrimitive)?.contentOrNull == id && "method" !in it }
    }

    private fun question(id: String, scope: String = "\"sessionId\":\"s\"", mode: String = "form") =
        """{"jsonrpc":"2.0","id":"$id","method":"elicitation/create","params":{$scope,"mode":"$mode","message":"Which port?",
        "requestedSchema":{"type":"object","properties":{"port":{"type":"integer"}}}}}"""

    private fun fixture(elicits: Boolean = true, block: suspend CoroutineScope.(Peer, AcpNdjsonConnection, ExternalAgentQuestions) -> Unit) = runBlocking {
        val root = Files.createTempDirectory("acp-elicitation-").toFile()
        val owner = SupervisorJob()
        val peer = Peer(root); val questions = ExternalAgentQuestions()
        val rpc = AcpNdjsonConnection(peer.process, FileRepository(root), peer.mapper, peer.host, ApprovalManager(), PermissionEngine(),
            CoroutineScope(owner + Dispatchers.IO), peer.io, elicit = if (elicits) { message, fields -> questions.ask("claude", message, fields) } else null)
        rpc.bindSession("s", "owner"); rpc.beginTurn(WorkspaceAgentMode.EDIT)
        try { withTimeout(10_000) { block(peer, rpc, questions) } }
        finally { rpc.close(); withContext(NonCancellable) { withTimeout(5_000) { owner.cancelAndJoin() } }; root.deleteRecursively() }
    }

    private suspend fun ExternalAgentQuestions.shown(count: Int = 1) = withTimeout(5_000) { while (pending.value.size != count) delay(2); pending.value }

    @Test fun answersDeclinesAndCancelsReachTheAgent() = fixture { peer, _, questions ->
        val replies = listOf(ExternalAgentQuestions.Reply.Accept(buildJsonObject { put("port", 8090) }) to """{"action":"accept","content":{"port":8090}}""",
            ExternalAgentQuestions.Reply.Decline to """{"action":"decline"}""", ExternalAgentQuestions.Reply.Cancel to """{"action":"cancel"}""")
        for ((index, case) in replies.withIndex()) {
            peer.emit(question("q$index"))
            val shown = questions.shown().single()
            assertEquals("Which port?", shown.message); assertEquals("claude", shown.agentId)
            assertTrue(questions.reply(shown.id, case.first))
            assertEquals(case.second, peer.reply("q$index")["result"].toString())
            questions.shown(0)
        }
    }

    @Test fun stopClosesTheQuestionAndAnswersCancel() = fixture { peer, rpc, questions ->
        peer.emit(question("q"))
        questions.shown()
        rpc.cancelTurn("s")
        assertEquals("""{"action":"cancel"}""", peer.reply("q")["result"].toString())
        peer.next { it["method"]?.jsonPrimitive?.content == "session/cancel" }
        questions.shown(0)
        assertFalse(rpc.hasPendingClientCalls)
    }

    @Test fun withdrawnQuestionLeavesTheScreenWithoutTouchingTheOther() = fixture { peer, _, questions ->
        peer.emit(question("a")); questions.shown(1); peer.emit(question("b")); questions.shown(2)
        peer.emit("""{"jsonrpc":"2.0","method":"$/cancel_request","params":{"requestId":"a"}}""")
        assertEquals("""{"action":"cancel"}""", peer.reply("a")["result"].toString())
        val left = questions.shown(1).single()
        questions.reply(left.id, ExternalAgentQuestions.Reply.Decline)
        assertEquals("""{"action":"decline"}""", peer.reply("b")["result"].toString())
        peer.emit("""{"jsonrpc":"2.0","method":"$/cancel_request","params":{"requestId":"unknown"}}""")
        peer.emit(question("c")); questions.shown(1)
    }

    @Test fun questionOutlivesTheTurnThatAskedIt() = fixture { peer, rpc, questions ->
        peer.emit(question("q"))
        val shown = questions.shown().single()
        rpc.endTurn(); rpc.beginTurn(WorkspaceAgentMode.EDIT)
        assertTrue(questions.reply(shown.id, ExternalAgentQuestions.Reply.Accept(buildJsonObject { put("port", 1) })))
        assertEquals("accept", peer.reply("q")["result"]!!.jsonObject["action"]!!.jsonPrimitive.content)
    }

    @Test fun foreignScopesAndUnsupportedModesAreRefused() = fixture { peer, rpc, questions ->
        fun code(value: JsonObject) = value["error"]!!.jsonObject["code"]!!.jsonPrimitive.int
        peer.emit(question("a", scope = "\"sessionId\":\"other\"")); assertEquals(-32603, code(peer.reply("a")))
        peer.emit(question("b", mode = "url")); assertEquals(-32602, code(peer.reply("b")))
        peer.emit(question("c", scope = "\"requestId\":999")); assertEquals(-32602, code(peer.reply("c")))
        assertTrue(questions.pending.value.isEmpty())
        val call = async { rpc.request("fixture/wait", JsonObject(emptyMap()), 5_000) }
        val id = peer.next { it["method"]?.jsonPrimitive?.content == "fixture/wait" }["id"]!!.jsonPrimitive.content
        peer.emit(question("d", scope = "\"requestId\":$id"))
        questions.reply(questions.shown().single().id, ExternalAgentQuestions.Reply.Decline)
        assertEquals("""{"action":"decline"}""", peer.reply("d")["result"].toString())
        peer.emit("""{"jsonrpc":"2.0","id":$id,"result":{}}"""); call.await()
    }

    @Test fun connectionWithoutAScreenRefusesInsteadOfWaitingForever() = fixture(elicits = false) { peer, _, _ ->
        peer.emit(question("q"))
        assertEquals(-32602, peer.reply("q")["error"]!!.jsonObject["code"]!!.jsonPrimitive.int)
    }

    @Test fun formQuestionsAreAdvertisedOnlyWithAScreenForThem() = runBlocking {
        val root = Files.createTempDirectory("acp-elicitation-start-").toFile()
        for (questions in listOf(ExternalAgentQuestions(), null)) {
            val peer = Peer(root); val owner = SupervisorJob(); val scope = CoroutineScope(owner + Dispatchers.IO)
            val start = scope.async { runCatching { WorkspaceAgentSessionBootstrap.start(WorkspaceAgentPluginCatalog.entries.first(), root, FileRepository(root),
                peer.host, ApprovalManager(), PermissionEngine(), scope, null, {}, peer.io, questions = questions) } }
            val capabilities = peer.next { it["method"]?.jsonPrimitive?.content == "initialize" }["params"]!!.jsonObject["clientCapabilities"]!!.jsonObject
            assertEquals(if (questions == null) null else "{\"form\":{}}", capabilities["elicitation"]?.toString())
            assertEquals("true", capabilities["terminal"].toString())
            peer.process.close(); start.cancel(); withTimeout(5_000) { owner.cancelAndJoin() }
        }
        root.deleteRecursively(); Unit
    }
}
