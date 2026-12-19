package com.baystudio.droide.core

import android.app.Application
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.NetworkCapabilities
import com.baystudio.droide.core.UbuntuGuestDns.Result
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class UbuntuDnsSessionTest {
    @Test fun activeGuestRepairsADeletionAfterThePackageLockAndHonorsVpn() = runBlocking {
        val app = RuntimeEnvironment.getApplication() as Application
        ApplicationWorkAdmission.initialize(app)
        ApplicationWorkAdmission.reopenFromUser()
        val manager = app.getSystemService(ConnectivityManager::class.java)!!
        val network = checkNotNull(manager.activeNetwork)
        val capabilities = ShadowNetworkCapabilities.newInstance()
        val shadow = shadowOf(capabilities)
        shadow.addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadow.addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        shadow.addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        val links = LinkProperties()
        shadowOf(manager).setLinkProperties(network, links)
        shadowOf(manager).setNetworkCapabilities(network, capabilities)
        val etc = File(app.filesDir.canonicalFile, "guest/${FoundryUbuntuGuestEnvironmentSpec.ROOT_DIR}/rootfs/etc")
        etc.mkdirs()
        val file = etc.resolve("resolv.conf")
        file.writeText(UbuntuGuestDns.DEFAULTS)
        val gate = FoundryUbuntuGuestMutationGate.mutex
        val monitor = UbuntuDnsRecovery.watchSessions(app, this)
        try {
            withTimeout(12_000) {
                withContext(Dispatchers.IO) { gate.withLock { UbuntuDnsRecovery.onAdmission(app, etc) {} } }
                delay(1_000)
                gate.withLock {
                    assertTrue(file.delete())
                    delay(900)
                    assertFalse(file.exists())
                    assertEquals(Result.BUSY, UbuntuDnsRecovery.check(app, repair = true))
                }
                while (UbuntuDnsRecovery.notice.value != Result.RESTORED) delay(20)
                assertEquals(UbuntuGuestDns.DEFAULTS, file.readText())
                shadow.addTransportType(NetworkCapabilities.TRANSPORT_VPN)
                shadowOf(manager).setNetworkCapabilities(network, capabilities)
                assertTrue(file.delete())
                while (UbuntuDnsRecovery.notice.value != Result.PROTECTED) delay(20)
                assertFalse(file.exists())
                shadow.removeTransportType(NetworkCapabilities.TRANSPORT_VPN)
                shadowOf(manager).setNetworkCapabilities(network, capabilities)
                while (shadowOf(manager).networkCallbacks.isEmpty()) delay(20)
                shadowOf(manager).networkCallbacks.toList().forEach { it.onCapabilitiesChanged(network, capabilities) }
                while (UbuntuDnsRecovery.notice.value != Result.RESTORED) delay(20)
                assertEquals(UbuntuGuestDns.DEFAULTS, file.readText())
                while (shadowOf(manager).networkCallbacks.isNotEmpty()) delay(20)
                ReflectionHelpers.callInstanceMethod<Unit>(links, "setUsePrivateDns",
                    ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType, true))
                shadowOf(manager).setLinkProperties(network, links)
                assertTrue(file.delete())
                while (UbuntuDnsRecovery.notice.value != Result.PROTECTED) delay(20)
                assertFalse(file.exists())
                // A package can install its own DNS configuration before the connection changes.
                while (shadowOf(manager).networkCallbacks.isEmpty()) delay(20)
                val custom = etc.resolve("manual")
                custom.writeText("nameserver 10.0.0.10\n")
                assertTrue(custom.renameTo(file))
                shadowOf(manager).setLinkProperties(network, LinkProperties())
                shadowOf(manager).networkCallbacks.toList().forEach { it.onLinkPropertiesChanged(network, LinkProperties()) }
                while (UbuntuDnsRecovery.notice.value != null) delay(20)
                assertEquals("nameserver 10.0.0.10\n", file.readText())
            }
        } finally {
            monitor.cancelAndJoin()
            ApplicationWorkAdmission.closeForExit()
        }
    }
}
