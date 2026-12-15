package com.baystudio.droide.core

import android.app.Application
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.FileNotFoundException
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class BrowserUploadFilesTest {
    private val app = RuntimeEnvironment.getApplication()
    private val root = Files.createTempDirectory("browser-upload-").toFile()

    @After fun tearDown() {
        PathSecurity.deleteTreeNoFollow(ChatMediaStoragePaths.directory(root))
        PathSecurity.deleteTreeNoFollow(root)
    }

    private fun args(vararg paths: Any) = buildJsonObject {
        put("files", JsonArray(paths.map { if (it is String) JsonPrimitive(it) else JsonPrimitive(it as Int) }))
    }

    private fun rejected(path: String, owner: String? = "session-a") =
        runCatching { BrowserUploadFiles.resolve(root, path, owner) }.exceptionOrNull()

    @Test fun filesArgumentIsABoundedListOfDistinctPaths() {
        assertEquals(listOf("videos/clip.mp4", "cover.png"), BrowserUploadFiles.paths(args("videos/clip.mp4", " cover.png ")))
        for (invalid in listOf(buildJsonObject {}, buildJsonObject { put("files", "videos/clip.mp4") }, args(), args("a", "a"),
            args("a", 3), args(*Array(11) { "f$it.txt" }), args(" "))) {
            assertTrue(invalid.toString(), runCatching { BrowserUploadFiles.paths(invalid) }.exceptionOrNull() is IllegalArgumentException)
        }
    }

    @Test fun onlyVisibleOrdinaryProjectFilesCanBeUploaded() {
        root.resolve("videos").mkdirs()
        root.resolve("videos/clip.mp4").writeBytes(ByteArray(3_000) { it.toByte() })
        root.resolve(".env").writeText("TOKEN=private")
        root.resolve(".git").mkdirs(); root.resolve(".git/config").writeText("[core]")
        root.resolve("node_modules/pkg").mkdirs(); root.resolve("node_modules/pkg/index.js").writeText("x")
        root.resolve("empty.txt").writeText("")
        Files.createSymbolicLink(root.resolve("link.mp4").toPath(), root.resolve("videos/clip.mp4").toPath())
        Files.createSymbolicLink(root.resolve("linked").toPath(), root.resolve("videos").toPath())
        val outside = Files.createTempFile("outside-", ".txt").toFile().apply { writeText("outside") }
        try {
            val file = BrowserUploadFiles.resolve(root, "videos/clip.mp4", "session-a")
            assertEquals("clip.mp4", file.name)
            assertEquals(3_000L, file.bytes)
            assertTrue(file.isUnchanged())
            for (path in listOf(".env", ".git/config", "node_modules/pkg/index.js", "empty.txt", "link.mp4",
                "linked/clip.mp4", "../${outside.name}", outside.absolutePath, "videos", "missing.txt", "videos\\clip.mp4")) {
                assertNotNull("$path must be refused", rejected(path))
            }
            root.resolve("videos/clip.mp4").appendBytes(byteArrayOf(1))
            assertFalse("A changed file no longer matches its review", file.isUnchanged())
        } finally { outside.delete() }
    }

    @Test fun chatAttachmentsBelongOnlyToTheirConversation() = runBlocking {
        val ref = ChatMediaStore(root).import("session-a", "holiday video.mp4", "video/mp4", ByteArray(512) { 7 }.inputStream())
        val file = BrowserUploadFiles.resolve(root, ref.path, "session-a")
        assertEquals("holiday video.mp4", file.name)
        assertEquals(512L, file.bytes)
        assertNotNull(rejected(ref.path, "session-b"))
        assertNotNull(rejected(ref.path, null))
    }

    @Test fun reviewTextNamesEveryFileAndItsSize() {
        assertEquals("999 B", BrowserUploadFiles.size(999))
        assertEquals("1.5 KB", BrowserUploadFiles.size(1_536))
        assertEquals("2.0 GB", BrowserUploadFiles.size(2L * 1024 * 1024 * 1024))
        assertEquals("a b.txt", BrowserUploadFiles.displayName("a\u0000 b.txt"))
        assertEquals("upload", BrowserUploadFiles.displayName("\n/\\"))
        root.resolve("docs").mkdirs()
        root.resolve("docs/report.pdf").writeBytes(ByteArray(2_048))
        root.resolve("cover.png").writeBytes(ByteArray(10))
        val files = listOf(BrowserUploadFiles.resolve(root, "docs/report.pdf", null), BrowserUploadFiles.resolve(root, "cover.png", null))
        assertEquals("report.pdf · 2.0 KB · docs/report.pdf\ncover.png · 10 B", BrowserUploadFiles.describe(files))
    }

    @Test fun providerServesOnlyRegisteredUnchangedFiles() {
        val authority = BrowserUploadGrants.authority(app)
        val provider = Robolectric.setupContentProvider(BrowserUploadContentProvider::class.java, authority)
        root.resolve("clip.mp4").writeBytes(ByteArray(64) { 3 })
        val file = BrowserUploadFiles.resolve(root, "clip.mp4", null)
        val uri = BrowserUploadGrants.register(app, file)
        assertEquals("content", uri.scheme)
        assertEquals(authority, uri.authority)
        assertEquals(BrowserUploadGrants.mediaType("clip.mp4"), provider.getType(uri))
        provider.query(uri, null, null, null, null).use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("clip.mp4", cursor.getString(cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)))
            assertEquals(64L, cursor.getLong(cursor.getColumnIndexOrThrow(OpenableColumns.SIZE)))
        }
        ParcelFileDescriptor.AutoCloseInputStream(provider.openFile(uri, "r")).use { assertEquals(64, it.readBytes().size) }
        assertTrue(runCatching { provider.openFile(uri, "w") }.exceptionOrNull() is FileNotFoundException)
        val forged = uri.buildUpon().path("v1/00000000-0000-0000-0000-000000000000/clip.mp4").build()
        assertTrue(runCatching { provider.openFile(forged, "r") }.exceptionOrNull() is FileNotFoundException)
        val renamed = uri.buildUpon().path("v1/${uri.pathSegments[1]}/other.mp4").build()
        assertTrue(runCatching { provider.query(renamed, null, null, null, null) }.exceptionOrNull() is FileNotFoundException)
        root.resolve("clip.mp4").writeBytes(ByteArray(65) { 4 })
        assertTrue("A file changed after approval is never streamed",
            runCatching { provider.openFile(uri, "r") }.exceptionOrNull() is FileNotFoundException)
    }
}
