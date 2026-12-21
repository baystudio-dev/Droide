package com.baystudio.droide.core

import java.io.IOException
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull

/** One selector per active listener, two fixed buffers per client. No HTTP rewriting or DNS.
 * The caller owns cancellation. Interrupting select closes the listener AND established streams. */
internal object LanForwarder {
    private const val CLIENT_LIMIT = 12
    private const val BUFFER = 8192
    private const val CONNECT_MS = 4000L
    private const val IDLE_MS = 300_000L
    private fun now() = System.nanoTime() / 1_000_000L

    suspend fun forward(
        wifi: ServerWifi, network: WifiLan, target: InetSocketAddress,
        alive: () -> Boolean, onListening: (Int) -> Unit,
    ) {
        require(target.address is Inet4Address && target.address.isLoopbackAddress &&
            target.address != TerminalPorts.localhost && target.port in 1024..65535)
        wifi.whileCurrent(network) {
            listen(network.ip, target.port, target, null, {
                if (!alive()) throw java.net.ConnectException()
                if (wifi.current() != network) throw WifiChanged()
                network.accepts(it)
            }, onListening) {}
        }
    }

    /** A random, time-limited GET endpoint with a constant response. Never reads the project. */
    suspend fun test(wifi: ServerWifi, network: WifiLan, onUrl: (String) -> Unit, onPeer: () -> Unit) {
        val path = "/" + UUID.randomUUID().toString().take(12)
        withTimeoutOrNull(120_000L) {
            wifi.whileCurrent(network) {
                listen(network.ip, 0, null, path, {
                    if (wifi.current() != network) throw WifiChanged()
                    network.accepts(it)
                }, { onUrl("http://" + network.host + ":" + it + path) }, onPeer)
            }
        }
    }

    private class Leg(val channel: SocketChannel) {
        val input: ByteBuffer = ByteBuffer.allocate(BUFFER)
        lateinit var key: SelectionKey
        var eof = false
        var sentFin = false

        fun interests(other: Leg) {
            if (!channel.isConnected) return
            var operations = 0
            if (!eof && input.hasRemaining()) operations = SelectionKey.OP_READ
            if (other.input.position() > 0) operations = operations or SelectionKey.OP_WRITE
            else if (other.eof && !sentFin) {
                channel.shutdownOutput()
                sentFin = true
            }
            key.interestOps(operations)
        }
    }

    private class Client(socket: SocketChannel) : AutoCloseable {
        val front = Leg(socket)
        var back: Leg? = null
        var deadline = now() + CONNECT_MS
        var response: ByteBuffer? = null

        fun start(selector: Selector, destination: InetSocketAddress?) {
            socketOptions(front.channel)
            front.key = front.channel.register(selector, SelectionKey.OP_READ, this)
            if (destination != null) {
                val server = Leg(SocketChannel.open())
                back = server
                socketOptions(server.channel)
                val connected = server.channel.connect(destination)
                server.key = server.channel.register(selector,
                    if (connected) SelectionKey.OP_READ else SelectionKey.OP_CONNECT, this)
                if (connected) deadline = now() + IDLE_MS
            }
        }

        private fun socketOptions(channel: SocketChannel) {
            channel.configureBlocking(false)
            channel.socket().tcpNoDelay = true
        }

        fun pump(key: SelectionKey): Boolean {
            val server = requireNotNull(back)
            val side = if (key === front.key) front else server
            val other = if (side === front) server else front
            if (key.isConnectable && !side.channel.finishConnect()) return true
            if (key.isReadable && side.channel.read(side.input) < 0) side.eof = true
            if (key.isWritable) {
                other.input.flip()
                side.channel.write(other.input)
                other.input.compact()
            }
            if (server.channel.isConnected) deadline = now() + IDLE_MS
            side.interests(other)
            other.interests(side)
            return !(side.sentFin && other.sentFin)
        }

