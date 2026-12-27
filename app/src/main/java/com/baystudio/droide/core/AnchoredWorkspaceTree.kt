package com.baystudio.droide.core

import java.io.File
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

    data class Snapshot(
        val files: MutableMap<String, WorkspaceFileFingerprintCache.Fingerprint> = linkedMapOf(),
        val directories: MutableSet<String> = linkedSetOf(),
        val opaque: MutableSet<String> = linkedSetOf(),
    )

    fun snapshot(root: File, fingerprints: WorkspaceFileFingerprintCache, context: CoroutineContext,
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
                            result.files[relative] = fingerprints.read(files, relative, File(root, relative).toPath(), context)
                        }
                        AnchoredWorkspaceFiles.Kind.ABSENT -> error("Workspace changed during inspection: $relative; retry after concurrent writes finish")
                        else -> result.opaque += relative
                    }
                    if (result.opaque.size > MAX_EXCLUDED_ENTRIES) throw WorkspaceInventoryCapacityException("excluded entries", MAX_EXCLUDED_ENTRIES)
                } }
            }
        }
        return result
    }
}
