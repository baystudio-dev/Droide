package com.baystudio.droide.ui

/** Exact document/view binding. All callbacks run synchronously on the editor owner. */
internal class EditorNativeMutationBinding(
    val owner: Any,
    private val isCurrent: () -> Boolean,
    private val captureSettled: () -> Unit,
    private val replaceAndPublish: (String, String, () -> Unit) -> Unit,
    private val editAllowed: () -> Boolean = { true },
) {
    private var applying = false

    private fun requireOwner(restoring: Boolean) {
        check(isCurrent() && (restoring || editAllowed())) { "Native editor ownership changed" }
        check(!applying) { "Native editor mutation is still publishing" }
    }
    fun requireCaptureAllowed() = requireOwner(restoring = false)

    fun prepare() = prepare(restoring = false)

    fun prepareDiscard() = prepare(restoring = true)

    private fun prepare(restoring: Boolean) {
        requireOwner(restoring)
        captureSettled()
        requireOwner(restoring)
    }

    fun apply(before: String, after: String, publish: () -> Unit) {
        replace(before, after, restoring = false, publish)
    }

    /** Explicitly discarding may also restore a dirty tab in Review Mode to its saved revision. */
    fun discard(document: EditorDocument) {
        check(document.nativeMutationBinding === this) { "The editor changed before discard" }
        replace(document.content, document.savedContent, restoring = true, document::discardUnsaved)
    }

    private fun replace(before: String, after: String, restoring: Boolean, publish: () -> Unit) {
        requireOwner(restoring)
        applying = true
        var published = false
        var publicationOpen = true
        try {
            replaceAndPublish(before, after) {
                check(publicationOpen) { "Native editor publication callback expired" }
                check(isCurrent() && (restoring || editAllowed())) { "Native editor ownership changed before publication" }
                check(!published) { "Native editor mutation published twice" }
                published = true
                publish()
            }
            check(published) { "Native editor mutation was not published" }
            check(isCurrent() && (restoring || editAllowed())) { "Native editor ownership changed during publication" }
        } finally {
            publicationOpen = false
            applying = false
        }
    }
}
