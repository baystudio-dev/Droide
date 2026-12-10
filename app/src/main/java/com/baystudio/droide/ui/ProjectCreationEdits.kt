package com.baystudio.droide.ui

import kotlinx.coroutines.sync.withLock

/** A discard decision applies to the specific buffers shown when New Project was requested. */
class ProjectCreationEdits internal constructor(
    private val state: EditorWorkspaceState,
    private val bridge: ActiveEditorBridge,
    private val saves: EditorSaveCoordinator,
    private val recoveryReady: () -> Boolean,
    private val saveAll: suspend () -> Pair<String, Throwable>?,
    private val persist: suspend () -> Unit,
    private val closeUncreated: (String) -> Unit,
) {
    internal data class Buffer(val path: String, val id: String, val revision: Int, val changeVersion: Int)

    internal fun review(): List<Buffer> {
        bridge.captureForSave()
        val pending = state.allDocuments().filter { it.hasPendingTabWork || it.requiresBufferCapture }
        check(pending.isEmpty() || recoveryReady()) { "Editor recovery is not ready. Try again when it finishes." }
        return pending
            .sortedBy { it.path }.map { Buffer(it.path, it.documentId, it.revision, it.changeVersion) }
    }

    internal suspend fun resolve(reviewed: List<Buffer>, save: Boolean) {
        if (save) {
            saveAll()?.let { (path, cause) -> throw IllegalStateException("Could not save $path. ${cause.message.orEmpty()}", cause) }
        } else {
            state.saveMutex.withLock {
                val documents = reviewed.mapNotNull { state.peek(it.path) }
                val native = documents.filter { it.nativeMutationBinding != null && it.persistenceRequired }
                native.forEach { it.nativeMutationBinding?.prepareDiscard() }
                check(review() == reviewed) { "The edited files changed. Review them again." }
                check(documents.none { it.isSaveInProgress }) { "A file is still being saved. Try again when it finishes." }
                // Publish into the mounted editor before persistence can capture its native buffer again.
                native.forEach { doc -> checkNotNull(doc.nativeMutationBinding).discard(doc) }
                documents.forEach { doc ->
                    if (doc !in native && doc.persistenceRequired) doc.discardUnsaved()
                    // An untitled/new path has no saved file to return to. Close only its editor buffer.
                    if (doc.persistenceRequired) closeUncreated(doc.path)
                }
            }
            saves.finishSavedPathWork(reviewed.map { it.path }).continuationFailure()?.let { (path, cause) ->
                throw IllegalStateException("Could not finish the pending save for $path. ${cause.message.orEmpty()}", cause)
            }
            persist()
        }
        check(review().isEmpty()) { "There are newer edits. Review them before continuing." }
    }
}
