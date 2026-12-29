package com.baystudio.droide.core

import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.Base64
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Any chat CLI can put a file in the conversation, through its MCP tool or the terminal command. */
class AcpChatFilesTest {
    @get:Rule val applicationWork: org.junit.rules.TestRule = ApplicationWorkAdmissionFixture()
    private val png = Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aYd0AAAAASUVORK5CYII=")

    private inner class Chat(val ide: ExternalIdeFixture, val copy: File, val session: AcpBrowserSession, val token: String) {
        val shown = mutableListOf<ChatMediaRef>()
        val asked = mutableListOf<String>()
        var retained = 0
        var readable = true
        val store = ChatMediaStore(ide.root)

        fun prompt(mode: WorkspaceAgentMode = WorkspaceAgentMode.EDIT, publish: (ChatMediaRef) -> Unit = { shown += it }) =
            session.begin("native", mode, AcpChatFiles(ide.root, store, "s-cli", mode == WorkspaceAgentMode.EDIT, AcpTurnMedia(),
                { asked += it; readable }, { retained++ }, publish))
        suspend fun send(path: String, linkOnly: Boolean? = null) = ExternalIdeToolRegistry.callResult(ide.binding.workspaceId, token,
            AcpChatFiles.TOOL, buildJsonObject { put("path", path); linkOnly?.let { put("reference_only", it) } }).text
        suspend fun refused(path: String): String = runCatching { send(path) }.exceptionOrNull()!!.message!!
        suspend fun command(directory: File?, vararg arguments: String) =
            DroideCliTool(unusedIdePackages(), ide.binding.workspaceId).executeResult(arguments.toList(), directory)
        fun file(path: String, bytes: ByteArray) = copy.resolve(path).apply { parentFile!!.mkdirs(); writeBytes(bytes) }
        fun large(folder: File, path: String) = folder.resolve(path).apply { parentFile!!.mkdirs() }
            .also { RandomAccessFile(it, "rw").use { file -> file.setLength(ChatMediaStore.MAX_FILE_BYTES + 1) } }
        fun receipt(text: String): JsonObject { assertTrue(text, text.startsWith("FILE_SENT ")); return Json.parseToJsonElement(text.removePrefix("FILE_SENT ")).jsonObject }
    }

    private fun chat(permissions: PermissionEngine = PermissionEngine(listOf(PermRule("*", "*", PermEffect.ALLOW))),
                     body: suspend Chat.() -> Unit) = runBlocking {
        ExternalIdeFixture(permissions, includeSkills = true, includeMedia = true, includeThemes = true).use { ide ->
            val copy = Files.createTempDirectory("cli-copy-").toRealPath().toFile()
            val session = AcpBrowserSession(coroutineContext.job).also { it.workingFiles = FileRepository(copy) }
            try { Chat(ide, copy, session, ExternalIdeToolRegistry.forAcp(ide.binding, session).token).body() }
            finally { session.close(); PathSecurity.deleteTreeNoFollow(copy) }
        }
    }

    @Test fun aNewFileOfTheCliIsCopiedIntoTheConversationBeforeSynchronization() = chat {
        file("hasil/logo.png", png); prompt()
        val receipt = receipt(send("hasil/logo.png"))
        assertEquals(JsonPrimitive(false), receipt["linked"])
        val ref = shown.single()
        assertEquals("logo.png" to "image/png", ref.name to ref.mediaType)
        assertArrayEquals(png, store.file(ref)!!.readBytes())
        assertEquals(listOf(ref), store.ownerRefs("s-cli")); assertEquals(1, retained)
        assertEquals(listOf("hasil/logo.png"), asked)
        assertFalse("The project changes only by synchronization", ide.root.resolve("hasil").exists())
        send(copy.resolve("hasil/logo.png").path)
        assertEquals("An absolute path is the same file", 2, shown.size)
    }

    @Test fun aLongVideoIsLinkedWithoutACopyOrSizeLimit() = chat {
        val film = large(copy, "render/film.mp4"); prompt()
        val receipt = receipt(send("render/film.mp4"))
        assertEquals(JsonPrimitive(true) to JsonPrimitive(film.length()), receipt["linked"] to receipt["bytes"])
        val ref = shown.single()
        assertTrue(ChatProjectFile.isLink(ref)); assertEquals("video/mp4", ref.mediaType); assertEquals(0, retained)
        assertTrue(store.ownerRefs("s-cli").isEmpty())
        assertNull("The card waits for synchronization", ChatMediaAccess.file(ide.root, ref))
        film.copyTo(ide.root.resolve("render/film.mp4"))
        assertEquals(film.length(), ChatMediaAccess.file(ide.root, ref)!!.length())
        file("kecil.txt", "x".toByteArray())
        assertEquals(JsonPrimitive(true), receipt(send("kecil.txt", linkOnly = true))["linked"])
    }

    @Test fun aTurnThatSavesNothingLinksOnlyFilesOfTheProject() = chat {
        large(copy, "baru.mp4"); prompt(WorkspaceAgentMode.PLAN)
        assertTrue(refused("baru.mp4").contains("Edit turn"))
        large(ide.root, "lama.mp4"); send("lama.mp4")
        file("catatan.txt", "isi".toByteArray()); send("catatan.txt")
        assertEquals(listOf("lama.mp4", "catatan.txt"), shown.map { it.name })
    }

