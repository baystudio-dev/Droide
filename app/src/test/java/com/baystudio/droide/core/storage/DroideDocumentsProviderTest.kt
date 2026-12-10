package com.baystudio.droide.core.storage

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.ProviderInfo
import android.database.ContentObserver
import android.provider.DocumentsContract
import androidx.test.core.app.ApplicationProvider
import com.baystudio.droide.core.PathSecurity
import java.io.File
import java.io.FileNotFoundException
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class DroideDocumentsProviderTest {
    private lateinit var context: Context
    private lateinit var root: File
    private lateinit var store: SharedWorkspaceStore
    private lateinit var provider: DroideDocumentsProvider
    @Before fun setup() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("shared-workspaces", Context.MODE_PRIVATE).edit().clear().commit()
        root = File(context.filesDir, "projects/provider-test").apply { mkdirs() }
        store = SharedWorkspaceStore(context)
        provider = DroideDocumentsProvider().apply { attachInfo(this@DroideDocumentsProviderTest.context, ProviderInfo().apply {
            authority = "${this@DroideDocumentsProviderTest.context.packageName}.documents"; exported = true; grantUriPermissions = true
            readPermission = "android.permission.MANAGE_DOCUMENTS"; writePermission = readPermission
        }) }
    }
    @After fun cleanup() { PathSecurity.deleteTreeNoFollow(File(context.filesDir, "projects")) }

    @Test fun coldRootQueryDoesNotExposeProjectsWithoutUserOptIn() {
        provider.queryRoots(null).use { assertEquals(0, it.count) }
        assertFalse(File(context.filesDir, "guest").exists())
        store.setShared(root, "Fixture", true)
        provider.queryRoots(null).use {
            assertEquals(1, it.count); assertTrue(it.moveToFirst())
            assertEquals("Droide · Fixture", it.getString(it.getColumnIndexOrThrow(DocumentsContract.Root.COLUMN_TITLE)))
        }
    }

    @Test fun openPickerCursorsCanObserveAProjectBeingSharedAndRevoked() {
        val authority = "${context.packageName}.documents"
        val roots = DocumentsContract.buildRootsUri(authority)
        var rootChanges = 0
        var listingChanges = 0
        provider.queryRoots(null).use { original ->
            assertEquals(roots, original.notificationUri)
            original.registerContentObserver(object : ContentObserver(null) {
                override fun onChange(selfChange: Boolean) { rootChanges++ }
            })
            store.setShared(root, "Fixture", true)
            assertTrue("A picker opened while no projects were shared must refresh", rootChanges > 0)
            provider.queryRoots(null).use { published ->
                assertTrue(published.moveToFirst())
                val doc = published.getString(published.getColumnIndexOrThrow(DocumentsContract.Root.COLUMN_DOCUMENT_ID))
                provider.queryChildDocuments(doc, null, sortOrder = null).use { children ->
                    children.registerContentObserver(object : ContentObserver(null) {
                        override fun onChange(selfChange: Boolean) { listingChanges++ }
                    })
                    store.setShared(root, "Fixture", false)
                    assertTrue("An open listing must receive revocation", listingChanges > 0)
                    assertThrows(FileNotFoundException::class.java) { provider.queryChildDocuments(doc, null, sortOrder = null) }
                }
            }
        }
        provider.queryRoots(null).use { assertEquals(0, it.count) }
    }

    @Test fun restoringSharedProjectsRefreshesOnlyValidOptInsAndKeepsTheirIds() {
        val other = File(root.parentFile, "second-share").apply { mkdirs() }
        val removed = requireNotNull(store.setShared(root, "Removed", true))
        val kept = requireNotNull(store.setShared(other, "Kept", true))
        store.setShared(root, "Removed", false)
        val restored = SharedWorkspaceStore(context)
        val component = ComponentName(context, DroideDocumentsProvider::class.java)
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, context.packageManager.getComponentEnabledSetting(component))
        provider.queryRoots(null).use { cursor ->
            var changes = 0
            cursor.registerContentObserver(object : ContentObserver(null) {
                override fun onChange(selfChange: Boolean) { changes++ }
            })
            restored.restorePickerVisibility()
            assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, context.packageManager.getComponentEnabledSetting(component))
            assertTrue(changes > 0)
            assertEquals(listOf(kept), restored.entries())
            assertThrows(FileNotFoundException::class.java) {
                provider.queryDocument(SharedDocumentIds.encode(removed.id, ""), null)
            }
            restored.setShared(other, "Kept", false)
            assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, context.packageManager.getComponentEnabledSetting(component))
            val lastChange = changes
            restored.restorePickerVisibility()
            assertEquals(lastChange, changes)
        }
    }

    @Test fun sharedListingsExcludeStateSecretsAndSymlinksAndRemainReadOnly() {
        File(root, "visible.txt").writeText("saved bytes")
        File(root, ".env").writeText("secret")
        File(root, ".droide").mkdir()
        Files.createSymbolicLink(File(root, "alias").toPath(), File(root, "visible.txt").toPath())
        store.setShared(root, "Fixture", true)
        val id = store.entries().single().id
        provider.queryChildDocuments(SharedDocumentIds.encode(id, ""), null, sortOrder = null).use { cursor ->
            assertEquals(1, cursor.count); assertTrue(cursor.moveToFirst())
            assertEquals("visible.txt", cursor.getString(cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)))
            assertEquals(0, cursor.getInt(cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_FLAGS)))
        }
        val file = SharedDocumentIds.encode(id, "visible.txt")
        for (mode in listOf("w", "rw", "rwt", "wa")) {
            assertThrows(FileNotFoundException::class.java) { provider.openDocument(file, mode, null) }
        }
        assertEquals("saved bytes", File(root, "visible.txt").readText())
        assertThrows(FileNotFoundException::class.java) { provider.openDocument(SharedDocumentIds.encode(id, "alias"), "r", null) }
    }

    @Test fun revokingShareRejectsPreviouslyValidDocumentIds() {
        store.setShared(root, "Fixture", true)
        val id = SharedDocumentIds.encode(store.entries().single().id, "visible.txt")
        store.setShared(root, "Fixture", false)
        assertThrows(FileNotFoundException::class.java) { provider.queryDocument(id, null) }
    }

    @Test fun recursiveCopyGetsEveryVisibleChildOrAnExplicitFailure() {
        val nested = File(root, "nested").apply { mkdir() }
        File(nested, ".env").writeText("private")
        val expected = mutableSetOf<String>()
        store.setShared(root, "Fixture", true)
        val parent = SharedDocumentIds.encode(store.entries().single().id, "nested")
        val name = DocumentsContract.Document.COLUMN_DISPLAY_NAME
        for (count in listOf(1999, 2000, 2001)) {
            while (expected.size < count) {
                val next = "file-${expected.size}.txt"
                File(nested, next).writeText(next)
                expected += next
            }
            provider.queryChildDocuments(parent, null, sortOrder = null).use { cursor ->
                val nameIndex = cursor.getColumnIndexOrThrow(name)
                val returned = mutableSetOf<String>()
                while (cursor.moveToNext()) returned += cursor.getString(nameIndex)
                assertEquals(expected, returned)
            }
        }
        assertThrows(FileNotFoundException::class.java) {
            provider.queryChildDocuments(parent, Array(96) { name }, sortOrder = null).close()
        }
    }
}
