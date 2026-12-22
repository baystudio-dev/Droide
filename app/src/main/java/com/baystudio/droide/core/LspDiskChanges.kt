package com.baystudio.droide.core

import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** Workspace-relative language-server inputs that appeared, changed or disappeared. */
internal class LspFileChanges {
    val created = arrayListOf<String>()
    val changed = arrayListOf<String>()
    val deleted = arrayListOf<String>()
    val paths get() = created + changed + deleted
    val isEmpty get() = created.isEmpty() && changed.isEmpty() && deleted.isEmpty()
}

/**
 * Finds outside changes to language-server inputs. Work starts only from an event and only while a
 * server needs it. There is no timer and no directory watch, and bursts of events share one check.
 */
internal class LspDiskChanges(
    private val root: File,
    private val scope: CoroutineScope,
    private val needed: () -> Boolean,
    private val openDocuments: () -> Collection<String>,
    private val limits: Limits = Limits(),
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val nanoTime: () -> Long = System::nanoTime,
    private val onChecked: suspend (Result) -> Unit,
) {
    data class Limits(val entries: Int = 50_000, val files: Int = 10_000, val depth: Int = 20,
        val scanMillis: Long = 5_000, val gapMillis: Long = 500, val folders: Int = 32)

    /** [unknown] means that files may differ beyond [changes]; [reported] means that they certainly do. */
    class Result(val changes: LspFileChanges, val unknown: Boolean, val reported: Boolean)

    private enum class Reason { BEGIN, POSSIBLE, REPORTED }
    private class Stamp(var value: Long, var pass: Int)

    // One relevant file costs one map entry; contents are never read.
    private val lane = Mutex()
    private val stamps = HashMap<String, Stamp>()
    private val folders = HashSet<String>()
    private var pass = 0
    @Volatile private var known = false
    @Volatile private var narrow = false

    private val lock = Any()
    private var running = false
    private var requested = 0L
    private var reason = Reason.BEGIN
    private var missed = false
    private var earliest: Long? = null
    private val finished = MutableStateFlow(0L)
    @Volatile var scans = 0; private set

    /** Remembers the current files before a server reads them. */
    fun begin() {
        if (synchronized(lock) { (known || running) && !missed }) return
        request(Reason.BEGIN)
    }

    /** Something may have changed files; [reported] when it certainly did. */
    fun check(reported: Boolean = false) {
        if (!needed()) { synchronized(lock) { missed = true }; return }
        request(if (reported) Reason.REPORTED else Reason.POSSIBLE)
    }

    /** Droide changed exactly these files or folders, so nothing else is read. */
    fun record(paths: List<String>, publish: suspend (LspFileChanges, unknown: Boolean) -> Unit) {
        if (!needed()) { synchronized(lock) { missed = true }; return }
        scope.launch(io) {
            val changes = LspFileChanges()
            val unknown = lane.withLock { paths.count { !observe(it, changes) } > 0 }
            if (unknown || !changes.isEmpty) deliver { publish(changes, unknown) }
        }
    }

    /** Waits for checks that events have already started. False when they are still pending. */
    suspend fun awaitPending(timeoutMillis: Long = 1_000): Boolean {
        val target = synchronized(lock) { if (!running) return true; requested }
        return withTimeoutOrNull(timeoutMillis) { finished.first { it >= target } } != null
    }

    /** Settles changes from processes that never announced them. Large projects rely on events alone. */
    suspend fun settle(timeoutMillis: Long = 5_000): Boolean {
        if (!narrow) check()
        return awaitPending(timeoutMillis)
    }

    private fun request(why: Reason) = synchronized(lock) {
        requested++
        if (why > reason) reason = why
        if (!running) { running = true; scope.launch(io) { drain() } }
    }

    private suspend fun drain() {
        while (true) {
            val wait = synchronized(lock) { earliest?.minus(nanoTime()) } ?: 0L
            if (wait > 0L) delay(TimeUnit.NANOSECONDS.toMillis(wait) + 1)
            val target: Long
            val why: Reason
            synchronized(lock) { target = requested; why = reason; reason = Reason.BEGIN; missed = false }
            val started = nanoTime()
            val first = !known
            val changes = LspFileChanges()
            val complete = lane.withLock { scan(changes) }
            // At most a tenth of the time is ever spent checking.
            val pause = maxOf(TimeUnit.MILLISECONDS.toNanos(limits.gapMillis), (nanoTime() - started) * 9)
            val unknown = why > Reason.BEGIN && (!complete || first)
            if (unknown || !changes.isEmpty) deliver { onChecked(Result(changes, unknown, why == Reason.REPORTED)) }
            synchronized(lock) {
                earliest = nanoTime() + pause
                finished.value = target
                if (requested == target) { running = false; return }
            }
        }
    }

    /** A server that stops while it is being notified must not end later checks. */
    private suspend fun deliver(block: suspend () -> Unit) {
        try { runSuspendCatching(block) } catch (_: CancellationException) { currentCoroutineContext().ensureActive() }
    }

    /** Caller owns [lane]. False when only the folders of open documents could be compared. */
    private fun scan(changes: LspFileChanges): Boolean {
        scans++
        if (!narrow) {
            if (walk("", limits.depth, changes.takeIf { known })) { known = true; return true }
            // Too large to compare as a whole, so it is never walked again.
            narrow = true
            stamps.clear()
        }
        val open = openDocuments().map { it.substringBeforeLast('/', "") }.distinct().take(limits.folders)
        open.forEach { folder -> walk(folder, 1, changes.takeUnless { folders.add(folder) }) }
        if (folders.retainAll(open.toSet())) keepOpenFolders()
        known = true
        return false
    }

    /** Compares one folder with its remembered state; a null [changes] only remembers it. */
    private fun walk(folder: String, depth: Int, changes: LspFileChanges?): Boolean {
        val current = ++pass
        val prefix = root.path.length + 1
        val base = if (folder.isEmpty()) root.toPath() else File(root, folder).toPath()
        val deadline = nanoTime() + TimeUnit.MILLISECONDS.toNanos(limits.scanMillis)
        var entries = 0
        var complete = true
        try {
            Files.walkFileTree(base, emptySet(), depth, object : SimpleFileVisitor<Path>() {
                private fun admitted(): Boolean {
                    if (++entries > limits.entries || stamps.size > limits.files || (entries and 255) == 0 && nanoTime() > deadline) complete = false
                    return complete
                }
                override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes) = when {
                    !admitted() -> FileVisitResult.TERMINATE
                    dir != base && LspDiskInputs.skipsFolder(dir.fileName.toString()) -> FileVisitResult.SKIP_SUBTREE
                    else -> FileVisitResult.CONTINUE
                }
                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (!admitted()) return FileVisitResult.TERMINATE
                    if (attrs.isRegularFile && LspDiskInputs.tracks(file.fileName.toString())) {
                        val path = file.toString().substring(prefix)
                        val value = stamp(attrs)
                        val existing = stamps[path]
                        if (existing == null) { stamps[path] = Stamp(value, current); changes?.created?.add(path) }
                        else { if (existing.value != value) { existing.value = value; changes?.changed?.add(path) }; existing.pass = current }
                    }
                    return FileVisitResult.CONTINUE
                }
                override fun visitFileFailed(file: Path, failure: IOException) = FileVisitResult.CONTINUE
                override fun postVisitDirectory(dir: Path, failure: IOException?) = FileVisitResult.CONTINUE
            })
        } catch (_: IOException) { complete = false }
        if (complete) forget(changes) { path, stamp -> stamp.pass != current &&
            if (depth > 1) inside(path, folder) else path.substringBeforeLast('/', "") == folder }
        return complete
    }

    /** Caller owns [lane]. False when a removed folder's former files are not remembered. */
    private fun observe(path: String, changes: LspFileChanges): Boolean {
        val clean = path.trim('/')
        if (clean.isEmpty()) return false
        val name = clean.substringAfterLast('/')
        if (clean.substringBeforeLast('/', "").split('/').any { it.isNotEmpty() && LspDiskInputs.skipsFolder(it) }) return true
        val attributes = try {
            Files.readAttributes(File(root, clean).toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        } catch (_: IOException) { null }
        val remembers = !narrow || clean.substringBeforeLast('/', "") in folders
        when {
            attributes == null -> {
                if (LspDiskInputs.tracks(name)) { stamps.remove(clean); changes.deleted += clean; return true }
                forget(changes) { candidate, _ -> inside(candidate, clean) }
                return known && !narrow
            }
            attributes.isDirectory -> return LspDiskInputs.skipsFolder(name) ||
                walk(clean, limits.depth, changes).also { if (narrow) keepOpenFolders() }
            attributes.isRegularFile && LspDiskInputs.tracks(name) -> {
                val existing = stamps[clean]
                (if (existing == null) changes.created else changes.changed) += clean
                if (existing != null) existing.value = stamp(attributes)
                else if (remembers) stamps[clean] = Stamp(stamp(attributes), pass)
            }
        }
        return true
    }

    private fun keepOpenFolders() { stamps.keys.retainAll { it.substringBeforeLast('/', "") in folders } }

    private inline fun forget(changes: LspFileChanges?, gone: (String, Stamp) -> Boolean) {
        val iterator = stamps.entries.iterator()
        while (iterator.hasNext()) {
            val (path, stamp) = iterator.next()
            if (gone(path, stamp)) { changes?.deleted?.add(path); iterator.remove() }
        }
    }

    private fun inside(path: String, folder: String) =
        folder.isEmpty() || path.length > folder.length && path[folder.length] == '/' && path.startsWith(folder)

    private fun stamp(attributes: BasicFileAttributes): Long =
        (attributes.size() * 31 + attributes.lastModifiedTime().to(TimeUnit.NANOSECONDS)) * 31 + attributes.fileKey().hashCode()
}
