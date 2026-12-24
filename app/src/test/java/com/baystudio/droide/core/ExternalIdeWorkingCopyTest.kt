package com.baystudio.droide.core

import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** A CLI in chat edits its own copy of the project, so Droide's tools must show it that copy. */
class ExternalIdeWorkingCopyTest {
    @get:Rule val applicationWork: org.junit.rules.TestRule = ApplicationWorkAdmissionFixture()

    private class Chat(val ide: ExternalIdeFixture, val copy: File, val token: String) {
        suspend fun mcp(name: String, arguments: JsonObjectBuilder.() -> Unit) =
            ExternalIdeToolRegistry.callResult(ide.binding.workspaceId, token, name, buildJsonObject(arguments)).text
        /** The terminal command knows only the folder it was started in. */
        suspend fun command(directory: File?, name: String, arguments: JsonObjectBuilder.() -> Unit) =
            DroideCliTool(unusedIdePackages(), ide.binding.workspaceId)
                .executeResult(listOf("ide", "call", name, buildJsonObject(arguments).toString()), directory)
        fun file(path: String, text: String) = copy.resolve(path).apply { parentFile!!.mkdirs() }.writeText(text)
    }

    private fun chat(body: suspend Chat.() -> Unit) = runBlocking {
        ExternalIdeFixture(includeSkills = true).use { ide ->
            val copy = Files.createTempDirectory("cli-copy-").toRealPath().toFile()
            val session = AcpBrowserSession(coroutineContext.job).also { it.workingFiles = FileRepository(copy) }
            try { Chat(ide, copy, ExternalIdeToolRegistry.forAcp(ide.binding, session).token).body() }
            finally { session.close(); PathSecurity.deleteTreeNoFollow(copy) }
        }
    }

    private fun query(text: String): JsonObjectBuilder.() -> Unit = { put("query", text) }
    private fun path(text: String): JsonObjectBuilder.() -> Unit = { put("path", text) }

    @Test fun searchReadAndListShowWhatTheChatCliJustCreatedAndChanged() = chat {
        ide.root.resolve("changed.txt").writeText("before-marker\n")
        file("changed.txt", "after-marker\n"); file("sample.kt", "old disk text\n")
        file("made/list.txt", (1..30).joinToString("\n") { if (it == 15 || it == 27) "nomor-$it" else "baris-$it" })
        file(".droide-sync-manifest.tsv", "nomor-99\tafter-marker\n")
        val found = mcp("droide_search_files") { put("query", "nomor-\\d+"); put("regex", true); put("context_lines", 2) }
        assertTrue(found, found.contains("source=cli_working_copy;") && found.contains("returned=2 "))
        for (line in listOf("  13- baris-13", "made/list.txt:15: nomor-15", "made/list.txt:27: nomor-27", "  29- baris-29")) assertTrue(line, found.contains(line))
        assertTrue(mcp("droide_search_files", query("after-marker")).contains("changed.txt:1: after-marker"))
        assertTrue(mcp("droide_search_files", query("before-marker")).contains("returned=0 "))
        assertTrue("Unsaved editor text stays visible", mcp("droide_search_files", query("unsaved needle")).contains("sample.kt:1: unsaved needle"))
        assertTrue(mcp("droide_read_file", path("sample.kt")).contains("unsaved needle"))
        assertTrue(mcp("droide_read_file", path("changed.txt")).contains("after-marker"))
        assertTrue(mcp("droide_list_files", path("made")).contains("FILE made/list.txt"))
        assertTrue(mcp("droide_list_files") {}.contains("DIR  made"))
    }

    @Test fun cleanEditorTextNeverHidesTheChangeOfTheCli() = chat {
        ide.documents.current = ide.documents.current.copy(content = "old disk text\n", dirty = false)
        file("sample.kt", "changed by the CLI\n")
        assertTrue(mcp("droide_read_file", path("sample.kt")).contains("changed by the CLI"))
        assertTrue(mcp("droide_search_files", query("changed by")).contains("sample.kt:1: changed by the CLI"))
    }

