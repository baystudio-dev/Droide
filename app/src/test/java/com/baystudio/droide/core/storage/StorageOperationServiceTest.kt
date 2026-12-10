package com.baystudio.droide.core.storage

import com.baystudio.droide.core.*
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.serialization.json.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class StorageOperationServiceTest {
    private val fixture = Files.createTempDirectory("device-storage-test").toFile()
    private val device = File(fixture, "volume").apply { mkdir() }
    private val project = File(fixture, "project").apply { mkdir() }
    private var snapshot = StorageAccessSnapshot(true, true, true, listOf(SharedStorageVolume(device.path, "Fixture", true, true)), 1)
    private val access = object : StorageAccessSource {
        override fun refresh() = snapshot
        override fun requireCurrent(snapshot: StorageAccessSnapshot) { check(snapshot == this@StorageOperationServiceTest.snapshot && snapshot.available) }
    }
    private val service = StorageOperationService(access, FileRepository(project))
    private val approvals = mutableListOf<Pair<String, String>>()
    @After fun cleanup() { PathSecurity.deleteTreeNoFollow(fixture) }

    private suspend fun call(operation: String, path: String = device.path, destination: String? = null,
                             content: String? = null, version: String? = null, mode: AgentMode = AgentMode.BUILD,
                             permit: suspend (String, String, String) -> Unit = { action, resource, _ -> approvals += action to resource }): JsonObject =
        Json.parseToJsonElement(service.execute(buildJsonObject {
            put("operation", operation); put("path", path)
            destination?.let { put("destination", it) }; content?.let { put("content", it) }; version?.let { put("version", it) }
        }, mode, {}, permit)).jsonObject

    @Test fun writesPublishExactBytesAndNeverOverwriteExistingFiles() = runBlocking {
        val file = File(device, "result.txt")
        call("write", file.path, content = "héllo 😀")
        assertEquals("héllo 😀", file.readText())
        assertTrue(runCatching { call("write", file.path, content = "wrong") }.isFailure)
        assertEquals("héllo 😀", file.readText())
        assertTrue(approvals.contains("edit" to file.path))
    }

    @Test fun directoryListingIncludesTypesWithoutReadingFileContents() = runBlocking {
        File(device, "folder").mkdir()
        File(device, "data.bin").writeBytes(byteArrayOf(0, -1, 0))
        val entries = call("list").getValue("result").jsonObject.getValue("entries").jsonArray
            .associate { it.jsonObject.getValue("name").jsonPrimitive.content to it.jsonObject.getValue("kind").jsonPrimitive.content }
        assertEquals(mapOf("folder" to "directory", "data.bin" to "file"), entries)
    }

    @Test fun binaryCopiesAndProjectImportExportPreserveOriginalBytes() = runBlocking {
        val bytes = ByteArray(200000) { (it % 251).toByte() }
        val original = File(device, "original.bin").apply { writeBytes(bytes) }
        call("copy", original.path, File(device, "copy.bin").path)
        call("import", original.path, "asset.bin")
        call("export", "asset.bin", File(device, "export.bin").path)
        for (file in listOf(File(device, "copy.bin"), File(project, "asset.bin"), File(device, "export.bin"))) assertArrayEquals(bytes, file.readBytes())
    }

    @Test fun staleDeleteVersionPreservesFileAndSuccessfulDeleteRetainsRecoveryCopy() = runBlocking {
        val file = File(device, "file.txt").apply { writeText("before") }
        val version = call("stat", file.path).getValue("result").jsonObject.getValue("version").jsonPrimitive.content
        file.writeText("after")
        assertTrue(runCatching { call("delete", file.path, version = version) }.isFailure)
        assertEquals("after", file.readText())
        val current = call("stat", file.path).getValue("result").jsonObject.getValue("version").jsonPrimitive.content
        val result = call("delete", file.path, version = current).getValue("result").jsonObject
        assertFalse(file.exists())
        assertEquals("after", File(result.getValue("retained_path").jsonPrimitive.content).readText())
        assertFalse(result.getValue("purged").jsonPrimitive.boolean)
    }

    @Test fun mutationIsRejectedInReadOnlyModesBeforePermissionsOrFilesystemWork() = runBlocking {
        for (mode in listOf(AgentMode.PLAN, AgentMode.REVIEW, AgentMode.EXPLORE)) {
            assertTrue(runCatching { call("write", File(device, "not-created").path, content = "x", mode = mode) }.isFailure)
        }
        assertTrue(approvals.isEmpty())
        assertTrue(device.listFiles()!!.isEmpty())
    }

    @Test fun revocationWhileAwaitingPermissionPreventsPublication() = runBlocking {
        val result = runCatching { call("write", File(device, "denied").path, content = "x", permit = { _, _, _ ->
            snapshot = snapshot.copy(enabled = false, generation = 2)
        }) }
        assertTrue(result.isFailure)
        assertTrue(device.listFiles()!!.isEmpty())
    }

    @Test fun symlinkEscapeAndPrivateWorkspaceTargetsAreRejected() = runBlocking {
        File(project, "secret").writeText("private")
        Files.createSymbolicLink(File(device, "alias").toPath(), project.toPath())
        for (path in listOf(File(device, "alias/secret").path, File(project, "secret").path, device.path + "/../project/secret")) {
            assertTrue(runCatching { call("read", path) }.isFailure)
        }
        assertTrue(approvals.isEmpty())
    }

    @Test fun textReadAndStatReturnMatchingVersionsAndUnicodeContent() = runBlocking {
        val file = File(device, "unicode.txt").apply { writeText("hello 日本語 😀") }
        val read = call("read", file.path).getValue("result").jsonObject
        val stat = call("stat", file.path).getValue("result").jsonObject
        assertEquals(file.readText(), read.getValue("text").jsonPrimitive.content)
        assertEquals(stat.getValue("version"), read.getValue("version"))
    }

    @Test fun existingMoveDestinationAndReadOnlyVolumePreserveBothFiles() = runBlocking {
        val first = File(device, "first").apply { writeText("one") }
        val second = File(device, "second").apply { writeText("two") }
        val version = call("stat", first.path).getValue("result").jsonObject.getValue("version").jsonPrimitive.content
        assertTrue(runCatching { call("move", first.path, second.path, version = version) }.isFailure)
        snapshot = snapshot.copy(volumes = snapshot.volumes.map { it.copy(writable = false) }, generation = 2)
        assertTrue(runCatching { call("write", File(device, "third").path, content = "three") }.isFailure)
        assertEquals("one", first.readText()); assertEquals("two", second.readText())
    }

    @Test fun aGrantWithoutAMountedVolumeReportsWhyTheToolCannotOpenAPath() = runBlocking {
        snapshot = snapshot.copy(volumes = emptyList())
        val status = call("status")
        assertTrue(status.getValue("granted").jsonPrimitive.boolean)
        assertFalse(status.getValue("ready").jsonPrimitive.boolean)
        val reason = status.getValue("reason").jsonPrimitive.content
        assertTrue(reason.contains("mounted"))
        assertEquals(reason, runCatching { call("list", "/sdcard") }.exceptionOrNull()?.message)
    }

    @Test fun statusReflectsAccessChangedWhilePermissionWasPending() = runBlocking {
        val result = call("status", permit = { _, _, _ ->
            snapshot = snapshot.copy(enabled = false, volumes = emptyList(), generation = 2)
        })
        assertFalse(result.getValue("enabled").jsonPrimitive.boolean)
        assertEquals(2L, result.getValue("generation").jsonPrimitive.long)
        assertTrue(result.getValue("locations").jsonArray.isEmpty())
    }

    @Test fun directoryMovePreservesChildrenAndRejectsAReplacedDirectoryVersion() = runBlocking {
        val source = File(device, "folder").apply { mkdir() }
        File(source, "child.txt").writeText("keep")
        val version = call("stat", source.path).getValue("result").jsonObject.getValue("version").jsonPrimitive.content
        val original = File(device, "original")
        Files.move(source.toPath(), original.toPath())
        source.mkdir()
        File(source, "other.txt").writeText("new")
        val destination = File(device, "destination")
        assertTrue(runCatching { call("move", source.path, destination.path, version = version) }.isFailure)
        assertFalse(destination.exists())
        assertEquals("new", File(source, "other.txt").readText())
        val moved = call("move", original.path, destination.path, version = version).getValue("result").jsonObject
        assertTrue(moved.getValue("moved").jsonPrimitive.boolean)
        assertFalse(original.exists())
        assertEquals("keep", File(destination, "child.txt").readText())
    }

    @Test fun statusDoesNotCompleteForAnOwnerClosedDuringPermission() = runBlocking {
        var open = true
        val result = runCatching {
            service.execute(buildJsonObject { put("operation", "status") }, AgentMode.BUILD,
                current = { check(open) { "Owner closed" } }, allow = { _, _, _ -> open = false })
        }
        assertTrue(result.isFailure)
    }

    @Test fun importHonorsUnsavedDocumentAdmissionAndPreservesSource() = runBlocking {
        val source = File(device, "draft.txt").apply { writeText("imported text") }
        val guarded = FileRepository(project, beforeMutation = {
            throw WorkspaceDocumentConflictException(listOf("draft.txt"))
        })
        val result = runCatching {
            StorageOperationService(access, guarded).execute(buildJsonObject {
                put("operation", "import"); put("path", source.path); put("destination", "draft.txt")
            }, AgentMode.BUILD, {}, { _, _, _ -> })
        }
        assertTrue(result.isFailure)
        assertFalse(File(project, "draft.txt").exists())
        assertEquals("imported text", source.readText())
    }

    @Test fun moveNeverReportsSuccessForAReplacedSourceAtAdmissionBoundaries() = runBlocking {
        for (boundary in 1..32) {
            val source = File(device, "move-$boundary").apply { writeText("before") }
            val destination = File(device, "moved-$boundary")
            val version = call("stat", source.path).getValue("result").jsonObject.getValue("version").jsonPrimitive.content
            var checks = 0
            var replaced = false
            val result = runCatching {
                service.execute(buildJsonObject {
                    put("operation", "move"); put("path", source.path)
                    put("destination", destination.path); put("version", version)
                }, AgentMode.BUILD, current = {
                    if (++checks == boundary && source.exists() && !destination.exists()) {
                        val replacement = File(device, "replacement-$boundary").apply { writeText("after") }
                        Files.move(replacement.toPath(), source.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                        replaced = true
                    }
                }, allow = { _, _, _ -> })
            }
            if (replaced) {
                assertTrue("Replacement at boundary $boundary was reported as a successful move", result.isFailure)
                assertEquals("after", (if (source.exists()) source else destination).readText())
            } else {
                assertTrue(result.isSuccess)
                assertEquals("before", destination.readText())
            }
        }
    }
    @Test fun cursorPagesAreOrderedBoundedAndReachEveryChild() = runBlocking {
        val names = (1..171).map { "berkas ${it.toString().padStart(3, '0')} Ω.txt" }
        names.reversed().forEach { File(device, it).writeText("x") }
        val observed = mutableListOf<String>()
        var cursor: String? = null
        do {
            val args = buildJsonObject {
                put("operation", "list"); put("path", device.path); put("limit", 53)
                cursor?.let { put("cursor", it) }
            }
            val page = Json.parseToJsonElement(service.execute(args, AgentMode.PLAN, {}, { _, _, _ -> }))
                .jsonObject.getValue("result").jsonObject
            val entries = page.getValue("entries").jsonArray.map { it.jsonObject.getValue("name").jsonPrimitive.content }
            assertTrue(entries.size in 1..53)
            observed += entries
            cursor = page["next_cursor"]?.jsonPrimitive?.content
            assertEquals(cursor != null, page.getValue("truncated").jsonPrimitive.boolean)
            if (cursor != null) assertEquals(entries.last(), cursor)
        } while (cursor != null)
        assertEquals(names, observed)
    }

    @Test fun listingContinuesAtTheLastEmittedNameWhenLongNamesFillTheResponse() = runBlocking {
        val expected = (100..219).map { "é".repeat(90) + "-$it" }
        expected.forEach { File(device, it).createNewFile() }
        suspend fun page(cursor: String? = null): JsonObject {
            val args = buildJsonObject {
                put("operation", "list"); put("path", device.path)
                cursor?.let { put("cursor", it) }
            }
            return Json.parseToJsonElement(service.execute(args, AgentMode.PLAN, {}, { _, _, _ -> }))
                .jsonObject.getValue("result").jsonObject
        }
        val first = page()
        val names = first.getValue("entries").jsonArray.map { it.jsonObject.getValue("name").jsonPrimitive.content }
        assertTrue(names.size in 1 until expected.size)
        assertEquals(names.last(), first.getValue("next_cursor").jsonPrimitive.content)
        val second = page(names.last())
        assertFalse(second.getValue("truncated").jsonPrimitive.boolean)
        assertEquals(expected, names + second.getValue("entries").jsonArray.map { it.jsonObject.getValue("name").jsonPrimitive.content })
    }

    @Test fun unrelatedReadAndListingFinishWhileASecondReaderOfTheDestinationWaits() = runBlocking {
        val other = File(device, "existing.txt").apply { writeText("ready") }
        val target = File(device, "new.txt")
        val staged = CountDownLatch(1)
        val release = CountDownLatch(1)
        val paused = AtomicBoolean()
        val writer = async(Dispatchers.IO) {
            service.execute(buildJsonObject { put("operation", "write"); put("path", target.path); put("content", "done") },
                AgentMode.BUILD, {
                    if (!paused.get() && device.list().orEmpty().any { it.startsWith(".droide-transfer-") } && paused.compareAndSet(false, true)) {
                        staged.countDown()
                        check(release.await(10, TimeUnit.SECONDS))
                    }
                }, { _, _, _ -> })
        }
        try {
            assertTrue(staged.await(5, TimeUnit.SECONDS))
            val reader = StorageOperationService(access, files = FileRepository(project))
            val admitted = CompletableDeferred<Unit>()
            val same = async(Dispatchers.IO) {
                reader.execute(buildJsonObject { put("operation", "read"); put("path", target.path) }, AgentMode.PLAN,
                    {}, { action, _, _ -> if (action == "read") admitted.complete(Unit) })
            }
            withTimeout(4000) {
                admitted.await()
                val read = reader.execute(buildJsonObject { put("operation", "read"); put("path", other.path) },
                    AgentMode.PLAN, {}, { _, _, _ -> })
                assertTrue(read.contains("ready")); assertTrue(call("list").containsKey("result"))
            }
            assertFalse(same.isCompleted)
            release.countDown()
            assertTrue(withTimeout(4000) { same.await() }.contains("done"))
        } finally { release.countDown(); writer.await() }
    }

    @Test fun collidingDestinationAppearingDuringAWriteIsPreserved() = runBlocking {
        val target = File(device, "reserved.txt")
        val inserted = AtomicBoolean()
        val result = runCatching {
            service.execute(buildJsonObject { put("operation", "write"); put("path", target.path); put("content", "mine") },
                AgentMode.BUILD, {
                    if (!target.exists() && device.list().orEmpty().any { it.startsWith(".droide-transfer-") } &&
                        inserted.compareAndSet(false, true)) target.writeText("another writer")
                }, { _, _, _ -> })
        }
        assertTrue(inserted.get()); assertTrue(result.isFailure)
        assertEquals("another writer", target.readText())
    }

    @Test fun directoryCannotBeMovedIntoItsOwnSubtree() = runBlocking {
        val folder = File(device, "parent").apply { mkdir() }
        val child = File(folder, "new")
        val version = call("stat", folder.path).getValue("result").jsonObject.getValue("version").jsonPrimitive.content
        assertTrue(runCatching { call("move", folder.path, child.path, version = version) }.isFailure)
        assertFalse(child.exists()); assertTrue(folder.isDirectory)
    }

    @Test fun directoryMovePreservesFilesAddedToTheReservedDestination() {
        val source = File(device, "source-dir").apply { mkdir() }
        val child = File(source, "project.txt").apply { writeText("project") }
        val destination = File(device, "destination-dir")
        val other = File(destination, "note.txt")
        AnchoredWorkspaceFiles(device).use { parent ->
            val result = runCatching {
                SharedStorageFiles.moveDirectory(parent, source.name, parent, destination.name, destination) {
                    other.writeText("added during move")
                }
            }
            assertTrue(result.isFailure)
        }
        assertEquals("project", child.readText())
        assertEquals("added during move", other.readText())
    }
}
