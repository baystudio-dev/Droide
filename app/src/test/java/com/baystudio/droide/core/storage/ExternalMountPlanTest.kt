package com.baystudio.droide.core.storage

import com.baystudio.droide.core.TerminalLaunchSpec
import org.junit.Assert.*
import org.junit.Test

class ExternalMountPlanTest {
    private val snapshot = StorageAccessSnapshot(true, true, true, listOf(
        SharedStorageVolume("/storage/emulated/10", "Primary", true, true),
        SharedStorageVolume("/storage/A123-4567", "SD", false, true)), 4)
    private val original = TerminalLaunchSpec(prefix = listOf("proot", "-r", "/private/rootfs", "-b", "/dev", "-w", "/private/project",
        "/usr/bin/env", "-i", "HOME=/root", "PATH=/usr/bin"), shell = "/bin/bash")

    @Test fun newUserLaunchAddsActualVolumesWithoutChangingCwdOrEnvironment() {
        for (purpose in StorageLaunchPurpose.entries.filter { it != StorageLaunchPurpose.PRIVATE }) {
            val next = ExternalMountPlan.apply(original, snapshot, purpose)
            assertTrue(next.prefix.contains("/storage/emulated/10:/sdcard"))
            assertTrue(next.prefix.contains("/storage/A123-4567:/storage/A123-4567"))
            assertEquals(original.prefix.drop(original.prefix.indexOf("-w")), next.prefix.drop(next.prefix.indexOf("-w")))
            assertEquals(original.environment, next.environment)
            assertEquals(4L, next.storageAccess.generation)
            assertEquals(purpose, next.storageAccess.purpose)
        }
        assertTrue(original.storageAccess.paths.isEmpty())
        assertFalse(original.prefix.any { it.startsWith("/storage/") })
    }

    @Test fun noMountsWithoutBothUserChoiceAndOsGrantOrForPrivateProbe() {
        for (state in listOf(snapshot.copy(supported = false), snapshot.copy(enabled = false), snapshot.copy(granted = false))) {
            assertEquals(original.prefix, ExternalMountPlan.apply(original, state, StorageLaunchPurpose.USER_TERMINAL).prefix)
        }
        assertEquals(original.prefix, ExternalMountPlan.apply(original, snapshot, StorageLaunchPurpose.PRIVATE).prefix)
    }

    @Test fun malformedOrPrivateVolumePathsCannotBecomeProotArguments() {
        for (path in listOf("/", "/data", "/data/user/0", "/storage/", "/storage/a:/data", "/storage/a\n-b", "/storage/../data", "/storage/a/")) {
            assertFalse(path, ExternalMountPlan.validVolumePath(path))
            val state = snapshot.copy(volumes = listOf(SharedStorageVolume(path, "bad", true, true)))
            assertEquals(original.prefix, ExternalMountPlan.apply(original, state, StorageLaunchPurpose.USER_TERMINAL).prefix)
        }
    }

    @Test fun remountingAnExistingSpecIsRejected() {
        val mounted = ExternalMountPlan.apply(original, snapshot, StorageLaunchPurpose.USER_TERMINAL)
        assertThrows(IllegalArgumentException::class.java) { ExternalMountPlan.apply(mounted, snapshot, StorageLaunchPurpose.USER_TASK) }
    }

    @Test fun volumeMatchingDoesNotConfusePathPrefixes() {
        assertNull(snapshot.volumeFor("/storage/A123-45678/file"))
        assertNotNull(snapshot.volumeFor("/storage/A123-4567/file"))
        assertNull(snapshot.copy(enabled = false).volumeFor("/storage/A123-4567/file"))
    }

    @Test fun liveUserLaunchCanReceiveLaterGrantsAndPrivateLaunchStaysIsolated() {
        val portal = java.io.File("/private/portal")
        val env = "PROOT_DROIDE_STORAGE_PORTAL"
        val disabled = snapshot.copy(enabled = false, volumes = emptyList())
        for (purpose in StorageLaunchPurpose.entries - StorageLaunchPurpose.PRIVATE) {
            val beforeGrant = ExternalMountPlan.applyLive(original, disabled, purpose, portal)
            assertTrue(beforeGrant.storageAccess.live)
            assertTrue(beforeGrant.storageAccess.paths.isEmpty())
            assertEquals(portal.path, beforeGrant.environment[env])
            assertEquals(original.prefix, beforeGrant.prefix)
            assertFalse(beforeGrant.interactiveCommand().any { env in it })
            val afterGrant = ExternalMountPlan.applyLive(original, snapshot, purpose, portal)
            assertEquals(beforeGrant.prefix, afterGrant.prefix)
            assertEquals(snapshot.volumes.map { it.path }, afterGrant.storageAccess.paths)
        }
        assertSame(original, ExternalMountPlan.applyLive(original, snapshot, StorageLaunchPurpose.PRIVATE, portal))
        assertSame(original, ExternalMountPlan.applyLive(original, snapshot.copy(supported = false),
            StorageLaunchPurpose.USER_TERMINAL, portal))
    }

