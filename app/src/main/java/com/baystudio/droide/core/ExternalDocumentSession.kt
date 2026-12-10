package com.baystudio.droide.core

import android.content.Context
import android.net.Uri
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID

/** Scratch snapshots may be evicted. Only uncommitted work and a pending picker payload live in noBackupFilesDir. */
internal class ExternalDocumentSession private constructor(
    val id: String,
    val scratch: File,
    private val recovery: File,
) {
    val baseline = File(recovery, "original")
    val draft = File(recovery, "draft")
    val copyInput = File(recovery, "copy-input")

    fun newReadDirectory(): File {
        check(scratch.isDirectory || scratch.mkdirs()) { "Cannot prepare the document" }
        return Files.createTempDirectory(scratch.toPath(), "read-").toFile()
    }

    fun checkpoint(doc: ExternalDocument.Opened, originalText: String, value: String) {
        val encoding = requireNotNull(doc.encoding)
        prepareRecovery()
        if (!baseline.isFile) {
            try { snapshot(doc.original, baseline) }
            catch (_: java.nio.file.NoSuchFileException) { encoding.store(baseline, originalText) }
        }
        encoding.store(draft, value)
    }

    fun freezeCopy(doc: ExternalDocument.Opened, originalText: String, value: String, dirty: Boolean) {
        prepareRecovery()
        if (dirty) {
            checkpoint(doc, originalText, value)
            snapshot(draft, copyInput)
        } else requireNotNull(doc.encoding).store(copyInput, value)
    }

    fun forgetDraft() {
        // Remove the commit marker first. Even a later crash cannot resurrect a discarded draft.
        Files.deleteIfExists(draft.toPath())
        Files.deleteIfExists(baseline.toPath())
        pruneEmpty()
    }

    fun forgetCopy() {
        Files.deleteIfExists(copyInput.toPath())
        pruneEmpty()
    }

    private fun prepareRecovery() {
        check(recovery.isDirectory || recovery.mkdirs()) { "Cannot prepare private document recovery" }
    }

    private fun pruneEmpty() {
        recovery.delete() // Only succeeds for an empty directory.
        recovery.parentFile?.delete()
    }

    fun release() {
        scratch.deleteRecursively()
        synchronized(active) { if (active[recovery] === this) active.remove(recovery) }
    }

    val ownsRecovery: Boolean get() = synchronized(active) { active[recovery] === this }

    companion object {
        private val active = mutableMapOf<File, ExternalDocumentSession>()

        fun acquire(context: Context, uri: Uri, preferredId: String, restoring: Boolean): ExternalDocumentSession {
            val hash = MessageDigest.getInstance("SHA-256").digest(uri.toString().toByteArray())
                .joinToString("") { "%02x".format(it) }
            val bucket = File(context.noBackupFilesDir, "external-document-drafts/$hash")
            val session = synchronized(active) {
                val preferred = File(bucket, preferredId)
                val legacy = File(context.cacheDir, "external-documents/$preferredId/draft")
                val exactRestore = restoring && (preferred.isDirectory || preferred in active || legacy.isFile)
                val resumable = if (exactRestore) null else bucket.listFiles()?.asSequence()
                    ?.filter { it !in active && File(it, "draft").isFile && File(it, "original").isFile }
                    ?.maxByOrNull { File(it, "draft").lastModified() }
                val dir = resumable ?: preferred
                val scratch = File(context.cacheDir, "external-document-views/" + UUID.randomUUID())
                ExternalDocumentSession(dir.name, scratch, dir).also { active[dir] = it }
            }
            try {
                // Recover tasks saved by the previous version before Android reclaims their cache.
                if (restoring) {
                    val legacy = File(context.cacheDir, "external-documents/$preferredId")
                    val oldDraft = File(legacy, "draft")
                    val oldBase = File(legacy, "original")
                    if (oldDraft.isFile && oldBase.isFile) {
                        if (!session.draft.isFile) {
                            session.prepareRecovery()
                            snapshot(oldBase, session.baseline)
                            snapshot(oldDraft, session.draft)
                        }
                        Files.deleteIfExists(oldDraft.toPath())
                        Files.deleteIfExists(oldBase.toPath())
                        legacy.delete()
                    }
                }
                return session
            } catch (error: Exception) {
                session.release()
                throw error
            }
        }

        /** Immutable app-private snapshots. A hard link avoids copying a large buffer on the same volume. */
        fun snapshot(from: File, to: File) {
            val temp = File(to.parentFile, "snapshot-" + UUID.randomUUID())
            try {
                try {
                    Files.createLink(temp.toPath(), from.toPath())
                } catch (_: java.io.IOException) {
                    Files.copy(from.toPath(), temp.toPath())
                } catch (_: UnsupportedOperationException) {
                    Files.copy(from.toPath(), temp.toPath())
                }
                Files.move(temp.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } finally { temp.delete() }
        }
    }
}
