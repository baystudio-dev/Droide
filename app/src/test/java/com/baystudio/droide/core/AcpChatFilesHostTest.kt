package com.baystudio.droide.core

import java.io.*
import java.nio.file.Files
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Real host, working copy, synchronization and media store. Only the CLI process is fake. */
class AcpChatFilesHostTest {
    @get:Rule val applicationWork: org.junit.rules.TestRule = ApplicationWorkAdmissionFixture()
    private val png = Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aYd0AAAAASUVORK5CYII=")

    private class Cli {
        private val prompts = Channel<JsonObject>(4)
        private val output = PipedOutputStream()
        private val input = object : ByteArrayOutputStream() {
            override fun flush() {
                val text = toString("UTF-8"); reset()
                text.lineSequence().filter(String::isNotBlank).map { Json.parseToJsonElement(it).jsonObject }.forEach { request ->
                    when (request["method"]?.jsonPrimitive?.content) {
                        "initialize" -> reply(request, buildJsonObject { put("protocolVersion", 1); put("agentCapabilities", buildJsonObject {}) })
                        "session/new", "session/set_mode" -> reply(request, buildJsonObject {
                            put("sessionId", "native")
                            put("modes", buildJsonObject {
                                put("currentModeId", "build")
                                put("availableModes", buildJsonArray { add(buildJsonObject { put("id", "build"); put("name", "build") }) })
                            })
                        })
                        "session/prompt" -> check(prompts.trySend(request).isSuccess)
                    }
                }
            }
        }
        @Volatile private var open = true
        val process = object : HostedStdioProcess {
            override val stdin: OutputStream = input
            override val stdout: InputStream = PipedInputStream(output, 65_536)
            override val stderr: InputStream = ByteArrayInputStream(byteArrayOf())
            override val isAlive get() = open
            override val exitCode get() = if (open) null else 0
            override suspend fun awaitExit() = 0
            override fun close() { open = false; runCatching { output.close() } }
        }
        suspend fun prompt() = withTimeout(5_000) { prompts.receive() }
        fun reply(request: JsonObject, result: JsonObject) = emit(buildJsonObject { put("jsonrpc", "2.0"); put("id", request.getValue("id")); put("result", result) })
        fun finish(request: JsonObject) = reply(request, buildJsonObject { put("stopReason", "end_turn") })
        fun update(kind: String, body: JsonObjectBuilder.() -> Unit) = emit(buildJsonObject {
            put("jsonrpc", "2.0"); put("method", "session/update")
            put("params", buildJsonObject { put("sessionId", "native"); put("update", buildJsonObject { put("sessionUpdate", kind); body() }) })
        })
        @Synchronized private fun emit(value: JsonObject) { output.write((value.toString() + "\n").toByteArray()); output.flush() }
    }

    private class Fixture(val project: File, val copy: File, val cli: Cli, val host: WorkspaceAgentPluginHost, val send: suspend (String) -> String) {
        val events = CopyOnWriteArrayList<WorkspaceAgentEvent>()
        val media get() = events.filterIsInstance<WorkspaceAgentEvent.Media>().map { it.ref }
        suspend fun turn(work: suspend () -> Unit) = coroutineScope {
            val running = async { host.runMediaTurn("opencode", "Make a video", emptyList(), "s-cli", WorkspaceAgentMode.EDIT, "native") { events += it } }
            val request = cli.prompt(); work(); cli.finish(request); running.await()
        }
        suspend fun awaitMedia(count: Int) = withTimeout(5_000) { while (media.size < count) delay(5) }
    }

    private fun fixture(block: suspend Fixture.() -> Unit) = runBlocking {
        ExternalIdeFixture().use { ide ->
            val base = Files.createTempDirectory("acp-chat-files-").toFile()
            val owned = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val local = LocalAgentWorkspaceProcessHost(ide.root, File(base, "cache"), owned, File(base, "copies"))
            val cli = Cli()
            val processes = object : StdioProcessHost {
                override val executionScope = ProcessExecutionScope.LOCAL_LINUX_ARM64
                override suspend fun resolveExecutable(command: String) = "/fixture/$command"
                override suspend fun pathMapper() = local.pathMapper()
                override suspend fun start(argv: List<String>, environment: Map<String, String>, resourceLimits: ProcessResourceLimits?) = cli.process
            }
            val host = WorkspaceAgentPluginHost(ide.root, File(base, "cache"), FileRepository(ide.root), processes, ApprovalManager(),
                PermissionEngine(listOf(PermRule("*", "*", PermEffect.ALLOW))), owned, local.workspaceIo)
            try {
                withTimeout(40_000) {
                    host.prepareSession("opencode", null, {})
                    // On a device the local process host supplies this copy while the CLI starts.
                    val session = browserSession(host).also { it.workingFiles = local.executionWriteFiles() }
                    val token = ExternalIdeToolRegistry.forAcp(ide.binding, session).token
                    Fixture(ide.root, File(local.pathMapper().remoteRoot), cli, host) { path ->
                        ExternalIdeToolRegistry.callResult(ide.binding.workspaceId, token, AcpChatFiles.TOOL, buildJsonObject { put("path", path) }).text
                    }.block()
                }
            } finally {
                host.close(); cli.process.close(); owned.coroutineContext.job.cancelAndJoin(); PathSecurity.deleteTreeNoFollow(base)
            }
        }
    }