    // Android 10 reports app data through /data/user/0, a link; the tracer would show the real path instead of /storage.
    @Test fun thePortalIsHandedOverByItsRealPath() {
        val base = java.nio.file.Files.createTempDirectory("droide-storage-link-").toFile().canonicalFile
        try {
            val real = java.io.File(base, "data/no_backup").apply { check(mkdirs()) }
            val link = java.nio.file.Files.createSymbolicLink(java.io.File(base, "user").toPath(), java.io.File(base, "data").toPath()).toFile()
            assertEquals(LiveStoragePortal.directoryIn(real), LiveStoragePortal.directoryIn(java.io.File(link, "no_backup")))
            assertEquals(java.io.File(real, "droide-storage-portal"), LiveStoragePortal(java.io.File(link, "no_backup")).directory)
        } finally { com.baystudio.droide.core.PathSecurity.deleteTreeNoFollow(base) }
    }

    @Test fun storageIndexRefreshRevokesOldLocationsAndPreservesUnrelatedData() {
        val dir = java.nio.file.Files.createTempDirectory("droide-storage-portal-").toFile()
        try {
            val portal = LiveStoragePortal(dir)
            val grant = java.io.File(portal.directory, "locations")
            val index = java.io.File(portal.directory, "index")
            val disabled = snapshot.copy(enabled = false, volumes = emptyList())
            portal.publish(disabled)
            assertFalse(grant.exists())
            portal.publish(snapshot)
            assertEquals(listOf("S\t/storage/A123-4567", "P\t/storage/emulated/10"), grant.readLines())
            assertEquals(setOf("emulated", "A123-4567", "self"), index.list()!!.toSet())
            val identity = java.nio.file.Files.readAttributes(grant.toPath(),
                java.nio.file.attribute.BasicFileAttributes::class.java).fileKey()
            portal.publish(snapshot.copy(generation = 8))
            assertEquals(identity, java.nio.file.Files.readAttributes(grant.toPath(),
                java.nio.file.attribute.BasicFileAttributes::class.java).fileKey())
            val sentinel = java.io.File(dir, "user-text").apply { writeText("keep") }
            java.nio.file.Files.createSymbolicLink(java.io.File(index, "unexpected").toPath(), sentinel.toPath())
            portal.publish(snapshot.copy(volumes = snapshot.volumes.filterNot { it.primary }))
            assertEquals(listOf("S\t/storage/A123-4567"), grant.readLines())
            assertEquals(setOf("A123-4567"), index.list()!!.toSet())
            assertEquals("keep", sentinel.readText())
            portal.publish(disabled)
            assertFalse(grant.exists())
            assertTrue(index.list()!!.isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun androidPrimaryAliasesUseTheGrantedUsersVolume() {
        val primary = snapshot.volumes.single { it.primary }
        for (alias in listOf("/sdcard", "/mnt/sdcard", "/storage/self/primary")) {
            assertEquals(java.io.File(primary.path).canonicalFile, ExternalMountPlan.resolve(snapshot, alias))
            assertEquals(java.io.File(primary.path, "Download/two words").canonicalFile,
                ExternalMountPlan.resolve(snapshot, "$alias/Download/two words"))
            assertThrows(IllegalArgumentException::class.java) { ExternalMountPlan.resolve(snapshot, "$alias/../../private") }
            assertThrows(IllegalStateException::class.java) { ExternalMountPlan.resolve(snapshot.copy(granted = false), alias) }
        }
        assertThrows(IllegalArgumentException::class.java) { ExternalMountPlan.resolve(snapshot, "/storage/self/primary-other") }
        assertThrows(IllegalArgumentException::class.java) { ExternalMountPlan.resolve(snapshot, "/storage/emulated/0/Download") }
        val removableOnly = snapshot.copy(volumes = snapshot.volumes.filterNot { it.primary })
        assertThrows(IllegalArgumentException::class.java) { ExternalMountPlan.resolve(removableOnly, "/sdcard/Download") }
    }
}
