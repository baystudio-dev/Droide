package com.baystudio.droide.core

import android.app.Application
import android.content.Intent
import android.content.pm.ProviderInfo
import android.net.Uri
import android.provider.OpenableColumns
import com.baystudio.droide.ui.AgentChatMediaOpener
import java.io.File
import java.io.FileNotFoundException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A large video in chat is a link to the project file: no copy, no size limit, always the current file. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ChatProjectFileTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val size = 300L * 1024 * 1024
    private lateinit var work: File
    private lateinit var provider: ChatMediaContentProvider

    @Before fun setup() {
        work = File(app.filesDir, "projects/video-${UUID.randomUUID()}").apply { mkdirs() }.canonicalFile
        provider = ChatMediaContentProvider().also { it.attachInfo(app, ProviderInfo().apply {
            authority = ChatMediaAccess.authority(app); exported = false; grantUriPermissions = true
        }) }
    }
    @After fun cleanup() { PathSecurity.deleteTreeNoFollow(work) }

    private fun film(path: String = "render/film akhir.mp4", bytes: Long = size): ChatMediaRef {
        val file = File(work, path).apply { parentFile!!.mkdirs() }
        RandomAccessFile(file, "rw").use { it.setLength(bytes) }
        return ChatProjectFile.link(path, "video/mp4", bytes)
    }
    private fun assertUnavailable(block: () -> Unit) = assertTrue(runCatching(block).exceptionOrNull() is FileNotFoundException)

    @Test fun openingAndSharingStreamTheProjectFileWithoutACopy() {
        val ref = film()
        assertNull(AgentChatMediaOpener.open(app, work, ref))
        val open = shadowOf(app).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW to "video/mp4", open.action to open.type)
        assertEquals(0, open.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        val uri = open.data!!
        assertFalse(uri.toString().contains("film") || uri.toString().contains(work.path))
        assertEquals("video/mp4", provider.getType(uri))
        provider.query(uri, null, null, null, null).use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("film akhir.mp4", cursor.getString(cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)))
            assertEquals(size, cursor.getLong(cursor.getColumnIndexOrThrow(OpenableColumns.SIZE)))
        }
        provider.openFile(uri, "r").use { assertEquals(size, it.statSize) }
        assertUnavailable { provider.openFile(uri, "rw") }
        assertNull(AgentChatMediaOpener.share(app, work, ref))
        @Suppress("DEPRECATION") val send = shadowOf(app).nextStartedActivity.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        @Suppress("DEPRECATION") assertEquals(uri, send.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
        assertFalse(File(work, ".droide").exists())
    }

    @Test fun theLinkFollowsTheFileAndNeverLeavesTheVisibleProject() {
        val ref = film()
        val uri = ChatMediaAccess.uri(app, work, ref)
        film(bytes = 5)
        provider.openFile(uri, "r").use { assertEquals("A new render replaces the old one", 5L, it.statSize) }
        val target = File(work, ref.path)
        assertTrue(target.delete())
        assertUnavailable { provider.openFile(uri, "r") }
        assertNull(ChatMediaAccess.file(work, ref))
        assertTrue(runCatching { ChatMediaAccess.uri(app, work, ref) }.isFailure)
        val outside = File(app.filesDir, "rahasia-${UUID.randomUUID()}.txt").apply { writeText("private") }
        Files.createSymbolicLink(target.toPath(), outside.toPath())
        assertUnavailable { provider.openFile(uri, "r") }
        File(work, ".env").writeText("TOKEN=x"); File(work, ".git").mkdirs(); File(work, ".git/config").writeText("x")
        for (path in listOf("../${outside.name}", outside.path, ".env", ".git/config", "render/../.env", "", "a//b")) {
            assertNull(path, ChatProjectFile.file(work, path))
            assertTrue(path, runCatching { ChatProjectFile.link(path, "text/plain", 1) }.isFailure)
            val forged = uri.buildUpon().path("/${ChatMediaAccess.PROJECT_FILE}/${uri.pathSegments[1]}/${ChatMediaAccess.encode(path)}").build()
            assertUnavailable { provider.openFile(forged, "r") }
        }
        assertEquals("private", outside.readText()); outside.delete()
    }

    @Test fun longNonLatinPathsFitInTheAddress() {
        val folder = "\u0623".repeat(110)
        val ref = film("$folder/$folder/$folder.mp4", 7)
        provider.openFile(ChatMediaAccess.uri(app, work, ref), "r").use { assertEquals(7L, it.statSize) }
    }

    @Test fun savingAndRemovingAConversationLeavesTheProjectFileAlone() = runBlocking {
        val ref = film()
        val saved = Json.decodeFromString<ChatMediaRef>(Json.encodeToString(ref))
        assertEquals(ref, saved)
        val store = ChatMediaStore(work)
        store.retain("s-video", listOf(saved))
        assertTrue(store.ownerRefs("s-video").isEmpty())
        val copy = store.import("s-video", "a.txt", "text/plain", byteArrayOf(1).inputStream())
        store.retain("s-video", listOf(saved, copy))
        assertEquals(listOf(copy), store.ownerRefs("s-video"))
        store.release("s-video", saved); store.releaseOwner("s-video"); store.cleanupExpired(Long.MAX_VALUE - 1)
        assertEquals(size, ChatMediaAccess.file(work, saved)!!.length())
    }

    @Test fun aFullMediaStoreIsReportedBeforeCopying() = runBlocking {
        val store = ChatMediaStore(work, limits = ChatMediaStore.Limits(fileBytes = 10, cacheBytes = 15, entries = 2))
        assertTrue(store.accepts(10)); assertFalse(store.accepts(11)); assertFalse(store.accepts(0))
        store.import("s", "a", "text/plain", ByteArray(10).inputStream())
        assertTrue(store.accepts(5)); assertFalse(store.accepts(6))
        store.import("s", "b", "text/plain", ByteArray(1).inputStream())
        assertFalse("No entry left", store.accepts(1))
    }

    @Test fun resultsKeepOpenAndExportForALinkedFile() {
        val ref = film()
        val part = AgentStreamPart("p", 1, AgentStreamPartKind.TOOL, AgentStreamPartState.COMPLETED,
            toolName = "send_media", producedFiles = listOf(ref.path))
        val rows = AgentSessionResults.page(listOf(AgentMessage("assistant", "", part), AgentMessage("assistant", "", media = listOf(ref)))).entries
        assertEquals(listOf("file:${ref.path}"), rows.map { it.key })
        assertTrue(rows.single() is AgentSessionResult.File)
    }
}
