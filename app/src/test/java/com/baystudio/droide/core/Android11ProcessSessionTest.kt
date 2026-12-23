package com.baystudio.droide.core

import android.app.Application
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/** The stand-in forks before every new session, as Toybox 0.8.3 in Android 11 does. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = Application::class)
class Android11ProcessSessionTest {
    private val root = Files.createTempDirectory("droide-session-").toFile()
    private val toybox = File(root, "toybox")

    @Before fun prepare() {
        ReflectionHelpers.setStaticField(LocalExecutionSubstrate::class.java, "filesDir", null)
        LocalExecutionSubstrate.init(RuntimeEnvironment.getApplication())
        toybox.writeText("""
            #!/bin/sh
            [ "${'$'}1" = setsid ] || exec "${'$'}@"
            shift
            if [ "${'$'}1" = -w ]; then shift; exec setsid --fork --wait "${'$'}@"; fi
            exec setsid --fork "${'$'}@"
        """.trimIndent() + "\n")
        assertTrue(toybox.setExecutable(true))
    }

    @After fun clean() {
        ReflectionHelpers.setStaticField(LocalExecutionSubstrate::class.java, "filesDir", null)
        PathSecurity.deleteTreeNoFollow(root)
    }

    private fun onHost(command: String) = command.replace("/system/bin/toybox", toybox.absolutePath).replace("/system/bin/sh", "/bin/sh")

    private fun run(command: String): ExecResult = runBlocking {
        LocalProcessSupervisor.capture(listOf("/bin/sh", "-c", command), root, timeoutMs = 10_000)
    }

    @Test(timeout = 30_000) fun aCommandReturnsItsOwnExitCodeAndCompleteOutput() {
        val lease = RemoteProcessLease.createLocal("exit-code")
        assertEquals(7, run(onHost(lease.wrap("exit 7"))).exitCode)
        assertNotEquals("A missing file must not look present", 0, run(onHost(lease.wrap("test -f ${root.path}/missing"))).exitCode)
        val late = run(onHost(lease.wrap("sleep 0.3; echo finished")))
        assertEquals(0 to "finished", late.exitCode to late.output.trim())
        val counted = lease.countedLocalWrap(CountedShellArgv.Node.literal("exit 9"))
        assertEquals(9, run(onHost(buildString { counted.write { append(it) } })).exitCode)
        assertEquals("The stand-in must reproduce the defect without waiting", 0,
            run(onHost(lease.wrap("exit 7")).replace("setsid -w", "setsid")).exitCode)
    }

    @Test(timeout = 30_000) fun stoppingACommandEndsItAndTheProcessThatWaitsForIt() {
        val lease = RemoteProcessLease.createLocal("stop")
        val pidFile = File(lease.pidFile)
        val process = ProcessBuilder("/bin/sh", "-c", onHost(lease.wrap("sleep 25"))).start()
        try {
            while (!pidFile.isFile || !pidFile.readText().contains(':')) Thread.sleep(10)
            val pid = pidFile.readText().substringBefore(':')
            assertTrue(process.isAlive && File("/proc/$pid").isDirectory)
            val stop = ProcessBuilder("/bin/sh", "-c", onHost(lease.terminateCommand())).start()
            assertTrue(stop.waitFor(10, TimeUnit.SECONDS))
            assertTrue(process.waitFor(5, TimeUnit.SECONDS))
            assertNotEquals(0, process.exitValue())
            assertFalse(File("/proc/$pid").exists())
            assertFalse(pidFile.exists())
        } finally { process.destroyForcibly() }
    }

    @Test fun onlyAndroid11WaitsBecauseAndroid10RejectsTheOption() {
        assertEquals("/system/bin/toybox setsid -w", toyboxSetsid())
        for (sdk in listOf(29, 31, 33, 35, 36)) assertEquals("$sdk", "/system/bin/toybox setsid", toyboxSetsid(sdk))
        val graphql = GraphqlWire.shellCommand(root, "a".repeat(32), listOf("server"))
        assertTrue(graphql, graphql.startsWith("exec /system/bin/toybox setsid -w /system/bin/sh -c "))
    }
}