    private fun browserSession(host: WorkspaceAgentPluginHost): AcpBrowserSession {
        fun Any.field(name: String): Any = javaClass.getDeclaredField(name).apply { isAccessible = true }.get(this)!!
        return checkNotNull((host.field("sessions") as Map<*, *>)["opencode"]).field("rpc").field("browserSession") as AcpBrowserSession
    }

    private fun JsonObjectBuilder.image(bytes: ByteArray) = put("content", buildJsonArray { add(buildJsonObject {
        put("type", "content")
        put("content", buildJsonObject { put("type", "image"); put("mimeType", "image/png"); put("data", Base64.getEncoder().encodeToString(bytes)) })
    }) })

    @Test fun aLongVideoOfTheCliOpensFromTheChatAfterTheReply() = fixture {
        val bytes = ChatMediaStore.MAX_FILE_BYTES + 4_096
        turn {
            copy.resolve("render").mkdirs()
            RandomAccessFile(copy.resolve("render/film.mp4"), "rw").use { it.setLength(bytes); it.write(byteArrayOf(0, 0, 0, 24)) }
            copy.resolve("render/poster.png").writeBytes(png)
            assertTrue(send("render/film.mp4").contains("\"linked\":true"))
            assertTrue(send("render/poster.png").contains("\"linked\":false"))
            assertFalse(project.resolve("render").exists())
        }
        val (film, poster) = media
        assertEquals(bytes, ChatMediaAccess.file(project, film)!!.length())
        assertArrayEquals(png, ChatMediaAccess.file(project, poster)!!.readBytes())
        assertArrayEquals(png, project.resolve("render/poster.png").readBytes())
        assertEquals("Only the small file uses chat storage", listOf(poster), ChatMediaStore(project).ownerRefs("s-cli"))
        assertTrue(runCatching { send("render/poster.png") }.exceptionOrNull()!!.message!!.contains("active ACP prompt"))
    }

    @Test fun imagesThatToolsProduceAreShownOnce() = fixture {
        turn {
            cli.update("tool_call") { put("toolCallId", "shot"); put("title", "Screenshot"); put("kind", "other"); image(png) }
            cli.update("tool_call_update") { put("toolCallId", "shot"); put("status", "completed"); image(png) }
            cli.update("tool_call") { put("toolCallId", "look"); put("title", "Read"); put("kind", "read") }
            cli.update("tool_call_update") { put("toolCallId", "look"); image(png + 1) }
            cli.update("agent_message_chunk") { put("content", buildJsonObject {
                put("type", "image"); put("mimeType", "image/png"); put("data", Base64.getEncoder().encodeToString(png + 2))
            }) }
            awaitMedia(2)
        }
        assertEquals(listOf(png.size.toLong(), png.size + 1L), media.map { it.bytes })
        assertTrue(events.none { it is WorkspaceAgentEvent.Status && it.message.contains("CLI media") })
    }

    @Test fun manyToolImagesNeverHideTheFileThatTheAgentSends() = fixture {
        turn {
            repeat(30) { index ->
                cli.update("tool_call_update") { put("toolCallId", "shot$index"); image(png + index.toByte()) }
                if (index < AcpTurnMedia.MAX_TOOL_IMAGES) awaitMedia(index + 1)
            }
            copy.resolve("hasil.zip").writeBytes(byteArrayOf(0x50, 0x4b, 3, 4))
            send("hasil.zip")
        }
        assertEquals(AcpTurnMedia.MAX_TOOL_IMAGES + 1, media.size)
        assertEquals("hasil.zip", media.last().name)
    }
}
