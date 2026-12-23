package com.baystudio.droide.core

/** Stored history entries never change, so only the first save that contains one reads its content.
 * Opening, sending, compacting and forking do not use this and still verify everything. */
internal class TypedChatAdmission {
    private data class Owner(val session: String, val target: TypedChatTarget)
    private var owner: Owner? = null
    private var admitted: Set<TypedChatEntry> = emptySet()
    private var generation = 0L

    @Synchronized fun clear() { owner = null; admitted = emptySet(); generation++ }

    fun verify(checkpoint: TypedChatCheckpoint, sessionId: String, checkActive: () -> Unit, history: () -> TypedChatHistory) {
        checkActive()
        val current = Owner(PathSecurity.safeLeafName(sessionId), checkpoint.target)
        val entries = TypedChatHistory.storedEntries(checkpoint)
        val (known, epoch) = synchronized(this) { (if (owner == current) admitted else emptySet()) to generation }
        val added = entries.filterNot { it in known }
        if (added.isNotEmpty()) {
            val source = history()
            added.forEach { checkActive(); source.verifyStored(it, sessionId, checkpoint.target) }
        }
        synchronized(this) { if (generation == epoch) { owner = current; admitted = entries } }
    }
}
