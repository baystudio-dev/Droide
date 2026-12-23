package com.baystudio.droide.ui

import android.app.Application
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.baystudio.droide.core.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w360dp-h640dp")
class AgentVersionCleanupUiTest {
    @get:Rule val compose = createComposeRule()
    private val node = MirrorMetadataAuthority.Node.file(WorkspaceSyncManifest.Entry("ab".repeat(32), 420))
    private val id = "00000000-0000-0000-0000-000000000001"
    private val item = MirrorRetainedRecovery.Item(MirrorMetadataAuthority.Intent(id, "file.kt", "replace", id,
        MirrorMetadataAuthority.Phase.APPLIED, node, node), MirrorRetainedRecovery.Role.ORIGINAL, AnchoredWorkspaceFiles.Kind.FILE, 8)
    private var found = MirrorVersionCleanup.Summary(12, 5L * 1_048_576, 3)
    private var deletions = 0
    private var failure: String? = null
    private lateinit var controller: AgentRetainedRecoveryController

    private fun show(supported: Boolean = true) {
        val actions = object : AgentRetainedRecoveryActions {
            override val supportsCleanup = supported
            override suspend fun list(cursor: MirrorRetainedRecovery.Cursor?) =
                MirrorRetainedRecovery.Page(if (deletions == 0) listOf(item) else emptyList(), null)
            override suspend fun inspect(item: MirrorRetainedRecovery.Item): MirrorRetainedRecovery.Inspection = error("Not opened")
            override suspend fun copy(inspection: MirrorRetainedRecovery.Inspection, destination: String): Long = error("Not copied")
            override suspend fun reviewCleanup() = found
            override suspend fun cleanUp(): MirrorVersionCleanup.Summary { failure?.let { error(it) }; deletions++; return found.copy(versions = 11) }
        }
        compose.setContent { DroideTheme {
            val scope = rememberCoroutineScope()
            controller = remember { AgentRetainedRecoveryController(scope, actions) { true } }
            AgentRetainedRecoveryDialog(controller)
        } }
        compose.runOnIdle { controller.open() }
        compose.waitForIdle()
    }

    @Test fun deletingNeedsItsOwnConfirmationAndReportsWhatWasFreed() {
        show()
        compose.onNodeWithText("Clean up old versions").performScrollTo().performClick()
        compose.onNodeWithText("Old versions: 12, using 5 MiB.").assertExists()
        compose.onNodeWithText("Versions that still need review and stay: 3.").assertExists()
        compose.onNodeWithText("It cannot be undone.", substring = true).assertExists()
        assertEquals("Opening the question deletes nothing", 0, deletions)
        compose.onNodeWithText("Back").performClick()
        assertEquals(0, deletions)

        compose.onNodeWithText("Clean up old versions").performScrollTo().performClick()
        compose.onNodeWithText("Delete old versions").performScrollTo().performClick()
        assertEquals(1, deletions)
        compose.onNodeWithText("Deleted old versions: 11. Freed 5 MiB.").assertExists()
        compose.onAllNodesWithText("Clean up old versions").assertCountEquals(0)
    }

    @Test fun nothingToDeleteOffersNoDeletion() {
        found = MirrorVersionCleanup.Summary(0, 0, 2); show()
        compose.onNodeWithText("Clean up old versions").performScrollTo().performClick()
        compose.onNodeWithText("There are no old versions to delete.").assertExists()
        compose.onAllNodesWithText("Delete old versions").assertCountEquals(0)
    }

    @Test fun aFailureIsShownAndCanBeRetried() {
        failure = "Stop the active CLI first"; show()
        compose.onNodeWithText("Clean up old versions").performScrollTo().performClick()
        compose.onNodeWithText("Delete old versions").performScrollTo().performClick()
        compose.onNodeWithText("Stop the active CLI first").assertExists()
        failure = null
        compose.onNodeWithText("Delete old versions").performScrollTo().performClick()
        assertEquals(1, deletions)
    }

    @Test fun earlierCopiesDoNotOfferTheCleanup() {
        show(supported = false)
        compose.onAllNodesWithText("Clean up old versions").assertCountEquals(0)
    }

    @Test @Config(qualifiers = "in-w360dp-h640dp") fun theQuestionIsAvailableInIndonesian() {
        show()
        compose.onNodeWithText("Bersihkan versi lama").performScrollTo().performClick()
        compose.onNodeWithText("Versi lama: 12, memakai 5 MiB.").assertExists()
        compose.onNodeWithText("Tidak bisa dibatalkan.", substring = true).assertExists()
        compose.onNodeWithText("Hapus versi lama").assertExists()
    }
}
