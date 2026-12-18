package com.baystudio.droide.core

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The chat composer's `@path` mentions read the project through the same filters as the Explorer and Quick Open. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AgentMentionPathsTest {
    @get:Rule val applicationWork: TestRule = ApplicationWorkAdmissionFixture()

    @Test(timeout = 30_000)
    fun mentionsListOneFolderLikeTheExplorerAndFindFilesLikeQuickOpen() = runBlocking {
        val root = Files.createTempDirectory("agent-mentions-").toFile()
        val agent = AgentService(FileRepository(root), NoProcessTerminal(), GitManager(root),
            perms = PermissionEngine(listOf(PermRule("*", "*", PermEffect.ALLOW))), maxSubagentDepth = 0)
        try {
            fun write(path: String) = File(root, path).apply { parentFile!!.mkdirs(); writeText("x") }
            write("src/main.kt")
            write("src/ui/MainScreen.kt")
            write("README.md")
            write("My Folder/notes.txt")
            write("node_modules/pkg/main.js")
            write(".droide/main-notes.txt")

            val top = agent.mentionFolder("")
            assertTrue(top.toString(), top.containsAll(listOf(PathEntry("src", true), PathEntry("README.md", false),
                PathEntry("My Folder", true))))
            assertFalse(top.toString(), top.any { it.name == ".droide" })
            assertEquals(setOf(PathEntry("main.kt", false), PathEntry("ui", true)), agent.mentionFolder("src").toSet())
            assertEquals(listOf(PathEntry("notes.txt", false)), agent.mentionFolder("My Folder"))
            // Nothing outside the project, and a file is not a folder.
            for (outside in listOf("../", "src/../..", "/etc", "src/main.kt")) {
                assertTrue(outside, runCatching { agent.mentionFolder(outside) }.isFailure)
            }

            val found = agent.mentionFiles("main")
            assertEquals(listOf("src/main.kt", "src/ui/MainScreen.kt"), found)
            assertTrue(agent.mentionFiles("zzz-nothing").isEmpty())
        } finally {
            agent.shutdown()
            PathSecurity.deleteTreeNoFollow(root)
        }
    }

    private class NoProcessTerminal : ITerminalSession {
        override val output = MutableStateFlow("")
        private fun forbidden(): Nothing = throw AssertionError("Mentions never run a process")
        override fun start() = forbidden()
        override fun send(cmd: String) = forbidden()
        override suspend fun execOnce(cmd: String, timeoutMs: Long): ExecResult = forbidden()
        override suspend fun execArgv(argv: List<String>, timeoutMs: Long): ExecResult = forbidden()
        override suspend fun execStreaming(cmd: String, timeoutMs: Long, onOutput: (String) -> Unit): ExecResult = forbidden()
        override suspend fun execStreamingWithInput(cmd: String, timeoutMs: Long, input: ProcessInputBuffer,
            onOutput: (String) -> Unit): ExecResult = forbidden()
        override fun interrupt() = Unit
        override fun clear() = Unit
        override fun destroy() = Unit
    }
}
