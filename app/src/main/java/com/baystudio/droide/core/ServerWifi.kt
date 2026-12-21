package com.baystudio.droide.core

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import java.io.IOException
import java.net.Inet4Address
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

internal class WifiChanged : IOException()

/** Only the default Wi-Fi network. Never select cellular, VPN or an interface by name. */
internal interface ServerWifi {
    val changes: Flow<WifiLan?>
    fun current(): WifiLan?

    suspend fun <T> whileCurrent(expected: WifiLan, block: suspend () -> T): T = coroutineScope {
        val observer = launch(start = CoroutineStart.UNDISPATCHED) {
            changes.collect { if (it != expected) throw WifiChanged() }
            throw WifiChanged()
        }
        try {
            if (current() != expected) throw WifiChanged()
            block()
        } finally {
            observer.cancel()
        }
    }
}

internal class AndroidServerWifi(context: Context) : ServerWifi {
    private val manager = context.applicationContext.getSystemService(ConnectivityManager::class.java)

    private fun resolve(network: Network, caps: NetworkCapabilities?, links: LinkProperties?): WifiLan? {
        if (caps == null || links == null || !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
            !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) return null
        val device = links.interfaceName?.takeIf { it.isNotBlank() } ?: return null
        val local = links.linkAddresses.singleOrNull {
            it.address is Inet4Address && it.address.isSiteLocalAddress && it.prefixLength in 8..30
        } ?: return null
        return WifiLan(network.networkHandle, device, local.address as Inet4Address, local.prefixLength)
    }

    override fun current(): WifiLan? = try {
        manager?.run {
            val network = activeNetwork ?: return@run null
            resolve(network, getNetworkCapabilities(network), getLinkProperties(network))
                ?.takeIf { network == activeNetwork }
        }
    } catch (_: RuntimeException) { null }

    // The default callback is scoped to the visible panel or an active listener. Do not call
    // synchronous ConnectivityManager queries from these callbacks or conflate a transient loss.
    override val changes: Flow<WifiLan?> = callbackFlow {
        val cm = manager ?: run { close(); return@callbackFlow }
        val listener = object : ConnectivityManager.NetworkCallback() {
            var selected: Network? = null
            var capabilities: NetworkCapabilities? = null
            var properties: LinkProperties? = null
            var blocked = false
            fun publish(value: WifiLan?) {
                if (trySend(value).isFailure) close(WifiChanged())
            }
            fun update(network: Network) {
                if (properties != null && capabilities != null)
                    publish(if (blocked) null else resolve(network, capabilities, properties))
            }
            override fun onAvailable(network: Network) {
                if (selected != null && selected != network) publish(null)
                selected = network
                properties = null
                capabilities = null
                blocked = false
            }
            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                if (network != selected) return
                capabilities = networkCapabilities
                update(network)
            }
            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                if (network != selected) return
                properties = linkProperties
                update(network)
            }
            override fun onBlockedStatusChanged(network: Network, isBlocked: Boolean) {
                if (network != selected) return
                blocked = isBlocked
                update(network)
            }
            override fun onLost(network: Network) {
                if (network != selected) return
                selected = null
                publish(null)
            }
        }
        try {
            cm.registerDefaultNetworkCallback(listener)
        } catch (_: RuntimeException) {
            trySend(null)
            close()
            return@callbackFlow
        }
        awaitClose { runCatching { cm.unregisterNetworkCallback(listener) } }
    }.distinctUntilChanged()
}
