package com.baystudio.droide.core

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import java.util.UUID
import kotlinx.coroutines.CancellationException

/** Called on IO under the Ubuntu mutation gate. A failed repair must leave the shell usable. */
internal class UbuntuGuestDns {
    companion object {
        const val FILE = "resolv.conf"
        const val DEFAULTS = "nameserver 1.1.1.1\nnameserver 8.8.8.8\n"
        private const val FIRST_RECORD = "nameserver 1.1.1.1"
    }

    enum class Result {
        DEFAULT, CUSTOM, RESTORED, MISSING, INCOMPLETE, CUSTOM_MISSING, UNKNOWN_EMPTY,
        LINKED, BROKEN_LINK, UNSAFE, OFFLINE, PROTECTED, BUSY, FAILED
    }

    enum class Network { AVAILABLE, OFFLINE, PROTECTED }
    enum class Request { ADMISSION, CHANGE, INSPECT, REPAIR }

    private data class Stamp(val key: Any, val size: Long, val modified: FileTime)
    private data class Snapshot(val stamp: Stamp, val text: String?, val mode: Int)
    private var healthy: Pair<Stamp, Result>? = null

    private fun stamp(attrs: BasicFileAttributes) =
        Stamp(checkNotNull(attrs.fileKey()), attrs.size(), attrs.lastModifiedTime())

    /** Only the exact installation default is adopted. Never store a user's resolver addresses. */
    fun reconcile(
        etc: File,
        owner: () -> String?,
        remember: (String) -> Unit,
        network: () -> Network,
        request: Request = Request.ADMISSION,
        checkCancelled: () -> Unit = {},
    ): Result {
        try {
            checkCancelled()
            val inspectOnly = request == Request.INSPECT
            val manual = request == Request.REPAIR
            val path = etc.resolve(FILE).toPath()
            val attributes = try {
                Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            } catch (_: NoSuchFileException) { null }
            if (request == Request.ADMISSION && attributes?.isRegularFile == true) {
                healthy?.let { (previous, result) -> if (previous == stamp(attributes)) return result }
            }
            healthy = null
            if (etc.canonicalFile != etc.absoluteFile) return Result.UNSAFE
            val directory = Files.readAttributes(etc.toPath(), BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            if (!directory.isDirectory) return Result.UNSAFE
            val directoryKey = checkNotNull(directory.fileKey()).toString()
            val prefix = "$directoryKey/"
            val saved = owner()
            val custom = prefix + "custom"
            fun record(value: String) {
                if (!inspectOnly && value != saved) remember(value)
            }
            if (attributes != null && !attributes.isRegularFile) {
                record(custom)
                return if (attributes.isSymbolicLink) inspectLink(etc) else Result.UNSAFE
            }

            AnchoredWorkspaceFiles(etc).use { files ->
                if (files.directoryKey() != directoryKey) return Result.UNSAFE
                val before = if (attributes == null) null else read(files, FILE)
                if (before == null) {
                    if (files.kind(FILE) != AnchoredWorkspaceFiles.Kind.ABSENT) return Result.FAILED
                    if (saved == custom && !manual) return Result.CUSTOM_MISSING
                } else {
                    if (before.stamp != stamp(checkNotNull(attributes))) return Result.FAILED
                    val identity = prefix + before.stamp.key
                    if (before.text == DEFAULTS) {
                        record(identity)
                        healthy = before.stamp to Result.DEFAULT
                        return Result.DEFAULT
                    }
                    // A complete first record is already a valid single-server customization.
                    val truncated = before.text != null && before.text.length < FIRST_RECORD.length &&
                        FIRST_RECORD.startsWith(before.text)
                    if (!truncated || (saved != identity && before.text != "")) {
                        record(custom)
                        healthy = before.stamp to Result.CUSTOM
                        return Result.CUSTOM
                    }
                    if (saved != identity && !manual) return Result.UNKNOWN_EMPTY
                }
                if (inspectOnly) return if (before == null) Result.MISSING else Result.INCOMPLETE
                when (network()) {
                    Network.OFFLINE -> return Result.OFFLINE
                    Network.PROTECTED -> return Result.PROTECTED
                    Network.AVAILABLE -> Unit
                }
                val installed = publish(files, before, checkCancelled)
                remember(prefix + installed.key)
                healthy = installed to Result.DEFAULT
                return Result.RESTORED
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return Result.FAILED
        }
    }

    /** Absolute targets refer to Ubuntu. The Android host must never follow them. */
    private fun inspectLink(etc: File): Result {
        val target = Files.readSymbolicLink(etc.resolve(FILE).toPath())
        val guestPath = java.nio.file.Paths.get("/etc").resolve(target).normalize().toString().removePrefix("/")
        if (guestPath.isEmpty()) return Result.LINKED
        return AnchoredWorkspaceFiles(checkNotNull(etc.parentFile)).use { root ->
            if (root.kind(guestPath) == AnchoredWorkspaceFiles.Kind.ABSENT) Result.BROKEN_LINK else Result.LINKED
        }
    }

    private fun read(files: AnchoredWorkspaceFiles, name: String): Snapshot =
        files.openRead(name).use { input ->
            val before = input.observe()
            val mode = input.permissionMode()
            check(input.linkCount() == 1L && mode and 0b111_000_010_010 == 0)
            val size = before.attributes.size()
            val text = if (size <= DEFAULTS.length) {
                val bytes = ByteArray(size.toInt())
                var count = 0
                while (count < bytes.size) {
                    val read = input.read(bytes, count, bytes.size - count)
                    check(read > 0)
                    count += read
                }
                check(input.read() == -1)
                bytes.toString(Charsets.UTF_8)
            } else null
            val after = input.observe()
            check(before.changed == after.changed && stamp(before.attributes) == stamp(after.attributes))
            Snapshot(stamp(before.attributes), text, mode)
        }

    private fun publish(files: AnchoredWorkspaceFiles, before: Snapshot?, checkCancelled: () -> Unit): Stamp {
        val pending = ".droide-dns-${UUID.randomUUID()}"
        val previous = "$pending.previous"
        var pendingKey: Any? = null
        try {
            val mode = before?.mode ?: 0b110_100_100
            check(mode == 0b110_000_000 || mode == 0b110_100_100)
            files.createNew(pending).use { output ->
                pendingKey = checkNotNull(output.observe().attributes.fileKey())
                output.write(DEFAULTS.toByteArray())
                output.force(mode)
            }
            checkCancelled()
            val ready = read(files, pending)
            check(ready.stamp.key == pendingKey && ready.text == DEFAULTS)
            if (before != null) {
                check(read(files, FILE) == before)
                files.moveNoReplace(FILE, files, previous)
            }
            try {
                // Another writer always wins the destination, including a concurrent package upgrade.
                if (before != null) check(read(files, previous) == before)
                val result = files.moveNoReplaceDurable(pending, files, FILE)
                check(result.durable && read(files, FILE) == ready)
            } catch (failure: Exception) {
                if (before != null) runCatching { files.moveNoReplace(previous, files, FILE) }
                throw failure
            }
            if (before != null) runCatching {
                if (read(files, previous) == before) files.deleteRedundantMetadata(previous, before.stamp.key)
            }
            return ready.stamp
        } finally {
            pendingKey?.let { key ->
                runCatching {
                    if (files.kind(pending) == AnchoredWorkspaceFiles.Kind.FILE) files.deleteRedundantMetadata(pending, key)
                }
            }
        }
    }
}
