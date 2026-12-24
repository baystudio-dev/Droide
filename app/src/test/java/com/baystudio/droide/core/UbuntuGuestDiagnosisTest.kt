package com.baystudio.droide.core

import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UbuntuGuestDiagnosisTest {
    @get:Rule val temporary = TemporaryFolder()

    private val passed = ExecResult(0, "one\n", timedOut = false)
    private val frozen = ExecResult(124, "", timedOut = true)

    private fun probe(vararg results: ExecResult): Pair<String?, Int> = runBlocking {
        val remaining = results.toMutableList()
        UbuntuGuestDiagnosis.frozenFork { remaining.removeAt(0) } to results.size - remaining.size
    }

    @Test fun aWorkingKernelIsAskedOnlyOnce() = assertEquals(null to 1, probe(passed))

    @Test fun aProbeThatFailsForAnotherReasonDoesNotStopTheInstallation() =
        assertEquals(null to 1, probe(ExecResult(182, "", timedOut = false)))

    @Test fun aSlowPhoneIsNotTakenForAFrozenKernel() = assertEquals(null to 2, probe(frozen, frozen))

    @Test fun aForkThatFreezesWhileOneProgramRunsNamesTheKernel() {
        assertEquals("" to 2, probe(frozen, passed))
        assertEquals("ptrace(GETEVENTMSG)" to 2, probe(frozen.copy(output = "ptrace(GETEVENTMSG)\n"), passed))
    }

    /** The guest check itself, with its Ubuntu files replaced by fixtures. */
    private fun runCheck(apt: Boolean = true, architecture: String = "arm64", certificates: String = "ca"): ExecResult {
        val files = temporary.newFolder()
        fun program(name: String, body: String) = File(files, name).apply { writeText("#!/bin/sh\n$body\n"); setExecutable(true) }
        if (apt) program("apt-get", "exit 0")
        val dpkg = program("dpkg", "echo $architecture")
        val bundle = File(files, "ca.crt").apply { writeText(certificates) }
        val script = UbuntuGuestDiagnosis.BOOTSTRAP_CHECK.replace("/usr/bin/apt-get", "$files/apt-get")
            .replace("/usr/bin/dpkg", dpkg.path).replace("/etc/ssl/certs/ca-certificates.crt", bundle.path)
        val process = ProcessBuilder("/bin/sh", "-c", script).directory(files).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        check(process.waitFor(10, TimeUnit.SECONDS))
        return ExecResult(process.exitValue(), output, timedOut = false)
    }

    @Test fun aSilentFailureNamesItsStep() {
        fun reason(result: ExecResult) = UbuntuGuestDiagnosis.describe(result, 1_240, "4.14.357")
        assertEquals(0, runCheck().exitCode)
        assertEquals("exit code 1 after 1.2 s, step apt-get, kernel 4.14.357", reason(runCheck(apt = false)))
        assertEquals("exit code 1 after 1.2 s, step dpkg, kernel 4.14.357", reason(runCheck(architecture = "amd64")))
        assertEquals("exit code 1 after 1.2 s, step certificates, kernel 4.14.357", reason(runCheck(certificates = "")))
    }

    @Test fun aTimeLimitAnEngineFailureAndItsOutputReadDifferently() {
        assertEquals("no answer after 30.0 s, step shell, kernel 4.14.357",
            UbuntuGuestDiagnosis.describe(frozen.copy(output = "droide-step=shell\n"), 30_010, "4.14.357"))
        assertEquals("exit code 182 after 0.4 s, kernel 5.10.1",
            UbuntuGuestDiagnosis.describe(ExecResult(182, "", timedOut = false), 400, "5.10.1"))
        assertEquals("exit code 255 after 0.4 s, step dpkg, kernel 5.10.1, Bad system call",
            UbuntuGuestDiagnosis.describe(ExecResult(255, "droide-step=shell\ndroide-step=dpkg\nBad system call\n", timedOut = false), 400, "5.10.1"))
    }

    @Test fun onlyANewInstallationProbesTheKernelAndDoesSoBeforeItsDownload() {
        // Structural guard only: this does not start PRoot or the Android manager.
        val relative = "src/main/java/com/baystudio/droide/core/FoundryUbuntuGuestEnvironment.kt"
        val source = listOf(File(relative), File("app/$relative")).first { it.isFile }.readText()
        val setup = source.substringAfter("private suspend fun ensureInstalledUnlocked")
        val order = listOf("readinessCache.mayReuse(", "if (isHealthy())", "if (existingGuestPresent())",
            "requireKernelRunsUbuntu(", "TrustedArtifactDownloader(").map(setup::indexOf)
        assertEquals(order.sorted(), order)
        assertEquals(2, source.split("requireKernelRunsUbuntu(").size - 1)
    }
}
