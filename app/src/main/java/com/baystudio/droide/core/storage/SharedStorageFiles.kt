package com.baystudio.droide.core.storage

import com.baystudio.droide.core.AnchoredWorkspaceFiles
import com.baystudio.droide.core.NativeFilePublication
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.SecureDirectoryStream
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*

/** Shared-volume operations only. Project files keep their strict atomic publication policy. */
internal object SharedStorageFiles {
    private fun leaf(name: String): String = name.also {
        require(it.isNotEmpty() && it != "." && it != ".." && '/' !in it && '\u0000' !in it && '\\' !in it)
    }

    private fun <T> at(parent: AnchoredWorkspaceFiles, name: String, block: (Path) -> T): T =
        parent.withPinnedRoot { fd -> block(File("/proc/self/fd/$fd", leaf(name)).toPath()) }

    /** False only when this filesystem rejects the no-replace operation. All other failures propagate. */
    fun tryMove(source: AnchoredWorkspaceFiles, from: String, target: AnchoredWorkspaceFiles, to: String): Boolean {
        val a = leaf(from).toByteArray(Charsets.UTF_8)
        val b = leaf(to).toByteArray(Charsets.UTF_8)
        val error = source.withPinnedRoot { src -> target.withPinnedRoot { dst ->
            NativeFilePublication.moveNoReplaceAnchored(src, a, dst, b)
        } }
        return when (error) {
            0 -> true
            22, 38, 95 -> false // EINVAL, ENOSYS, EOPNOTSUPP on Linux/Android.
            17 -> throw FileAlreadyExistsException(to)
            else -> throw FileSystemException(from, to, "Shared-storage move failed (errno=$error)")
        }
    }

    fun publish(parent: AnchoredWorkspaceFiles, destination: File, input: InputStream, bytes: Long,
                current: () -> Unit, verifySource: () -> Unit,
                verifiedCopy: (AnchoredWorkspaceFiles.Observation) -> Unit = {}): JsonObject {
        val name = destination.name
        check(parent.kind(name) == AnchoredWorkspaceFiles.Kind.ABSENT) { "Destination exists; use a new name" }
        var stage = ".droide-transfer-${UUID.randomUUID()}"
        val atomicStage = ".droide-transfer-${UUID.randomUUID()}"
        var owned = false
        var visible = false
        var committed = false
        try {
            current()
            parent.createNew(stage).use { provisional ->
                owned = true
                // Test the actual mount before streaming any payload. Some Android FUSE volumes reject flags.
                if (tryMove(parent, stage, parent, atomicStage)) {
                    stage = atomicStage
                    transfer(input, provisional, bytes, current, verifySource)
                    current()
                    verifyNamed(parent, stage, provisional.observe())
                    check(tryMove(parent, stage, parent, name)) { "Volume changed during publication" }
                    committed = true
                    verifyNamed(parent, name, provisional.observe())
                    verifiedCopy(provisional.observe())
                } else {
                    val receipt = buildJsonObject {
                        put("destination", name); put("expected_bytes", bytes)
                        put("notice", "A shared-storage transfer may be incomplete. Inspect before retrying.")
                    }.toString().toByteArray(Charsets.UTF_8)
                    provisional.write(receipt)
                    provisional.forceContents()
                    val receiptIdentity = provisional.observe()
                    provisional.close()
                    // Some removable volumes cannot sync a directory. The completion reports durability.
                    runCatching { parent.forceDirectory() }
                    // The destination creation is exclusive even when another app creates the same name.
                    current()
                    val output = try { parent.createNew(name) } catch (failure: Exception) {
                        owned = !discardOwned(parent, stage, receiptIdentity)
                        throw failure
                    }
                    output.use {
                        visible = true
                        val digest = MessageDigest.getInstance("SHA-256")
                        transfer(input, it, bytes, current, verifySource, digest)
                        val written = it.observe()
                        parent.openRead(name).use { saved ->
                            check(saved.observe().attributes.size() == bytes &&
                                digest.digest().contentEquals(checksum(saved, bytes, current))) {
                                "Destination contents changed during transfer"
                            }
                        }
                        current()
                        verifyNamed(parent, name, written)
                        committed = true
                        verifiedCopy(written)
                    }
                    if (!discardOwned(parent, stage, receiptIdentity))
                        return completed(parent, bytes, File(destination.parentFile, stage).path)
                }
            }
            return completed(parent, bytes)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            val detail = when {
                committed -> "File published at $destination; inspect before retrying"
                visible -> "Transfer incomplete at $destination; receipt at ${File(destination.parentFile, stage)}"
                owned -> "Transfer incomplete; retained at ${File(destination.parentFile, stage)}"
                else -> "Transfer failed at $destination"
            }
            throw IOException("$detail. ${failure.message}", failure)
        }
    }

