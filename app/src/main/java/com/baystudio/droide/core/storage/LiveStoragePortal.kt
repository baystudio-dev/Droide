package com.baystudio.droide.core.storage

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import com.baystudio.droide.core.AnchoredWorkspaceFiles
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.SecureDirectoryStream
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.attribute.BasicFileAttributeView

/** A manifest rename publishes Android's current grant to already-running local PRoot processes.
 * The separate guest-visible index contains only empty directory entries, never storage data. */
internal class LiveStoragePortal(noBackupFiles: File) {
    companion object {
        // The tracer compares this with real paths, and Android 10 reaches app data through a link.
        fun directoryIn(noBackupFiles: File) = File(noBackupFiles.canonicalFile, "droide-storage-portal")
    }

    val directory = directoryIn(noBackupFiles)
    private var published: List<Pair<String, Boolean>>? = null

    @Synchronized
    fun publish(snapshot: StorageAccessSnapshot) {
        val roots = if (snapshot.available) snapshot.volumes
            .filter { ExternalMountPlan.validVolumePath(it.path) }
            .distinctBy { it.path }
            .map { it.path to it.primary }
            .sortedBy { it.first } else emptyList()
        if (roots == published) return
        val portal = directory.toPath()
        val grant = portal.resolve("locations")
        // Revoke first. A failed replacement or a process interrupted midway must leave
        // new opens denied. Only the app owns this parent directory.
        published = null
        Files.deleteIfExists(grant)
        if (roots.isEmpty() && !Files.exists(portal)) {
            published = roots
            return
        }
        Files.createDirectories(portal)
        val index = portal.resolve("index")
        val nextIndex = Files.createTempDirectory(portal, "next-")
        val contents = roots.joinToString(separator = "") { (path, primary) ->
            (if (primary) "P\t" else "S\t") + path + "\n"
        }
        var retired: Path? = null
        try {
            val primaryCount = roots.count { it.second }
            check(primaryCount <= 1) { "Multiple primary storage volumes" }
            for ((path, _) in roots) Files.createDirectories(nextIndex.resolve(path.removePrefix("/storage/")))
            if (primaryCount == 1) Files.createDirectories(nextIndex.resolve("self/primary"))
            if (Files.exists(index, NOFOLLOW_LINKS)) {
                retired = Files.createTempDirectory(portal, "retired-")
                Files.move(index, retired, ATOMIC_MOVE)
            }
            Files.move(nextIndex, index, ATOMIC_MOVE)
        } finally {
            // Unsuccessful cleanup of an old directory cannot authorize or block a new volume.
            listOfNotNull(retired, nextIndex).forEach {
                if (Files.exists(it, NOFOLLOW_LINKS)) try {
                    discardEmptyIndex(it)
                } catch (_: Exception) { /* Keep an inaccessible generation for later recovery. */ }
            }
        }
        if (roots.isNotEmpty()) {
            val temp = Files.createTempFile(portal, "grant-", ".tmp")
            try {
                Files.write(temp, contents.toByteArray(Charsets.UTF_8))
                Files.move(temp, grant, ATOMIC_MOVE)
            } finally {
                Files.deleteIfExists(temp)
            }
        }
        published = roots
    }

    // Retired generations contain names only. Traverse pinned directory handles and never
    // follow a replaced entry. Preserve unexpected files rather than deleting their contents.
    private fun discardEmptyIndex(retired: Path) {
        Files.newDirectoryStream(retired.parent).use { stream ->
            val parent = stream as? SecureDirectoryStream<Path> ?: return discardAndroidIndex(retired)
            fun discard(directory: SecureDirectoryStream<Path>, name: Path) {
                val attributes = directory.getFileAttributeView(name, BasicFileAttributeView::class.java, NOFOLLOW_LINKS)
                if (!attributes.readAttributes().isDirectory) return
                directory.newDirectoryStream(name, NOFOLLOW_LINKS).use { child ->
                    for (entry in child) discard(child, entry.fileName)
                }
                try {
                    directory.deleteDirectory(name)
                } catch (_: java.nio.file.DirectoryNotEmptyException) {
                    // It contains unexpected data, outside the app's generated index.
                }
            }
            discard(parent, retired.fileName)
        }
    }

    // Android file providers may lack Java's secure directory stream. Pin each
    // parent with the same native directory handles used for project operations.
    private fun discardAndroidIndex(retired: Path) {
        fun discard(parent: AnchoredWorkspaceFiles, name: String) {
            if (parent.kind(name) != AnchoredWorkspaceFiles.Kind.DIRECTORY) return
            parent.openDirectory(name).use { dir -> dir.forEachChild("") { discard(dir, it) } }
            parent.withPinnedRoot { fd ->
                try {
                    // The trailing slash makes the kernel require a directory even
                    // if its name was replaced with a regular file or symlink.
                    Os.remove("/proc/self/fd/$fd/$name/")
                } catch (error: ErrnoException) {
                    if (error.errno != OsConstants.ENOTEMPTY && error.errno != OsConstants.ENOENT) throw error
                }
            }
        }
        AnchoredWorkspaceFiles(retired.parent.toFile()).use { discard(it, retired.fileName.toString()) }
    }
}
