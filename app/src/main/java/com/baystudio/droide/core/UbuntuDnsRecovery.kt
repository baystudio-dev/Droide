package com.baystudio.droide.core

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import com.baystudio.droide.core.UbuntuGuestDns.Request
import com.baystudio.droide.core.UbuntuGuestDns.Result
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Only local file damage can trigger a write. Network state can defer a repair, never cause one. */
internal object UbuntuDnsRecovery {
    private val dns = UbuntuGuestDns()
    private val watch = UbuntuDnsWatch()
    private val current = MutableStateFlow<Result?>(null)
    val notice: StateFlow<Result?> = current
    private var lastProblem: Result? = null
    @Volatile private var restoredAt = 0L

    fun dismiss(result: Result): Boolean = current.compareAndSet(result, null) &&
        (result != Result.RESTORED || System.nanoTime() - restoredAt in 0..15_000_000_000L)

    private fun record(result: Result) {
        when (result) {
            Result.DEFAULT -> {
                lastProblem = null
                if (current.value != Result.RESTORED) current.value = null
            }
            Result.CUSTOM, Result.LINKED -> {
                lastProblem = null
                current.value = null
            }
            Result.RESTORED -> {
                lastProblem = null
                restoredAt = System.nanoTime()
                current.value = result
            }
            else -> if (lastProblem != result) {
                lastProblem = result
                current.value = result
            }
        }
    }

    private fun directory(app: Context) =
        File(app.filesDir.canonicalFile, "guest/${FoundryUbuntuGuestEnvironmentSpec.ROOT_DIR}/rootfs/etc")

    /** Already inside the mutation gate. The cached admission path costs one file stat. */
    suspend fun onAdmission(app: Context, etc: File, checkCancelled: () -> Unit) {
        if (!watch.settling()) reconcile(app, etc, Request.ADMISSION, checkCancelled)
    }

    fun watchSessions(app: Context, scope: CoroutineScope): Job = scope.launch(Dispatchers.IO) {
        try {
            val etc = directory(app)
            val epoch = ApplicationWorkAdmission.requireOpen()
            watch.hold(etc, { signal -> subscribeNetwork(app, signal) }) {
                FoundryUbuntuGuestMutationGate.mutex.withLock {
                    reconcile(app, etc, Request.CHANGE) {
                        if (!ApplicationWorkAdmission.isCurrentOpen(epoch)) throw CancellationException("Ubuntu session ended")
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Optional observation cannot terminate an interactive session.
        }
    }

    suspend fun check(context: Context, repair: Boolean): Result = withContext(Dispatchers.IO) {
        val gate = FoundryUbuntuGuestMutationGate.mutex
        if (!gate.tryLock()) return@withContext Result.BUSY
        try {
            val app = context.applicationContext
            if (!ApplicationWorkAdmission.isOpen || watch.settling()) return@withContext Result.BUSY
            val result = reconcile(app, directory(app), if (repair) Request.REPAIR else Request.INSPECT) {
                check(ApplicationWorkAdmission.isOpen)
            }
            if (result == Result.MISSING || result == Result.INCOMPLETE) {
                when (networkPolicy(app)) {
                    UbuntuGuestDns.Network.PROTECTED -> Result.PROTECTED
                    UbuntuGuestDns.Network.OFFLINE -> Result.OFFLINE
                    UbuntuGuestDns.Network.AVAILABLE -> result
                }
            } else result
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            Result.FAILED
        } finally {
            gate.unlock()
        }
    }

    private suspend fun reconcile(app: Context, etc: File, request: Request, checkCancelled: () -> Unit): Result {
        val context = currentCoroutineContext()
        val preferences by lazy { app.getSharedPreferences("ubuntu_dns_v1", Context.MODE_PRIVATE) }
        val result = dns.reconcile(
            etc = etc,
            owner = { preferences.getString("owner", null) },
            remember = { check(preferences.edit().putString("owner", it).commit()) },
            network = { networkPolicy(app) },
            request = request,
            checkCancelled = { context.ensureActive(); checkCancelled() },
        )
        if (request != Request.INSPECT) record(result)
        return result
    }

    private fun networkPolicy(app: Context): UbuntuGuestDns.Network {
        val manager = app.getSystemService(ConnectivityManager::class.java) ?: return UbuntuGuestDns.Network.PROTECTED
        val active = manager.activeNetwork ?: return UbuntuGuestDns.Network.OFFLINE
        val capabilities = manager.getNetworkCapabilities(active) ?: return UbuntuGuestDns.Network.OFFLINE
        val links = manager.getLinkProperties(active) ?: return UbuntuGuestDns.Network.PROTECTED
        return when {
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
                !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) ||
                links.isPrivateDnsActive || links.privateDnsServerName != null -> UbuntuGuestDns.Network.PROTECTED
            !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ||
                !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) -> UbuntuGuestDns.Network.OFFLINE
            else -> UbuntuGuestDns.Network.AVAILABLE
        }
    }

    private fun subscribeNetwork(app: Context, signal: () -> Unit): AutoCloseable? {
        val manager = app.getSystemService(ConnectivityManager::class.java) ?: return null
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) = signal()
            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) = signal()
        }
        try {
            manager.registerDefaultNetworkCallback(callback)
        } catch (_: RuntimeException) {
            return null
        }
        return AutoCloseable { runCatching { manager.unregisterNetworkCallback(callback) } }
    }
}
