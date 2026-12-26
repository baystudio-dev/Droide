package com.baystudio.droide.core

import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

/** Uses the production filesystem JNI; run with its host library on java.library.path. */
class UbuntuRuntimeFilesystemTest {
    private fun fixture(test: (File) -> Unit) {
        val root = Files.createTempDirectory("droide runtime ").toFile().canonicalFile
        try { test(root) } finally { PathSecurity.deleteTreeNoFollow(root) }
    }

    @Test fun sharedMemoryIsPrivateToTheAppAndReusedWithoutRemovingLiveObjects() = fixture { root ->
        val first = UbuntuRuntimeFilesystem.bindings(root) { true }
        assertEquals(listOf("-b", "${root.path}/runtime-shm:/dev/shm", "-b", "/dev/urandom:/dev/random"), first)
        val memory = root.resolve("runtime-shm")
        val live = memory.resolve("sem.running-worker").apply { writeText("owned by a live process") }
        val identity = Files.readAttributes(memory.toPath(), java.nio.file.attribute.BasicFileAttributes::class.java).fileKey()
        assertEquals(first, UbuntuRuntimeFilesystem.bindings(root) { true })
        assertEquals(identity, Files.readAttributes(memory.toPath(), java.nio.file.attribute.BasicFileAttributes::class.java).fileKey())
        assertEquals("owned by a live process", live.readText())
        assertFalse(memory.toPath().startsWith(root.resolve("guest").toPath()))
    }

    @Test fun missingDescriptorAliasesAreMappedWithoutReplacingExistingHostAliases() = fixture { root ->
        val argv = UbuntuRuntimeFilesystem.bindings(root) { it == "/dev/stdout" }
        assertTrue(argv.contains("/proc/self/fd:/dev/fd"))
        assertTrue(argv.contains("/proc/self/fd/0:/dev/stdin"))
        assertTrue(argv.contains("/proc/self/fd/2:/dev/stderr"))
        assertFalse(argv.contains("/proc/self/fd/1:/dev/stdout"))
        assertEquals(listOf("-b", "-b", "-b", "-b", "-b"), argv.filter { it == "-b" })
    }

    @Test fun collidingFileIsPreservedAndNeverUsedAsSharedMemory() = fixture { root ->
        val collision = root.resolve("runtime-shm").apply { writeText("preserve") }
        assertThrows(IllegalStateException::class.java) { UbuntuRuntimeFilesystem.bindings(root) }
        assertEquals("preserve", collision.readText())
    }

    @Test fun symlinkCannotRedirectTheSharedMemoryBind() = fixture { root ->
        val outside = Files.createTempDirectory("droide-shm-outside-").toFile()
        try {
            val sentinel = outside.resolve("sentinel").apply { writeText("keep") }
            Files.createSymbolicLink(root.resolve("runtime-shm").toPath(), outside.toPath())
            assertThrows(IllegalStateException::class.java) { UbuntuRuntimeFilesystem.bindings(root) }
            assertEquals("keep", sentinel.readText())
            assertEquals(listOf("sentinel"), outside.listFiles()!!.map { it.name })
        } finally { PathSecurity.deleteTreeNoFollow(outside) }
    }

    @Test fun readableProcessorStatisticsStayTheHostsOwn() = fixture { root ->
        assertFalse(UbuntuRuntimeFilesystem.bindings(root).any { it.endsWith(":/proc/stat") })
        assertEquals(listOf("runtime-shm"), root.list()!!.toList())
    }

    @Test fun closedProcessorStatisticsAreReplacedAndFollowTheDevice() = fixture { root ->
        val file = root.resolve("runtime-proc-stat")
        val argv = UbuntuRuntimeFilesystem.bindings(root, { UbuntuRuntimeFilesystem.cpuStatistics(8, 1_700_000_000) }) { true }
        assertEquals(listOf("-b", "${file.path}:/proc/stat"), argv.takeLast(2))
        val lines = file.readLines()
        assertEquals((0..7).map { "cpu$it" }, lines.map { it.substringBefore(' ') }.filter { it.matches(Regex("cpu\\d+")) })
        assertTrue("btime 1700000000" in lines)

        val written = file.lastModified().also { file.setLastModified(it - 60_000) } - 60_000
        assertEquals(argv, UbuntuRuntimeFilesystem.bindings(root, { file.readText() }) { true })
        assertEquals("Unchanged statistics are not written again", written, file.lastModified())
        assertEquals(argv, UbuntuRuntimeFilesystem.bindings(root, { UbuntuRuntimeFilesystem.cpuStatistics(8, 1_700_000_900) }) { true })
        assertTrue("btime 1700000900" in file.readLines())
        assertEquals(setOf("runtime-shm", "runtime-proc-stat"), root.list()!!.toSet())
    }

    @Test fun statisticsThatCannotBeWrittenNeverStopTheTerminal() = fixture { root ->
        val sentinel = root.resolve("runtime-proc-stat/keep").apply { parentFile.mkdirs(); writeText("keep") }
        val argv = UbuntuRuntimeFilesystem.bindings(root, { "cpu 0\n" }) { true }
        assertEquals(listOf("-b", "${root.path}/runtime-shm:/dev/shm", "-b", "/dev/urandom:/dev/random"), argv)
        assertEquals("keep", sentinel.readText())
        assertEquals(setOf("runtime-shm", "runtime-proc-stat"), root.list()!!.toSet())
    }

    @Test fun statisticsLinkIsReplacedWithoutTouchingItsTarget() = fixture { root ->
        val outside = Files.createTempFile("droide-stat-outside-", null).toFile().apply { writeText("keep") }
        try {
            Files.createSymbolicLink(root.resolve("runtime-proc-stat").toPath(), outside.toPath())
            UbuntuRuntimeFilesystem.bindings(root, { "cpu 0\n" }) { true }
            assertEquals("keep", outside.readText())
            assertEquals("cpu 0\n", root.resolve("runtime-proc-stat").readText())
            assertFalse(Files.isSymbolicLink(root.resolve("runtime-proc-stat").toPath()))
        } finally { outside.delete() }
    }
}
