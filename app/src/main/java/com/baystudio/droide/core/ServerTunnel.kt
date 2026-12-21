package com.baystudio.droide.core

import java.net.Inet4Address
import java.net.InetSocketAddress

/** User-visible recipes only. Never use a host, path or command supplied by terminal output. */
internal class ServerTunnel(endpoint: InetSocketAddress, https: Boolean) {
    init {
        require(endpoint.address is Inet4Address && endpoint.address.isLoopbackAddress &&
            endpoint.address != TerminalPorts.localhost && endpoint.port in 1024..65535)
    }
    private val origin = requireNotNull(endpoint.address.hostAddress)
    private val port = endpoint.port
    val cloudflare = "cloudflared tunnel --url " + TerminalPorts.Hint(port, https).url(origin)

    fun ssh(destination: String, remotePort: Int): String? {
        if (destination.length !in 3..320 || remotePort !in 1024..65535) return null
        val user = destination.substringBefore('@')
        val host = destination.substringAfter('@', "")
        if (!user.matches(Regex("[a-zA-Z0-9_][a-zA-Z0-9_.-]{0,63}")) ||
            host.length !in 1..253 || host.split('.').any {
                !it.matches(Regex("[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?"))
            }) return null
        return "ssh -NT -o ExitOnForwardFailure=yes -o ServerAliveInterval=30 -o ServerAliveCountMax=3 " +
            "-R 127.0.0.1:$remotePort:$origin:$port $destination"
    }
}
