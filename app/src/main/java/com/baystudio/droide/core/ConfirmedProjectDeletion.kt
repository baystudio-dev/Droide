package com.baystudio.droide.core

import java.net.URLDecoder
import java.nio.file.DirectoryStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermission.OWNER_EXECUTE
import java.nio.file.attribute.PosixFilePermission.OWNER_WRITE
import java.util.ArrayDeque
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.ensureActive

internal data class ProjectDeletionSelection(
    val project: DroideProject,
    val containerKey: String,
    val directoryKey: String?,
)

/** Only used after the catalog has committed an explicitly confirmed deletion. Each open
 * directory pins its parent entry. A link inside the project is unlinked as a leaf. */
internal object ConfirmedProjectDeletion {
    private fun descriptorPath(fd: Int) = Paths.get("/proc/self/fd/$fd")
    private fun attributes(entry: Path) = Files.readAttributes(entry, BasicFileAttributes::class.java, NOFOLLOW_LINKS)

    private fun entryNameBytes(entry: Path): ByteArray {
        val name = entry.fileName.toString()
        if ('\uFFFD' !in name) return name.toByteArray(Charsets.UTF_8)
        // Git and terminal tools can create names that are not UTF-8. A path URI preserves
        // their original bytes. In a URI path segment a literal plus is part of the name.
        val component = entry.toUri().rawPath.removeSuffix("/").substringAfterLast('/')
        return URLDecoder.decode(component.replace("+", "%2B"), Charsets.ISO_8859_1.name())
            .toByteArray(Charsets.ISO_8859_1)
    }

    private class Frame(val entry: Path, val key: Any, val fd: Int, val children: DirectoryStream<Path>) : AutoCloseable {
        val iterator = children.iterator()
        override fun close() {
            try { children.close() } finally { NativeFilePublication.closeDescriptor(fd) }
        }
    }

    private fun open(parent: Int, entry: Path, key: Any, device: Any): Frame {
        val fd = NativeFilePublication.openDirectoryRelative(parent, entryNameBytes(entry))
        check(fd >= 0) { "Cannot open project directory ${entry.fileName} (errno=${-fd})" }
        try {
            val pinned = descriptorPath(fd)
            check(Files.readAttributes(pinned, BasicFileAttributes::class.java).fileKey() == key &&
                Files.getAttribute(pinned, "unix:dev") == device) { "Project directory changed or contains another filesystem" }
            if (!Files.isWritable(pinned) || !Files.isExecutable(pinned)) {
                Files.setPosixFilePermissions(pinned, Files.getPosixFilePermissions(pinned) + OWNER_WRITE + OWNER_EXECUTE)
            }
            val children = Files.newDirectoryStream(pinned)
            return try { Frame(entry, key, fd, children) } catch (t: Throwable) { children.close(); throw t }
        } catch (t: Throwable) { NativeFilePublication.closeDescriptor(fd); throw t }
    }

    fun empty(files: AnchoredWorkspaceFiles, name: String, expectedKey: String, context: CoroutineContext) {
        require(name.startsWith(".delete-") && PathSecurity.safeLeafName(name) == name)
        emptyChecked(files, name, expectedKey, context)
    }

    /** Only for a payload that a validated lease, or the user's own confirmation, has selected. */
    fun emptyRetained(operation: AnchoredWorkspaceFiles, expectedKey: String, context: CoroutineContext): Long =
        emptyChecked(operation, "original", expectedKey, context)

    private fun emptyChecked(files: AnchoredWorkspaceFiles, name: String, expectedKey: String, context: CoroutineContext): Long {
        var bytes = 0L
        files.withPinnedRoot { parent ->
            val container = descriptorPath(parent)
            val root = container.resolve(name)
            val rootKey = checkNotNull(attributes(root).fileKey())
            check(rootKey.toString() == expectedKey) { "The folder awaiting deletion changed" }
            val device = Files.getAttribute(container, "unix:dev")
            val stack = ArrayDeque<Frame>()
            stack.push(open(parent, root, rootKey, device))
            try {
                while (stack.isNotEmpty()) {
                    context.ensureActive()
                    val frame = stack.element()
                    if (frame.iterator.hasNext()) {
                        val entry = frame.iterator.next()
                        val before = attributes(entry)
                        if (before.isDirectory) {
                            stack.push(open(frame.fd, entry, checkNotNull(before.fileKey()), device))
                        } else {
                            Files.delete(entry)
                            bytes += before.size()
                        }
                    } else {
                        check(attributes(frame.entry).fileKey() == frame.key) { "A project directory changed during deletion" }
                        if (stack.size == 1) {
                            check(NativeFilePublication.forceDirectory(frame.fd) == 0) { "Could not confirm the empty project folder" }
                        } else Files.delete(frame.entry)
                        stack.pop().close()
                    }
                }
            } finally {
                while (stack.isNotEmpty()) stack.pop().close()
            }
        }
        return bytes
    }
}
