package com.baystudio.droide.core

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred

/** Follows one chat submission from local history admission to its exact session/prompt reply.
 * The UI requests Stop on this object even before bootstrap has supplied a session ID. */
internal class AcpPromptTurn : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<AcpPromptTurn>

    sealed interface Delivery {
        data object Unsent : Delivery
        data object Untracked : Delivery
        class Dispatched(private val cancelNative: suspend () -> Unit) : Delivery {
            private val reply = CompletableDeferred<Unit>()
            val acknowledged get() = reply.isCompleted && !reply.isCancelled

            fun acknowledge() { reply.complete(Unit) }
            fun endRequest() { if (!reply.isCompleted) reply.cancel() }

            suspend fun cancelAndAwait() {
                if (!reply.isCompleted) cancelNative()
                reply.await()
            }
        }
    }

    @Volatile private var delivery: Delivery = Delivery.Unsent
    @Volatile private var stopped = false
    val stoppedBeforeSend get() = stopped && delivery === Delivery.Unsent
    val acknowledged get() = (delivery as? Delivery.Dispatched)?.acknowledged == true
    val stoppedWithoutReply get() = stopped && delivery is Delivery.Dispatched && !acknowledged

    @Synchronized fun enterBackend() {
        requireRunning()
        delivery = Delivery.Untracked
    }

    @Synchronized fun trackTransport() {
        delivery = Delivery.Unsent
        requireRunning()
    }

    /** Called under the ACP writer lock, immediately before the first possible prompt byte. */
    @Synchronized fun dispatch(cancelNative: suspend () -> Unit, admit: () -> Unit) {
        requireRunning()
        admit()
        delivery = Delivery.Dispatched(cancelNative)
    }

    fun acknowledge() { (delivery as? Delivery.Dispatched)?.acknowledge() }
    fun endRequest() { (delivery as? Delivery.Dispatched)?.endRequest() }

    @Synchronized fun requestStop(): Delivery {
        stopped = true
        return delivery
    }

    private fun requireRunning() {
        if (stopped) throw CancellationException("Chat stopped before dispatch")
    }
}
