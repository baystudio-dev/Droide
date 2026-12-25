package com.baystudio.droide.core

import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.eclipse.jgit.api.Git
import org.junit.Assert.*
import org.junit.Test

class GitSpecialFilesTest {
    @Test(timeout = 30_000) fun pipesAndSocketsAreIgnoredLikeInGitWhileRealFilesAreStaged() = runBlocking {
        val root = Files.createTempDirectory("dgs").toFile()
        try {
            val manager = GitManager(root)
            manager.init()
            root.resolve("src").mkdirs(); root.resolve("src/Main.kt").writeText("fun main() = Unit\n"); root.resolve("run.sh").apply { writeText("true\n"); setExecutable(true) }
            Files.createSymbolicLink(root.resolve("link").toPath(), java.nio.file.Path.of("run.sh"))
            fun make(vararg command: String) = assertTrue(ProcessBuilder(*command).start().waitFor(10, TimeUnit.SECONDS))
            make("mkfifo", root.resolve("pipe").path, root.resolve("src/pipe").path)
            make("python3", "-c", "import socket,sys; socket.socket(socket.AF_UNIX).bind(sys.argv[1])", root.resolve("s").path)
            assertTrue(root.list()!!.toList().containsAll(listOf("pipe", "s")))

            assertEquals(setOf("link", "run.sh", "src/Main.kt"), manager.changes().map { it.path }.toSet())
            assertEquals("Staged working tree changes", manager.stageAll())
            Git.open(root).use { git ->
                val cache = git.repository.readDirCache()
                assertEquals(mapOf("link" to "120000", "run.sh" to "100755", "src/Main.kt" to "100644"),
                    (0 until cache.entryCount).map(cache::getEntry).associate { it.pathString to it.fileMode.toString() })
            }
            manager.configureIdentity("Workflow Test", "workflow@example.com")
            assertTrue(manager.commitAll("First").startsWith("Committed"))
            assertEquals("Nothing to stage", manager.stageAll())
        } finally { PathSecurity.deleteTreeNoFollow(root) }
    }
}
