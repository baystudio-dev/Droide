package com.baystudio.droide.ui

import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.baystudio.droide.core.*
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Replies kept in the private archive use the same actions as every other reply. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w360dp-h640dp", shadows = [AgentSelectionMagnifierShadow::class])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AgentSavedReplyActionsTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val temporary = TemporaryFolder()

    private val app get() = RuntimeEnvironment.getApplication()
    private fun clipboard(): String? = (app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
        .primaryClip?.getItemAt(0)?.text?.toString()

    private fun show(text: String, complete: Boolean = true) {
        val workspace = File(temporary.root, "workspace").apply { mkdirs() }
        val saved = AgentPublicContentStores.forWorkspace(workspace, "session").begin("run", "reply").use { capture ->
            capture.append(text)
            if (complete) capture.finishAfterProviderCompletion() else capture.finishIncomplete()
        }
        val message = AgentMessage("assistant", saved.preview, textPresentation = AgentTextPresentation.RESPONSE,
            presentationId = "reply", publicContent = saved.reference)
        compose.setContent { DroideTheme {
            Column(Modifier.width(360.dp).height(640.dp).verticalScroll(rememberScrollState())) {
                AgentPublicTextInteractionHost("conversation") { AgentTranscriptItem(message, false, workspace, "session") }
            }
        } }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Loading response…").fetchSemanticsNodes().isEmpty() }
    }

    private fun copy() = compose.onNodeWithContentDescription("Copy response").performScrollTo().performClick()

    @Test fun aReplyShownInFullKeepsCopySelectionAndExport() {
        show("Halo! Ada yang bisa saya bantu?")
        copy()
        assertEquals("Halo! Ada yang bisa saya bantu?", clipboard())
        compose.onNodeWithContentDescription("Select response text").performClick()
        compose.onNodeWithContentDescription("Close text selection").assertExists()
        compose.onNodeWithText("Read response").assertDoesNotExist()
        compose.onNodeWithText("Export response").assertDoesNotExist()
        compose.onNodeWithContentDescription("Export response").assertIsEnabled()
    }

    @Test fun aReplyLongerThanItsPreviewIsCopiedWholeAndCanStillBeReadAndDownloaded() {
        val text = "baris panjang 🌏\n".repeat(3_000)
        show(text)
        copy()
        compose.waitUntil(5_000) { clipboard() != null }
        assertEquals(text, clipboard())
        compose.onNodeWithContentDescription("Export response").assertIsEnabled()
        compose.onNodeWithContentDescription("Read response").performClick()
        compose.onNodeWithText("Response · page 1").assertExists()
    }

    @Test fun aReplyBeyondTheClipboardLimitIsRefusedInsteadOfCutShort() {
        show("x".repeat(MAX_AGENT_CLIPBOARD_TEXT_CHARS + 1))
        copy()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("too large for one clipboard copy", substring = true)
            .fetchSemanticsNodes().isNotEmpty() }
        assertEquals(null, clipboard())
    }

    @Test fun anInterruptedReplyStaysMarkedAsPartial() {
        show("Baru separuh jawaban", complete = false)
        compose.onNodeWithText("Partial response.").assertExists()
        copy()
        assertEquals("Baru separuh jawaban", clipboard())
    }

    private fun bounds(description: String) = compose.onNodeWithContentDescription(description, useUnmergedTree = true)
        .fetchSemanticsNode().boundsInRoot

    private fun touch(x: Float, y: Float) { compose.onRoot().performTouchInput { click(Offset(x, y)) }; compose.waitForIdle() }

    @Test fun compactIconsLineUpWithTheTextAndStayEasyToTouch() {
        val text = "Halo!"
        compose.setContent { DroideTheme {
            Column(Modifier.width(360.dp).padding(20.dp)) {
                AgentPublicTextInteractionHost("conversation") {
                    // The built-in agent and external CLIs share these controls.
                    AgentPublicTextContent(text, AgentTextPresentation.RESPONSE, "reply", emptyList())
                }
            }
        } }
        val density = app.resources.displayMetrics.density
        val copy = bounds("Copy response"); val select = bounds("Select response text")
        assertEquals(16f, copy.width / density, .5f)
        assertEquals(16f, select.width / density, .5f)
        assertEquals(20f, (select.left - copy.right) / density, .5f)
        assertEquals(compose.onNodeWithText(text).fetchSemanticsNode().boundsInRoot.left, copy.left, density)
        // Between the icons, each side belongs to the icon it is closer to.
        touch(copy.right + 8 * density, copy.center.y)
        assertEquals(text, clipboard())
        compose.onNodeWithContentDescription("Close text selection").assertDoesNotExist()
        // Android's 48 dp target reaches past the smaller button.
        touch(select.center.x, select.center.y + 22 * density)
        compose.onNodeWithContentDescription("Close text selection").assertExists()
    }
}
