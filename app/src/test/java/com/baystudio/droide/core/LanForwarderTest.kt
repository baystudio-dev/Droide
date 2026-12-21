package com.baystudio.droide.core

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger

class LanForwarderTest {
    private val front = InetAddress.getByName("127.0.0.2") as Inet4Address
    private val back = InetAddress.getByName("127.40.2.4") as Inet4Address
    private val wifi = WifiLan(11, "wlan0", InetAddress.getByName("192.168.1.34") as Inet4Address, 24)
    private fun connect(port: Int) = Socket().apply {
        soTimeout = 3000
        connect(InetSocketAddress(front, port), 1500)
    }
    private fun Socket.closedByPeer() = try { getInputStream().read() == -1 }
        catch (_: java.net.SocketException) { true }

    @Test fun bidirectionalStreamingWithHalfCloseAndBackPressure() = runBlocking {
        val data = ByteArray(512 * 1024 + 193) { (it % 251).toByte() }
        ServerSocket(0, 8, back).use { server ->
            server.soTimeout = 3000
            val listening = CompletableDeferred<Int>()
            val job = launch(Dispatchers.IO) {
                LanForwarder.listen(front, 0, InetSocketAddress(back, server.localPort), null,
                    { true }, { listening.complete(it) }) {}
            }
            try {
                val port = withTimeout(3000) { listening.await() }
                val reply = async(Dispatchers.IO) {
                    server.accept().use {
                        it.soTimeout = 4000
                        val received = it.getInputStream().readBytes()
                        assertArrayEquals(data, received)
                        it.getOutputStream().write(received.reversedArray())
                        it.shutdownOutput()
                    }
                }
                connect(port).use {
                    it.getOutputStream().write(data)
                    it.shutdownOutput()
                    assertArrayEquals(data.reversedArray(), it.getInputStream().readBytes())
                }
                reply.await()
                assertTrue(job.isActive)
            } finally { withTimeout(2500) { job.cancelAndJoin() } }
        }
        Unit
    }

    @Test fun wifiLossClosesExistingConnectionsAndReleasesListener() = runBlocking {
        val monitor = object : ServerWifi {
            override val changes = MutableStateFlow<WifiLan?>(wifi)
            override fun current() = changes.value
        }
        val up = CompletableDeferred<Int>()
        val task = async(Dispatchers.IO) {
            runCatching {
                monitor.whileCurrent(wifi) {
                    LanForwarder.listen(front, 0, null, "/test", { true }, { up.complete(it) }) {}
                }
            }.exceptionOrNull()
        }
        try {
            val port = withTimeout(3000) { up.await() }
            connect(port).use { socket ->
                socket.getOutputStream().write("GET /te".toByteArray())
                monitor.changes.value = wifi.copy(handle = 12) // same address, different network
                val cause = withTimeout(2000) { task.await() }
                assertTrue(cause.toString(), cause is WifiChanged)
                assertTrue(socket.closedByPeer())
            }
            assertEquals(TerminalPorts.Probe.REFUSED, TerminalPorts.check(front, port))
        } finally { task.cancelAndJoin() }
    }

    @Test fun probeRequiresExactPathAndNeverServesProjectFiles() = runBlocking {
        val up = CompletableDeferred<Int>()
        val confirmations = AtomicInteger()
        val task = launch(Dispatchers.IO) {
            LanForwarder.listen(front, 0, null, "/abc", { true }, { up.complete(it) }) { confirmations.incrementAndGet() }
        }
        try {
            val port = withTimeout(3000) { up.await() }
            for (path in listOf("/", "/.droide/settings", "/abc?x=1", "/abc/../.git", "/secret")) {
                connect(port).use {
                    it.getOutputStream().write("GET $path HTTP/1.1\r\nHost: test\r\n\r\n".toByteArray())
                    assertTrue(it.closedByPeer())
                }
            }
            assertEquals(0, confirmations.get())
            connect(port).use {
                it.getOutputStream().write("GET /abc HTTP/1.1\r\nHost: test\r\n".toByteArray())
                it.getOutputStream().write("\r\n".toByteArray())
                val reply = it.getInputStream().reader().readText()
                assertTrue(reply.startsWith("HTTP/1.1 200 OK"))
                assertEquals("Droide OK\n", reply.substringAfter("\r\n\r\n"))
            }
            assertEquals(1, confirmations.get())
        } finally { withTimeout(2500) { task.cancelAndJoin() } }
    }

