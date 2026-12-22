package com.baystudio.droide.core

import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal class IncompleteEmptyProjectSetup(val generation: String) : IllegalStateException(
    "Initial setup stopped after recording the registration. The project catalog and workspace folders are empty.",
)

/** Application-only first registration; existing catalogs keep their current store and format. */
internal class DefaultProjectStartup(
    appFilesDir: File,
    private val modeGuard: DefaultCatalogModeGuard = DefaultCatalogModeGuard(appFilesDir),
    private val checkpoint: (String) -> Unit = {},
) {
    private val app = appFilesDir.canonicalFile
    private val metadata = File(app, ".droide")
    private val storage = File(app, "catalog-startup")
    private val slot = File(storage, "initial-project-registration")
    private val membership = File(storage, "catalog-membership.json")

    internal fun requireDefaultMode() = modeGuard.requireDefaultMode()
    /** An interrupted first registration has no catalog yet and keeps its own resume path in [prepare]. */
    val hasCatalog: Boolean get() = File(metadata, "projects.json").isFile

    private fun checkedCheckpoint(point: String) {
        requireDefaultMode()
        checkpoint(point)
        requireDefaultMode()
    }

    suspend fun prepare(emptySetupGeneration: String? = null) = withContext(Dispatchers.IO) {
        WorkspaceFileMutationLocks.withRoot(app) { guard ->
            requireDefaultMode()
            val context = currentCoroutineContext()
            guard.requireRoot(app)
            val hasEvidence = AnchoredWorkspaceFiles(app).use { files ->
                val storageKind = files.kind(storage.name)
                val existing = storageKind != AnchoredWorkspaceFiles.Kind.ABSENT
                if (emptySetupGeneration != null) {
                    check(storageKind == AnchoredWorkspaceFiles.Kind.DIRECTORY &&
                        files.kind(".droide") == AnchoredWorkspaceFiles.Kind.DIRECTORY &&
                        files.kind("projects") == AnchoredWorkspaceFiles.Kind.DIRECTORY &&
                        files.kind(storage.name + "/" + membership.name) == AnchoredWorkspaceFiles.Kind.FILE &&
                        files.kind(storage.name + "/" + slot.name) == AnchoredWorkspaceFiles.Kind.ABSENT) {
                        "The reviewed registration changed. Retry normal startup."
                    }
                }
                // Do not enroll or migrate a pre-existing installation merely by opening it.
                if (!existing && files.kind(".droide/projects.json") != AnchoredWorkspaceFiles.Kind.ABSENT) return@withRoot
                if (existing && (files.kind(storage.name + "/" + membership.name) != AnchoredWorkspaceFiles.Kind.ABSENT ||
                        files.kind(storage.name + "/" + slot.name) != AnchoredWorkspaceFiles.Kind.ABSENT)) {
                    check(files.kind(".droide") == AnchoredWorkspaceFiles.Kind.DIRECTORY &&
                        files.kind("projects") == AnchoredWorkspaceFiles.Kind.DIRECTORY) {
                        "Registered workspace storage is missing. Existing records were preserved."
                    }
                }
                ensureDirectory(files, ".droide")
                ensureDirectory(files, "projects")
                if (!existing) {
                    // A missing catalog is not authority to adopt arbitrary project folders.
                    FileProjectStore(app).loadCatalog()
                    ensureDirectory(files, storage.name)
                }
                files.openDirectory(storage.name).use { owner ->
                    var populated = false
                    owner.forEachChild { populated = true }
                    if (!populated) {
                        val catalog = FileProjectStore(app).loadCatalog()
                        check(!catalog.revision.existed) { "Empty startup evidence cannot replace an existing registration" }
                    }
                    populated
                }
            }
            val bootstrap = CanonicalJournalBootstrap(slot, MAX_CATALOG_BYTES) { checkedCheckpoint("enrollment/$it") }
            val witnessOnly = hasEvidence && AnchoredWorkspaceFiles(storage).use { files ->
                files.kind(slot.name) == AnchoredWorkspaceFiles.Kind.ABSENT &&
                    files.kind(membership.name) == AnchoredWorkspaceFiles.Kind.FILE
            }
            if (emptySetupGeneration != null) check(witnessOnly) { "Setup changed. Retry normal startup." }
            if (witnessOnly) {
                bootstrap.finishReviewedEmptyRegistration(metadata, InitialProjectRegistration.AUTHORITY_ID, membership, context) { generation ->
                    requireDefaultMode()
                    AnchoredWorkspaceFiles(app).use { files ->
                        for (folder in listOf(".droide", "projects")) files.forEachChild(folder) {
                            error("Existing project data requires review before setup can continue.")
                        }
                        files.forEachChild(storage.name) { name ->
                            check(name == membership.name) { "Additional registration records require review." }
                        }
                    }
                    if (emptySetupGeneration == null) throw IncompleteEmptyProjectSetup(generation)
                    check(emptySetupGeneration == generation) { "The reviewed registration changed. Retry normal startup." }
                }
            }
            val inspection = if (hasEvidence) {
                try {
                    bootstrap.inspectWithMembership(metadata, InitialProjectRegistration.AUTHORITY_ID, membership, context)
                } catch (changed: CanonicalJournalBootstrap.StaleInitialMembership) {
                    // A completed, default-mode install can survive an Android storage remount
                    // or a file-preserving data copy. Never resume pending work with new keys.
                    if (witnessOnly || emptySetupGeneration != null) throw changed
                    val bindings = changed.history
                    checkedCheckpoint("reopen-before-review")
                    val saved = bootstrap.inspectRestoredInitial(metadata, membership, context, bindings)
                    val registration = InitialProjectRegistration(app, saved.enrollment, MAX_CATALOG_BYTES)
                    registration.verifyRestoredCatalog(saved.history, bindings)
                    checkedCheckpoint("reopen-after-review")
                    check(bootstrap.inspectRestoredInitial(metadata, membership, context, bindings) == saved)
                    registration.verifyRestoredCatalog(saved.history, bindings)
                    requireDefaultMode()
                    context.ensureActive()
                    guard.requireRoot(app)
                    return@withRoot
                }
            } else {
                bootstrap.createWithMembership(metadata, InitialProjectRegistration.AUTHORITY_ID, membership, context)
                bootstrap.inspectWithMembership(metadata, InitialProjectRegistration.AUTHORITY_ID, membership, context)
            }
            val registration = InitialProjectRegistration(app, inspection.enrollment, MAX_CATALOG_BYTES, ::checkedCheckpoint)
            if (inspection.history.pending == null && inspection.history.completed.isEmpty()) registration.prepare()
            // resume() completes only witnessed outcomes. It never replays an uncertain move.
            registration.resume()
            requireDefaultMode()
            context.ensureActive()
            guard.requireRoot(app)
        }
    }

    /** The user reviewed that the registered Default folder is gone. Its receipts are kept aside and the existing
     * catalog then opens like one from before first registration was recorded. */
    suspend fun retireFirstRegistration() = withContext(Dispatchers.IO) {
        WorkspaceFileMutationLocks.withRoot(app) { guard ->
            requireDefaultMode()
            guard.requireRoot(app)
            AnchoredWorkspaceFiles(app).use { files ->
                if (files.kind(storage.name) == AnchoredWorkspaceFiles.Kind.ABSENT) return@withRoot
                check(files.kind(".droide/projects.json") == AnchoredWorkspaceFiles.Kind.FILE) {
                    "Registered project catalog is missing. Existing records were preserved."
                }
                val retired = "${storage.name}-retired-${UUID.randomUUID()}"
                check(files.moveNoReplaceDurable(storage.name, files, retired).durable) {
                    "First registration records could not be set aside; existing project data was preserved"
                }
            }
            modeGuard.storageRetired()
            requireDefaultMode()
        }
    }

    private fun ensureDirectory(files: AnchoredWorkspaceFiles, name: String) {
        when (files.kind(name)) {
            AnchoredWorkspaceFiles.Kind.ABSENT -> check(files.createDirectory(name).durable) {
                "Startup storage creation needs recovery: $name; existing project data was preserved"
            }
            AnchoredWorkspaceFiles.Kind.DIRECTORY -> files.directoryKey(name)
            else -> error("Startup storage is not an owned directory: $name")
        }
    }

    private companion object { const val MAX_CATALOG_BYTES = 1_000_000L }
}