    @Test fun projectFilesOutsideTheCopyRemainReachable() = chat {
        ide.root.resolve("only-project.txt").writeText("project text")
        val read = mcp("droide_read_file", path("only-project.txt"))
        assertTrue(read, read.contains("source=editor_workspace") && read.contains("project text"))
        for (outside in listOf("../outside", "/etc/passwd", copy.resolve("../outside").path)) assertTrue(outside, runCatching { mcp("droide_read_file", path(outside)) }.isFailure)
        assertTrue(runCatching { mcp("droide_read_file", path(".git/config")) }.isFailure)
    }

    @Test fun absolutePathsInsideTheCopyOrTheProjectAreAccepted() = chat {
        file("made/new.txt", "from the CLI"); ide.root.resolve("only-project.txt").writeText("project text")
        assertTrue(mcp("droide_read_file", path(copy.resolve("made/new.txt").path)).contains("from the CLI"))
        assertTrue(mcp("droide_list_files", path(copy.path)).contains("DIR  made"))
        assertTrue(mcp("droide_read_file", path(ide.root.resolve("only-project.txt").path)).contains("project text"))
        assertTrue("Hidden state stays hidden", runCatching { mcp("droide_read_file", path(copy.resolve(".git/config").path)) }.isFailure)
        assertTrue(command(null, "droide_read_file", path(ide.root.resolve("only-project.txt").path)).stdout.contains("project text"))
    }

    @Test fun theTerminalCommandUsesTheCopyOnlyInsideIt() = chat {
        file("uji/skill-uji/SKILL.md", skillMarkdown("skill-uji")); file("uji/skill-uji/references/info.md", "Info")
        val import: JsonObjectBuilder.() -> Unit = { put("operation", "import"); put("path", "uji/skill-uji") }
        for (elsewhere in listOf(null, ide.root, copy.parentFile)) {
            val refused = command(elsewhere, "droide_skill", import)
            assertEquals(DroideCliExitCode.USAGE to "No file or folder at uji/skill-uji", refused.exitCode to refused.stderr)
            assertTrue(command(elsewhere, "droide_search_files", query("skill-uji")).stdout.contains("source=editor_workspace"))
        }
        assertTrue(command(copy.resolve("uji"), "droide_search_files", query("skill-uji")).stdout.contains("uji/skill-uji/SKILL.md"))
        val saved = command(copy, "droide_skill", import)
        assertTrue(saved.toString(), saved.exitCode == 0 && saved.stdout.contains("\"name\":\"skill-uji\",\"files\":2"))
        assertEquals("Info", ide.root.resolve(".droide/skills/skill-uji/references/info.md").readText())
        assertTrue(command(copy, "droide_help") { put("section", "identity") }.stdout.contains("fixture identity"))
    }

    @Test fun theFolderOfACommandComesFromItsOwnEnvironment() {
        val folder = Files.createTempDirectory("cli-caller-").toRealPath().toFile()
        val process = ProcessBuilder("/bin/sh", "-c", "cd \"\$1\" && exec sleep 20", "sh", folder.path).start()
        try {
            val pid = (Process::class.java.getMethod("pid").invoke(process) as Number).toInt()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (cliCallerDirectory(pid) != folder && System.nanoTime() < deadline) Thread.sleep(10)
            assertEquals(folder, cliCallerDirectory(pid))
            folder.resolve("7").mkdir(); folder.resolve("7/environ").writeText("HOME=/root\u0000OLDPWD=/tmp\u0000")
            assertNull("A command without a folder uses the project", cliCallerDirectory(7, folder))
            assertNull(cliCallerDirectory(8, folder))
        } finally { process.destroyForcibly(); PathSecurity.deleteTreeNoFollow(folder) }
    }
}
