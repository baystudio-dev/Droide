package com.baystudio.droide.core

import android.app.Application
import android.net.ConnectivityManager
import android.net.LinkAddress
import android.net.LinkProperties
import android.net.NetworkCapabilities
import java.net.InetAddress
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.channels.Channel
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
@Config(sdk = [29,35], application = Application::class)
class ServerWifiTest {
    private fun links(ip: String): LinkProperties = LinkProperties().apply {
        ReflectionHelpers.callInstanceMethod<Unit>(this, "setInterfaceName",
            ReflectionHelpers.ClassParameter.from(String::class.java, "wlan0"))
        ReflectionHelpers.callInstanceMethod<Boolean>(this, "addLinkAddress",
            ReflectionHelpers.ClassParameter.from(LinkAddress::class.java, ReflectionHelpers.callConstructor(LinkAddress::class.java,
                ReflectionHelpers.ClassParameter.from(InetAddress::class.java, InetAddress.getByName(ip)),
                ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType!!, 24))))
    }

    @Test fun localWifiNeedsNoInternetAndObserverReleasesOnDismiss() = runBlocking {
        val app = RuntimeEnvironment.getApplication() as Application
        val manager = app.getSystemService(ConnectivityManager::class.java)!!
        val network = checkNotNull(manager.activeNetwork)
        val caps = ShadowNetworkCapabilities.newInstance()
        shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        val info = links("192.168.10.21")
        val cm = shadowOf(manager)
        cm.setNetworkCapabilities(network, caps)
        cm.setLinkProperties(network, info)
        val wifi = AndroidServerWifi(app)
        assertEquals("192.168.10.21", wifi.current()?.host)
        val old = cm.networkCallbacks.toSet()
        val events = Channel<WifiLan?>(10)
        val job = launch { wifi.changes.collect { events.send(it) } }
        try {
            withTimeout(4000) {
                while (cm.networkCallbacks.toSet() == old) yield()
                val cb = (cm.networkCallbacks.toSet() - old).single()
                cb.onAvailable(network)
                cb.onCapabilitiesChanged(network, caps)
                cb.onLinkPropertiesChanged(network, info)
                assertEquals(wifi.current(), events.receive())
                cb.onLinkPropertiesChanged(network, links("192.168.10.22"))
                assertEquals("192.168.10.22", events.receive()?.host)
                cb.onBlockedStatusChanged(network, true)
                assertNull(events.receive())
                cb.onBlockedStatusChanged(network, false)
                assertNotNull(events.receive())
                shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_VPN)
                cb.onCapabilitiesChanged(network, caps)
                assertNull(events.receive())
                assertNull(wifi.current())
            }
        } finally { job.cancelAndJoin() }
        assertEquals(old, cm.networkCallbacks.toSet())
    }
}
