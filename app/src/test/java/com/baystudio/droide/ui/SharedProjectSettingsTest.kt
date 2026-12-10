package com.baystudio.droide.ui

import android.app.Application
import android.content.Intent
import android.provider.DocumentsContract
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.baystudio.droide.core.storage.SharedWorkspaceStore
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
