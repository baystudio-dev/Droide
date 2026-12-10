package com.baystudio.droide.core

import android.app.Application
import android.content.*
import android.content.pm.PackageManager
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import com.baystudio.droide.ui.EditorFilePublicationTestRunner
import java.io.File
import java.nio.charset.CharacterCodingException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

/** Opaque Downloads-style IDs. Only the test provider ever maps them to filesystem paths. */
internal class OpenWithFileProvider(private val root: File) : ContentProvider() {
    val source = Uri.parse("content://droide.openwith.test/document/237")
    val copy = Uri.parse("content://droide.openwith.test/document/238")
    val original = File(root, "source")
    val destination = File(root, "copy")
    var displayName = "AGENTS.md"
    var type: String? = "application/octet-stream"
    var size: Long? = null
    val modes = mutableListOf<String>()
    override fun onCreate() = true
    override fun getType(uri: Uri) = type
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, order: String?): Cursor {
        val columns = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(columns).apply {
            addRow(columns.map { when (it) {
                OpenableColumns.DISPLAY_NAME -> displayName
                OpenableColumns.SIZE -> size ?: original.length()
                else -> null
            } })
        }
    }
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        synchronized(modes) { modes.add(mode) }
        val file = when (uri) { source -> original; copy -> destination; else -> error("Unknown document") }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode))
    }
    override fun insert(uri: Uri, values: ContentValues?): Uri? = error("No inserts")
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = error("No deletes")
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = error("No updates")
}

@RunWith(EditorFilePublicationTestRunner::class)
@Config(sdk = [29, 35], application = Application::class)
class ExternalDocumentTest {
    @get:Rule val temp = TemporaryFolder()
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private lateinit var provider: OpenWithFileProvider
    private var grant = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    private val context get() = object : ContextWrapper(app) {
        override fun checkUriPermission(uri: Uri, pid: Int, uid: Int, modeFlags: Int) =
            if (modeFlags and grant == modeFlags) PackageManager.PERMISSION_GRANTED else PackageManager.PERMISSION_DENIED
    }
    @Before fun attach() {
        provider = OpenWithFileProvider(temp.newFolder()).also {
            it.attachInfo(app, ProviderInfo().apply { authority = it.source.authority; exported = true; grantUriPermissions = true })
            ShadowContentResolver.registerProviderInternal(it.source.authority, it)
        }
        provider.original.writeText("# Instructions\r\n")
    }

    private fun intent(type: String?, action: String = Intent.ACTION_VIEW, uri: Uri = provider.source) =
        Intent(action).setDataAndType(uri, type).addCategory(Intent.CATEGORY_DEFAULT)
    private fun offered(type: String?, action: String = Intent.ACTION_VIEW, uri: Uri = provider.source): Boolean =
        app.packageManager.queryIntentActivities(intent(type, action, uri), PackageManager.MATCH_DEFAULT_ONLY)
            .any { it.activityInfo.name == "com.baystudio.droide.ExternalDocumentActivity" }

    @Test fun androidOffersTheReaderForDownloadsAndOnlyRelevantActions() {
        for (mime in listOf("text/markdown", "text/plain", "text/x-python", "application/json", "application/octet-stream")) {
            assertTrue("View $mime", offered(mime))
            assertTrue("Edit $mime", offered(mime, Intent.ACTION_EDIT))
        }
        provider.type = null
        assertTrue("Missing MIME with opaque ID", offered(null))
        assertTrue("Legacy file URI without type", offered(null, uri = Uri.parse("file:///storage/emulated/0/Download/AGENTS.md")))
        for (mime in listOf("application/pdf", ExternalDocument.DOCX, "image/jpeg")) {
            assertTrue(mime, offered(mime)); assertFalse(mime, offered(mime, Intent.ACTION_EDIT))
        }
        assertFalse(offered("application/vnd.android.package-archive"))
        assertFalse(offered("vnd.android.document/directory"))
        assertFalse(offered("text/plain", uri = Uri.parse("https://example.org/AGENTS.md")))
        assertFalse(offered("text/plain", Intent.ACTION_SEND))
    }

    @Test fun opaqueReadOnlyFileOpensAndSaveAsLeavesTheOriginalAlone() = runBlocking {
        val selected = ExternalDocument.from(intent("application/octet-stream"))!!
        val opened = selected.open(context, temp.newFolder(), null, false)
        assertEquals("AGENTS.md", opened.name); assertFalse(opened.writable)
        assertEquals("text/markdown", opened.mimeType)
        val encoding = requireNotNull(opened.encoding)
        assertEquals("# Instructions\r\n", encoding.read(opened.original))
        val draft = temp.newFile()
        encoding.store(draft, "An edited copy\n")
        assertThrows(IllegalStateException::class.java) { selected.save(context, opened, draft) }
        assertThrows(IllegalArgumentException::class.java) { selected.saveCopy(context, provider.source, draft) }
        selected.saveCopy(context, provider.copy, draft)
        assertEquals("An edited copy\n", provider.destination.readText())
        assertEquals("# Instructions\r\n", provider.original.readText())
    }

