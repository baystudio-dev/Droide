package com.baystudio.droide.core

import com.baystudio.droide.core.UbuntuGuestDns.Network
import com.baystudio.droide.core.UbuntuGuestDns.Request
import com.baystudio.droide.core.UbuntuGuestDns.Result
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Test

class UbuntuGuestDnsTest {
    private class Guest(val root: File) {
        val etc = root.resolve("etc").apply { mkdir() }
        val file = etc.resolve("resolv.conf")
        var dns = UbuntuGuestDns()
        var owner: String? = null
        var network = Network.AVAILABLE
        var policyReads = 0
        var records = 0

        fun check(request: Request = Request.ADMISSION, checkpoint: () -> Unit = {}) = dns.reconcile(
            etc, { owner }, { owner = it; records++ }, { policyReads++; network }, request, checkpoint,
        )
    }

    private fun fixture(test: Guest.() -> Unit) {
        val root = Files.createTempDirectory("guest dns ").toFile().canonicalFile
        try { Guest(root).test() } finally { PathSecurity.deleteTreeNoFollow(root) }
    }

    @Test fun existingInstallationAndWarmDeletionRecoverExactlyOnce() = fixture {
        assertEquals(Result.MISSING, check(Request.INSPECT))
        assertFalse(file.exists())
        assertEquals(Result.RESTORED, check())
        assertEquals("nameserver 1.1.1.1\nnameserver 8.8.8.8\n", file.readText())
        val modified = file.lastModified()
        repeat(100) { assertEquals(Result.DEFAULT, check()) }
        assertEquals(modified, file.lastModified())
        assertEquals(1, records)
        assertEquals(1, policyReads)
        assertTrue(file.delete())
        assertEquals(Result.RESTORED, check())
        assertEquals(UbuntuGuestDns.DEFAULTS, file.readText())
        assertEquals(listOf(file.name), etc.list()!!.toList())
    }

    @Test fun emptyOrTruncatedManagedFileSurvivesRestartAndKeepsItsMode() = fixture {
        file.writeText(UbuntuGuestDns.DEFAULTS)
        Files.setPosixFilePermissions(file.toPath(), PosixFilePermissions.fromString("rw-------"))
        assertEquals(Result.DEFAULT, check())
        for (damage in listOf("", "nameserver 1.1.")) {
            file.writeText(damage)
            dns = UbuntuGuestDns()
            assertEquals(Result.INCOMPLETE, check(Request.INSPECT))
            assertEquals(Result.RESTORED, check())
            assertEquals(UbuntuGuestDns.DEFAULTS, file.readText())
            assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file.toPath())))
        }
        assertEquals(listOf(file.name), etc.list()!!.toList())
    }

    @Test fun manualConfigurationAndItsDeletionRequireAnExplicitDecision() = fixture {
        file.writeText(UbuntuGuestDns.DEFAULTS)
        assertEquals(Result.DEFAULT, check())
        for (custom in listOf("nameserver 1.1.1.1\n", "nameserver 10.0.0.1\nsearch office\n", "#".repeat(200_000))) {
            file.writeText(custom)
            assertEquals(Result.CUSTOM, check(Request.CHANGE))
            assertEquals(Result.CUSTOM, check(Request.REPAIR))
            assertEquals(custom, file.readText())
        }
        assertTrue(file.delete())
        dns = UbuntuGuestDns()
        assertEquals(Result.CUSTOM_MISSING, check())
        assertEquals(0, policyReads)
        assertFalse(file.exists())
        assertEquals(Result.RESTORED, check(Request.REPAIR))
    }

    @Test fun unrecognizedEmptyFileIsOnlyRepairedOnRequest() = fixture {
        file.writeText("")
        assertEquals(Result.UNKNOWN_EMPTY, check())
        assertEquals(0, file.length())
        assertEquals(Result.RESTORED, check(Request.REPAIR))
        assertEquals(UbuntuGuestDns.DEFAULTS, file.readText())
    }

    @Test fun offlineAndProtectedNetworksDeferWritesEvenForExplicitRetry() = fixture {
        for (policy in listOf(Network.OFFLINE, Network.PROTECTED)) {
            network = policy
            val deferred = if (policy == Network.OFFLINE) Result.OFFLINE else Result.PROTECTED
            assertEquals(deferred, check())
            assertEquals(deferred, check(Request.REPAIR))
            assertFalse(file.exists())
        }
        network = Network.AVAILABLE
        assertEquals(Result.RESTORED, check(Request.CHANGE))
        assertEquals(Result.DEFAULT, check(Request.CHANGE))
    }

    @Test fun linksDirectoriesAndRedirectedParentsAreNeverWrittenThrough() = fixture {
        val outside = root.resolve("outside").apply { mkdir() }
        val target = outside.resolve("resolv.conf")
        Files.createSymbolicLink(file.toPath(), target.toPath())
        assertEquals(Result.BROKEN_LINK, check())
        assertEquals(Result.BROKEN_LINK, check(Request.REPAIR))
        assertFalse(target.exists())
        target.writeText("")
        assertEquals(Result.BROKEN_LINK, check(Request.REPAIR))
        assertTrue(file.delete())
        Files.createSymbolicLink(file.toPath(), etc.toPath().relativize(target.toPath()))
        assertEquals(Result.LINKED, check(Request.REPAIR))
        assertTrue(file.delete())
        Files.createLink(file.toPath(), target.toPath())
        assertEquals(Result.FAILED, check(Request.REPAIR))
        assertTrue(file.delete())
        assertTrue(file.mkdir())
        assertEquals(Result.UNSAFE, check())
        assertTrue(file.delete())
        assertTrue(etc.delete())
        Files.createSymbolicLink(etc.toPath(), outside.toPath())
        assertEquals(Result.UNSAFE, check(Request.REPAIR))
        assertEquals("", target.readText())
    }

    @Test fun aWriterWinningDuringStagingIsPreserved() = fixture {
        var calls = 0
        assertEquals(Result.FAILED, check {
            if (++calls == 2) file.writeText("nameserver 10.9.0.1\n")
        })
        assertEquals("nameserver 10.9.0.1\n", file.readText())
        assertEquals(listOf(file.name), etc.list()!!.toList())
    }

    @Test fun cancellationAndReadOnlyFilesPreservePriorState() = fixture {
        file.writeText(UbuntuGuestDns.DEFAULTS)
        assertEquals(Result.DEFAULT, check())
        file.writeText("")
        var calls = 0
        assertThrows(CancellationException::class.java) {
            check { if (++calls == 2) throw CancellationException("closed") }
        }
        assertEquals(listOf(file.name), etc.list()!!.toList())
        Files.setPosixFilePermissions(file.toPath(), PosixFilePermissions.fromString("r--r--r--"))
        assertEquals(Result.FAILED, check())
        assertEquals("", file.readText())
    }
}
