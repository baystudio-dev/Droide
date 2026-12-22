package com.baystudio.droide.core

import com.baystudio.droide.ui.WorkspaceVisibilityReconciler
import com.baystudio.droide.ui.WorkspaceVisibilityReconciler.Visibility
import java.io.*
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

/** Production manager and transport with an authored in-memory peer; counts every workspace check. */
class LspDiskNotificationTest {
    @Test(timeout=20000) fun terminalChangesReachTheRunningServerWithoutARestart() = runBlocking<Unit> {
        Fixture().use { f ->
            f.start("main.py")
            f.file("pkg/b.py"); f.file("notes.bin"); f.command()
            assertEquals(listOf("file:///workspace/pkg/b.py" to 1), f.host.peers.single().changes())
            f.file("pkg/b.py", "changed"); f.command()
            File(f.root, "pkg/b.py").delete(); f.command()
            assertEquals(listOf(1, 2, 3), f.host.peers.single().changes().map { it.second })
            f.command()
            assertEquals("An unchanged project sends nothing", 3, f.host.peers.single().changes().size)
            assertTrue(f.host.peers.single().isAlive)
            assertEquals(5, f.manager.disk.scans)
        }
    }

    @Test(timeout=20000) fun ownWritesAreAnnouncedExactlyAndNeverScanned() = runBlocking<Unit> {
        Fixture().use { f ->
            f.start("main.py")
            val bridge = f.bridge()
            val files = FileRepository(f.root, onMutation = { bridge.persistedMutation(it) })
            files.writeText("new.py", "x = 1"); files.writeText("notes.txt", "text"); files.writeText("new.py", "x = 2")
            awaitUntil { f.host.peers.single().changes().size == 2 }
            assertTrue(files.move("new.py", "renamed.py"))
            awaitUntil { f.host.peers.single().changes().size == 4 }
            assertEquals(setOf("file:///workspace/new.py" to 3, "file:///workspace/renamed.py" to 1), f.host.peers.single().changes().drop(2).toSet())
            assertEquals("Only the baseline was read", 1, f.manager.disk.scans)
            f.command()
            assertEquals("Known writes are not repeated", 4, f.host.peers.single().changes().size)
        }
    }

    @Test(timeout=20000) fun withoutALiveServerNoEventEverScans() = runBlocking<Unit> {
        Fixture().use { f ->
            val bridge = f.bridge()
            f.file("main.py"); f.manager.didOpen("readme.txt", "text")
            repeat(20) {
                f.manager.checkWorkspaceFiles(); bridge.reconcileExternalCommand()
                bridge.persistedMutation(FileRepository.Mutation.Write("main.py")); f.manager.checkWorkspaceFiles(reported = true)
            }
            delay(700)
            assertEquals(0, f.manager.disk.scans)
            f.start("main.py")
            assertEquals(1, f.manager.disk.scans)
        }
    }

    @Test(timeout=20000) fun tabsFocusAndIdleTimeNeverScan() = runBlocking<Unit> {
        Fixture().use { f ->
            f.start("main.py"); f.file("other.py"); f.command()
            val scans = f.manager.disk.scans
            val bridge = f.bridge()
            var returns = 0
            val owner = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            val pane = WorkspaceVisibilityReconciler(owner, bridge, {}, {}, { _, failure -> throw failure },
                observe = { bridge.observeDocument(it) }, onReturn = { returns++; f.manager.checkWorkspaceFiles() })
            pane.update(Visibility(true, true, true, "main.py"))
            repeat(50) { n ->
                pane.update(Visibility(true, true, true, if (n % 2 == 0) "other.py" else "main.py", editorFocused = n % 3 == 0))
            }
            delay(1_200)
            assertEquals(0, returns)
            assertEquals(scans, f.manager.disk.scans)
            pane.update(Visibility(true, false, true, "main.py")); pane.update(Visibility(true, true, true, "main.py"))
            assertEquals(1, returns)
            f.manager.disk.awaitPending(5_000)
            assertEquals(scans + 1, f.manager.disk.scans)
            pane.close(); owner.cancel()
        }
    }

    @Test(timeout=20000) fun aBurstOfCommandsAndGitStaysOneCheck() = runBlocking<Unit> {
        Fixture().use { f ->
            f.start("main.py"); f.command()
            val scans = f.manager.disk.scans
            f.file("b.py")
            repeat(100) { f.manager.checkWorkspaceFiles(reported = it % 10 == 0) }
            f.manager.disk.awaitPending(5_000); delay(700)
            assertTrue("${f.manager.disk.scans - scans}", f.manager.disk.scans - scans in 1..2)
            assertEquals(1, f.host.peers.single().changes().size)
        }
    }

    @Test(timeout=20000) fun aServerWithoutChangeNotificationsRestartsOnlyForItsOwnFiles() = runBlocking<Unit> {
        Fixture().use { f ->
            f.start("a.mk")
            f.file("notes.txt"); f.file("tool.py"); f.command()
            assertTrue("Unrelated files keep the server", f.host.peers.single().isAlive)
            f.file("rules/b.mk"); f.command()
            assertFalse(f.host.peers.single().isAlive)
            assertTrue(f.host.peers.single().changes().isEmpty())
            f.manager.completionItems("a.mk", 1, 1)
            assertEquals(2, f.host.peers.size)
            assertEquals(1, f.approvals)
        }
    }

