package com.baystudio.droide.core

import android.os.FileObserver
import com.baystudio.droide.core.UbuntuGuestDns.Result
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class UbuntuDnsWatchTest {
    @Test fun sharedSubscriptionCoalescesChangesAndStopsAfterLastSession() = runBlocking {
        val etc = Files.createTempDirectory("dns-watch").toFile().canonicalFile
        val subscribed = CompletableDeferred<(Int, String?) -> Unit>()
        val stopped = CompletableDeferred<Unit>()
        val events = Channel<Unit>(Channel.UNLIMITED)
        val count = AtomicInteger()
        val watch = UbuntuDnsWatch({ _, callback ->
            count.incrementAndGet()
            subscribed.complete(callback)
            AutoCloseable { stopped.complete(Unit) }
        }, settleMillis = 40)
        try {
            withTimeout(5_000) {
                fun session() = launch(start = CoroutineStart.UNDISPATCHED) {
                    watch.hold(etc, { error("Healthy DNS should not watch connectivity") }) {
                        events.send(Unit)
                        Result.DEFAULT
                    }
                }
                val terminal = session()
                val acp = session()
                val fileEvent = subscribed.await()
                events.receive()
                assertEquals(1, count.get())
                terminal.cancelAndJoin()
                assertFalse(stopped.isCompleted)
                fileEvent(FileObserver.DELETE, "hosts")
                fileEvent(FileObserver.MODIFY, "resolv.conf")
                delay(130)
                assertTrue(events.tryReceive().isFailure)
                repeat(50) { fileEvent(FileObserver.CLOSE_WRITE, "resolv.conf") }
                fileEvent(FileObserver.MOVED_TO, "resolv.conf")
                events.receive()
                delay(120)
                assertTrue(events.tryReceive().isFailure)
                acp.cancelAndJoin()
                stopped.await()
                fileEvent(FileObserver.DELETE, "resolv.conf")
                delay(100)
                assertTrue(events.tryReceive().isFailure)
            }
        } finally { etc.delete() }
    }

    @Test fun deferredRepairRetriesOnNetworkChangeAndReleasesNetworkCallback() = runBlocking {
        val etc = Files.createTempDirectory("dns-deferred").toFile().canonicalFile
        val network = CompletableDeferred<() -> Unit>()
        val offlineEnded = CompletableDeferred<Unit>()
        val count = AtomicInteger()
        val watch = UbuntuDnsWatch({ _, _ -> AutoCloseable {} }, settleMillis = 15)
        try {
            withTimeout(5_000) {
                val client = launch {
                    watch.hold(etc, { signal ->
                        network.complete(signal)
                        AutoCloseable { offlineEnded.complete(Unit) }
                    }) {
                        if (count.incrementAndGet() == 1) Result.OFFLINE else Result.RESTORED
                    }
                }
                network.await().invoke()
                offlineEnded.await()
                assertEquals(2, count.get())
                client.cancelAndJoin()
            }
        } finally { etc.delete() }
    }
}
