package com.baystudio.droide.core

import com.baystudio.droide.core.storage.StorageLaunchPurpose
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class TerminalServersTest {
    @get:Rule val admission: org.junit.rules.TestRule = ApplicationWorkAdmissionFixture()

    private val network = WifiLan(8L, "wlan0", InetAddress.getByName("192.168.10.5") as Inet4Address, 24)
    private val fakeWifi = object : ServerWifi {
        override val changes = MutableStateFlow<WifiLan?>(null)
        override fun current() = changes.value
    }
    private class Child(host: String, port: Int) : HostedStdioProcess {
        val socket = ServerSocket(port, 4, InetAddress.getByName(host))
        private val exit = CompletableDeferred<Int>()
        override val stdin = ByteArrayOutputStream()
        override val stdout = ByteArrayInputStream(("test".repeat(4096) + "tail").toByteArray())
        override val stderr = ByteArrayInputStream(byteArrayOf())
        override val isAlive get() = !exit.isCompleted
        override var exitCode: Int? = null
        override suspend fun awaitExit() = exit.await()
        override fun close() {
            socket.close()
            exitCode = 0
            exit.complete(0)
        }
    }

    private fun request() = TerminalServers.Request("serve", ServerSocket(0, 1, TerminalPorts.localhost).use { it.localPort })

    @Test fun foregroundAcknowledgementRequiredAndNoExecutionAfterClose() = runBlocking {
        var launched = false
        val servers = TerminalServers(this, fakeWifi, { _, _ -> null }) { _, _, _ ->
            launched = true
            error("missing admission")
        }
        assertTrue(servers.start(request()))
        withTimeout(2000) { servers.state.first { it.phase == TerminalServers.Phase.EXITED } }
        assertEquals(TerminalServers.Issue.SERVICE, servers.state.value.issue)
        servers.close()
        assertFalse(servers.start(request()))
        assertFalse(launched)
    }

    @Test fun restartUsesFreshAliasAndRejectsStaleOrPrivateTargets() = runBlocking {
        val leases = AtomicInteger()
        var created = 0
        val servers = TerminalServers(this, fakeWifi, { ready, _ ->
            leases.incrementAndGet()
            ready()
            AutoCloseable { leases.decrementAndGet() }
        }) { _, request, host -> created++; Child(host, request.port) }
        try {
            val request = request()
            assertTrue(servers.start(request))
            assertFalse(servers.start(request))
            val original = withTimeout(3000) { servers.state.first { it.ready } }.target!!
            assertTrue(original.address.isLoopbackAddress)
            assertNotEquals(TerminalPorts.localhost, original.address)
            assertNull(servers.state.value.sharing)
            assertFalse(servers.share(InetSocketAddress(TerminalPorts.localhost, 1234), network))
            assertTrue(servers.share(original, network))
            withTimeout(2000) { servers.state.first { !it.changing && it.issue == TerminalServers.Issue.WIFI } }
            assertTrue(servers.state.value.ready)
            assertEquals(1, leases.get())
            withTimeout(3000) { servers.restart() }
            val next = withTimeout(3000) { servers.state.first { it.ready } }.target!!
            assertNotEquals(original, next)
            assertFalse(servers.share(original, network))
            assertEquals(2, created)
            assertEquals(1, leases.get())
            assertEquals(8192, servers.logs().length)
            assertTrue(servers.logs().endsWith("tail"))
            assertNull(servers.state.value.sharing)
        } finally { withTimeout(2000) { servers.close()?.join() } }
        assertEquals(0, leases.get())
        assertEquals(TerminalServers.Phase.EXITED, servers.state.value.phase)
        assertNull(servers.state.value.target)
    }

    @Test fun foregroundLossStopsOnlyOwnedSession() = runBlocking {
        val stop = CompletableDeferred<() -> Unit>()
        val servers = TerminalServers(this, fakeWifi, { ready, cancel ->
            stop.complete(cancel)
            ready()
            AutoCloseable {}
        }) { _, request, host -> Child(host, request.port) }
        val request = request()
        ServerSocket(request.port, 1, TerminalPorts.localhost).use { other ->
            try {
                servers.start(request)
                val owned = withTimeout(3000) { servers.state.first { it.ready } }.target!!
                stop.await().invoke()
                withTimeout(2000) { servers.state.first { !it.busy } }
                assertEquals(TerminalPorts.Probe.REFUSED, TerminalPorts.check(owned.address, request.port))
                assertFalse(other.isClosed)
                assertEquals(TerminalPorts.Probe.OPEN, TerminalPorts.check(TerminalPorts.localhost, request.port))
            } finally { servers.close()?.join() }
        }
        Unit
    }

    @Test fun noCommandOrSocketWhenCancelledDuringStartup() = runBlocking {
        val scheduled = CompletableDeferred<Unit>()
        val released = CompletableDeferred<Unit>()
        val servers = TerminalServers(this, fakeWifi, { _, _ ->
            scheduled.complete(Unit)
            AutoCloseable { released.complete(Unit) }
        }) { _, _, _ -> error("command after cancellation") }
        servers.start(request())
        withTimeout(2000) {
            scheduled.await()
            servers.close()?.join()
            released.await()
        }
        assertEquals(TerminalServers.Phase.EXITED, servers.state.value.phase)
    }

    @Test fun managedPortGuardBlocksWildcardWithoutTakingLocalhost() = runBlocking {
        val denied = CompletableDeferred<Boolean>()
        val request = request()
        val servers = TerminalServers(this, fakeWifi, { ready, _ ->
            ready()
            AutoCloseable {}
        }) { _, req, host ->
            denied.complete(try {
                ServerSocket().use {
                    it.reuseAddress = true
                    it.bind(InetSocketAddress("0.0.0.0", req.port))
                }
                false
            } catch (_: java.net.BindException) { true })
            Child(host, req.port)
        }
        try {
            servers.start(request)
            assertTrue(withTimeout(2000) { denied.await() })
            ServerSocket(request.port, 1, TerminalPorts.localhost).use { assertTrue(it.isBound) }
        } finally { servers.close()?.join() }
        ServerSocket(request.port).use { assertTrue(it.isBound) }
    }

    @Test fun occupiedPortDoesNotLaunchOrTerminateTheOtherService() = runBlocking {
        var launched = false
        val servers = TerminalServers(this, fakeWifi, { ready, _ ->
            ready()
            AutoCloseable {}
        }) { _, _, _ -> launched = true; error("unexpected launch") }
        ServerSocket(0).use {
            servers.start(TerminalServers.Request("serve", it.localPort))
            val exit = withTimeout(2000) { servers.state.first { value -> !value.busy } }
            assertEquals(TerminalServers.Issue.PORT, exit.issue)
            assertFalse(it.isClosed)
            assertFalse(launched)
        }
        Unit
    }

    @Test fun commandWaitingOnStdinRunsUntilStoppedAndLogsArePlainText() = runBlocking {
        lateinit var child: LocalHostedProcess
        val servers = TerminalServers(this, fakeWifi, { ready, _ -> ready(); AutoCloseable {} }) { scope, _, _ ->
            createOwnedLocalHostedProcess({
                ProcessBuilder("/bin/sh", "-c", "printf '\\033[32mready\\033[0m\\n'; exec cat").start()
            }, scope, {}).also { child = it }
        }
        try {
            servers.start(request())
            withTimeout(3000) { while (!servers.logs().endsWith("\n")) delay(20) }
            assertEquals("ready\n", servers.logs())
            delay(300)
            assertTrue(child.isAlive)
            assertEquals(TerminalServers.Phase.ACTIVE, servers.state.value.phase)
        } finally { withTimeout(5000) { servers.close()?.join() } }
        assertFalse(child.isAlive)
        assertNotEquals(TerminalServers.Issue.CLEANUP, servers.state.value.issue)
    }

    /** A shell process whose interrupter is a real signal, chosen so that CI job control cannot mask it. */
    private fun shellServers(scope: CoroutineScope, script: String, signal: String?, started: (LocalHostedProcess) -> Unit) =
        TerminalServers(scope, fakeWifi, { ready, _ -> ready(); AutoCloseable {} }) { lifetime, _, _ ->
            val process = ProcessBuilder("/bin/sh", "-c", script).start()
            createOwnedLocalHostedProcess({ process }, lifetime, {}).also {
                if (signal != null) it.interrupter = {
                    val pid = Process::class.java.getMethod("pid").invoke(process).toString()
                    assertEquals(0, ProcessBuilder("kill", "-$signal", pid).start().waitFor())
                }
                started(it)
            }
        }

    @Test fun stopAndRestartLetAServerSaveItsDataFirst() = runBlocking {
        val folder = Files.createTempDirectory("server-stop-").toFile()
        try {
            val saved = folder.resolve("saved")
            val script = "trap 'sleep 0.7; echo data >> \"${saved.path}\"; exit 0' USR1; echo up; while :; do sleep 0.05; done"
            val servers = shellServers(this, script, "USR1") {}
            suspend fun up() = withTimeout(3000) { while (servers.logs() != "up\n") delay(20) }
            try {
                servers.start(request()); up()
                withTimeout(4000) { servers.restart() }; up()
                assertEquals(listOf("data"), saved.readLines())
                val began = System.nanoTime()
                withTimeout(4000) { servers.stop()?.join() }
                assertTrue("A finished server ends the wait", (System.nanoTime() - began) / 1_000_000 < TerminalServers.STOP_GRACE_MS - 1000)
            } finally { withTimeout(7000) { servers.close()?.join() } }
            assertEquals(listOf("data", "data"), saved.readLines())
            assertNull(servers.state.value.issue)
        } finally { folder.deleteRecursively() }
    }

    @Test fun aServerThatIgnoresTheRequestIsStillEndedAfterTheGracePeriod() = runBlocking {
        lateinit var child: LocalHostedProcess
        val servers = shellServers(this, "trap '' USR1; echo up; while :; do sleep 0.05; done", "USR1") { child = it }
        servers.start(request())
        withTimeout(3000) { while (servers.logs() != "up\n") delay(20) }
        val began = System.nanoTime()
        withTimeout(TerminalServers.STOP_GRACE_MS + 2500) { servers.stop()?.join() }
        assertTrue((System.nanoTime() - began) / 1_000_000 >= TerminalServers.STOP_GRACE_MS)
        assertFalse(child.isAlive)
        assertEquals(TerminalServers.Phase.EXITED, servers.state.value.phase)
        assertNull(servers.state.value.issue)
    }

    @Test fun appExitDoesNotWaitForTheGracePeriod() = runBlocking {
        lateinit var child: LocalHostedProcess
        val servers = shellServers(this, "trap '' USR1; echo up; while :; do sleep 0.05; done", "USR1") { child = it }
        servers.start(request())
        withTimeout(3000) { while (servers.logs() != "up\n") delay(20) }
        val stopping = servers.close()
        // Exit closes every hosted process directly, next to the terminal's own shutdown.
        child.close()
        withTimeout(TerminalServers.STOP_GRACE_MS - 1500) { stopping?.join() }
        assertFalse(child.isAlive)
        assertFalse(child.interrupt())
    }

    @Test fun refusedWildcardBindIsNamedWhetherTheCommandExitsOrKeepsRunning() = runBlocking {
        for ((script, expected) in listOf(
            "echo 'Error: listen EADDRINUSE: address already in use 0.0.0.0:3000' >&2; exit 1" to TerminalServers.Issue.ADDRESS_IN_USE,
            "echo 'Error: listen EADDRINUSE: address already in use 0.0.0.0:3000' >&2; exec sleep 60" to TerminalServers.Issue.ADDRESS_IN_USE,
            "echo 'module not found' >&2; exit 1" to null,
        )) {
            val servers = shellServers(this, script, null) {}
            try {
                servers.start(request())
                if ("exit" in script) withTimeout(4000) { servers.state.first { !it.busy } } else {
                    withTimeout(3000) { while (servers.logs().isEmpty()) delay(20) }
                    servers.recheck()
                }
                assertEquals(script, expected, servers.state.value.issue)
            } finally { withTimeout(4000) { servers.close()?.join() } }
        }
    }

    @Test fun managedCommandsReceiveTheirAddressAndLivePythonOutput() {
        assertEquals(mapOf("HOST" to "127.4.5.6", "PORT" to "8080", "PYTHONUNBUFFERED" to "1"),
            TerminalServers.environment("127.4.5.6", 8080))
    }

    @Test fun stopCompletesOnlyAfterTheNextStartIsPossible() = runBlocking {
        val holding = CompletableDeferred<Unit>()
        val servers = TerminalServers(this, fakeWifi, { _, _ ->
            holding.complete(Unit)
            AutoCloseable {}
        }) { _, _, _ -> error("command after cancellation") }
        servers.start(request())
        withTimeout(2000) { holding.await() }
        synchronized(servers) {
            val stopping = requireNotNull(servers.stop())
            assertNull(runBlocking { withTimeoutOrNull(500) { stopping.join() } })
        }
        withTimeout(2000) { servers.stop()?.join() }
        assertEquals(TerminalServers.Phase.EXITED, servers.state.value.phase)
        assertTrue(servers.start(request()))
        withTimeout(2000) { servers.close()?.join() }
        assertEquals(TerminalServers.Phase.EXITED, servers.state.value.phase)
    }

    @Test fun generatedLoopbackAddressesAreAlwaysUsable() = runBlocking {
        val servers = TerminalServers(this, fakeWifi, { ready, _ -> ready(); AutoCloseable {} }) { _, _, _ ->
            error("address accepted")
        }
        val request = request()
        withTimeout(20_000) {
            repeat(2000) {
                assertTrue(servers.start(request))
                servers.state.first { it.phase == TerminalServers.Phase.EXITED }
                assertEquals(TerminalServers.Issue.START, servers.state.value.issue)
            }
        }
    }

    private suspend fun CoroutineScope.interruptedRestart(action: suspend (TerminalServers, CountDownLatch, AtomicInteger) -> Unit) {
        val stopping = CountDownLatch(1)
        val created = AtomicInteger()
        val servers = TerminalServers(this, fakeWifi, { ready, _ ->
            ready()
            AutoCloseable { stopping.await() }
        }) { _, request, host -> created.incrementAndGet(); Child(host, request.port) }
        try {
            servers.start(request())
            withTimeout(3000) { servers.state.first { it.ready } }
            val panel = launch(Dispatchers.Default) { servers.restart() }
            withTimeout(3000) { servers.state.first { it.phase == TerminalServers.Phase.STOPPING } }
            panel.cancel()
            action(servers, stopping, created)
        } finally {
            stopping.countDown()
            withTimeout(3000) { servers.close()?.join() }
        }
    }

    @Test fun restartFinishesWhenThePanelClosesWhileStopping() = runBlocking {
        interruptedRestart { servers, stopping, created ->
            stopping.countDown()
            withTimeout(3000) { servers.state.first { it.ready && it.phase == TerminalServers.Phase.ACTIVE } }
            assertEquals(2, created.get())
        }
    }

    @Test fun closingTheTabWinsOverAnUnfinishedRestart() = runBlocking {
        interruptedRestart { servers, stopping, created ->
            val closing = servers.close()
            stopping.countDown()
            withTimeout(3000) { closing?.join() }
            delay(200)
            assertEquals(1, created.get())
            assertFalse(servers.state.value.busy)
        }
    }

    @Test fun serverUsesTerminalStorageAndDoesNotBlockAFolderExport() = runBlocking {
        val root = Files.createTempDirectory("server-export-").toFile()
        suspend fun LocalLinuxProcessHost.sleep() = startAdmitted(listOf("sleep"), emptyMap(), null,
            prepareStart = { { createOwnedLocalHostedProcess({ ProcessBuilder("sleep", "30").start() }, this@runBlocking, {}) } },
            admitStart = { it() })
        suspend fun canExport() = runCatching { ExportWriterAdmission.withQuiescentCapture(root) {} }.isSuccess
        fun canDelete() = runCatching { ExportWriterAdmission.beginCapture(root).close() }.isSuccess
        // The exit ledger confirms cleanup shortly after awaitExit().
        suspend fun eventually(condition: suspend () -> Boolean) = withTimeout(3000) { while (!condition()) delay(10) }
        try {
            val host = TerminalServers.processHost(root, this)
            assertEquals(StorageLaunchPurpose.USER_TERMINAL, host.storagePurpose)
            val server = host.sleep()
            try {
                assertTrue(ExportWriterAdmission.snapshotBlockers(root, prepareManagedWriters = true).isEmpty())
                assertTrue(canExport())
                assertFalse("Project deletion still waits for the server", canDelete())
                val tool = LocalLinuxProcessHost(root, this).sleep()
                try { assertFalse(canExport()) } finally { tool.close(); tool.awaitExit() }
                eventually { canExport() }
                assertFalse(canDelete())
            } finally { server.close(); server.awaitExit() }
            eventually { canDelete() }
        } finally { root.deleteRecursively() }
    }
}
