package com.baystudio.droide.core

import com.baystudio.droide.BuildConfig
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.suspendCancellableCoroutine
import okio.buffer
import okio.source
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Bound before the user opens their browser. Only the login coroutine owns the listener. */
internal class OpenRouterLoopback(port: Int) : Closeable {
    private val server = ServerSocket(port, 4, InetAddress.getByName("127.0.0.1"))
    private val client = AtomicReference<Socket?>()
    val port get() = server.localPort

    override fun close() {
        runCatching { server.close() }
        runCatching { client.getAndSet(null)?.close() }
    }

    // The caller runs on Dispatchers.IO. Closing both sockets interrupts accept and a partial request.
    suspend fun receive(attempt: OpenRouterLogin.Attempt): String = suspendCancellableCoroutine { result ->
        result.invokeOnCancellation { close() }
        try {
            while (result.isActive) {
                val socket = server.accept()
                client.set(socket)
                socket.use {
                    if (!result.isActive) return@use
                    val target = try { readTarget(socket) } catch (_: IOException) { null }
                    val code = try { target?.let(attempt::callbackCode) } catch (denied: OpenRouterLogin.Denied) {
                        respond(socket, attempt.state)
                        throw denied
                    }
                    respond(socket, code?.let { attempt.state })
                    if (code != null) {
                        result.resume(code)
                        return@suspendCancellableCoroutine
                    }
                }
                client.compareAndSet(socket, null)
            }
        } catch (error: Exception) {
            if (result.isActive) result.resumeWithException(error)
        }
    }

    private fun readTarget(socket: Socket): String? {
        if (!socket.inetAddress.isLoopbackAddress) return null
        socket.soTimeout = 2500
        val input = socket.source().buffer()
        input.timeout().deadline(3, java.util.concurrent.TimeUnit.SECONDS)
        val request = input.readUtf8LineStrict(8192).split(' ')
        if (request.size != 3 || request[0] != "GET" || request[2] != "HTTP/1.1") return null
        var hostSeen = false
        var budget = 16_384L
        while (budget > 0) {
            val header = input.readUtf8LineStrict(budget)
            if (header.isEmpty()) return request[1].takeIf { hostSeen }
            budget -= header.length + 2
            if (header.substringBefore(':').equals("Host", ignoreCase = true)) {
                if (hostSeen || header.substringAfter(':').trim() != "localhost:$port") return null
                hostSeen = true
            }
        }
        return null
    }

    private fun respond(socket: Socket, ticket: String?) {
        val body = if (ticket == null) "" else {
            // Only a one-use foreground hint reaches Android. The code is never forwarded to another app.
            returnTicket.set(ReturnTicket(ticket, System.nanoTime()))
            val link = "intent://openrouter/return?ticket=$ticket#Intent;scheme=com.baystudio.droide.oauth;package=${BuildConfig.APPLICATION_ID};end"
            val back = if (Locale.getDefault().language == "id") "Kembali ke Droide" else "Return to Droide"
            """<!doctype html><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
                <title>Droide</title><style>body{font:18px system-ui;text-align:center;padding:22vh 1rem;background:#10141c;color:white}
                a{display:inline-block;padding:14px 22px;border-radius:24px;background:#75beff;color:#102338;text-decoration:none}</style>
                <h2>Droide</h2><a href="$link">$back</a><script>history.replaceState(null,"","/");location.replace("$link")</script>"""
        }
        val bytes = body.toByteArray()
        val status = if (ticket == null) "404 Not Found" else "200 OK"
        val headers = "HTTP/1.1 $status\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${bytes.size}\r\n" +
            "Cache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nX-Frame-Options: DENY\r\nConnection: close\r\n\r\n"
        // The browser may close the tab after sending its grant.
        try {
            socket.getOutputStream().apply { write(headers.toByteArray()); write(bytes); flush() }
        } catch (_: IOException) { }
    }

    private class ReturnTicket(val value: String, val created: Long)

    companion object {
        private val returnTicket = AtomicReference<ReturnTicket?>()

        fun claimReturn(uri: String): Boolean {
            val ticket = returnTicket.get() ?: return false
            return uri == "com.baystudio.droide.oauth://openrouter/return?ticket=${ticket.value}" &&
                System.nanoTime() - ticket.created in 0L..120_000_000_000L &&
                returnTicket.compareAndSet(ticket, null)
        }
    }
}
