package com.baystudio.droide.core

import java.io.File
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileSystemException
import java.security.MessageDigest
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal class MirrorWorkingCopyMutations(
    private val source: File,
    private val working: File,
    private val authority: MirrorMetadataAuthority,
    private val checkpoint: (String, MirrorMetadataAuthority.Intent) -> Unit = { _, _ -> },
) {
    data class Result(val path: String, val applied: Boolean, val conflict: String?, val retained: File?, val stable: File? = null,
                      val postponed: Boolean = false)
    private val retainedRoot = File(authority.directory, "retained")
    private val preparedRoot = File(authority.directory, "prepared")

    suspend fun apply(guard: WorkspaceMutationGuard, expectedRevision: Long,
                      proposals: List<MirrorMetadataAuthority.Proposal>): List<Result> {
        guard.requireRoot(working)
        val context = currentCoroutineContext()
        context.ensureActive()
        var state = authority.load()
        check(state.revision == expectedRevision) { "Synchronization revision changed; no working-copy file was mutated" }
        for (proposal in proposals) if (proposal.before.type == MirrorMetadataAuthority.NodeType.FILE) {
            check(state.baseline[proposal.path] == WorkspaceSyncManifest.Entry(proposal.before.sha256, proposal.before.mode)) {
                "A working-copy file is not the published baseline: ${proposal.path}; it was preserved"
            }
        } else if (proposal.before.type == MirrorMetadataAuthority.NodeType.ABSENT) {
            check(state.baseline.keys.none { it == proposal.path || it.startsWith("${proposal.path}/") } &&
                state.directoryHistory.none { it == proposal.path || it.startsWith("${proposal.path}/") }) {
                "A missing working-copy entry is an unpublished CLI deletion: ${proposal.path}; it was preserved"
            }
        } else if (proposal.before.type == MirrorMetadataAuthority.NodeType.DIRECTORY) {
            WorkspaceProcessPathGuard.requireUnused(File(working, proposal.path))
        }
        // An interruption can only leave one group open, and only its own files need checking afterwards.
        val results = ArrayList<Result>(proposals.size)
        for (group in proposals.chunked(GROUP_SIZE)) {
            context.ensureActive()
            val intents = authority.prepareBatch(state.revision, group)
            try { state = applyGroup(guard, state, intents, context, results) }
            catch (failure: Exception) {
                try { withContext(NonCancellable) { settleInterrupted(guard) } }
                catch (cleanup: Exception) { if (cleanup !== failure) failure.addSuppressed(cleanup) }
                throw failure
            }
        }
        return results
    }

    private fun applyGroup(guard: WorkspaceMutationGuard, initial: MirrorMetadataAuthority.State,
                           intents: List<MirrorMetadataAuthority.Intent>, context: CoroutineContext,
                           result: MutableList<Result>): MirrorMetadataAuthority.State {
        var state = initial
        val nextBaseline = state.baseline.toMutableMap()
        val nextDirectories = state.directoryHistory.toMutableSet()
        val nextConflicts = state.conflicts.toMutableSet()
        val receipts = mutableListOf<MirrorMetadataAuthority.Transition>()
        val postponed = mutableListOf<String>()
        val folders = UnsyncedFolders()
        fun flush(prepared: AnchoredWorkspaceFiles) {
            folders.force(prepared)
            state = authority.finishBatchWithHistory(state.revision, receipts, nextBaseline, nextConflicts, nextDirectories)
            receipts.clear()
        }
        folders.use { AnchoredWorkspaceFiles(source).use { canonical -> AnchoredWorkspaceFiles(working).use { copy ->
            AnchoredWorkspaceFiles(retainedRoot).use { retained -> AnchoredWorkspaceFiles(preparedRoot).use { prepared ->
                for (intent in intents) {
                    context.ensureActive()
                    guard.requireRoot(working)
                    checkpoint("prepared", intent)
                    if (intent.proposed.type == MirrorMetadataAuthority.NodeType.FILE && !stage(canonical, prepared, intent, context)) {
                        postponed += intent.id
                        result += Result(intent.path, false, null, null, postponed = true)
                        continue
                    }
                    checkpoint("staged", intent)
                    if (intent.proposed.type == MirrorMetadataAuthority.NodeType.FILE) {
                        check(node(prepared, preparedRoot, intent.id, context) == intent.proposed) {
                            "Prepared synchronization file changed; CLI data was preserved and recovery is required at $preparedRoot"
                        }
                    }
                    val hadEntry = intent.before.type != MirrorMetadataAuthority.NodeType.ABSENT
                    if (hadEntry) {
                        if (intent.before.type == MirrorMetadataAuthority.NodeType.DIRECTORY) {
                            WorkspaceProcessPathGuard.requireUnused(File(working, intent.path))
                        }
                        val moved = copy.moveNoReplaceDurable(intent.path, retained, intent.retainedName)
                        requireDurable(moved, intent)
                        checkpoint("retired", intent)
                        if (node(retained, retainedRoot, intent.retainedName, context) != intent.before ||
                            (intent.before.type == MirrorMetadataAuthority.NodeType.DIRECTORY &&
                                !knownDirectory(File(retainedRoot, intent.retainedName), intent.path, state, context))) {
                            val restored = retained.moveNoReplaceDurable(intent.retainedName, copy, intent.path)
                            if (restored.published) requireDurable(restored, intent)
                            else check(restored.error == 17) { "Cannot restore retained CLI work (errno=${restored.error}); inspect $retainedRoot" }
                            receipts += MirrorMetadataAuthority.Transition(intent.id, MirrorMetadataAuthority.Phase.PREPARED, MirrorMetadataAuthority.Phase.CONFLICT)
                            result += Result(intent.path, false, "CLI entry changed before capture; both current and retained data were preserved",
                                File(retainedRoot, intent.retainedName).takeUnless { restored.published })
                            nextConflicts += intent.path
                            if (receipts.size >= RECEIPTS_BEFORE_COMMIT) flush(prepared)
                            continue
                        }
                        stableCopy(retained, intent, context)
                        checkpoint("snapshot", intent)
                        check(node(retained, retainedRoot, intent.stableName, context) == intent.before) {
                            "Stable retained copy changed; publication stopped and all versions remain at $retainedRoot"
                        }
                        if (node(retained, retainedRoot, intent.retainedName, context) != intent.before) {
                            val restored = retained.moveNoReplaceDurable(intent.retainedName, copy, intent.path)
                            if (restored.published) requireDurable(restored, intent)
                            else check(restored.error == 17) { "Cannot restore CLI work; inspect $retainedRoot" }
                            nextConflicts += intent.path
                            receipts += MirrorMetadataAuthority.Transition(intent.id, MirrorMetadataAuthority.Phase.PREPARED, MirrorMetadataAuthority.Phase.CONFLICT)
                            result += Result(intent.path, false, "CLI continued writing during stable capture; live and stable versions were preserved",
                                File(retainedRoot, intent.retainedName).takeUnless { restored.published }, File(retainedRoot, intent.stableName))
                            if (receipts.size >= RECEIPTS_BEFORE_COMMIT) flush(prepared)
                            continue
                        }
                    }
                    receipts += MirrorMetadataAuthority.Transition(intent.id, MirrorMetadataAuthority.Phase.PREPARED, MirrorMetadataAuthority.Phase.RETAINED)
                    val publication = when (intent.proposed.type) {
                        MirrorMetadataAuthority.NodeType.FILE ->
                            if (hadEntry) prepared.moveNoReplaceDurable(intent.id, copy, intent.path)
                            else folders.publish(prepared, intent.id, copy, intent.path)
                        MirrorMetadataAuthority.NodeType.DIRECTORY -> copy.createDirectory(intent.path)
                        MirrorMetadataAuthority.NodeType.ABSENT -> AnchoredWorkspaceFiles.MoveReceipt(true, 0)
                    }
                    if (!publication.published && publication.error == 17) {
                        nextConflicts += intent.path
                        receipts += MirrorMetadataAuthority.Transition(intent.id, MirrorMetadataAuthority.Phase.RETAINED, MirrorMetadataAuthority.Phase.CONFLICT)
                        result += Result(intent.path, false, "CLI created a concurrent destination; no version was overwritten",
                            File(retainedRoot, intent.retainedName).takeIf { hadEntry }, File(retainedRoot, intent.stableName).takeIf { hadEntry })
                    } else {
                        requireDurable(publication, intent)
                        checkpoint("published", intent)
                        val matches = node(copy, working, intent.path, context) == intent.proposed
                        val retainedChanged = hadEntry && node(retained, retainedRoot, intent.retainedName, context) != intent.before
                        if (!matches || retainedChanged) nextConflicts += intent.path
                        receipts += MirrorMetadataAuthority.Transition(intent.id, MirrorMetadataAuthority.Phase.RETAINED,
                            if (matches) MirrorMetadataAuthority.Phase.APPLIED else MirrorMetadataAuthority.Phase.CONFLICT)
                        result += Result(intent.path, matches,
                            when {
                                !matches -> "CLI changed the published path concurrently; both live and retained versions were preserved"
                                retainedChanged -> "An open CLI writer changed its retained inode after publication; inspect both retained and stable versions"
                                else -> null
                            },
                            File(retainedRoot, intent.retainedName).takeIf { hadEntry }, File(retainedRoot, intent.stableName).takeIf { hadEntry })
                        if (matches) record(intent, nextBaseline, nextDirectories)
                    }
                    if (receipts.size >= RECEIPTS_BEFORE_COMMIT) flush(prepared)
                }
                if (receipts.isNotEmpty()) flush(prepared)
                authority.withdraw(postponed)
            } }
        } } }
        intents.lastOrNull()?.let { checkpoint("receipts", it) }
        return state
    }

    /** Closes what a stopped, failed or killed synchronization left open, judged only by where each version is now.
     * Nothing is replayed: an unpublished change is undone and the next refresh compares that path again. */
    suspend fun settleInterrupted(guard: WorkspaceMutationGuard) {
        guard.requireRoot(working)
        val pending = authority.pendingOperations()
        if (pending.isEmpty()) return
        val context = currentCoroutineContext()
        var state = authority.load()
        val withdrawn = mutableListOf<String>()
        AnchoredWorkspaceFiles(working).use { copy -> AnchoredWorkspaceFiles(retainedRoot).use { retained ->
            AnchoredWorkspaceFiles(preparedRoot).use { prepared ->
                for (group in pending.chunked(64)) {
                    val receipts = mutableListOf<MirrorMetadataAuthority.Transition>()
                    val baseline = state.baseline.toMutableMap()
                    val directories = state.directoryHistory.toMutableSet()
                    val conflicts = state.conflicts.toMutableSet()
                    for (intent in group) {
                        context.ensureActive()
                        guard.requireRoot(working)
                        // One unreadable entry becomes its own review instead of closing the whole working copy.
                        val outcome = try { outcome(copy, retained, prepared, intent, context) }
                            catch (cancelled: CancellationException) { throw cancelled }
                            catch (_: Exception) { Outcome.UNCLEAR }
                        when (outcome) {
                            Outcome.UNCHANGED -> withdrawn += intent.id
                            Outcome.PUBLISHED -> {
                                receipts += completion(intent, MirrorMetadataAuthority.Phase.APPLIED)
                                record(intent, baseline, directories)
                                if (intent.before.type != MirrorMetadataAuthority.NodeType.ABSENT &&
                                    node(retained, retainedRoot, intent.retainedName, context) != intent.before) conflicts += intent.path
                            }
                            Outcome.UNCLEAR -> {
                                receipts += completion(intent, MirrorMetadataAuthority.Phase.CONFLICT)
                                conflicts += intent.path
                            }
                        }
                    }
                    if (receipts.isNotEmpty()) {
                        retained.forceDirectory()
                        state = authority.finishBatchWithHistory(state.revision, receipts, baseline, conflicts, directories)
                    }
                }
            }
        } }
        authority.withdraw(withdrawn)
    }

    /** Folders that received new entries. Each becomes durable once per commit, always before the receipts that rely on it. */
    private class UnsyncedFolders : java.io.Closeable {
        private val opened = linkedMapOf<String, AnchoredWorkspaceFiles>()

        fun publish(prepared: AnchoredWorkspaceFiles, id: String, copy: AnchoredWorkspaceFiles, path: String): AnchoredWorkspaceFiles.MoveReceipt {
            val folder = copy.openDirectory(path.substringBeforeLast('/', ""))
            var kept = false
            try {
                val key = folder.directoryKey()
                prepared.moveNoReplace(id, folder, path.substringAfterLast('/'))
                kept = opened.putIfAbsent(key, folder) == null
                return AnchoredWorkspaceFiles.MoveReceipt(true, 0)
            } catch (_: FileAlreadyExistsException) { return AnchoredWorkspaceFiles.MoveReceipt(false, 17) }
            finally { if (!kept) folder.close() }
        }

        fun force(prepared: AnchoredWorkspaceFiles) {
            if (opened.isEmpty()) return
            prepared.forceDirectory()
            opened.values.forEach { it.forceOpenDirectory() }
            close()
        }

        override fun close() {
            val folders = opened.values.toList()
            opened.clear()
            folders.forEach { it.close() }
        }
    }

    private enum class Outcome { UNCHANGED, PUBLISHED, UNCLEAR }

    /** The staged file leaves `prepared` only by being published, so its presence proves the change is not visible yet. */
    private fun outcome(copy: AnchoredWorkspaceFiles, retained: AnchoredWorkspaceFiles, prepared: AnchoredWorkspaceFiles,
                        intent: MirrorMetadataAuthority.Intent, context: CoroutineContext): Outcome {
        val absent = AnchoredWorkspaceFiles.Kind.ABSENT
        val staged = prepared.kind(intent.id) != absent
        val current = copy.kind(intent.path)
        if (intent.before.type == MirrorMetadataAuthority.NodeType.ABSENT) {
            if (!staged && current != absent) when (intent.proposed.type) {
                MirrorMetadataAuthority.NodeType.DIRECTORY -> if (current == AnchoredWorkspaceFiles.Kind.DIRECTORY) return published(copy, intent)
                else -> if (node(copy, working, intent.path, context) == intent.proposed) return published(copy, intent)
            }
            discardStaged(prepared, intent)
            return Outcome.UNCHANGED
        }
        val stableKind = retained.kind(intent.stableName)
        if (retained.kind(intent.retainedName) == absent) {
            if (stableKind != absent) return Outcome.UNCLEAR
            discardStaged(prepared, intent)
            return Outcome.UNCHANGED
        }
        val stable = stableKind != absent && node(retained, retainedRoot, intent.stableName, context) == intent.before
        val published = when (intent.proposed.type) {
            MirrorMetadataAuthority.NodeType.FILE -> !staged
            MirrorMetadataAuthority.NodeType.DIRECTORY -> current == AnchoredWorkspaceFiles.Kind.DIRECTORY
            MirrorMetadataAuthority.NodeType.ABSENT -> stable
        }
        if (published) return if (stable) published(copy, intent) else Outcome.UNCLEAR
        if (current != absent) return Outcome.UNCLEAR
        // Repeatable after another interruption: drop the duplicate, return the CLI's own file, then drop the staged copy.
        if (stableKind != absent && !PathSecurity.deleteTreeNoFollow(File(retainedRoot, intent.stableName))) return Outcome.UNCLEAR
        val restored = retained.moveNoReplaceDurable(intent.retainedName, copy, intent.path)
        if (!restored.published) return Outcome.UNCLEAR
        requireDurable(restored, intent)
        discardStaged(prepared, intent)
        return Outcome.UNCHANGED
    }

    /** The process may have died between the rename and its directory flush; the CLI may since have removed the folder. */
    private fun published(copy: AnchoredWorkspaceFiles, intent: MirrorMetadataAuthority.Intent): Outcome {
        val parent = intent.path.substringBeforeLast('/', "")
        if (parent.isEmpty() || copy.kind(parent) == AnchoredWorkspaceFiles.Kind.DIRECTORY) copy.openDirectory(parent).use { it.forceDirectory() }
        return Outcome.PUBLISHED
    }

    private fun discardStaged(prepared: AnchoredWorkspaceFiles, intent: MirrorMetadataAuthority.Intent) {
        if (prepared.kind(intent.id) != AnchoredWorkspaceFiles.Kind.FILE) return
        val key = prepared.openRead(intent.id).use { it.observe().attributes.fileKey() } ?: return
        prepared.deleteRedundantMetadata(intent.id, key)
    }

    private fun completion(intent: MirrorMetadataAuthority.Intent, next: MirrorMetadataAuthority.Phase) = buildList {
        if (next == MirrorMetadataAuthority.Phase.APPLIED && intent.phase == MirrorMetadataAuthority.Phase.PREPARED) {
            add(MirrorMetadataAuthority.Transition(intent.id, intent.phase, MirrorMetadataAuthority.Phase.RETAINED))
        }
        add(MirrorMetadataAuthority.Transition(intent.id,
            if (next == MirrorMetadataAuthority.Phase.APPLIED) MirrorMetadataAuthority.Phase.RETAINED else intent.phase, next))
    }

    private fun record(intent: MirrorMetadataAuthority.Intent, baseline: MutableMap<String, WorkspaceSyncManifest.Entry>,
                       directories: MutableSet<String>) {
        // Only a folder can have had entries below it, so an ordinary file never needs a scan of the whole project.
        if (intent.before.type == MirrorMetadataAuthority.NodeType.DIRECTORY) {
            baseline.keys.removeAll { it.startsWith("${intent.path}/") }
            directories.removeAll { it.startsWith("${intent.path}/") }
        }
        baseline -= intent.path
        directories -= intent.path
        if (intent.proposed.type == MirrorMetadataAuthority.NodeType.FILE) {
            baseline[intent.path] = WorkspaceSyncManifest.Entry(intent.proposed.sha256, intent.proposed.mode)
        } else if (intent.proposed.type == MirrorMetadataAuthority.NodeType.DIRECTORY) directories += intent.path
    }

    fun requireNoInterruptedWork() {
        authority.loadExecutionReadyState()
    }

    fun requireUbuntuLocalConsistency(guard: WorkspaceMutationGuard) {
        guard.requireRoot(working)
        requireNoInterruptedWork()
        guard.requireRoot(working)
    }

    suspend fun inspectRetainedVersions(guard: WorkspaceMutationGuard,
        fingerprints: WorkspaceFileFingerprintCache = WorkspaceFileFingerprintCache(maxEntries = 0)): Set<String> {
        guard.requireRoot(working)
        authority.loadSettledState()
        val context = currentCoroutineContext()
        val detected = linkedSetOf<String>()
        AnchoredWorkspaceFiles(retainedRoot).use { retained ->
            val state = authority.visitOperations { records -> for (record in records) {
                context.ensureActive()
                guard.requireRoot(working)
                if (record.before.type == MirrorMetadataAuthority.NodeType.ABSENT) continue
                val kind = retained.kind(record.retainedName)
                if (record.phase == MirrorMetadataAuthority.Phase.APPLIED) {
                    check(node(retained, retainedRoot, record.stableName, context, fingerprints) == record.before) {
                        "Stable retained version is missing or changed for ${record.path}; recovery stopped at $retainedRoot"
                    }
                    check(kind != AnchoredWorkspaceFiles.Kind.ABSENT) {
                        "Retained CLI inode is missing for ${record.path}; inspect $retainedRoot"
                    }
                }
                if (kind != AnchoredWorkspaceFiles.Kind.ABSENT) {
                    val current = node(retained, retainedRoot, record.retainedName, context, fingerprints)
                    val reviewedSignature = if (record.acknowledgedOriginal != null && kind == AnchoredWorkspaceFiles.Kind.DIRECTORY)
                        MirrorRecoverySnapshot.observe(retainedRoot, record.retainedName, context).node.signature() else current?.signature()
                    val changed = if (record.acknowledgedOriginal != null) record.acknowledgedOriginal != reviewedSignature else current != record.before
                    if (changed) detected += record.path
                }
            } }
            if (detected.isNotEmpty()) authority.commit(state.revision, state.baseline, state.conflicts + detected)
        }
        return detected
    }

    /** False when the project file itself changed or vanished meanwhile: only that file waits for the next refresh. */
    private fun stage(canonical: AnchoredWorkspaceFiles, prepared: AnchoredWorkspaceFiles,
                      intent: MirrorMetadataAuthority.Intent, context: CoroutineContext): Boolean {
        val replaces = intent.before.type != MirrorMetadataAuthority.NodeType.ABSENT
        try { copyVerified(canonical, intent.path, prepared, intent.id, preparedRoot, intent.proposed, context, forceName = replaces) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) {
            // The source may change once more during this check, which only confirms that it has to wait.
            val unchanged = try { node(canonical, source, intent.path, context) == intent.proposed }
                catch (_: WorkspaceFileChangingException) { false }
            if (unchanged) throw failure
            discardStaged(prepared, intent)
            return false
        }
        return true
    }

    private fun copyVerified(original: AnchoredWorkspaceFiles, originalPath: String, destination: AnchoredWorkspaceFiles,
                             destinationPath: String, destinationRoot: File, expected: MirrorMetadataAuthority.Node,
                             context: CoroutineContext, forceName: Boolean = true) {
        original.openRead(originalPath).use { input ->
            val before = input.observe()
            WorkspaceTransferSpace.requireAvailable(destinationRoot, before.attributes.size(), 192L * 1024 * 1024)
            destination.createNew(destinationPath).use { output ->
                val hash = MessageDigest.getInstance("SHA-256")
                val buffer = ByteArray(64 * 1024)
                var count = 0L
                var sinceSpaceCheck = 0L
                while (true) {
                    context.ensureActive()
                    val size = input.read(buffer)
                    if (size < 0) break
                    check(size.toLong() <= before.attributes.size() - count) { "Source grew while preparing synchronization; CLI data was preserved" }
                    output.write(buffer, 0, size)
                    hash.update(buffer, 0, size)
                    count += size
                    sinceSpaceCheck += size
                    if (sinceSpaceCheck >= 16L * 1024 * 1024) {
                        WorkspaceTransferSpace.requireAvailable(destinationRoot, before.attributes.size() - count, 192L * 1024 * 1024)
                        sinceSpaceCheck = 0
                    }
                }
                val after = input.observe()
                check(count == before.attributes.size() && unchanged(before, after) &&
                    hash.digest().hex() == expected.sha256 &&
                    (if (before.executable) 493 else 420) == expected.mode) {
                    "Source changed while preparing synchronization; working and retained data remain at $working and $retainedRoot"
                }
                val named = original.openRead(originalPath).use { it.observe() }
                check(unchanged(before, named)) { "Source identity changed while preparing synchronization; CLI data was preserved" }
                output.force(expected.mode, forceName)
            }
        }
    }

    private fun stableCopy(retained: AnchoredWorkspaceFiles, intent: MirrorMetadataAuthority.Intent,
                           context: CoroutineContext) {
        if (intent.before.type == MirrorMetadataAuthority.NodeType.FILE) {
            copyVerified(retained, intent.retainedName, retained, intent.stableName, retainedRoot, intent.before, context)
            return
        }
        check(intent.before.type == MirrorMetadataAuthority.NodeType.DIRECTORY)
        val tree = AnchoredWorkspaceTree.snapshot(File(retainedRoot, intent.retainedName), WorkspaceFileFingerprintCache(maxEntries = 0), context)
        check(tree.opaque.isEmpty()) { "Retained directory changed before stable capture; all bytes were preserved" }
        requireDurable(retained.createDirectory(intent.stableName), intent)
        for (directory in tree.directories.sortedBy { it.count { character -> character == '/' } }) {
            context.ensureActive()
            requireDurable(retained.createDirectory("${intent.stableName}/$directory"), intent)
        }
        for ((path, value) in tree.files) {
            context.ensureActive()
            copyVerified(retained, "${intent.retainedName}/$path", retained, "${intent.stableName}/$path", retainedRoot,
                MirrorMetadataAuthority.Node.file(WorkspaceSyncManifest.Entry(value.sha256, if (value.executable) 493 else 420)), context)
        }
    }

    /** Only the repeated inspection of old versions passes a cache; publication always reads the bytes. */
    private fun node(files: AnchoredWorkspaceFiles, root: File, relative: String, context: CoroutineContext,
                     fingerprints: WorkspaceFileFingerprintCache = WorkspaceFileFingerprintCache(maxEntries = 0),
    ): MirrorMetadataAuthority.Node? = when (files.kind(relative)) {
        AnchoredWorkspaceFiles.Kind.ABSENT -> MirrorMetadataAuthority.Node.absent
        AnchoredWorkspaceFiles.Kind.FILE -> {
            val value = fingerprints.read(files, relative, File(root, relative).toPath(), context)
            MirrorMetadataAuthority.Node.file(WorkspaceSyncManifest.Entry(value.sha256, if (value.executable) 493 else 420))
        }
        AnchoredWorkspaceFiles.Kind.DIRECTORY -> directoryNode(File(root, relative), context, fingerprints)
        else -> null
    }

    private fun requireDurable(receipt: AnchoredWorkspaceFiles.MoveReceipt, intent: MirrorMetadataAuthority.Intent) {
        if (!receipt.durable) throw FileSystemException(intent.path, authority.directory.path,
            "Synchronization ${if (receipt.published) "published but durability is unconfirmed" else "did not publish"} (errno=${receipt.error}); all retained versions were preserved for recovery")
    }

    private fun unchanged(a: AnchoredWorkspaceFiles.Observation, b: AnchoredWorkspaceFiles.Observation) =
        a.attributes.fileKey() == b.attributes.fileKey() && a.attributes.size() == b.attributes.size() &&
            a.attributes.lastModifiedTime() == b.attributes.lastModifiedTime() && a.changed == b.changed && a.executable == b.executable

    private fun knownDirectory(
        root: File,
        relative: String,
        state: MirrorMetadataAuthority.State,
        context: CoroutineContext,
    ): Boolean {
        val tree = AnchoredWorkspaceTree.snapshot(root, WorkspaceFileFingerprintCache(maxEntries = 0), context)
        if (tree.opaque.isNotEmpty()) return false
        val prefix = "$relative/"
        val expected = state.baseline.filterKeys { it.startsWith(prefix) }.mapKeys { it.key.removePrefix(prefix) }
        if (tree.files.mapValues { (_, file) -> WorkspaceSyncManifest.Entry(file.sha256, if (file.executable) 493 else 420) } != expected) return false
        val expectedDirectories = state.directoryHistory.filter { it.startsWith(prefix) }.mapTo(linkedSetOf()) { it.removePrefix(prefix) }
        val knownRoot = relative in state.directoryHistory || expected.isNotEmpty() || expectedDirectories.isNotEmpty()
        for (path in expected.keys + expectedDirectories.toList()) {
            var slash = path.indexOf('/')
            while (slash >= 0) {
                expectedDirectories += path.substring(0, slash)
                slash = path.indexOf('/', slash + 1)
            }
        }
        return knownRoot && tree.directories == expectedDirectories
    }

    companion object {
        private const val GROUP_SIZE = 256
        // One entry adds up to two receipts and the authority accepts 256 at once.
        private const val RECEIPTS_BEFORE_COMMIT = 255
        fun directoryNode(root: File, context: CoroutineContext,
                          fingerprints: WorkspaceFileFingerprintCache = WorkspaceFileFingerprintCache(maxEntries = 0)): MirrorMetadataAuthority.Node {
            val tree = AnchoredWorkspaceTree.snapshot(root, fingerprints, context)
            val rows = tree.directories.map { "D\t$it" } + tree.opaque.map { "O\t$it" } +
                tree.files.map { (path, value) -> "F\t$path\t${value.sha256}\t${if (value.executable) 493 else 420}" }
            val hash = MessageDigest.getInstance("SHA-256")
            rows.sorted().forEach { hash.update(it.toByteArray(Charsets.UTF_8)); hash.update('\n'.code.toByte()) }
            return MirrorMetadataAuthority.Node.directory(hash.digest().hex())
        }
        private fun ByteArray.hex() = joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}
