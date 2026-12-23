package com.baystudio.droide.core

import java.io.File
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Deletes old versions on request, and the oldest ones of a file that has more than [MAX_VERSIONS].
 * Unresolved conflicts and versions that a CLI still changed after their replacement are always kept. */
internal class MirrorVersionCleanup(
    private val source: File,
    private val working: File,
    private val authority: MirrorMetadataAuthority =
        MirrorMetadataAuthority(File(working.parentFile, ".${working.name}-sync-authority"), source, working),
) {
    data class Summary(val versions: Int, val bytes: Long, val kept: Int)

    private val bootstrap = LocalMirrorAuthorityBootstrap(source, working)
    private val retained = File(authority.directory, "retained")
    private val prepared = File(authority.directory, "prepared")

    /** File sizes only, so the question can name what would be freed. */
    suspend fun summary(): Summary = withContext(Dispatchers.IO) {
        WorkspaceFileMutationLocks.withCaptureRoot(working) { guard ->
            val state = bootstrap.readLinkedState(guard, authority)
            val (old, kept) = finished().partition { !overlaps(it.path, state.conflicts) }
            val context = currentCoroutineContext()
            Summary(old.size, old.sumOf { record -> context.ensureActive(); names(record).sumOf(::bytes) }, kept.size)
        }
    }

    suspend fun clean(requireCurrent: () -> Unit): Summary = withContext(Dispatchers.IO) {
        MirrorRecoveryWriterFence.mutate(source, working) { _, guard ->
            authority.requireNoPendingProcessOwners()
            MirrorWorkingCopyMutations(source, working, authority).settleInterrupted(guard)
            requireCurrent()
            val all = finished()
            val freed = release(guard, all)
            Summary(freed.first, freed.second, all.size - freed.first)
        }
    }

    /** Runs while no CLI process can still hold an old file open; otherwise a later synchronization does it. */
    suspend fun limit(guard: WorkspaceMutationGuard, versions: Int = MAX_VERSIONS) {
        val beyond = authority.versionsBeyond(versions)
        if (beyond.isNotEmpty() && authority.pendingProcessOwners().isEmpty()) release(guard, beyond)
    }

    private fun finished() = ArrayList<MirrorMetadataAuthority.Intent>().also { result ->
        authority.visitOperations { page -> page.filterTo(result) {
            it.phase == MirrorMetadataAuthority.Phase.APPLIED || it.phase == MirrorMetadataAuthority.Phase.CONFLICT
        } }
    }

    private suspend fun release(guard: WorkspaceMutationGuard, records: List<MirrorMetadataAuthority.Intent>): Pair<Int, Long> {
        val state = bootstrap.readLinkedExecutionState(guard, authority)
        val context = currentCoroutineContext()
        val released = records.filter { !overlaps(it.path, state.conflicts) && unchanged(it, context) }
        guard.requireRoot(working)
        context.ensureActive()
        // The record goes first: a file without a record is only leftover data, a record without its file is damage.
        authority.release(state.revision, released.map { it.id })
        return released.size to sweep()
    }

    private fun unchanged(record: MirrorMetadataAuthority.Intent, context: CoroutineContext): Boolean = try {
        val version = MirrorRecoverySnapshot.observe(retained, record.retainedName, context).node
        version.type == MirrorMetadataAuthority.NodeType.ABSENT || version == record.before ||
            record.acknowledgedOriginal == version.signature()
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (_: Exception) { false }

    /** Also collects what an interrupted cleanup left behind. A file that cannot be deleted is tried again next time. */
    private fun sweep(): Long {
        val recorded = HashSet<String>()
        authority.visitOperations { page -> page.forEach { recorded += it.id; recorded += it.stableName } }
        var freed = 0L
        for (folder in listOf(retained, prepared)) for (file in folder.listFiles().orEmpty()) {
            if (file.name in recorded || !OWNED_NAME.matches(file.name)) continue
            val size = bytes(file)
            if (PathSecurity.deleteTreeNoFollow(file)) freed += size
        }
        return freed
    }

    private fun names(record: MirrorMetadataAuthority.Intent) =
        listOf(File(retained, record.retainedName), File(retained, record.stableName), File(prepared, record.id))

    private fun bytes(file: File): Long {
        if (!Files.exists(file.toPath(), NOFOLLOW_LINKS)) return 0
        var total = 0L
        Files.walkFileTree(file.toPath(), object : SimpleFileVisitor<Path>() {
            override fun visitFile(path: Path, attributes: BasicFileAttributes): FileVisitResult {
                total += attributes.size()
                return FileVisitResult.CONTINUE
            }
        })
        return total
    }

    private fun overlaps(path: String, conflicts: Set<String>) =
        conflicts.any { it == path || it.startsWith("$path/") || path.startsWith("$it/") }

    companion object {
        const val MAX_VERSIONS = 50
        private val OWNED_NAME = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}(\\.stable)?")
    }
}