    private fun completed(parent: AnchoredWorkspaceFiles, bytes: Long, receipt: String? = null): JsonObject {
        val durable = runCatching { parent.forceDirectory() }.isSuccess
        return buildJsonObject {
            put("created", true); put("bytes", bytes); put("durable", durable)
            if (!durable) put("notice", "File created; directory synchronization was not confirmed")
            if (receipt != null) put("retained_receipt", receipt)
        }
    }

    private fun transfer(input: InputStream, output: AnchoredWorkspaceFiles.OpenedFile, bytes: Long,
                         current: () -> Unit, verifySource: () -> Unit, digest: MessageDigest? = null) {
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            current()
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            check(total <= bytes) { "Source size changed" }
            output.write(buffer, 0, count)
            digest?.update(buffer, 0, count)
        }
        check(total == bytes) { "Transfer ended before all bytes were received" }
        verifySource()
        current()
        output.forceContents()
    }

    fun checksum(input: InputStream, bytes: Long, current: () -> Unit): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            current()
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            check(total <= bytes) { "File grew during verification" }
            digest.update(buffer, 0, count)
        }
        check(total == bytes) { "File size changed during verification" }
        return digest.digest()
    }

    fun verifyNamed(parent: AnchoredWorkspaceFiles, name: String, expected: AnchoredWorkspaceFiles.Observation) {
        parent.openRead(name).use {
            val observed = it.observe()
            check(observed.attributes.fileKey() != null && observed.attributes.fileKey() == expected.attributes.fileKey() &&
                observed.attributes.size() == expected.attributes.size() && observed.changed == expected.changed &&
                observed.attributes.lastModifiedTime() == expected.attributes.lastModifiedTime()) {
                "Shared file changed during transfer; inspect $name"
            }
        }
    }

    /** A plain rename is only used for a new, locally generated recovery name. */
    fun retain(parent: AnchoredWorkspaceFiles, name: String): String {
        val retained = ".droide-removed-${UUID.randomUUID()}"
        if (!tryMove(parent, name, parent, retained)) {
            at(parent, name) { src -> at(parent, retained) { dst ->
                if (!Files.notExists(dst, NOFOLLOW_LINKS)) throw FileAlreadyExistsException(retained)
                Files.move(src, dst, ATOMIC_MOVE)
            } }
        }
        return retained
    }

    /** Only dispose of generated entries whose pinned contents still match. */
    fun discardOwned(parent: AnchoredWorkspaceFiles, name: String, expected: AnchoredWorkspaceFiles.Observation): Boolean =
        runCatching {
            require(name.startsWith(".droide-transfer-") || name.startsWith(".droide-removed-"))
            verifyNamed(parent, name, expected)
            at(parent, name) { Files.delete(it) }
        }.isSuccess

    /** POSIX directory rename can only replace an empty directory. Ours is allocated exclusively. */
    fun moveDirectory(source: AnchoredWorkspaceFiles, from: String, target: AnchoredWorkspaceFiles, to: String,
                      absoluteTarget: File, verify: () -> Unit) {
        val reservation = target.createDirectory(to)
        check(reservation.published) { "Cannot reserve $absoluteTarget (errno=${reservation.error})" }
        val key = target.directoryKey(to)
        try {
            verify()
            at(source, from) { src -> at(target, to) { dst ->
                val attrs = Files.readAttributes(dst, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
                check(attrs.isDirectory && attrs.fileKey()?.toString() == key) { "Destination reservation changed" }
                Files.move(src, dst, ATOMIC_MOVE)
            } }
        } catch (failure: Exception) {
            // rmdir preserves a regular file or nonempty directory that appeared in the meantime.
            val released = runCatching {
                target.withPinnedRoot { fd ->
                    Files.newDirectoryStream(File("/proc/self/fd/$fd").toPath()).use { stream ->
                        val secure = stream as? SecureDirectoryStream<Path> ?: return@withPinnedRoot false
                        if (target.directoryKey(to) != key) return@withPinnedRoot false
                        secure.deleteDirectory(File(leaf(to)).toPath())
                        true
                    }
                }
            }.getOrDefault(false)
            if (failure is CancellationException) throw failure
            val detail = if (released) "Destination reservation released" else "Inspect the reserved directory $absoluteTarget"
            throw IOException("Directory move incomplete. $detail. ${failure.message}", failure)
        }
    }
}
