package com.baystudio.droide.core

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Exercise the IDE's plan, policy and argument boundary with actual host shells and temporary scripts. */
class ShellRunIntegrationTest {
    @get:Rule val temp = TemporaryFolder()

    private class HostShell : ITerminalSession {
        override val output = MutableStateFlow("")
        override suspend fun execArgv(argv: List<String>, timeoutMs: Long): ExecResult {
            val process = ProcessBuilder(argv).redirectErrorStream(true).apply {
                environment().remove("BASH_ENV")
                environment().remove("ENV")
            }.start()
            try {
                process.outputStream.close()
                check(process.waitFor(10, TimeUnit.SECONDS)) { "Shell test took too long" }
                return ExecResult(process.exitValue(), process.inputStream.bufferedReader().use { it.readText() }, false)
            } finally { if (process.isAlive) process.destroyForcibly() }
        }

        override fun start() = Unit
        override fun send(cmd: String) = error("Expected argv")
        override suspend fun execOnce(cmd: String, timeoutMs: Long): ExecResult = error("Expected argv")
        override fun interrupt() = Unit
        override fun clear() = Unit
        override fun destroy() = Unit
    }

    private fun runScript(name: String, script: String) = runBlocking {
        val project = temp.newFolder("workspace with spaces")
        project.resolve(name).writeText(script)
        val plan = (Runner.resolveFilePlan(name, project) as Runner.FilePlanResolution.Ready).plan
        val decision = RunExecutionPolicy.decide(plan, localRuntimeAvailable = true)
        assertEquals(RunExecutionPolicy.Target.LOCAL_LINUX_ARM64, decision.target)
        Runner(HostShell(), project).runPlanResult(decision.plan, timeoutMs = 0L)
    }

    @Test fun runReadsTheFileAndPreservesItsArgumentBoundaries() {
        val result = runScript("-my demo.sh", "#!/usr/bin/env -S bash -euo pipefail\nprintf 'file=%s\\n' \"$0\"\n")
        assertTrue(result.output, result.success)
        assertTrue(result.output, "file=./-my demo.sh" in result.output)
    }

    @Test fun failedPipelineStopsABashScriptBeforeTheNextStatement() {
        val result = runScript("strict.bash", "#!/usr/bin/env -S bash -euo pipefail\nfalse | true\necho UNEXPECTED\n")
        assertEquals(result.output, 1, result.exitCode)
        assertFalse("UNEXPECTED" in result.output)
    }

    @Test fun shErrexitIsNotLost() {
        val result = runScript("strict.sh", "#!/bin/sh -e\nfalse\necho UNEXPECTED\n")
        assertEquals(result.output, 1, result.exitCode)
        assertFalse("UNEXPECTED" in result.output)
    }

    @Test fun plainScriptStillUsesTheDefaultShell() {
        val result = runScript("plain.sh", "echo plain-ok\n")
        assertTrue(result.output, result.success)
        assertTrue("plain-ok" in result.output)
    }
}
