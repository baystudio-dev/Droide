package com.baystudio.droide.core

import java.io.File
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.util.UUID

/** Adds an optional configuration file to the Ubuntu guest; a file that already exists is never replaced. */
internal object UbuntuGuestDefaultFile {
    fun install(rootfs: File, path: String, content: String): Boolean = try {
        AnchoredWorkspaceFiles(rootfs).use { root ->
            for (directory in generateSequence(File(path).parentFile) { it.parentFile }.toList().asReversed()) {
                if (root.kind(directory.path) == AnchoredWorkspaceFiles.Kind.ABSENT) root.createDirectory(directory.path)
                if (root.kind(directory.path) != AnchoredWorkspaceFiles.Kind.DIRECTORY) return false
            }
            when (root.kind(path)) {
                AnchoredWorkspaceFiles.Kind.FILE -> return true
                AnchoredWorkspaceFiles.Kind.ABSENT -> Unit
                else -> return false
            }
            val pending = ".droide-default-${UUID.randomUUID()}.tmp"
            var identity: Any? = null
            try {
                root.createNew(pending).use { file ->
                    identity = file.observe().attributes.fileKey()
                    file.write(content.toByteArray(Charsets.UTF_8))
                    file.openWriteChannel().use { it.force(true) }
                }
                val result = root.moveNoReplaceDurable(pending, root, path)
                result.durable || result.error == 17 && root.kind(path) == AnchoredWorkspaceFiles.Kind.FILE
            } catch (_: FileAlreadyExistsException) {
                root.kind(path) == AnchoredWorkspaceFiles.Kind.FILE
            } finally {
                identity?.let { key ->
                    if (root.kind(pending) == AnchoredWorkspaceFiles.Kind.FILE) {
                        runCatching { root.deleteRedundantMetadata(pending, key) }
                    }
                }
            }
        }
    } catch (_: IOException) {
        false
    } catch (_: IllegalStateException) {
        false
    } catch (_: IllegalArgumentException) {
        false
    }
}
