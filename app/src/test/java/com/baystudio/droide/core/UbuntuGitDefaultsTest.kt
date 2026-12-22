package com.baystudio.droide.core

import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class UbuntuGitDefaultsTest {
    private fun fixture(test: (File) -> Unit) {
        val root = Files.createTempDirectory("droide git ").toFile().canonicalFile
        try { test(root) } finally { PathSecurity.deleteTreeNoFollow(root) }
    }

    private fun config(root: File): File = root.resolve(UbuntuGitDefaults.CONFIG)

    private fun git(root: File, vararg args: String): String {
        assumeTrue("Host integration requires Git", File("/usr/bin/git").canExecute())
        val home = root.resolve("root").apply { mkdirs() }
        val process = ProcessBuilder(listOf("/usr/bin/git") + args).directory(home).redirectErrorStream(true).apply {
            environment().keys.removeAll { it.startsWith("GIT_") }
            environment() += mapOf("GIT_CONFIG_SYSTEM" to config(root).path, "HOME" to home.path, "XDG_CONFIG_HOME" to home.path)
        }.start()
        try {
            process.outputStream.close()
            val output = process.inputStream.bufferedReader().readText()
            assertTrue("Git must finish within the test deadline", process.waitFor(20, TimeUnit.SECONDS))
            assertEquals(output, 0, process.exitValue())
            return output.trim()
        } finally { process.destroyForcibly() }
    }

    @Test fun gitAcceptsTheDefaultAndUserOrRepositorySettingsOverrideIt() = fixture { root ->
        assertTrue(UbuntuGitDefaults.install(root))
        assertEquals("rename", git(root, "config", "core.createObject"))
        git(root, "init", "-q", "repo")
        val note = root.resolve("root/note.txt").apply { writeText("kept\n") }
        val blob = git(root, "-C", "repo", "hash-object", "-w", note.path)
        assertEquals("kept", git(root, "-C", "repo", "cat-file", "-p", blob))
        git(root, "config", "--global", "core.createObject", "link")
        assertEquals("link", git(root, "-C", "repo", "config", "core.createObject"))
        git(root, "-C", "repo", "config", "core.createObject", "rename")
        assertEquals("rename", git(root, "-C", "repo", "config", "core.createObject"))
    }

    @Test fun anExistingSystemConfigurationIsKept() = fixture { root ->
        config(root).apply { parentFile!!.mkdirs(); writeText("[safe]\n\tdirectory = *\n") }
        assertTrue(UbuntuGitDefaults.install(root))
        assertEquals("[safe]\n\tdirectory = *\n", config(root).readText())
        assertEquals(listOf("etc"), root.list()!!.toList())
    }
}
