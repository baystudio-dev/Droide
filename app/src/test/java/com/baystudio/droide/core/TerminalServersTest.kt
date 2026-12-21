package com.baystudio.droide.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test

class TerminalServersTest {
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
}