    @Test fun originalSaveChecksActualGrantConflictsAndTruncatesShorterText() = runBlocking {
        val selected = ExternalDocument.from(intent("text/markdown", Intent.ACTION_EDIT).addFlags(grant))!!
        val opened = selected.open(context, temp.newFolder(), "text/markdown", false)
        assertTrue(opened.writable)
        val draft = temp.newFile()
        opened.encoding!!.store(draft, "OK\n")
        provider.original.writeText("edited elsewhere\n")
        assertThrows(IllegalStateException::class.java) { selected.save(context, opened, draft) }
        assertEquals("edited elsewhere\n", provider.original.readText())
        provider.original.writeBytes(opened.original.readBytes())
        grant = Intent.FLAG_GRANT_READ_URI_PERMISSION
        assertThrows(IllegalStateException::class.java) { selected.save(context, opened, draft) }
        grant = grant or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        selected.save(context, opened, draft)
        assertEquals("OK\n", provider.original.readText())
    }

    @Test fun handlesUnicodeAndPreservesBomAndLineEndings() = runBlocking {
        val text = "satu\r\nñ🙂\n"
        for ((charset, prefix) in listOf(Charsets.UTF_8 to byteArrayOf(-17,-69,-65),
            Charsets.UTF_16LE to byteArrayOf(-1,-2), Charsets.UTF_16BE to byteArrayOf(-2,-1))) {
            val bytes = prefix + text.toByteArray(charset)
            provider.original.writeBytes(bytes)
            val opened = ExternalDocument.from(intent("text/plain"))!!.open(context, temp.newFolder(), null, false)
            val encoding = opened.encoding!!
            assertEquals(text, encoding.read(opened.original))
            val draft = temp.newFile()
            encoding.store(draft, text)
            assertArrayEquals(bytes, draft.readBytes())
        }
    }

    @Test fun binaryAndOversizeInputAreNeverEditableAndNamesAreOnlyLabels() = runBlocking {
        val selected = ExternalDocument.from(intent("application/octet-stream"))!!
        provider.displayName = "../../untrusted.md"
        provider.original.writeBytes(byteArrayOf(97, 0, 98))
        val staging = temp.newFolder()
        val opened = selected.open(context, staging, null, false)
        assertEquals(staging, opened.original.parentFile)
        assertThrows(BinaryFileException::class.java) { opened.encoding!!.read(opened.original) }
        provider.original.writeBytes(byteArrayOf(-1, 0, 35))
        val invalid = selected.open(context, temp.newFolder(), null, false)
        assertThrows(CharacterCodingException::class.java) { invalid.encoding!!.read(invalid.original) }
        provider.size = Long.MAX_VALUE
        val calls = provider.modes.size
        try { selected.open(context, temp.newFolder(), null, false); fail("Oversize file was admitted") }
        catch (_: IllegalArgumentException) {}
        assertEquals(calls, provider.modes.size)
    }

    @Test fun opaquePreviewUsesTheAdvertisedMediaTypeAndDoesNotOfferEditing() = runBlocking {
        provider.displayName = "document"
        for ((mime, kind) in listOf("application/pdf" to ExternalDocument.Kind.PDF, ExternalDocument.DOCX to ExternalDocument.Kind.DOCX,
            "image/png" to ExternalDocument.Kind.IMAGE)) {
            val result = ExternalDocument.from(intent(mime).addFlags(grant))!!.open(context, temp.newFolder(), mime, false)
            assertEquals(kind, result.kind); assertNull(result.encoding); assertFalse(result.writable)
        }
    }

    @Test fun interruptedProviderReadDoesNotPublishAPartialDocument() = runBlocking {
        provider.size = provider.original.length() + 8
        val staging = temp.newFolder()
        try { ExternalDocument.from(intent("text/plain"))!!.open(context, staging, null, false); fail("Incomplete read") }
        catch (_: IllegalStateException) {}
        assertTrue(staging.listFiles()!!.isEmpty())
    }

    @Test fun rawPrivatePathsAndNonDocumentActionsAreRefused() = runBlocking {
        val privateFile = File(app.filesDir, "private.txt").apply { writeText("private") }
        val request = ExternalDocument.from(intent("text/plain", uri = Uri.fromFile(privateFile)))!!
        try { request.open(context, temp.newFolder(), null, false); fail("Opened a private raw path") }
        catch (_: IllegalArgumentException) {}
        assertNull(ExternalDocument.from(intent("text/plain", uri = Uri.parse("https://example.org/a.txt"))))
        assertNull(ExternalDocument.from(intent("text/plain", action = Intent.ACTION_SEND)))
    }

    @Test fun legacyPublicDownloadsFileOpensReadOnlyWithoutBroadeningPermissions() = runBlocking {
        val volume = temp.newFolder("shared-volume")
        org.robolectric.shadows.ShadowEnvironment.setExternalStorageDirectory(volume.toPath())
        val downloads = File(volume, android.os.Environment.DIRECTORY_DOWNLOADS)
        check(downloads.isDirectory || downloads.mkdirs())
        val file = File.createTempFile("droide-open-", ".md", downloads)
        try {
            file.writeText("# Public note")
            val selected = ExternalDocument.from(intent(null, Intent.ACTION_EDIT, Uri.fromFile(file)).addFlags(grant))!!
            val opened = selected.open(context, temp.newFolder(), null, false)
            assertEquals("# Public note", opened.encoding!!.read(opened.original))
            assertFalse(opened.writable)
        } finally { file.delete() }
    }
}
