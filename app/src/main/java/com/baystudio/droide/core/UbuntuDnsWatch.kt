package com.baystudio.droide.core

import android.os.FileObserver
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** One directory subscription for the app's shared Ubuntu, independent of any individual tab. */
internal class UbuntuDnsWatch(
    private val subscribe: (File, (Int, String?) -> Unit) -> AutoCloseable? = WorkspaceDirectoryEvents::subscribe,
    private val settleMillis: Long = 600,
) {
    private var users = 0
    private var worker: Job? = null
    @Volatile private var lastEditNanos = 0L

    fun settling(): Boolean {
        val edit = lastEditNanos
        return edit != 0L && System.nanoTime() - edit in 0 until settleMillis * 1_000_000
    }

    suspend fun hold(
        directory: File,
        onNetworkChange: (() -> Unit) -> AutoCloseable?,
        check: suspend () -> UbuntuGuestDns.Result,
    ) {
        synchronized(this) {
            users++
            if (worker?.isActive != true) {
                worker = CoroutineScope(Dispatchers.IO).launch {
                    try {
                        observe(directory, onNetworkChange, check)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // Admission still inspects the file on devices where observation is unavailable.
                    }
                }
            }
        }
        try {
            awaitCancellation()
        } finally {
            synchronized(this) {
                if (--users == 0) {
                    worker?.cancel()
                    worker = null
                    lastEditNanos = 0
                }
            }
        }
    }

    private suspend fun observe(
        directory: File,
        onNetworkChange: (() -> Unit) -> AutoCloseable?,
        check: suspend () -> UbuntuGuestDns.Result,
    ) {
        if (directory.canonicalFile != directory.absoluteFile) return
        val identity = WorkspaceDirectoryIdentity(directory)
        val changes = Channel<Unit>(Channel.CONFLATED)
        var network: AutoCloseable? = null
        val completed = FileObserver.DELETE or FileObserver.MOVED_FROM or FileObserver.MOVED_TO or FileObserver.CLOSE_WRITE
        val subscription = try {
            subscribe(directory) { event, name ->
                if (name == UbuntuGuestDns.FILE) {
                    // An open writer can temporarily truncate a valid file. Only process completed changes.
                    if (event and FileObserver.MODIFY != 0) lastEditNanos = System.nanoTime()
                    if (event and completed != 0 && changes.trySend(Unit).isSuccess) lastEditNanos = System.nanoTime()
                }
            }
        } catch (_: Exception) {
            null
        }
        try {
            // Close the gap between launch and registration, including attaches during an APT transaction.
            changes.trySend(Unit)
            for (change in changes) {
                do { delay(settleMillis) } while (changes.tryReceive().isSuccess || settling())
                identity.requireCurrent()
                when (check()) {
                    UbuntuGuestDns.Result.OFFLINE, UbuntuGuestDns.Result.PROTECTED -> {
                        if (network == null) network = onNetworkChange { changes.trySend(Unit) }
                    }
                    else -> {
                        network?.close()
                        network = null
                    }
                }
            }
        } finally {
            changes.close()
            try { subscription?.close() } finally { network?.close() }
        }
    }
}
