package com.baystudio.droide.ui

import android.Manifest
import android.app.Application
import android.content.Intent
import android.provider.DocumentsContract
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.baystudio.droide.BuildConfig
import com.baystudio.droide.core.storage.SharedWorkspaceStore
import com.baystudio.droide.core.storage.StorageAccessController
import com.baystudio.droide.core.storage.StorageEnvironmentShadow
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w420dp-h900dp-port-mdpi")
class SharedProjectSettingsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test @Config(sdk = [29], shadows = [StorageEnvironmentShadow::class]) fun androidTenAsksForStorageInADialogAndTheButtonOpensTheAppPage() {
        if (!BuildConfig.DEVICE_STORAGE) return
        openStorageSwitch()
        val asked = requireNotNull(shadowOf(compose.activity).lastRequestedPermission).requestedPermissions
        assertEquals(listOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE), asked.toList())
        assertEquals("android.content.pm.action.REQUEST_PERMISSIONS", shadowOf(compose.activity).nextStartedActivity.action)
        assertNull("the dialog is enough", shadowOf(compose.activity).nextStartedActivity)
        compose.onNodeWithText("Open Android file access, tap Permissions and allow Storage.").assertExists()
        compose.onNodeWithText("Android file access").performClick()
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, shadowOf(compose.activity).nextStartedActivity.action)
    }

    @Test @Config(sdk = [30, 35], shadows = [StorageEnvironmentShadow::class]) fun laterVersionsStillOpenTheAllFilesPage() {
        if (!BuildConfig.DEVICE_STORAGE) return
        openStorageSwitch()
        assertNull(shadowOf(compose.activity).lastRequestedPermission)
        assertEquals(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, shadowOf(compose.activity).nextStartedActivity.action)
        compose.onNodeWithText("Open Android file access and allow Droide to manage all files.").assertExists()
    }

    private fun openStorageSwitch() {
        StorageEnvironmentShadow.granted = false
        val controller = StorageAccessController.get(compose.activity)
        controller.setEnabled(false)
        compose.setContent { DroideTheme { Column { StorageAccessSection(null, "") } } }
        compose.onNode(isToggleable()).assertIsOff().performClick()
        compose.waitUntil(timeoutMillis = 10_000) { controller.state.value.enabled && compose.onAllNodes(isToggleable() and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
    }

    @Test fun togglePublishesTheCurrentProjectAndOpensItsReadOnlyRootImmediately() {
        val activity = compose.activity
        val project = File(activity.filesDir, "projects/picker-test").apply { mkdirs() }
        val store = SharedWorkspaceStore(activity)
        val ioTimeoutMillis = 10_000L
        try {
            compose.setContent { DroideTheme { Column { StorageAccessSection(project, "Picker test") } } }
            val toggle = hasContentDescription("Show project in Android Files") and isToggleable()
            compose.waitUntil(timeoutMillis = ioTimeoutMillis) { compose.onAllNodes(toggle and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Open in Android Files").assertDoesNotExist()
            compose.onNode(toggle).assertIsOff().performClick()
            compose.waitUntil(timeoutMillis = ioTimeoutMillis) { compose.onAllNodesWithText("Open in Android Files").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Open in Android Files").performClick()
            val published = store.entries().single { it.root == project.canonicalFile }
            val view = requireNotNull(shadowOf(activity).nextStartedActivity)
            assertEquals(Intent.ACTION_VIEW, view.action)
            assertEquals(DocumentsContract.Root.MIME_TYPE_ITEM, view.type)
            assertEquals(store.rootUri(published), view.data)
            val uriGrants = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PREFIX_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, view.flags and uriGrants)
            compose.onNode(toggle).assertIsOn().performClick()
            compose.waitUntil(timeoutMillis = ioTimeoutMillis) { compose.onAllNodesWithText("Open in Android Files").fetchSemanticsNodes().isEmpty() }
            assertTrue(store.entries().none { it.id == published.id })
        } finally {
            store.setShared(project, "Picker test", false)
            project.delete()
        }
    }
}