    @Test fun peerRejectionPrecedesAnyUpstreamDial() = runBlocking {
        ServerSocket(0, 1, back).use { server ->
            server.soTimeout = 300
            val up = CompletableDeferred<Int>()
            val job = launch(Dispatchers.IO) {
                LanForwarder.listen(front, 0, InetSocketAddress(back, server.localPort), null,
                    { false }, { up.complete(it) }) {}
            }
            try {
                connect(withTimeout(3000) { up.await() }).use { assertTrue(it.closedByPeer()) }
                try { server.accept().use { fail("connected to a private upstream") } }
                catch (_: java.net.SocketTimeoutException) {}
            } finally { job.cancelAndJoin() }
        }
        Unit
    }

    @Test fun disappearedInterfaceAndAppLoopbackCannotBeActivated() = runBlocking {
        val offline = object : ServerWifi {
            override val changes = MutableStateFlow<WifiLan?>(null)
            override fun current() = null
        }
        val stale = runCatching { offline.whileCurrent(wifi) { error("stale listener") } }.exceptionOrNull()
        assertTrue(stale is WifiChanged)
        listOf("127.0.0.1","0.0.0.0","192.168.1.9","::1").forEach { ip ->
            val error = runCatching {
                LanForwarder.forward(offline, wifi, InetSocketAddress(ip, 8888), { true }) { fail() }
            }.exceptionOrNull()
            assertTrue(error is IllegalArgumentException)
        }
    }

    @Test fun reloadingServerDropsOneClientAndKeepsSharing() = runBlocking {
        val port = ServerSocket(0, 1, back).use { it.localPort }
        val up = CompletableDeferred<Int>()
        val job = launch(Dispatchers.IO) {
            LanForwarder.listen(front, 0, InetSocketAddress(back, port), null, { true }, { up.complete(it) }) {}
        }
        try {
            val shared = withTimeout(3000) { up.await() }
            repeat(3) { connect(shared).use { assertTrue(it.closedByPeer()) } }
            ServerSocket(port, 4, back).use { server ->
                server.soTimeout = 3000
                connect(shared).use { client ->
                    server.accept().use { it.getOutputStream().write(7) }
                    assertEquals(7, client.getInputStream().read())
                }
            }
            assertTrue(job.isActive)
        } finally { withTimeout(2500) { job.cancelAndJoin() } }
    }

    @Test fun stoppedServerEndsSharing() = runBlocking {
        val port = ServerSocket(0, 1, back).use { it.localPort }
        val up = CompletableDeferred<Int>()
        val task = async(Dispatchers.IO) {
            runCatching {
                LanForwarder.listen(front, 0, InetSocketAddress(back, port), null,
                    { throw java.net.ConnectException() }, { up.complete(it) }) {}
            }.exceptionOrNull()
        }
        connect(withTimeout(3000) { up.await() }).use { assertTrue(it.closedByPeer()) }
        assertTrue(withTimeout(3000) { task.await() } is java.net.ConnectException)
    }

    @Test fun severalBrowsersCanKeepTheirConnectionsOpen() = runBlocking {
        ServerSocket(0, 40, back).use { server ->
            server.soTimeout = 3000
            val up = CompletableDeferred<Int>()
            val job = launch(Dispatchers.IO) {
                LanForwarder.listen(front, 0, InetSocketAddress(back, server.localPort), null,
                    { true }, { up.complete(it) }) {}
            }
            val sockets = mutableListOf<Socket>()
            try {
                val port = withTimeout(3000) { up.await() }
                repeat(28) { index ->
                    val client = connect(port).also { sockets += it }
                    server.accept().also { sockets += it }.getOutputStream().write(index)
                    assertEquals(index, client.getInputStream().read())
                }
            } finally {
                sockets.forEach { it.close() }
                withTimeout(2500) { job.cancelAndJoin() }
            }
        }
        Unit
    }
}