    @Test fun refusedFilesNeverReachTheChat() = chat {
        file("ok.txt", "isi".toByteArray()); file("kosong.txt", ByteArray(0)); file(".env", "TOKEN=x".toByteArray())
        Files.createSymbolicLink(copy.resolve("luar").toPath(), File("/etc/passwd").toPath())
        prompt()
        for (path in listOf("tidak-ada.mp4", "kosong.txt", ".env", ".git/config", "../ok.txt", "/etc/passwd", "luar", "")) assertTrue(path, runCatching { send(path) }.isFailure)
        readable = false
        assertTrue(refused("ok.txt").contains("Permission denied"))
        assertTrue(shown.isEmpty() && store.ownerRefs("s-cli").isEmpty())
    }

    @Test fun failedSendsDoNotUseUpTheReply() = chat {
        file("ok.txt", "isi".toByteArray()); prompt()
        repeat(40) { assertTrue(runCatching { send("tidak-ada.txt") }.isFailure) }
        repeat(AcpTurnMedia.MAX_ITEMS) { send("ok.txt") }
        assertTrue(refused("ok.txt").contains("already shows ${AcpTurnMedia.MAX_ITEMS} files"))
        prompt(); send("ok.txt")
        assertEquals(AcpTurnMedia.MAX_ITEMS + 1, shown.size)
    }

    @Test fun aCopyThatCannotBeShownIsRemoved() = chat {
        file("ok.txt", "isi".toByteArray()); prompt { error("The conversation is closed") }
        assertEquals("The conversation is closed", refused("ok.txt"))
        assertTrue(store.ownerRefs("s-cli").isEmpty())
    }

    @Test fun onlyTheActivePromptReceivesFiles() = chat {
        file("ok.txt", "isi".toByteArray())
        assertTrue(refused("ok.txt").contains("active ACP prompt"))
        prompt(); send("ok.txt"); session.end()
        assertTrue(refused("ok.txt").contains("active ACP prompt"))
        assertEquals(1, shown.size)
        assertTrue("A user's own terminal has no chat", runCatching { ide.call(AcpChatFiles.TOOL, buildJsonObject { put("path", "ok.txt") }) }.isFailure)
    }

    @Test fun theTerminalCommandWorksForACliWithoutMcp() = chat {
        file("hasil/laporan akhir.txt", "isi".toByteArray()); prompt()
        val sent = command(copy.resolve("hasil"), "send", "laporan akhir.txt")
        assertEquals(sent.toString(), DroideCliExitCode.OK, sent.exitCode)
        assertEquals("hasil/laporan akhir.txt", receipt(sent.stdout)["path"]!!.jsonPrimitive.content)
        assertEquals(DroideCliExitCode.OK, command(copy, "send", copy.resolve("hasil/laporan akhir.txt").path).exitCode)
        assertEquals(DroideCliExitCode.OK, command(copy, "ide", "call", AcpChatFiles.TOOL, "{\"path\":\"hasil/laporan akhir.txt\"}").exitCode)
        assertEquals(3, shown.size)
        for (elsewhere in listOf(null, ide.root, copy.parentFile)) {
            val refused = command(elsewhere, "send", "sample.kt")
            assertEquals(DroideCliExitCode.USAGE, refused.exitCode); assertTrue(refused.stderr.contains("Droide chat"))
        }
        for (wrong in listOf(emptyArray(), arrayOf("a", "b"), arrayOf("--help"), arrayOf(" ")))
            assertEquals(DroideCliExitCode.USAGE, command(copy, "send", *wrong).exitCode)
        assertEquals(3, shown.size)
    }

    @Test fun theCommandReachesTheConnectionThatIsAnswering() = chat {
        val idle = AcpBrowserSession(currentCoroutineContext().job).also { it.workingFiles = FileRepository(copy) }
        try {
            ExternalIdeToolRegistry.forAcp(ide.binding, idle)
            file("ok.txt", "isi".toByteArray()); prompt()
            assertEquals(DroideCliExitCode.OK, command(copy, "send", "ok.txt").exitCode)
            assertEquals(1, shown.size)
        } finally { idle.close() }
    }

    @Test fun theToolIsOfferedOnlyInsideAChatAndFitsTheCatalogReply() = chat {
        suspend fun tools(token: String) = ExternalIdeProtocol.rpc(ide.binding.workspaceId, token,
            """{"jsonrpc":"2.0","id":1,"method":"tools/list"}""")
        val chat = tools(token)
        val names = Json.parseToJsonElement(chat).jsonObject["result"]!!.jsonObject["tools"]!!.jsonArray.map { it.jsonObject["name"]!!.jsonPrimitive.content }
        assertEquals(1, names.count { it == AcpChatFiles.TOOL })
        assertTrue("${chat.length}", chat.length < 60_000)
        assertFalse(tools(ide.binding.token).contains(AcpChatFiles.TOOL))
        assertTrue(runCatching { ExternalIdeToolRegistry.callResult(ide.binding.workspaceId, token, AcpChatFiles.TOOL,
            buildJsonObject { put("path", "ok.txt"); put("url", "https://example.com") }) }.isFailure)
    }
}
