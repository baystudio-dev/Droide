package com.baystudio.droide.core.storage

import java.text.Normalizer
import java.util.Locale
import kotlinx.coroutines.CompletableDeferred

/** Acquires all paths for an operation together. Reads of another file do not queue behind a transfer. */
internal object StorageOperationLocks {
    private class Request(val reads: Set<String>, val writes: Set<String>) {
        val done = CompletableDeferred<Unit>()
        fun conflicts(other: Request): Boolean =
            writes.any { write -> other.reads.any { inside(it, write) } ||
                other.writes.any { inside(it, write) || inside(write, it) } } ||
                other.writes.any { write -> reads.any { inside(it, write) } }

        private fun inside(path: String, parent: String) = path == parent || path.startsWith("$parent/")
    }

    private val queue = mutableListOf<Request>()

    suspend fun <T> withPaths(reads: Set<String>, writes: Set<String>, action: suspend () -> T): T {
        // Shared volumes can fold case and Unicode. Conservatively serialize equivalent spellings.
        fun key(path: String) = Normalizer.normalize(path.uppercase(Locale.ROOT), Normalizer.Form.NFC)
        val request = Request(reads.mapTo(mutableSetOf(), ::key), writes.mapTo(mutableSetOf(), ::key))
        val prior = synchronized(queue) {
            queue.filter(request::conflicts).map { it.done }.also { queue.add(request) }
        }
        try {
            prior.forEach { it.await() }
            return action()
        } finally {
            synchronized(queue) { queue.remove(request) }
            request.done.complete(Unit)
        }
    }
}
