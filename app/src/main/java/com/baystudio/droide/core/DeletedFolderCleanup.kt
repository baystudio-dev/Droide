package com.baystudio.droide.core

import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Frees the space of folders deleted from Explorer, only when the user confirms it. A folder first leaves the
 * recovery list in one move and is emptied afterwards, so an interrupted deletion is finished the next time.
 */
internal class DeletedFolderCleanup(
    private val root: File,
    private val custody: LocalDirectoryDeleteCustody = LocalDirectoryDeleteCustody(root),
) {
    /** [source] is the former project path, or null when its record can no longer be read. */
    data class Item(val id: String, val source: String?)
    data class Result(val folders: Int, val bytes: Long, val kept: Int)

    /** For the menu: one short listing, no folder contents. */
    suspend fun any(): Boolean = withContext(Dispatchers.IO) {
        try { AnchoredWorkspaceFiles(root).use { files -> files.kind(LEAVING) == AnchoredWorkspaceFiles.Kind.DIRECTORY || ids(files).isNotEmpty() } }
        catch (_: Exception) { false }
    }

    /** Newest first. Sizes are separate because counting a large folder takes longer than naming it. */
    suspend fun list(): List<Item> = withContext(Dispatchers.IO) {
        sweep()
        AnchoredWorkspaceFiles(root).use { files ->
            ids(files).sortedByDescending { File(root, "$HOME/$it").lastModified() }.map { Item(it, source(files, it)) }
        }
    }

    suspend fun size(id: String): Long = withContext(Dispatchers.IO) {
        walk(PathSecurity.resolveWithin(root, "$HOME/${requireId(id)}/original"), currentCoroutineContext(), delete = false)
    }

    suspend fun delete(ids: List<String>): Result = withContext(Dispatchers.IO) {
        ids.forEach(::requireId)
        val moved = WorkspaceFileMutationLocks.withRoot(root) { guard ->
            AnchoredWorkspaceFiles(root).use { files -> ids.filter { detach(files, it, guard) } }
        }
        val freed = sweep()
        val unfinished = moved.count { File(root, "$LEAVING/$it").exists() }
        Result(moved.size - unfinished, freed, ids.size - moved.size + unfinished)
    }

    /** False while an agent still reads this folder for an archive. */
    private fun detach(files: AnchoredWorkspaceFiles, id: String, guard: WorkspaceMutationGuard): Boolean = try {
        val token = custody.inspect(id).takeIf { it.state == LocalDirectoryDeleteCustody.State.RETAINED }?.token
        val lease = token?.let { custody.acquireRecovery(it, guard) }
        try {
            if (files.kind(LEAVING) == AnchoredWorkspaceFiles.Kind.ABSENT) files.createDirectory(LEAVING)
            files.kind("$HOME/$id/original") == AnchoredWorkspaceFiles.Kind.DIRECTORY &&
                files.moveNoReplaceDurable("$HOME/$id", files, "$LEAVING/$id").published
        } finally { lease?.close() }
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (_: Exception) { false }

    private suspend fun sweep(): Long {
        val caller = currentCoroutineContext()
        val present = AnchoredWorkspaceFiles(root).use { it.kind(LEAVING) == AnchoredWorkspaceFiles.Kind.DIRECTORY }
        return if (present) walk(PathSecurity.resolveWithin(root, LEAVING), caller, delete = true) else 0L
    }

    /** Total file size. Links are counted and deleted themselves, never followed. */
    private fun walk(tree: File, caller: CoroutineContext, delete: Boolean): Long {
        var bytes = 0L
        Files.walkFileTree(tree.toPath(), object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                // Package caches such as Go modules are read-only folders.
                if (delete && !Files.isWritable(dir)) dir.toFile().setWritable(true)
                return FileVisitResult.CONTINUE
            }
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                caller.ensureActive()
                if (!delete || remove(file)) bytes += attrs.size()
                return FileVisitResult.CONTINUE
            }
            override fun visitFileFailed(file: Path, exc: IOException) = FileVisitResult.CONTINUE
            override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                if (delete) remove(dir)
                return FileVisitResult.CONTINUE
            }
        })
        return bytes
    }

    private fun remove(path: Path): Boolean = try { Files.deleteIfExists(path) } catch (_: IOException) { false }

    private fun ids(files: AnchoredWorkspaceFiles): List<String> {
        if (files.kind(HOME) != AnchoredWorkspaceFiles.Kind.DIRECTORY) return emptyList()
        val found = ArrayList<String>()
        files.forEachChild(HOME) { name ->
            if (UUID_NAME.matches(name) && files.kind("$HOME/$name/original") == AnchoredWorkspaceFiles.Kind.DIRECTORY) found += name
        }
        return found
    }

    private fun source(files: AnchoredWorkspaceFiles, id: String): String? = try {
        files.read("$HOME/$id/prepared.json") { input, observed ->
            check(observed.attributes.size() <= LocalDirectoryDeleteCustody.MAX_RECORD_BYTES)
            Json.parseToJsonElement(input.readBytes().toString(Charsets.UTF_8)).jsonObject["source"]?.jsonPrimitive?.content
        }
    } catch (_: Exception) { null }

    private fun requireId(id: String): String = id.also { require(UUID_NAME.matches(it) && UUID.fromString(it).toString() == it) }

    private companion object {
        const val HOME = LocalDirectoryDeleteCustody.HOME
        const val LEAVING = ".droide/local-delete-leaving"
        val UUID_NAME = Regex("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")
    }
}
