package com.baystudio.droide.core

/** Android can give the same storage another device number after a restart or a system update. Inode numbers stay.
 * When [from] and [to] name one directory under two device numbers, [convert] moves other keys the same way. */
internal class StorageRenumbering(from: String, to: String) {
    private val old: String?
    private val new: String

    init {
        val a = FILE_KEY.matchEntire(from)
        val b = FILE_KEY.matchEntire(to)
        old = if (a != null && b != null && a.groupValues[2] == b.groupValues[2]) a.groupValues[1] else null
        new = b?.groupValues?.get(1).orEmpty()
    }

    fun convert(key: String): String = if (old != null && key.startsWith(old)) new + key.substring(old.length) else key

    private companion object {
        // The string form of a UnixFileKey.
        val FILE_KEY = Regex("""(\(dev=[0-9a-fA-F]{1,16},)(ino=-?[0-9]{1,20}\))""")
    }
}

/** A CLI synchronization authority keeps the device numbers of its identity file in every record. */
internal fun AnchoredWorkspaceFiles.authorityNumbers(): StorageRenumbering {
    val current = directoryKey()
    val recorded = if (kind("identity") != AnchoredWorkspaceFiles.Kind.FILE) null else read("identity") { input, observed ->
        if (observed.attributes.size() > 4_096) null
        else input.readBytes().toString(Charsets.UTF_8).lineSequence().elementAtOrNull(2)
    }
    return StorageRenumbering(current, recorded ?: current)
}

internal fun AnchoredWorkspaceFiles.authorityKey(): String = authorityNumbers().convert(directoryKey())
