package com.baystudio.droide.core

import java.io.File
import java.util.UUID

/** A chat card for a project file. Nothing is copied, so its size is not limited; opening it uses the current file. */
internal object ChatProjectFile {
    private const val PREFIX = "p-"

    fun isLink(ref: ChatMediaRef): Boolean = ref.id.startsWith(PREFIX)

    fun linkable(path: String): Boolean = AgentSessionResults.safePath(path) && AgentWorkspacePathPolicy.visible(path)

    fun link(path: String, mediaType: String, bytes: Long, now: Long = System.currentTimeMillis()): ChatMediaRef {
        require(linkable(path)) { "The file is too large to copy into chat. Save it in a visible project folder to share it as a link." }
        return ChatMediaRef(PREFIX + UUID.randomUUID(), path, path.substringAfterLast('/').take(160), mediaType, bytes, now, Long.MAX_VALUE)
    }

    /** The file now at this path, or null while it is missing, hidden or reached through a symbolic link. */
    fun file(workDir: File, path: String): File? = if (!linkable(path)) null else runCatching {
        File(workDir, path).also { AgentWorkspaceArtifacts.requireRegular(workDir, it) }
    }.getOrNull()
}
