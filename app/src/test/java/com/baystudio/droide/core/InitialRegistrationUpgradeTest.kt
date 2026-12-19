package com.baystudio.droide.core

import android.app.Application
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class InitialRegistrationUpgradeTest {
    @get:org.junit.Rule val admission: org.junit.rules.TestRule = ApplicationWorkAdmissionFixture()
    private val witness = "catalog-startup/catalog-membership.json"
    private val slot = "catalog-startup/initial-project-registration"

    private fun fixture(block: suspend (File) -> Unit) = runBlocking {
        val base = Files.createTempDirectory("initial-upgrade-").toFile()
        try {
            withTimeout(60_000) { block(base.resolve("files").apply { mkdir() }) }
        } finally { assertTrue(PathSecurity.deleteTreeNoFollow(base)) }
    }

    // Retain the original so the filesystem cannot reuse its inode for the copy.
    private fun copyInPlace(file: File) {
        val saved = File(file.parentFile, "backup-" + UUID.randomUUID())
        Files.move(file.toPath(), saved.toPath())
        if (saved.isDirectory) {
            saved.walkTopDown().forEach { from ->
                val target = file.resolve(from.relativeTo(saved))
                if (from.isDirectory) target.mkdirs()
                else Files.copy(from.toPath(), target.toPath(), StandardCopyOption.COPY_ATTRIBUTES)
            }
        } else Files.copy(saved.toPath(), file.toPath(), StandardCopyOption.COPY_ATTRIBUTES)
        assertNotEquals(Files.getAttribute(saved.toPath(), "unix:ino"), Files.getAttribute(file.toPath(), "unix:ino"))
        assertTrue(PathSecurity.deleteTreeNoFollow(saved))
    }

    private fun snapshot(root: File) = root.walkTopDown().associate { f ->
        val bytes = if (f.isFile) MessageDigest.getInstance("SHA-256").digest(f.readBytes()).toList() else null
        f.relativeTo(root).path to (Files.getAttribute(f.toPath(), "unix:ino") to bytes)
    }

    private suspend fun mustRefuse(app: File) {
        val before = snapshot(app)
        val manager = ProjectManager.forApplication(app)
        assertNotNull(runCatching { manager.init() }.exceptionOrNull())
        assertEquals(before, snapshot(app))
        assertNull(manager.active())
    }

    @Test fun byteIdenticalMembershipWithANewInodeReopensWithoutRewritingEvidence() = fixture { app ->
        val manager = ProjectManager.forApplication(app).apply { init() }
        val second = manager.add("Saved")
        manager.switch(second.id)
        val keep = File(second.rootPath, "unsaved-work.txt").apply { writeText("keep") }
        copyInPlace(app.resolve(witness))
        val before = snapshot(app.resolve("catalog-startup"))
        val catalog = app.resolve(".droide/projects.json").readText()
        repeat(2) {
            val reopened = ProjectManager.forApplication(app).apply { init() }
            assertEquals(second.id, reopened.activeId.value)
            assertEquals(catalog, app.resolve(".droide/projects.json").readText())
            assertEquals("keep", keep.readText())
            assertEquals(before, snapshot(app.resolve("catalog-startup")))
        }
    }

    @Test fun copiedPrivateTreeKeepsProjectAndCanStillSaveCatalogChanges() = fixture { app ->
        val manager = ProjectManager.forApplication(app).apply { init() }
        val saved = manager.add("Existing")
        manager.switch(saved.id)
        val keep = File(saved.rootPath, "Keep.txt").apply { writeText("stable") }
        copyInPlace(app)
        val before = snapshot(app.resolve("catalog-startup"))
        val reopened = ProjectManager.forApplication(app).apply { init() }
        assertEquals(saved.id, reopened.activeId.value)
        val next = reopened.add("Next")
        reopened.switch(next.id)
        val again = ProjectManager.forApplication(app).apply { init() }
        assertEquals(next.id, again.activeId.value)
        assertTrue(again.projects.value.contains(saved))
        assertEquals("stable", keep.readText())
        assertEquals(before, snapshot(app.resolve("catalog-startup")))
    }

    @Test fun metadataDirectoryRecreatedAfterUpdateDoesNotRepeatSetup() = fixture { app ->
        ProjectManager.forApplication(app).init()
        copyInPlace(app.resolve(".droide"))
        val before = snapshot(app)
        DefaultProjectStartup(app).prepare()
        assertEquals(before, snapshot(app))
    }

    @Test fun incompleteTransactionCannotBeReplayedWithChangedIdentity() = fixture { app ->
        val stop = runCatching {
            DefaultProjectStartup(app) { if (it == "directory-ready") throw CancellationException("interrupted") }.prepare()
        }.exceptionOrNull()
        assertTrue(stop is CancellationException)
        copyInPlace(app.resolve(witness))
        mustRefuse(app)
        assertFalse(app.resolve(".droide/projects.json").exists())
    }

    @Test fun mismatchedGenerationOrMissingWitnessNeverGetsReplaced() = fixture { app ->
        ProjectManager.forApplication(app).init()
        val file = app.resolve(witness)
        val original = file.readText()
        val other = original.replace(Regex("[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}"), UUID.randomUUID().toString())
        assertNotEquals(original, other)
        file.writeText(other)
        copyInPlace(file)
        mustRefuse(app)
        assertTrue(file.delete())
        mustRefuse(app)
    }

    @Test fun partialReplacementDoesNotAdoptAnotherDefaultDirectory() = fixture { app ->
        ProjectManager.forApplication(app).init()
        copyInPlace(app.resolve(witness))
        copyInPlace(app.resolve("projects/default"))
        mustRefuse(app)
    }

    @Test fun damagedRetainedProposalBlocksReopeningAnOtherwiseCompleteCopy() = fixture { app ->
        ProjectManager.forApplication(app).init()
        copyInPlace(app)
        val proposal = app.resolve("$slot/authority/custody").listFiles()!!.single { it.name.endsWith(".after") }
        proposal.writeText("corrupt")
        mustRefuse(app)
    }

    @Test fun competingPublicationOrForeignDirectoryReceiptStaysBlocked() = fixture { app ->
        ProjectManager.forApplication(app).init()
        copyInPlace(app)
        val pending = app.resolve("catalog-startup/.catalog-membership.json.pending")
        pending.writeText("interrupted")
        mustRefuse(app)
        assertTrue(pending.delete())
        app.resolve("$slot/initial-directory/completed.json").writeText("{}")
        mustRefuse(app)
    }

    @Test fun applicationModeEvidenceArrivingDuringReviewStopsStartup() = fixture { app ->
        ProjectManager.forApplication(app).init()
        copyInPlace(app.resolve(witness))
        val pending = app.resolve("catalog-startup/.startup-admission.json.pending")
        val result = runCatching {
            DefaultProjectStartup(app) {
                if (it == "reopen-after-review") pending.writeText("review")
            }.prepare()
        }
        assertTrue(pending.exists())
        assertNotNull(result.exceptionOrNull())
    }

    @Test fun intactUpdateUsesOrdinaryStartupWithoutRestoreFallback() = fixture { app ->
        val manager = ProjectManager.forApplication(app).apply { init() }
        val active = manager.add("Saved")
        manager.switch(active.id)
        val before = snapshot(app)
        DefaultProjectStartup(app) { point -> check(!point.startsWith("reopen-")) }.prepare()
        assertEquals(before, snapshot(app))
        assertEquals(active.id, ProjectManager.forApplication(app).apply { init() }.activeId.value)
    }

    @Test fun invalidWitnessKeyOrPathCannotMasqueradeAsAnUpdate() = fixture { app ->
        ProjectManager.forApplication(app).init()
        val file = app.resolve(witness)
        val original = file.readText()
        val key = Files.readAttributes(file.toPath(), java.nio.file.attribute.BasicFileAttributes::class.java).fileKey().toString()
        assertTrue(original.contains(key))
        file.writeText(original.replace(key, "foreign"))
        mustRefuse(app)
        file.writeText(original.replace(file.path, file.path + ".elsewhere"))
        copyInPlace(file)
        mustRefuse(app)
    }

    @Test fun incompleteStorageIsNotRecreatedOverRegisteredData() = fixture { app ->
        ProjectManager.forApplication(app).init()
        copyInPlace(app.resolve(witness))
        for (name in listOf(".droide", "projects")) {
            val dir = app.resolve(name)
            val saved = app.resolve("held")
            Files.move(dir.toPath(), saved.toPath())
            val before = snapshot(app)
            assertTrue(runCatching { DefaultProjectStartup(app).prepare() }.isFailure)
            assertEquals(before, snapshot(app))
            Files.move(saved.toPath(), dir.toPath())
        }
    }

    @Test fun copiedRegistrationAndOriginalProjectTreeDoNotFormACompleteRestore() = fixture { app ->
        ProjectManager.forApplication(app).init()
        copyInPlace(app.resolve(".droide"))
        copyInPlace(app.resolve("catalog-startup"))
        mustRefuse(app)
    }

    @Test fun replacementDuringReviewIsNotTreatedAsAnotherUpdate() = fixture { app ->
        ProjectManager.forApplication(app).init()
        copyInPlace(app)
        var injected = false
        val failure = runCatching {
            DefaultProjectStartup(app) { point ->
                if (point == "reopen-after-review") {
                    copyInPlace(app.resolve("projects/default"))
                    injected = true
                }
            }.prepare()
        }.exceptionOrNull()
        assertTrue(injected)
        assertNotNull(failure)
    }

    @Test fun missingCatalogOrRedirectedDefaultIsNeverAdopted() = fixture { app ->
        ProjectManager.forApplication(app).init()
        copyInPlace(app)
        val catalog = app.resolve(".droide/projects.json")
        val root = app.resolve("projects/default")
        val redirect = app.resolve("projects/wrong").apply { mkdir() }
        val other = catalog.readText().replace(root.path, redirect.path)
        assertNotEquals(catalog.readText(), other)
        catalog.writeText(other)
        mustRefuse(app)
        assertTrue(catalog.delete())
        mustRefuse(app)
    }
}
