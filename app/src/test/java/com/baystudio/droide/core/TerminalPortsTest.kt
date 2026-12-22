package com.baystudio.droide.core

import org.junit.Assert.*
import org.junit.Test
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.security.MessageDigest

class TerminalPortsTest {
    private fun address(value: String) = InetAddress.getByName(value) as Inet4Address

    @Test fun detectsCommonOutputWithoutReplayingParametersOrCredentials() {
        val output = """
            Serving HTTP on 0.0.0.0 port 8888 (http://0.0.0.0:8888/) ...
            Local: http://localhost:5173/?token=secret
            Listening on port 4444
            https://[::1]:8443/
            curl -v http://127.0.0.1:8888
            http://127.0.0.1:4200@evil.invalid/
            http://evil.invalid:1234 http://127.0.0.1:65536 http://127.0.0.1:0
        """.trimIndent()
        val hints = TerminalPorts.hints(output)
        assertEquals(listOf(8888, 8443, 4444, 5173), hints.map { it.port })
        assertEquals("https://192.168.2.3:8443", hints[1].url("192.168.2.3"))
        assertFalse(hints.toString().contains("secret"))
    }

    @Test fun recognizesARefusedWildcardBindFromCommonServers() {
        for (line in listOf(
            "Error: listen EADDRINUSE: address already in use :::3000",
            "OSError: [Errno 98] Address already in use",
            "[ERROR] [Errno 98] error while attempting to bind on address ('0.0.0.0', 8000): address already in use",
            "Failed to listen on 0.0.0.0:8000 (reason: Address already in use)",
            "Could not create server TCP listening socket *:6379: bind: Address already in use",
            "listen tcp :8080: bind: address already in use",
        )) assertTrue(line, TerminalPorts.addressInUse(line))
        for (line in listOf("", "Listening on port 3000", "connect ECONNREFUSED 127.0.0.1:5432", "Errno 99"))
            assertFalse(line, TerminalPorts.addressInUse(line))
    }

    @Test fun boundedTailAndHints() {
        assertTrue(TerminalPorts.hints("http://localhost:99 " + "a".repeat(200000)).isEmpty())
        assertEquals(listOf(8,7,6,5,4,3), TerminalPorts.hints((1..8).joinToString(" ") {
            "\u001b[31mhttp://localhost:$it/\u001b[0m"
        }).map { it.port })
    }

    @Test fun distinguishesReportedBindFailureFromBusyPort() {
        val example = "OSError: [Errno 99] Cannot assign requested address"
        assertTrue(TerminalPorts.invalidBind(example))
        assertTrue(TerminalFailureDiagnostics.hint(1, example, "python3")!!.contains("Ports"))
        assertTrue(TerminalFailureDiagnostics.hint(1, "EADDRINUSE", "node")!!.contains("occupied"))
        assertNull(TerminalFailureDiagnostics.hint(0, example, "echo"))
    }

    @Test fun onlyPeersOnTheSelectedSubnetAreAccepted() {
        val lan = WifiLan(1, "wlan0", address("192.168.8.130"), 25)
        assertTrue(lan.accepts(address("192.168.8.254")))
        for (peer in listOf("192.168.8.130","192.168.8.128","192.168.8.255","192.168.8.127",
            "192.168.9.130","127.0.0.1","1.1.1.1","::1")) assertFalse(peer, lan.accepts(InetAddress.getByName(peer)))
        assertTrue(runCatching { lan.copy(ip = address("1.1.1.1")) }.isFailure)
        assertTrue(runCatching { lan.copy(prefix = 0) }.isFailure)
    }

    @Test fun tunnelRecipesArePinnedToLocalOriginAndNeverAcceptShellArguments() {
        val recipe = ServerTunnel(InetSocketAddress("127.3.2.1", 5173), false)
        assertEquals("cloudflared tunnel --url http://127.3.2.1:5173", recipe.cloudflare)
        val ssh = recipe.ssh("dev@my-vps.example", 12345)!!
        assertTrue(ssh.contains("-R 127.0.0.1:12345:127.3.2.1:5173 dev@my-vps.example"))
        assertTrue(ssh.contains("ExitOnForwardFailure=yes"))
        for (name in listOf("-o@foo","foo@bar;id","foo@bar\n","foo@a.b &","user@example.com -v",
            "a@b@c","a@-bad","a@","user@host:22","a@b..c","a@$(id)")) assertNull(name, recipe.ssh(name, 2000))
        assertNull(recipe.ssh("user@host",0))
        assertTrue(runCatching { ServerTunnel(InetSocketAddress("127.0.0.1",8888), false) }.isFailure)
    }

    @Test fun qrMatchesIndependentVersionThreeReferenceIncludingPaddingAndQuietZone() {
        val hashes = mapOf(
            "http://192.168.1.23:8889" to "85c8fc3bf4db27099cb0b9a1895dbcb64ee5950ec999a203484fbcea51f421e1",
            "http://192.168.200.252:60123/bd410aa4-4cf" to "7abf0878b5232ec2f83fdfd58b091b046a9f5a171f6ec1be732cc5ccaf314a88",
            "https://10.1.0.1:12345" to "904a867e57f13d6f5a63a53f34a984aab5c4511c7c8241c83b590856dd8ae40e"
        )
        assertEquals(4, LanQr.MARGIN)
        hashes.forEach { (url, expected) ->
            val data = LanQr.encode(url).joinToString("") { if (it) "1" else "0" }
            assertEquals(expected, MessageDigest.getInstance("SHA-256").digest(data.toByteArray())
                .joinToString("") { "%02x".format(it) })
        }
        assertTrue(runCatching { LanQr.encode("a".repeat(54)) }.isFailure)
    }

    @Test fun outgoingConnectionFailureIsNotReportedAsAnInvalidBind() {
        val outgoing = """
            Error: connect EADDRNOTAVAIL 2606:4700::6810:1822:443 - Local (:::0)
              code: 'EADDRNOTAVAIL',
              syscall: 'connect',
            npm error code EADDRNOTAVAIL
            curl: (7) Failed to connect to example.test port 443: Cannot assign requested address
            Failed to establish a new connection: [Errno 99] Cannot assign requested address
            dial tcp [2001:db8::1]:443: connect: cannot assign requested address
            java.net.ConnectException: Cannot assign requested address
        """.trimIndent()
        assertFalse(TerminalPorts.invalidBind(outgoing))
        assertNull(TerminalFailureDiagnostics.hint(1, outgoing, "npm install"))
        for (bind in listOf(
            "Error: listen EADDRNOTAVAIL: address not available 192.168.1.9:3000",
            "[Errno 99] error while attempting to bind on address ('192.168.1.9', 8000): cannot assign requested address",
            "Failed to listen on 192.168.1.9:8000 (reason: Cannot assign requested address)",
            "listen tcp 192.168.1.9:8080: bind: cannot assign requested address",
        )) assertTrue(bind, TerminalPorts.invalidBind(outgoing + "\n" + bind))
    }
}
