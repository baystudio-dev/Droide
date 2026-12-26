package com.baystudio.droide.core

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ProjectPermanentDeletionTest {
    private fun fixture(block: suspend (File, ProjectManager) -> Unit) = runBlocking {
        val app = Files.createTempDirectory("droide-delete-project-").toFile()
        try { block(app, ProjectManager(app).apply { init() }) }
        finally { PathSecurity.deleteTreeNoFollow(app) }
    }

    @Test fun deletionReleasesTheLocalTreeAndKeepsDefaultAndExternalData() = fixture { app, manager ->
        val outside = File(app, "device-folder").apply { mkdir() }
        val original = File(outside, "work.txt").apply { writeText("external") }
        val project = manager.add("Local copy", treeUri = "content://test/tree/original")
        manager.restoreToRecent(project.id)
        val root = File(project.rootPath)
        val objects = File(root, ".git/objects").apply { mkdirs() }
        objects.resolve("history").writeText("git")
        assertTrue(objects.setWritable(false, false))
        val rawName = java.nio.file.Paths.get(java.net.URI.create(root.toPath().toUri().toASCIIString() + "%FF+directory"))
        assertTrue(rawName.toUri().rawPath.endsWith("/%FF+directory"))
        Files.createDirectory(rawName)
        Files.write(rawName.resolve("work"), byteArrayOf(1))
        Files.createSymbolicLink(root.resolve("directory link").toPath(), outside.toPath())
        Files.createSymbolicLink(root.resolve("broken link").toPath(), outside.resolve("missing").toPath())
        Files.createLink(root.resolve("file link").toPath(), original.toPath())
        val review = manager.reviewProjectDeletion(project.id)
        coroutineScope { List(2) { async { manager.deleteProject(review) } }.awaitAll() }
        assertFalse(root.exists())
        assertFalse(File(root.parentFile, ".delete-${project.id}").exists())
        assertEquals("external", original.readText())
        assertTrue(manager.recentProjects.value.none { it.id == project.id })
        assertTrue(manager.pendingProjectDeletions.value.isEmpty())
        val reopened = ProjectManager(app).apply { init() }
        assertEquals(listOf("default"), reopened.projects.value.map { it.id })
        assertTrue(reopened.activeRoot().isDirectory)
    }

    @Test fun storedAndMissingProjectsCanBeDeletedWithoutRecreatingThem() = fixture { _, manager ->
        val stored = manager.add("Stored")
        manager.removeWorkspace(stored.id)
        File(stored.rootPath, "data").writeText("local")
        manager.deleteProject(manager.reviewProjectDeletion(stored.id))
        assertFalse(File(stored.rootPath).exists())
        val missing = manager.add("Missing")
        manager.removeWorkspace(missing.id)
        assertTrue(PathSecurity.deleteTreeNoFollow(File(missing.rootPath)))
        val review = manager.reviewProjectDeletion(missing.id)
        assertNull(review.directoryKey)
        manager.deleteProject(review)
        assertFalse(File(missing.rootPath).exists())
        assertTrue(manager.storedProjects.value.isEmpty())
    }

    @Test fun applicationCatalogRequiresTheProjectWriterToFinishFirst() = fixture { app, _ ->
        val manager = ProjectManager.forApplication(app).apply { init() }
        val project = manager.add("Busy")
        val folder = File(project.rootPath)
        val file = folder.resolve("work").apply { writeText("running") }
        val selection = manager.reviewProjectDeletion(project.id)
        ExportWriterAdmission.beginWriter(folder, "test terminal").use {
            assertTrue(runCatching { manager.deleteProject(selection) }.isFailure)
            assertEquals("running", file.readText())
            assertTrue(manager.projects.value.any { it.id == project.id })
        }
        manager.deleteProject(selection)
        assertFalse(folder.exists())
        assertTrue(ProjectManager.forApplication(app).apply { init() }.projects.value.none { it.id == project.id })
    }

    @Test fun aReviewCannotDeleteAnActiveDefaultOrReplacedFolder() = fixture { _, manager ->
        assertTrue(runCatching { manager.reviewProjectDeletion("default") }.isFailure)
        val project = manager.add("Working")
        val review = manager.reviewProjectDeletion(project.id)
        val root = File(project.rootPath)
        root.resolve("draft").writeText("original")
        manager.switch(project.id)
        assertTrue(runCatching { manager.deleteProject(review) }.isFailure)
        assertTrue(runCatching { manager.reviewProjectDeletion(project.id) }.isFailure)
        manager.switch("default")
        val original = File(root.parentFile, "kept-original")
        Files.move(root.toPath(), original.toPath())
        assertTrue(root.mkdir())
        root.resolve("draft").writeText("replacement")
        assertTrue(runCatching { manager.deleteProject(review) }.isFailure)
        assertEquals("original", original.resolve("draft").readText())
        assertEquals("replacement", root.resolve("draft").readText())
        assertTrue(manager.projects.value.any { it.id == project.id })
    }

    @Test fun restartBeforeCatalogCommitRestoresFilesInsteadOfPurging() = fixture { app, manager ->
        val project = manager.add("Interrupted")
        val original = File(project.rootPath, "work").apply { writeText("keep") }
        val store = FileProjectStore(app)
        val review = manager.reviewProjectDeletion(project.id)
        val relocation = ProjectWorkspaceRelocation(app)
        relocation.withLock {
            val before = store.load()
            relocation.move(relocation.prepare(project, before, before - project, store, review))
        }
        val restarted = ProjectManager(app).apply { init() }
        assertEquals("keep", original.readText())
        assertTrue(restarted.pendingProjectDeletions.value.isEmpty())
        assertTrue(restarted.projects.value.any { it.id == project.id })
    }

    @Test fun pendingCleanupAfterRestartIsBoundToTheConfirmedTreeAndCanRetry() = fixture { app, manager ->
        val legacy = manager.add("Retained workspace")
        val retainedLegacy = File(requireNotNull(manager.deleteWorkspace(legacy.id)?.recoveryPath))
        val project = manager.add("Interrupted")
        File(project.rootPath, "work").writeText("delete")
        val store = FileProjectStore(app)
        val review = manager.reviewProjectDeletion(project.id)
        val relocation = ProjectWorkspaceRelocation(app)
        relocation.withLock {
            val before = store.load()
            val after = before - project
            relocation.move(relocation.prepare(project, before, after, store, review))
            store.save(after)
        }
        val restarted = ProjectManager(app).apply { init() }
        assertEquals(mapOf(project.id to project.name), restarted.pendingProjectDeletions.value)
        val retained = File(File(project.rootPath).parentFile, ".delete-${project.id}")
        val held = File(app, "held-tree")
        Files.move(retained.toPath(), held.toPath())
        assertTrue(retained.mkdir())
        retained.resolve("other-work").writeText("preserve")
        assertTrue(runCatching { restarted.retryProjectDeletion(project.id) }.isFailure)
        assertEquals("preserve", retained.resolve("other-work").readText())
        Files.move(retained.toPath(), File(app, "replacement").toPath())
        Files.move(held.toPath(), retained.toPath())
        restarted.retryProjectDeletion(project.id)
        restarted.retryProjectDeletion(legacy.id)
        assertFalse(retained.exists())
        assertTrue(retainedLegacy.isDirectory)
        assertTrue(ProjectManager(app).apply { init() }.pendingProjectDeletions.value.isEmpty())
    }

    @Test fun anInterruptedDeletionDoesNotLockTheProjectListAfterTheStorageIsRenumbered() = fixture { app, manager ->
        val project = manager.add("Interrupted")
        val kept = manager.add("Kept")
        File(project.rootPath, "work").writeText("confirmed")
        val store = FileProjectStore(app)
        val review = manager.reviewProjectDeletion(project.id)
        val relocation = ProjectWorkspaceRelocation(app)
        relocation.withLock {
            val before = store.load()
            relocation.move(relocation.prepare(project, before, before - project, store, review))
            store.save(before - project)
        }
        val record = app.walkTopDown().single { it.isFile && "\"sourceKey\"" in runCatching { it.readText() }.getOrDefault("") }
        val written = record.readText().replace(Regex("dev=[0-9a-f]+,"), "dev=dead,")

        // Another container is still refused, whatever its device number is.
        record.writeText(written.replace(Regex("(\"appKey\":\"\\(dev=dead,ino=)"), "$19"))
        assertTrue(runCatching { ProjectManager(app).init() }.isFailure)

        record.writeText(written)
        val restarted = ProjectManager(app).apply { init() }
        assertTrue(restarted.projects.value.any { it.id == kept.id })
        assertEquals(setOf(project.id), restarted.pendingProjectDeletions.value.keys)
        restarted.retryProjectDeletion(project.id)
        assertFalse(record.exists())
        assertFalse(File(app, "projects/.delete-${project.id}").exists())
        assertTrue(File(kept.rootPath).isDirectory)
    }

    @Test fun aLateFileIsNotRecursivelyErasedAfterTheEmptyDirectoryReceipt() = fixture { app, manager ->
        val project = manager.add("Late write")
        val store = FileProjectStore(app)
        val review = manager.reviewProjectDeletion(project.id)
        val retained = File(File(project.rootPath).parentFile, ".delete-${project.id}")
        val late = retained.resolve("late.txt")
        val relocation = ProjectWorkspaceRelocation(app, checkpoint = {
            if (it == "before-empty-project-unlink") late.writeText("new work")
        })
        relocation.withLock {
            val before = store.load()
            val after = before - project
            relocation.move(relocation.prepare(project, before, after, store, review))
            store.save(after)
            relocation.finish(store)
            assertTrue(runCatching { relocation.finishDeletion(project.id, store) }.isFailure)
        }
        val restarted = ProjectManager(app).apply { init() }
        assertTrue(runCatching { restarted.retryProjectDeletion(project.id) }.isFailure)
        assertEquals("new work", late.readText())
        Files.move(late.toPath(), File(app, "rescued.txt").toPath())
        restarted.retryProjectDeletion(project.id)
        assertFalse(retained.exists())
    }

    @Test fun anUnreadableDirectoryReportsItsRetainedLocationAndCanRetry() = fixture { _, manager ->
        val project = manager.add("Protected files")
        val root = File(project.rootPath)
        val folder = root.resolve("protected").apply { mkdir() }
        folder.resolve("work").writeText("protected work")
        val retained = File(root.parentFile, ".delete-${project.id}")
        val permissions = Files.getPosixFilePermissions(folder.toPath())
        try {
            Files.setPosixFilePermissions(folder.toPath(), emptySet())
            org.junit.Assume.assumeFalse(Files.isReadable(folder.toPath()))
            val review = manager.reviewProjectDeletion(project.id)
            val failure = runCatching { manager.deleteProject(review) }.exceptionOrNull()
            assertTrue(failure?.message.orEmpty().contains(retained.path))
            assertEquals(project.name, manager.pendingProjectDeletions.value[project.id])
            Files.setPosixFilePermissions(retained.resolve("protected").toPath(), permissions)
            manager.retryProjectDeletion(project.id)
            assertFalse(retained.exists())
        } finally {
            for (candidate in listOf(folder, retained.resolve("protected"))) {
                if (candidate.exists()) Files.setPosixFilePermissions(candidate.toPath(), permissions)
            }
        }
    }
}
