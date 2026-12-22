package com.baystudio.droide.core

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LspDiskChangesTest {
    private class Fixture(test: TestScope, limits: LspDiskChanges.Limits = LspDiskChanges.Limits()) {
        val root: File = Files.createTempDirectory("lsp-disk-").toFile().canonicalFile
        var live = true
        var open = listOf<String>()
        var failure: Exception? = null
        val results = mutableListOf<LspDiskChanges.Result>()
        val recorded = mutableListOf<Pair<LspFileChanges, Boolean>>()
        val disk = LspDiskChanges(root, test, { live }, { open }, limits, StandardTestDispatcher(test.testScheduler),
            { test.currentTime * 1_000_000 }) { results += it; failure?.let { reason -> throw reason } }
        fun write(path: String, text: String = path) = File(root, path).apply { parentFile!!.mkdirs(); writeText(text) }
        fun record(vararg paths: String) = disk.record(paths.toList()) { changes, unknown -> recorded += changes to unknown }
        fun last() = results.last().changes.run { listOf(created.sorted(), changed.sorted(), deleted.sorted()) }
    }

    private fun check(limits: LspDiskChanges.Limits = LspDiskChanges.Limits(), body: suspend TestScope.(Fixture) -> Unit) = runTest {
        val f = Fixture(this, limits)
        try { body(f) } finally { PathSecurity.deleteTreeNoFollow(f.root) }
    }

    @Test fun nothingIsReadWithoutAServerThatNeedsIt() = check { f ->
        f.live = false
        f.write("a.py")
        repeat(50) { f.disk.check(); f.disk.check(reported = true); f.record("a.py") }
        f.disk.awaitPending()
        advanceUntilIdle()
        assertEquals(0, f.disk.scans)
        assertTrue(f.results.isEmpty() && f.recorded.isEmpty())
    }

    @Test fun anIdleProjectIsReadOnceAndNeverAgain() = check { f ->
        f.write("a.py")
        repeat(5) { f.disk.begin() }
        advanceUntilIdle()
        repeat(5) { f.disk.begin() }
        testScheduler.advanceTimeBy(24 * 60 * 60 * 1_000L)
        advanceUntilIdle()
        assertEquals(1, f.disk.scans)
        assertTrue(f.results.isEmpty())
    }

    @Test fun aBurstOfEventsSharesOnePacedCheck() = check { f ->
        f.write("a.py"); f.disk.begin(); advanceUntilIdle()
        repeat(200) { f.disk.check() }
        advanceUntilIdle()
        assertEquals(2, f.disk.scans)
        // Continuous events stay behind the pause between two checks.
        val before = f.disk.scans
        val start = currentTime
        repeat(100) { f.disk.check(); testScheduler.advanceTimeBy(50); testScheduler.runCurrent() }
        advanceUntilIdle()
        assertTrue("${f.disk.scans - before}", f.disk.scans - before <= (currentTime - start) / 500 + 1)
        assertTrue(f.results.isEmpty())
    }

    @Test fun outsideChangesAreReportedExactlyAndOnlyOnce() = check { f ->
        f.write("pkg/a.py"); f.write("pkg/b.py"); f.write("gone/c.go"); f.write("notes.bin")
        f.disk.begin(); advanceUntilIdle()
        f.write("pkg/a.py", "changed by the terminal"); f.write("new/d.php"); f.write("notes.bin", "other")
        PathSecurity.deleteTreeNoFollow(File(f.root, "gone"))
        f.disk.check(); advanceUntilIdle()
        assertEquals(listOf(listOf("new/d.php"), listOf("pkg/a.py"), listOf("gone/c.go")), f.last())
        f.disk.check(reported = true); advanceUntilIdle()
        assertEquals(1, f.results.size)
        assertFalse(f.results.single().unknown)
    }

    @Test fun dependenciesAndHiddenFoldersAreNeverWalked() = check { f ->
        f.disk.begin(); advanceUntilIdle()
        listOf("node_modules/x/a.py", ".git/a.py", ".venv/a.py", "venv/lib/site-packages/a.py", "obj/a.props", "__pycache__/a.py")
            .forEach { f.write(it) }
        f.disk.check(); advanceUntilIdle()
        assertTrue(f.results.isEmpty())
    }

    @Test fun ownWritesReadOnlyTheNamedPaths() = check { f ->
        f.write("a.py"); f.write("dir/one.py"); f.write("dir/deep/two.go"); f.disk.begin(); advanceUntilIdle()
        f.write("a.py", "saved"); f.write("b.py"); f.write("readme.txt")
        f.record("a.py", "b.py", "readme.txt"); advanceUntilIdle()
        f.recorded.single().let { (changes, unknown) ->
            assertEquals(listOf("b.py") to listOf("a.py"), changes.created to changes.changed)
            assertTrue(changes.deleted.isEmpty()); assertFalse(unknown)
        }
        assertTrue(File(f.root, "dir").renameTo(File(f.root, "moved")))
        f.record("dir", "moved"); advanceUntilIdle()
        f.recorded.last().let { (changes, unknown) ->
            assertEquals(listOf("moved/deep/two.go", "moved/one.py"), changes.created.sorted())
            assertEquals(listOf("dir/deep/two.go", "dir/one.py"), changes.deleted.sorted())
            assertFalse(unknown)
        }
        assertEquals(1, f.disk.scans)
        // The next check does not repeat what was already announced.
        f.disk.check(); advanceUntilIdle()
        assertTrue(f.results.isEmpty())
    }

    @Test fun eventsMissedWithoutAServerAreCaughtUpWhenOneStarts() = check { f ->
        f.write("a.py"); f.disk.begin(); advanceUntilIdle()
        f.live = false
        f.write("a.py", "changed"); f.disk.check(); advanceUntilIdle()
        assertEquals(1, f.disk.scans)
        f.live = true
        f.disk.begin(); advanceUntilIdle()
        assertEquals(2, f.disk.scans)
        assertEquals(listOf("a.py"), f.results.single().changes.changed)
    }

    @Test fun aHugeProjectIsWalkedOnceAndThenOnlyFoldersOfOpenFiles() = check(LspDiskChanges.Limits(entries = 40)) { f ->
        repeat(60) { f.write("big/$it.py") }
        f.write("src/open.py"); f.write("src/other.py"); f.write("src/sub/far.py")
        f.open = listOf("src/open.py")
        f.disk.begin(); advanceUntilIdle()
        assertTrue(f.results.isEmpty())
        f.write("src/other.py", "changed"); f.write("src/new.py"); f.write("src/sub/far.py", "changed"); f.write("big/1.py", "changed")
        f.disk.check(); advanceUntilIdle()
        assertEquals(listOf(listOf("src/new.py"), listOf("src/other.py"), listOf()), f.last())
        assertTrue(f.results.single().unknown)
        // Settling adds no further check here because the whole project cannot be compared.
        val scans = f.disk.scans
        f.disk.settle()
        assertEquals(scans, f.disk.scans)
        File(f.root, "src/new.py").delete()
        f.disk.check(reported = true); advanceUntilIdle()
        assertEquals(listOf("src/new.py"), f.results.last().changes.deleted)
        assertTrue(f.results.last().reported)
        f.record("vanished-folder"); advanceUntilIdle()
        assertTrue(f.recorded.single().second)
    }

    @Test fun aServerThatStopsDuringDeliveryNeverEndsLaterChecks() = check { f ->
        f.disk.begin(); advanceUntilIdle()
        f.failure = CancellationException("transport closed")
        f.write("a.py"); f.disk.check(); advanceUntilIdle()
        f.failure = null
        f.write("b.py"); f.disk.check(); advanceUntilIdle()
        assertEquals(listOf("b.py"), f.results.last().changes.created)
        assertEquals(3, f.disk.scans)
    }

    @Test fun waitingCoversChecksThatAlreadyStarted() = check { f ->
        f.write("a.py"); f.disk.begin(); advanceUntilIdle()
        f.write("a.py", "changed"); f.disk.check()
        val waiter = async { f.disk.awaitPending(); f.results.size }
        assertEquals(1, waiter.await())
        val started = currentTime
        f.disk.awaitPending()
        assertEquals("Nothing is pending", started, currentTime)
        // An unfinished check is never mistaken for an unchanged project.
        assertFalse(f.disk.settle(100))
        assertTrue(f.disk.settle())
    }

    @Test fun inputsFollowTheServersThatUseThem() {
        fun spec(id: String) = LanguageServerRegistry.builtIns.single { it.id == id }
        listOf("a.py", "a.pyi", "pyproject.toml", "a.go", "go.mod", "a.php", "CMakeLists.txt", "x.cmake", "Makefile", "a.md",
            "a.cs", "App.csproj", "App.sln", "Directory.Build.props", "nuget.config", "a.erl", "main.tf", "vars.tf.json", "a.PY")
            .forEach { assertTrue(it, LspDiskInputs.tracks(it)) }
        listOf("a.txt", "photo.png", "a.kt", "package.json", "app.apk").forEach { assertFalse(it, LspDiskInputs.tracks(it)) }
        assertTrue(LspDiskInputs.affects(spec("python-pyright"), "src/a.py"))
        assertFalse(LspDiskInputs.affects(spec("python-pyright"), "src/a.go"))
        assertEquals(setOf("python-pyright", "gopls", "intelephense"),
            LanguageServerRegistry.builtIns.filter(LspDiskInputs::notifies).map { it.id }.toSet())
        assertFalse(LspDiskInputs.notifies(spec("gopls").copy(source = "extension")))
        listOf("App.csproj", "x/App.sln", "Directory.Packages.props", "obj/a.targets", "global.json").forEach { assertTrue(it, LspDiskInputs.isCSharpProject(it)) }
        listOf("Program.cs", ".editorconfig").forEach { assertTrue(it, LspDiskInputs.isCSharpSource(it)); assertFalse(it, LspDiskInputs.isCSharpProject(it)) }
    }
}
