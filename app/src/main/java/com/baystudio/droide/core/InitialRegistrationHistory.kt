package com.baystudio.droide.core

/** File identities observed for one read-only check of a completed first registration.
 * These bindings never authorize a write or survive the startup check. */
internal class InitialRegistrationHistory(val witness: String) {
    private val observed = mutableMapOf<String, String>()
    private var copiedTree = false

    fun observeMembership(root: String, currentRoot: String, parent: String, currentParent: String,
                          member: String, currentMember: String) {
        check(root != currentRoot || parent != currentParent || member != currentMember)
        // The witness is the only file that stores its own old key. Reject malformed
        // keys and keys from another volume even when its generation is valid.
        check(FILE_KEY.matches(member) && member.substringBefore(',') == parent.substringBefore(','))
        observe(root, currentRoot)
        observe(parent, currentParent)
        observe(member, currentMember)
        copiedTree = root != currentRoot && parent != currentParent && member != currentMember
    }

    // A metadata-only change cannot explain a new database or a new Default directory.
    // A full copy/remount must account for every protected identity, not just a subset.
    fun matches(recorded: String, current: String): Boolean {
        if (observed.isEmpty() || (recorded != current) != copiedTree) return false
        observe(recorded, current)
        return true
    }

    fun requireKey(recorded: String, current: String): String {
        check(matches(recorded, current)) { "The registered project or its journal was replaced" }
        return current
    }

    private fun observe(recorded: String, current: String) {
        check(recorded.isNotBlank() && recorded.length <= 256 && current.isNotBlank())
        val prior = observed[recorded]
        if (prior == null) {
            check(current !in observed.values) { "Registration entries cannot share a file identity" }
            observed[recorded] = current
        } else {
            check(prior == current) { "Registration changed while checking stored projects" }
        }
    }

    private companion object {
        // Android libcore's UnixFileKey string representation.
        val FILE_KEY = Regex("""\(dev=[0-9a-fA-F]{1,16},ino=-?[0-9]{1,20}\)""")
    }
}
