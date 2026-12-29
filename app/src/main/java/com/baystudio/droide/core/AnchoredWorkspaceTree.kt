package com.baystudio.droide.core

import java.io.File
import java.nio.file.FileSystemException
import java.util.Locale
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.ensureActive

internal class WorkspaceInventoryCapacityException(kind: String, limit: Int) : IllegalArgumentException(
    "Workspace exceeds the ACP synchronization limit of ${"%,d".format(Locale.US, limit)} $kind. " +
        "Open a smaller project folder for full synchronization or run the CLI directly in Terminal",
)

internal object AnchoredWorkspaceTree {
    const val MAX_FILES = 20_000
    const val MAX_DIRECTORIES = 40_000
    private const val MAX_EXCLUDED_ENTRIES = 40_000
    private const val MAX_REREAD_BYTES = 4L * 1024 * 1024

    data class Snapshot(
        val files: MutableMap<String, WorkspaceFileFingerprintCache.Fingerprint> = linkedMapOf(),
        val directories: MutableSet<String> = linkedSetOf(),
        val opaque: MutableSet<String> = linkedSetOf(),
        /** Opaque only for now: written while they were read. */
        val changing: MutableSet<String> = linkedSetOf(),
    ) {
        /** What is really left out of this view, without the files that only wait for their writer. */
        fun excluded(waiting: Set<String> = changing): Set<String> = if (waiting.isEmpty()) opaque else opaque - waiting
    }

    /** With [postponeChanging], a file that is still being written is left out as opaque instead of ending the scan. */
    fun snapshot(root: File, fingerprints: WorkspaceFileFingerprintCache, context: CoroutineContext,
                 postponeChanging: Boolean = false,
                 excluded: (String) -> Boolean = { !AgentWorkspacePathPolicy.visible(it) }): Snapshot {
        val result = Snapshot()
        val pending = java.util.ArrayDeque<String>().apply { add("") }
        AnchoredWorkspaceFiles(root).use { files ->
            while (pending.isNotEmpty()) {
                context.ensureActive()
                val parent = pending.removeFirst()
                files.pinnedRead { files.forEachChild(parent) { name ->
                    context.ensureActive()
                    val relative = if (parent.isEmpty()) name else "$parent/$name"
                    if (excluded(relative)) result.opaque += relative else when (files.kind(relative)) {
                        AnchoredWorkspaceFiles.Kind.DIRECTORY -> {
                            if (result.directories.size >= MAX_DIRECTORIES) throw WorkspaceInventoryCapacityException("directories", MAX_DIRECTORIES)
                            result.directories += relative
                            pending.add(relative)
                        }
                        AnchoredWorkspaceFiles.Kind.FILE -> {
                            if (result.files.size >= MAX_FILES) throw WorkspaceInventoryCapacityException("visible files", MAX_FILES)
                            val read = { fingerprints.read(files, relative, File(root, relative).toPath(), context) }
                            val value = if (postponeChanging) settled(files, relative, read) else read()
                            if (value != null) result.files[relative] = value else result.postpone(relative)
                        }
                        AnchoredWorkspaceFiles.Kind.ABSENT -> {
                            check(postponeChanging) { "Workspace changed during inspection: $relative; retry after concurrent writes finish" }
                            result.postpone(relative)
                        }
                        else -> result.opaque += relative
                    }
                    if (result.opaque.size > MAX_EXCLUDED_ENTRIES) throw WorkspaceInventoryCapacityException("excluded entries", MAX_EXCLUDED_ENTRIES)
                } }
            }
        }
        return result
    }

    /** A second look catches most files saved in between; a large file is not hashed twice for it. */
    private fun settled(files: AnchoredWorkspaceFiles, relative: String,
                        read: () -> WorkspaceFileFingerprintCache.Fingerprint): WorkspaceFileFingerprintCache.Fingerprint? {
        repeat(2) {
            try { return read() }
            catch (changing: WorkspaceFileChangingException) { if (changing.size > MAX_REREAD_BYTES) return null }
            catch (failure: FileSystemException) { if (files.kind(relative) == AnchoredWorkspaceFiles.Kind.ABSENT) return null else throw failure }
        }
        return null
    }

    private fun Snapshot.postpone(relative: String) {
        changing += relative
        opaque += relative
    }

    fun changingNotice(paths: Set<String>): String? = if (paths.isEmpty()) null else
        "Still being written, so this follows with the next synchronization: " +
            paths.sorted().take(3).joinToString { it.replace(Regex("\\p{C}"), "?").take(120) } + if (paths.size > 3) ", ..." else ""
}