    private class Fixture : AutoCloseable {
        val root = Files.createTempDirectory("droide-notify-").toFile().canonicalFile
        val job = SupervisorJob(); val scope = CoroutineScope(job + Dispatchers.IO)
        val host = Host(root); var approvals = 0
        val manager = ProfessionalLspManager(scope, FileRepository(root), object : LspManager {
            override val diagnostics = MutableStateFlow<Map<String, List<LspDiagnostic>>>(emptyMap())
            override suspend fun diagnose(relPath: String): String = error("No CLI execution")
            override suspend fun lsp(op: String, path: String, line: Int, col: Int): String = error("No CLI execution")
        }, remoteProcessHost = host, approveProjectAnalysis = { _, current -> approvals++; current() })
        fun file(path: String, text: String = path) = File(root, path).apply { parentFile!!.mkdirs(); writeText(text) }
        fun bridge() = WorkspaceDocumentAuthorityBridge({ manager.checkWorkspaceFiles() }) { paths ->
            if (paths == null) manager.checkWorkspaceFiles(reported = true) else manager.workspaceFilesChanged(paths)
        }
        suspend fun start(path: String) {
            file(path); manager.didOpen(path, path)
            if (path.endsWith(".mk")) manager.enableProjectAnalysis(path)
            manager.completionItems(path, 1, 1); manager.disk.awaitPending(5_000)
        }
        suspend fun command() { manager.checkWorkspaceFiles(); manager.disk.awaitPending(5_000) }
        override fun close() { manager.close(); host.peers.forEach { it.close() }; job.cancel(); PathSecurity.deleteTreeNoFollow(root) }
    }

    private class Host(private val root: File) : StdioProcessHost {
        override val executionScope = ProcessExecutionScope.LOCAL_LINUX_ARM64
        val peers = CopyOnWriteArrayList<Peer>()
        override suspend fun resolveExecutable(command: String): String = "/usr/bin/$command"
        override suspend fun pathMapper() = WorkspacePathMapper(root, "/workspace")
        override suspend fun start(argv: List<String>, environment: Map<String, String>, resourceLimits: ProcessResourceLimits?): HostedStdioProcess =
            Peer().also { peers += it }
        override suspend fun startInWorkspace(argv: List<String>, environment: Map<String, String>, workspaceDirectory: String): HostedStdioProcess =
            Peer().also { peers += it }
    }

    private class Peer : HostedStdioProcess {
        private val observed = CopyOnWriteArrayList<JsonObject>()
        private val alive = AtomicBoolean(true)
        private val out = QueuedInput(); private val err = QueuedInput(); private val pending = ByteArrayOutputStream()
        override val stdin = object : OutputStream() {
            @Synchronized override fun write(b: Int) { pending.write(b) }
            @Synchronized override fun write(b: ByteArray, off: Int, len: Int) { pending.write(b, off, len) }
            @Synchronized override fun flush() {
                val message = Json.parseToJsonElement(ContentLengthProtocol.readMessage(ByteArrayInputStream(pending.toByteArray()))!!).jsonObject
                pending.reset(); observed += message
                when (message["method"]?.jsonPrimitive?.content) {
                    "initialize" -> reply(message, Json.parseToJsonElement(
                        """{"capabilities":{"positionEncoding":"utf-16","textDocumentSync":{"openClose":true,"change":1},"completionProvider":{}}}"""))
                    "textDocument/completion" -> reply(message, Json.parseToJsonElement("[{\"label\":\"fixture\"}]"))
                    "shutdown" -> reply(message, JsonNull)
                    "exit" -> close()
                }
            }
        }
        override val stdout: InputStream get() = out
        override val stderr: InputStream get() = err
        override val isAlive get() = alive.get()
        override val exitCode get() = if (isAlive) null else 0
        override suspend fun awaitExit(): Int { while (isAlive) delay(5); return 0 }
        override fun close() { if (alive.compareAndSet(true, false)) { out.close(); err.close() } }
        fun changes() = observed.filter { it["method"] == JsonPrimitive("workspace/didChangeWatchedFiles") }
            .flatMap { it["params"]!!.jsonObject["changes"]!!.jsonArray }
            .map { it.jsonObject["uri"]!!.jsonPrimitive.content to it.jsonObject["type"]!!.jsonPrimitive.int }
        private fun reply(request: JsonObject, result: JsonElement) {
            val bytes = ByteArrayOutputStream()
            ContentLengthProtocol.writeMessage(bytes, buildJsonObject { put("jsonrpc", "2.0"); put("id", request["id"]!!); put("result", result) }.toString())
            out.offer(bytes.toByteArray())
        }
    }

    private class QueuedInput : InputStream() {
        private val bytes = LinkedBlockingQueue<Int>()
        override fun read() = bytes.take()
        override fun read(buffer: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            val first = read(); if (first < 0) return -1
            buffer[off] = first.toByte(); var size = 1
            while (size < len) { val next = bytes.poll() ?: break; if (next < 0) { bytes.offer(-1); break }; buffer[off + size++] = next.toByte() }
            return size
        }
        fun offer(value: ByteArray) { value.forEach { bytes.add(it.toInt() and 255) } }
        override fun close() { bytes.offer(-1) }
    }

    private companion object { suspend fun awaitUntil(check: () -> Boolean) = withTimeout(5_000) { while (!check()) delay(5) } }
}
