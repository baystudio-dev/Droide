package com.baystudio.droide.core

import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket

/** Output is untrusted. Retain just the scheme and port, never paths, query strings or commands. */
internal object TerminalPorts {
    data class Hint(val port: Int, val https: Boolean = false) {
        fun url(host: String) = (if (https) "https" else "http") + "://$host:$port"
    }

    private val listener = Regex(
        """(?i)(?:^|[\s(\[=])(?:(https?://)?(?:127\.0\.0\.1|localhost|0\.0\.0\.0|\[::1?]):|serving HTTP on [\d.:]+ port |listening on port )([0-9]{1,5})(?=$|[\s/?#),])"""
    )

    fun hints(output: String): List<Hint> {
        val found = linkedMapOf<Int, Hint>()
        for (match in listener.findAll(Ansi.strip(output.takeLast(16_384)))) {
            val port = match.groupValues[2].toInt()
            if (port !in 1..65535) continue
            found.remove(port)
            found[port] = Hint(port, match.groupValues[1].equals("https://", true))
            if (found.size > 6) found.remove(found.keys.first())
        }
        return found.values.toList().asReversed()
    }

    fun invalidBind(output: String): Boolean = output.contains("EADDRNOTAVAIL", ignoreCase = true) ||
        output.contains("Cannot assign requested address", ignoreCase = true)

    enum class Probe { OPEN, REFUSED, UNAVAILABLE }

    /** Explicit, connect-only check of one port on this phone. No DNS, proxy, application bytes or remote scans. */
    fun check(address: InetAddress, port: Int): Probe {
        require(port in 1..65535)
        return try {
            Socket(Proxy.NO_PROXY).use { it.connect(InetSocketAddress(address, port), 450) }
            Probe.OPEN
        } catch (e: java.net.ConnectException) {
            if (e.message.orEmpty().contains("refused", true)) Probe.REFUSED else Probe.UNAVAILABLE
        } catch (_: IOException) {
            Probe.UNAVAILABLE
        } catch (_: SecurityException) {
            Probe.UNAVAILABLE
        }
    }

    val localhost: InetAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
}

internal data class WifiLan(val handle: Long, val device: String, val ip: Inet4Address, val prefix: Int) {
    val host: String get() = requireNotNull(ip.hostAddress)
    init {
        require(device.isNotBlank() && ip.isSiteLocalAddress && prefix in 8..30)
    }

    fun accepts(peer: InetAddress): Boolean {
        if (peer !is Inet4Address || !peer.isSiteLocalAddress || peer == ip) return false
        fun number(value: Inet4Address) = value.address.fold(0) { n, byte -> (n shl 8) or (byte.toInt() and 255) }
        val mask = -1 shl (32 - prefix)
        val client = number(peer)
        val network = number(ip) and mask
        return (client and mask) == network && client != network && client != (network or mask.inv())
    }
}
