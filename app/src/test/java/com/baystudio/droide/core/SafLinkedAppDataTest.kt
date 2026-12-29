package com.baystudio.droide.core

import android.app.Application
import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.IntentFilter
import android.content.pm.ProviderInfo
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsProvider
import java.io.File
import java.nio.file.Files
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

/** Android 10 reports filesDir as /data/user/0/<package>/files, where /data/user/0 is a system link to /data/data. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class, shadows = [SafPreservationDirectoryOs::class])
class SafLinkedAppDataTest {
    private val base = Files.createTempDirectory("saf-linked-data-").toFile().canonicalFile
    private val data = File(base, "data/app/files").apply { check(mkdirs()) }
    private val linkedFiles = File(base, "user/0").let { link ->
        check(link.parentFile!!.mkdirs()); Files.createSymbolicLink(link.toPath(), File(base, "data").toPath()); File(link, "app/files")
    }
    private val external = File(base, "external").apply { check(mkdir()) }
    private val context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
        override fun getApplicationContext(): Context = this
        override fun getFilesDir() = linkedFiles
    }
    private val project = ProjectWorkspacePolicy.defaultRoot(ProjectWorkspacePolicy.projectsRoot(linkedFiles), "imported").apply { check(mkdirs()) }
    private val tree = register()
    private fun mirror() = SafMirror(context, tree.toString(), project)

    @After fun cleanup() {
        try { assertEquals(0, SafPreservationDirectoryOs.openCount()) }
        finally { SafPreservationDirectoryOs.reset(); PathSecurity.deleteTreeNoFollow(base) }
    }

    @Test(timeout = 30_000) fun aFolderIsImportedAndSynchronizedBothWays(): Unit = runBlocking {
        File(external, "src").mkdir(); File(external, "src/main.kt").writeText("fun main() {}"); File(external, "notes.txt").writeText("one")
        mirror().refreshFromTree()
        assertEquals("fun main() {}", File(project, "src/main.kt").readText())

        File(external, "notes.txt").writeText("two")
        mirror().refreshFromTree()
        assertEquals("two", File(project, "notes.txt").readText())

        val editor = FileRepository(project, newFilePublisher = NewProjectFilePublisher.platform, participant = mirror().repositoryParticipant())
        editor.writeText("src/main.kt", "fun main() = Unit")
        assertEquals("fun main() = Unit", File(external, "src/main.kt").readText())
        assertTrue(editor.move("src/main.kt", "src/app.kt")); assertTrue(File(external, "src/app.kt").isFile)
        assertTrue(editor.delete("src/app.kt")); assertFalse(File(external, "src/app.kt").exists())
        File(project, "added.txt").writeText("local")
        mirror().refreshFromTree()
        assertEquals("local", File(external, "added.txt").readText())
        mirror().requireExportReadable("")

        assertTrue("one journal in the app's own folder", File(data, "saf-owned-operations").list()!!.size == 1)
    }

    @Test(timeout = 30_000) fun aLinkInsideTheAppFolderIsStillRefused(): Unit = runBlocking {
        File(external, "notes.txt").writeText("one")
        val elsewhere = File(base, "elsewhere").apply { check(mkdir()) }
        Files.createSymbolicLink(File(data, "saf-owned-operations").toPath(), elsewhere.toPath())
        val failure = runCatching { mirror().refreshFromTree() }.exceptionOrNull()
        assertEquals("SAF evidence must not traverse a symbolic link", failure?.message)
        assertTrue(elsewhere.list()!!.isEmpty()); assertFalse(File(project, "notes.txt").exists())
    }

    private fun register(): Uri {
        val app = RuntimeEnvironment.getApplication(); val authority = "droide.linked.${UUID.randomUUID()}"
        SafPreservationDirectoryOs.allow(File(base, "data"))
        val info = ProviderInfo().apply {
            this.authority = authority; name = "$authority.Provider"; packageName = app.packageName; applicationInfo = app.applicationInfo
            enabled = true; exported = true; grantUriPermissions = true
            readPermission = "android.permission.MANAGE_DOCUMENTS"; writePermission = readPermission
        }
        val provider = Folder(external).apply { attachInfo(app, info) }
        Shadows.shadowOf(app.packageManager).apply {
            addOrUpdateProvider(info)
            addIntentFilterForProvider(ComponentName(info.packageName, info.name), IntentFilter(DocumentsContract.PROVIDER_INTERFACE))
        }
        ShadowContentResolver.registerProviderInternal(authority, Bridge(provider).apply {
            attachInfo(app, ProviderInfo().apply { this.authority = authority })
        })
        return DocumentsContract.buildTreeDocumentUri(authority, "root")
    }

    private class Folder(private val root: File) : DocumentsProvider() {
        override fun onCreate() = true
        override fun queryRoots(projection: Array<out String>?) = MatrixCursor(projection ?: arrayOf(DocumentsContract.Root.COLUMN_ROOT_ID))
        override fun queryDocument(documentId: String, projection: Array<out String>?) = cursor(projection).apply { row(this, documentId) }
        override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, sortOrder: String?) =
            cursor(projection).apply { file(parentDocumentId).list()!!.sorted().forEach { row(this, "$parentDocumentId/$it") } }
        override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor =
            ParcelFileDescriptor.open(file(documentId), ParcelFileDescriptor.parseMode(mode))
        override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String {
            val created = File(file(parentDocumentId), PathSecurity.safeLeafName(displayName))
            check(if (mimeType == Document.MIME_TYPE_DIR) created.mkdir() else created.createNewFile())
            return "$parentDocumentId/$displayName"
        }
        override fun deleteDocument(documentId: String) { check(PathSecurity.deleteTreeNoFollow(file(documentId))) }
        override fun isChildDocument(parentDocumentId: String, documentId: String) = documentId.startsWith("$parentDocumentId/")
        private fun file(id: String) = if (id == "root") root else File(root, id.removePrefix("root/"))
        private fun cursor(projection: Array<out String>?) = MatrixCursor(projection ?: arrayOf(Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS))
        private fun row(cursor: MatrixCursor, id: String) {
            val file = file(id)
            val values = mapOf<String, Any?>(Document.COLUMN_DOCUMENT_ID to id, Document.COLUMN_DISPLAY_NAME to file.name,
                Document.COLUMN_MIME_TYPE to if (file.isDirectory) Document.MIME_TYPE_DIR else "application/octet-stream",
                Document.COLUMN_SIZE to if (file.isFile) file.length() else 0L, Document.COLUMN_LAST_MODIFIED to file.lastModified(),
                Document.COLUMN_FLAGS to (Document.FLAG_SUPPORTS_DELETE or
                    if (file.isDirectory) Document.FLAG_DIR_SUPPORTS_CREATE else Document.FLAG_SUPPORTS_WRITE))
            cursor.addRow(cursor.columnNames.map { values[it] }.toTypedArray())
        }
    }

    private class Bridge(private val folder: DocumentsProvider) : ContentProvider() {
        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?) =
            folder.query(uri, projection, Bundle(), null)
        override fun query(uri: Uri, projection: Array<out String>?, args: Bundle?, signal: CancellationSignal?) =
            folder.query(uri, projection, args, signal)
        override fun getType(uri: Uri) = folder.getType(uri)
        override fun openFile(uri: Uri, mode: String) = folder.openFile(uri, mode)
        override fun openFile(uri: Uri, mode: String, signal: CancellationSignal?) = folder.openFile(uri, mode, signal)
        override fun call(method: String, arg: String?, extras: Bundle?) = folder.call(method, arg, extras)
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
    }
}
