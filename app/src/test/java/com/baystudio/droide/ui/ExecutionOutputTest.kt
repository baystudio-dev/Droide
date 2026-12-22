package com.baystudio.droide.ui

import com.baystudio.droide.core.AndroidDevelopmentManager
import com.baystudio.droide.core.BuildDiagnostic
import com.baystudio.droide.core.RunnerExecutionResult
import com.baystudio.droide.core.awaitWorkspaceOperation
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class ExecutionOutputTest {
    private fun result(success: Boolean, problems: List<BuildDiagnostic> = emptyList(), artifacts: List<File> = emptyList()) =
        AndroidDevelopmentManager.BuildResult(success, if (success) 0 else 1, "build log", artifacts, 1_500, problems)

    @Test fun aBuildStillReportsAfterItsScreenIsGone() = runBlocking {
        val output = EditorWorkspaceState().executionOutput
        val workspace = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val screen = CoroutineScope(Job() + Dispatchers.Unconfined)
        val build = CompletableDeferred<AndroidDevelopmentManager.BuildResult>()
        try {
            val request = screen.launch(start = CoroutineStart.UNDISPATCHED) {
                awaitWorkspaceOperation(workspace.async { output.build("Android: Build Debug APK") { build.await() } })
            }
            screen.cancel(); request.join()
            assertNull(output.outcome)
            build.complete(result(true, artifacts = listOf(File("out/app-debug.apk"))))
            withTimeout(5_000) { while (output.outcome == null) yield() }
            assertEquals("Android: Build Debug APK succeeded in ${"%.1f".format(1.5)}s · 1 artifact(s)", output.outcome?.message)
            assertEquals("build log", output.text)
            assertEquals("app-debug.apk", output.apk?.name)
        } finally { workspace.cancel() }
    }

    @Test fun aFailedBuildOpensItsProblemsOrItsLog() = runBlocking {
        val output = ExecutionOutput()
        output.build("Build") { result(false) }
        assertTrue(output.sheetOpen)
        assertNull(output.outcome?.show)
        val problem = BuildDiagnostic("app/Main.kt", 3, 1, 1, "Unresolved reference")
        output.build("Build") { result(false, listOf(problem)) }
        assertFalse(output.sheetOpen)
        assertEquals(ExecutionOutput.Show.PROBLEMS, output.outcome?.show)
        assertEquals(listOf(problem), output.diagnostics)
        output.build("Build") { error("No SDK") }
        assertTrue(output.sheetOpen && "No SDK" in output.text)
        assertTrue(output.outcome?.message.orEmpty().startsWith("Build failed: "))
    }

    @Test fun aRunNamesItsFileAndExit() = runBlocking {
        val output = ExecutionOutput()
        output.runFile("src/main.py", inSheet = true) { RunnerExecutionResult("hello", 0) }
        assertEquals("Run: main.py · Exit 0", output.title)
        assertEquals("hello", output.runText)
        assertEquals("src/main.py", output.runPath)
        assertTrue(output.sheetOpen)
        assertNull(output.outcome)
        output.runFile("src/main.py", inSheet = false) { RunnerExecutionResult("again", null, timedOut = true) }
        assertEquals("Run: main.py · Timed out", output.title)
        assertEquals(ExecutionOutput.Show.OUTPUT_PANEL, output.outcome?.show)
    }
}
