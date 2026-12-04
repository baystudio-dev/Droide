package com.baystudio.droide.core

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class LocalAgentExecutableLookupTest {
    @get:Rule val admission: org.junit.rules.TestRule = ApplicationWorkAdmissionFixture()

    @Test fun oneShellResolvesTheCurrentPathKeepingMissingAndMultilineEntriesSeparate() = runBlocking {
        val root = Files.createTempDirectory("acp-lookup-").toFile()
        try {
            val bin = File(root, "bin with space").apply { mkdir() }
            val odd = File(root, "line\nbreak").apply { mkdir() }
            fun install(directory: File, name: String) = Files.createSymbolicLink(File(directory, name).toPath(), File("/bin/sh").toPath())
            install(bin, "codex")
            install(odd, "multiline")
            val shell = File(root, "lookup.sh").apply {
                writeText("export PATH=" + LocalExecutionSubstrate.shellQuote("$odd:$bin") + "\nexec /bin/sh \"\$@\"\n")
            }
            val local = LocalLinuxProcessHost(root, this)
            var launches = 0
            val resolve = suspend {
                local.resolveExecutables(listOf("codex", "codex", "missing", "multiline", "bad/path", "new-cli", "printf")) {
                    launches++
                    TerminalLaunchSpec(prefix = listOf("/bin/sh"), shell = shell.path)
                }
            }
            val first = resolve()
            assertEquals(1, launches)
            assertEquals(File(bin, "codex").path, first["codex"])
            assertTrue(listOf("missing", "multiline", "bad/path", "new-cli", "printf").all { first[it] == null })
            Files.delete(File(bin, "codex").toPath())
            install(bin, "new-cli")
            val next = resolve()
            assertEquals(2, launches)
            assertNull(next["codex"])
            assertEquals(File(bin, "new-cli").path, next["new-cli"])
        } finally { PathSecurity.deleteTreeNoFollow(root) }
    }

    @Test fun incompleteBatchDoesNotAssociateAnExecutableWithTheWrongCommand() = runBlocking {
        val root = Files.createTempDirectory("acp-lookup-partial-").toFile()
        try {
            val script = File(root, "partial.sh").apply { writeText("printf '/bin/sh\\000'") }
            val result = LocalLinuxProcessHost(root, this).resolveExecutables(listOf("a", "b")) {
                TerminalLaunchSpec(prefix = listOf("/bin/sh"), shell = script.path)
            }
            assertTrue(result.isEmpty())
        } finally { PathSecurity.deleteTreeNoFollow(root) }
    }
}
