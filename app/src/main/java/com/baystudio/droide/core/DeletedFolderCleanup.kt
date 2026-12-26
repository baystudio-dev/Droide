package com.baystudio.droide.core

import com.baystudio.droide.core.LocalDirectoryDeleteCustody.Companion.HOME
import com.baystudio.droide.core.LocalDirectoryDeleteCustody.Companion.LEAVING
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Listing is read-only. A cleanup needs a matching receipt, or the user's own confirmation for one unverified folder. */
internal class DeletedFolderCleanup(
    private val root: File,
    private val custody: LocalDirectoryDeleteCustody = LocalDirectoryDeleteCustody(root),
) {
    /** [payload] identifies the listed folder itself. [token] is null when its records do not prove where it came from. */
    data class Item(val id: String, val source: String?, val token: LocalDirectoryDeleteCustody.Token?, val leaving: Boolean,
                    val payload: String) {
        val path get() = (if (leaving) LEAVING else HOME) + "/" + id
    }
    data class Result(val folders: Int, val bytes: Long, val kept: Int)

    suspend fun any(): Boolean = withContext(Dispatchers.IO) {
        try { AnchoredWorkspaceFiles(root).use { ids(it, HOME).isNotEmpty() || ids(it, LEAVING).isNotEmpty() } }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { false }
    }

    suspend fun list(): List<Item> = withContext(Dispatchers.IO) {
        val caller = currentCoroutineContext()
        AnchoredWorkspaceFiles(root).use { files ->
            listOf(HOME, LEAVING).flatMap { base ->
                ids(files, base).mapNotNull { id ->
                    caller.ensureActive()
                    val leaving = base == LEAVING
                    val payload = try { files.directoryKey("$base/$id/original") } catch (_: Exception) { return@mapNotNull null }
                    val record = custody.inspectForCleanup(files, id, leaving)
                        .takeIf { it.state == LocalDirectoryDeleteCustody.State.RETAINED }
                    Item(id, record?.source, record?.token, leaving, payload)
                }
            }.sortedByDescending { File(root, it.path).lastModified() }
        }
    }

    suspend fun size(item: Item): Long = withContext(Dispatchers.IO) {
        require(UUID_NAME.matches(item.id))
        val caller = currentCoroutineContext()
        val tree = PathSecurity.resolveWithin(root, item.path + "/original")
        var bytes = 0L
        Files.walkFileTree(tree.toPath(), object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                caller.ensureActive()
                return FileVisitResult.CONTINUE
            }
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                caller.ensureActive()
                bytes += attrs.size()
                return FileVisitResult.CONTINUE
            }
            override fun visitFileFailed(file: Path, exc: IOException) = FileVisitResult.CONTINUE
        })
        bytes
    }

    suspend fun delete(selected: List<Item>): Result = withContext(Dispatchers.IO) {
        require(selected.all { UUID_NAME.matches(it.id) && (it.token == null || it.token.operation == it.id) })
        val caller = currentCoroutineContext()
        var removed = 0
        var bytes = 0L
        for (item in selected) {
            caller.ensureActive()
            val token = item.token ?: continue
            var held: LocalDirectoryDeleteCustody.RecoveryLease? = null
            try {
                AnchoredWorkspaceFiles(root).use { files ->
                    // Serialize the move only. Keep exclusive custody of this operation during the longer walk.
                    WorkspaceFileMutationLocks.withRoot(root) { guard ->
                        val lease = custody.acquireForCleanup(token, guard, item.leaving)
                        held = lease
                        check(lease.validate().source == item.source)
                        if (!item.leaving) {
                            if (files.kind(LEAVING) == AnchoredWorkspaceFiles.Kind.ABSENT) check(files.createDirectory(LEAVING).durable)
                            check(files.directoryKey(item.path) == lease.operationKey)
                            check(files.moveNoReplaceDurable(item.path, files, "$LEAVING/${item.id}").durable)
                        }
                        lease.validateStaged()
                    }
                    val lease = checkNotNull(held)
                    bytes += finish(files, LEAVING, item.id, lease.operationKey, lease.payloadKey, caller) { lease.validateStaged() }
                    removed++
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Keep changed, in-use or partially emptied records for inspection. */ }
            finally { held?.close() }
        }
        Result(removed, bytes, selected.size - removed)
    }

    /** For one folder that the user confirmed on its own. It must still be the listed folder. Unknown files beside it stay. */
    suspend fun deleteUnverified(item: Item): Result = withContext(Dispatchers.IO) {
        require(UUID_NAME.matches(item.id) && item.token == null)
        val caller = currentCoroutineContext()
        var held: Closeable? = null
        try {
            AnchoredWorkspaceFiles(root).use { files ->
                val operationKey = WorkspaceFileMutationLocks.withRoot(root) { guard ->
                    held = custody.lockUnverified(files, item.path, guard)
                    // A deletion that was still being recorded while the list was read is verified by now.
                    check(custody.inspectForCleanup(files, item.id, item.leaving).state != LocalDirectoryDeleteCustody.State.RETAINED)
                    files.directoryKey(item.path)
                }
                val base = item.path.substringBeforeLast('/')
                Result(1, finish(files, base, item.id, operationKey, item.payload, caller) {}, 0)
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { Result(0, 0L, 1) }
        finally { held?.close() }
    }

    private fun finish(files: AnchoredWorkspaceFiles, base: String, id: String, operationKey: String, payloadKey: String,
                       caller: CoroutineContext, confirm: () -> Unit): Long = files.openDirectory(base).use { parent ->
        val bytes = parent.openDirectory(id).use { operation ->
            check(operation.directoryKey() == operationKey)
            val removed = ConfirmedProjectDeletion.emptyRetained(operation, payloadKey, caller)
            confirm()
            // Unlink only known receipts, never recursively sweep staging or another operation.
            operation.withPinnedRoot { fd ->
                val slot = Paths.get("/proc/self/fd/$fd")
                val payload = slot.resolve("original")
                check(identity(payload) == payloadKey)
                Files.delete(payload)
                for (name in RECEIPTS) unlink(slot.resolve(name))
            }
            removed
        }
        parent.withPinnedRoot { fd ->
            val slot = Paths.get("/proc/self/fd/$fd", id)
            check(identity(slot) == operationKey)
            unlink(slot)
        }
        bytes
    }

    /** The folder itself is gone by now. A record that cannot go, or a slot with unknown files, may stay. */
    private fun unlink(path: Path) { try { Files.deleteIfExists(path) } catch (_: IOException) { } }

    private fun identity(path: Path) = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        .takeIf { it.isDirectory }?.fileKey()?.toString()

    private fun ids(files: AnchoredWorkspaceFiles, base: String): List<String> {
        if (files.kind(base) != AnchoredWorkspaceFiles.Kind.DIRECTORY) return emptyList()
        val found = ArrayList<String>()
        files.forEachChild(base) { name ->
            if (UUID_NAME.matches(name) && files.kind("$base/$name") == AnchoredWorkspaceFiles.Kind.DIRECTORY &&
                files.kind("$base/$name/original") == AnchoredWorkspaceFiles.Kind.DIRECTORY) found += name
        }
        return found
    }

    private companion object {
        val RECEIPTS = listOf("observer-attempt.json", "observer-outcome.json", "retained.json", "prepared.json", "lock")
        val UUID_NAME = Regex("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")
    }
}
