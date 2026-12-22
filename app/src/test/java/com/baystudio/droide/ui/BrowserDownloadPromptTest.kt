package com.baystudio.droide.ui

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.baystudio.droide.core.AgentBrowserController
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class BrowserDownloadPromptTest {
    @get:Rule val compose = createComposeRule()
    private val root = Files.createTempDirectory("browser-download-ui-").toFile()
    private val controller = AgentBrowserController(root)
    private val shown = mutableListOf<String>()
    @After fun cleanup() { root.deleteRecursively() }

    @Test fun aRecreatedScreenStillShowsTheTransferAndItsResultOnce() {
        val bytes = CompletableDeferred<Unit>()
        val restoration = StateRestorationTester(compose)
        restoration.setContent { DroideTheme { BrowserDownloadPrompt(controller, null, presented = true) { shown += it } } }
        compose.runOnIdle { controller.downloads.start("tool.zip") { bytes.await() } }
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Cancel").assertIsDisplayed()
        compose.runOnIdle { bytes.completeExceptionally(IOException("Download returned HTTP 503")) }
        compose.waitUntil(5_000) { shown.isNotEmpty() }
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        assertEquals(1, shown.size)
        assertEquals("Download returned HTTP 503", shown.single().substringAfter(" · "))
        assertNull(controller.downloads.outcome.value)
    }

    @Test fun cancelStopsTheTransferWithoutAMessage() {
        compose.setContent { DroideTheme { BrowserDownloadPrompt(controller, null, presented = true) { shown += it } } }
        compose.runOnIdle { controller.downloads.start("tool.zip") { CompletableDeferred<Unit>().await() } }
        compose.onNodeWithText("Cancel").performClick()
        compose.waitUntil(5_000) { !controller.downloads.active.value }
        compose.waitForIdle()
        assertFalse(controller.downloads.active.value)
        assertEquals(emptyList<String>(), shown)
    }
}