        fun answer(path: String, success: () -> Unit): Boolean {
            val reply = response
            if (reply != null) {
                front.channel.write(reply)
                if (reply.hasRemaining()) return true
                success()
                return false
            }
            val buffer = front.input
            val start = buffer.position()
            if (front.channel.read(buffer) < 0) return false
            // Accept only the short, exact GET request after receiving complete headers.
            val data = buffer.array()
            for (i in maxOf(start, 3) until buffer.position()) {
                if (data[i].toInt() != 10 || data[i-1].toInt() != 13 ||
                    data[i-2].toInt() != 10 || data[i-3].toInt() != 13) continue
                val first = String(data, 0, minOf(i, 96), Charsets.US_ASCII).substringBefore("\r\n")
                if (first != "GET $path HTTP/1.1" && first != "GET $path HTTP/1.0") return false
                response = ByteBuffer.wrap(("HTTP/1.1 200 OK\r\nConnection: close\r\nCache-Control: no-store\r\n" +
                    "Content-Type: text/plain\r\nContent-Length: 10\r\n\r\nDroide OK\n").toByteArray())
                front.key.interestOps(SelectionKey.OP_WRITE)
                return true
            }
            return buffer.hasRemaining()
        }

        override fun close() {
            runCatching { front.channel.close() }
            runCatching { back?.channel?.close() }
        }
    }

    internal suspend fun listen(
        ip: Inet4Address, port: Int, destination: InetSocketAddress?, testPath: String?,
        allow: (java.net.InetAddress) -> Boolean, onListening: (Int) -> Unit, onPeer: () -> Unit,
    ) = runInterruptible(Dispatchers.IO) {
        require(ip.isSiteLocalAddress || ip.isLoopbackAddress)
        require((destination == null) != (testPath == null))
        if (destination != null) require(destination.address?.isLoopbackAddress == true &&
            destination.address != TerminalPorts.localhost)
        Selector.open().use { selector ->
            ServerSocketChannel.open().use { listener ->
                listener.configureBlocking(false)
                listener.socket().reuseAddress = true
                listener.bind(InetSocketAddress(ip, port), CLIENT_LIMIT)
                listener.register(selector, SelectionKey.OP_ACCEPT)
                val clients = mutableSetOf<Client>()
                onListening(listener.socket().localPort)
                try {
                    while (!Thread.currentThread().isInterrupted) {
                        val next = clients.minOfOrNull { it.deadline }
                        if (next == null) selector.select() else selector.select(maxOf(1L, next - now()))
                        if (Thread.currentThread().isInterrupted) break
                        val keys = selector.selectedKeys().iterator()
                        while (keys.hasNext()) {
                            val key = keys.next()
                            keys.remove()
                            if (!key.isValid) continue
                            if (key.isAcceptable) {
                                val channel = listener.accept() ?: continue
                                if (clients.size >= CLIENT_LIMIT) {
                                    channel.close()
                                    continue
                                }
                                val client = Client(channel)
                                try {
                                    if (allow(channel.socket().inetAddress)) {
                                        try {
                                            client.start(selector, destination)
                                            clients += client
                                        } catch (lost: java.net.ConnectException) { throw lost }
                                        catch (_: IOException) { /* A disconnected client cannot stop the listener. */ }
                                    }
                                } finally {
                                    if (client !in clients) client.close()
                                }
                            } else {
                                val client = key.attachment() as Client
                                val keep = try {
                                    if (testPath == null) client.pump(key) else client.answer(testPath, onPeer)
                                } catch (lost: java.net.ConnectException) { throw lost }
                                catch (_: IOException) { false }
                                if (!keep) {
                                    client.close()
                                    clients.remove(client)
                                }
                            }
                        }
                        val time = now()
                        clients.removeAll { if (it.deadline <= time) { it.close(); true } else false }
                    }
                } finally {
                    clients.forEach { it.close() }
                }
            }
        }
    }
}
