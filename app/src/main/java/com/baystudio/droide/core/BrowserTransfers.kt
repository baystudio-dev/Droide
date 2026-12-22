package com.baystudio.droide.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** The accepted download of one browser. Its workspace owns it, so rotation or a hidden browser cannot stop it. */
internal class BrowserTransfers {
    class Outcome(val fileName: String, val failure: Exception?)

    private val owner = SupervisorJob()
    private var transfer: Job? = null
    private val _active = MutableStateFlow(false)
    val active: StateFlow<Boolean> = _active.asStateFlow()
    private val _outcome = MutableStateFlow<Outcome?>(null)
    val outcome: StateFlow<Outcome?> = _outcome.asStateFlow()

    fun start(fileName: String, save: suspend () -> Unit) {
        if (!_active.compareAndSet(expect = false, update = true)) return
        _outcome.value = null
        transfer = CoroutineScope(owner + Dispatchers.Main.immediate).launch {
            val failure = try { save(); null }
                catch (timeout: TimeoutCancellationException) { timeout }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) { failure }
            _outcome.value = Outcome(fileName, failure)
        }.also { it.invokeOnCompletion { _active.value = false } }
    }

    fun consume(shown: Outcome) { _outcome.compareAndSet(shown, null) }
    fun cancel() { transfer?.cancel() }
    fun close() = owner.cancel()
    suspend fun closeAndJoin() = owner.cancelAndJoin()
}
