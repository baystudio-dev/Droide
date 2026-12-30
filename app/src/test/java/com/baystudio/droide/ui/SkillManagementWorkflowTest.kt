package com.baystudio.droide.ui

import android.app.Application
import android.os.Looper
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.baystudio.droide.core.*
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.util.ReflectionHelpers
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w320dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SkillManagementWorkflowTest {
    @get:Rule val applicationWork: org.junit.rules.TestRule = ApplicationWorkAdmissionFixture()
    // Skill files are read off the main thread; this dispatcher brings the screen back to it before the next frame.
    @OptIn(ExperimentalTestApi::class)
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>(StandardTestDispatcher())
    private val root = Files.createTempDirectory("skills-ui-").toFile()
    private val management = SkillManagement(FileRepository(root))
    @After fun cleanup() { PathSecurity.deleteTreeNoFollow(root) }

    private fun mount() {
        compose.setContent { DroideTheme { Surface {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) { SkillManagementSection(management, "workspace") }
        } } }
        compose.waitUntil(5000) { compose.onAllNodesWithContentDescription("Refresh skills").fetchSemanticsNodes().isNotEmpty() }
    }

    private fun traverseNativeDialogWindow() {
        assertTrue("Automatic Compose idling stays enabled", compose.mainClock.autoAdvance)
        var idleAfterTraversal = false
        repeat(2) {
            compose.mainClock.advanceTimeByFrame()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            compose.runOnUiThread {
                val environment = ReflectionHelpers.getField<Any>(compose, "environment")
                val registry = ReflectionHelpers.getField<Any>(environment, "composeRootRegistry")
                val idler = ReflectionHelpers.getField<Any>(environment, "composeIdlingResource")
                ReflectionHelpers.callInstanceMethod<Boolean>(idler, "isIdleNow")
                val owners: Set<Any> = ReflectionHelpers.callInstanceMethod(registry, "getRegisteredComposeRoots")
                for (owner in owners) {
                    val ownerView = ReflectionHelpers.callInstanceMethod<View>(owner, "getView")
                    if (ownerView.rootView !== compose.activity.window.decorView.rootView && ownerView.isAttachedToWindow && ownerView.isShown &&
                        ownerView.windowVisibility == View.VISIBLE &&
                        ReflectionHelpers.callInstanceMethod<Boolean>(owner, "getHasPendingMeasureOrLayout")) {
                        ReflectionHelpers.callInstanceMethod<Void>(ownerView, "measureAndLayoutForTest")
                    }
                }
                idleAfterTraversal = ReflectionHelpers.callInstanceMethod<Boolean>(idler, "isIdleNow")
            }
        }
        assertTrue("Native dialog layout and the normal Compose clock must settle", idleAfterTraversal)
    }


    /** Opening a dialog reads files first, so its window has to exist before its layout can settle. */
    private fun awaitDialog() {
        val end = System.nanoTime() + 10_000_000_000
        fun showing() = org.robolectric.shadows.ShadowDialog.getLatestDialog()?.isShowing == true
        while (!showing() && System.nanoTime() < end) {
            compose.mainClock.advanceTimeByFrame()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        assertTrue("The dialog did not open", showing())
        traverseNativeDialogWindow()
    }

    @Test fun createAndOpenSkillThroughSettingsOnNarrowScreen() {
        mount()
        compose.waitUntil(5000) { compose.onAllNodes(hasContentDescription("Create skill") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Create skill").performClick()
        traverseNativeDialogWindow()
        compose.onNodeWithText("Save", substring = false).performClick()
        compose.waitUntil(10000) { root.resolve(".droide/skills/my-skill/SKILL.md").isFile }
        compose.waitUntil(5000) { compose.onAllNodesWithText("my-skill", substring = false).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("my-skill", substring = false).performScrollTo().performClick()
        awaitDialog()
        compose.onNodeWithText("Remove skill", substring = false).assertExists()
        compose.onNodeWithText("Cancel", substring = false).performClick()
    }

    @Test fun concurrentFileChangeKeepsTheDraftOpenAndDoesNotOverwriteUserContent() {
        runBlocking { management.save(skillMarkdown(), "workspace") }
        mount()
        compose.waitUntil(5000) { compose.onAllNodesWithText("review-code", substring = false).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("review-code", substring = false).performScrollTo().performClick()
        awaitDialog()
        val input = compose.onAllNodes(hasSetTextAction()).onLast()
        input.performSemanticsAction(SemanticsActions.RequestFocus)
        traverseNativeDialogWindow()
        input.performTextReplacement(skillMarkdown(body = "Unsaved dialog draft"))
        traverseNativeDialogWindow()
        root.resolve(".droide/skills/review-code/SKILL.md").writeText(skillMarkdown(body = "Newer file edit"))
        compose.onNodeWithText("Save", substring = false).performClick()
        compose.waitUntil(5000) { compose.onAllNodesWithText("Skill already exists or changed", substring = true).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(root.resolve(".droide/skills/review-code/SKILL.md").readText().contains("Newer file edit"))
        compose.onNodeWithText("Unsaved dialog draft", substring = true).assertExists()
    }

    private fun pick(uri: android.net.Uri) {
        compose.waitUntil(5000) { compose.onAllNodes(hasContentDescription("Import skill") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Import skill").performClick()
        val request = Shadows.shadowOf(compose.activity).nextStartedActivityForResult
        compose.runOnIdle { assertTrue(compose.activity.activityResultRegistry.dispatchResult(request.requestCode, android.app.Activity.RESULT_OK,
            android.content.Intent().setData(uri))) }
    }
    private fun waitFor(text: String) = compose.waitUntil(10_000) { compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }

    @Test fun importingAnArchiveNamesEverySkillAndAsksBeforeReplacingOne() {
        val uri = android.net.Uri.parse("content://downloads/skills")
        var body = "First version"
        Shadows.shadowOf(compose.activity.contentResolver).registerInputStreamSupplier(uri) {
            skillZip("one/SKILL.md" to skillMarkdown("one", body).toByteArray(), "one/references/guide.md" to "Guide".toByteArray(),
                "two/SKILL.md" to skillMarkdown("two").toByteArray()).inputStream()
        }
        mount(); pick(uri)
        waitFor("Imported one (files: 2)"); compose.onNodeWithText("Imported two (files: 1)").assertExists()
        compose.onNodeWithText("one", substring = false).performScrollTo().performClick()
        awaitDialog()
        compose.onNodeWithText("Files in this skill: 2").assertExists()
        compose.onNodeWithText("references/guide.md").assertExists()
        compose.onNodeWithText("Cancel", substring = false).performClick()

        body = "Second version"; pick(uri)
        awaitDialog()
        compose.onNodeWithText("already here: one, two", substring = true).assertExists()
        compose.onNodeWithText("Cancel", substring = false).performClick()
        assertTrue(root.resolve(".droide/skills/one/SKILL.md").readText().contains("First version"))
        pick(uri); awaitDialog()
        compose.onNodeWithText("Replace", substring = false).performClick()
        waitFor("Imported one (files: 2)")
        assertTrue(root.resolve(".droide/skills/one/SKILL.md").readText().contains("Second version"))
    }

    @Test fun removingNamesTheFilesAndBuiltInSkillsOfferNoRemoval() {
        runBlocking { management.importFile(skillZip("SKILL.md" to skillMarkdown().toByteArray(), "guide.md" to "Guide".toByteArray()).inputStream(), "workspace") }
        mount()
        compose.waitUntil(5000) { compose.onAllNodesWithText("review-code", substring = false).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("review-code", substring = false).performScrollTo().performClick()
        awaitDialog()
        compose.onNodeWithText("Remove skill", substring = false).performScrollTo().performClick()
        traverseNativeDialogWindow()
        compose.onNodeWithText("all of its files (2)", substring = true).assertExists()
        assertTrue(root.resolve(".droide/skills/review-code/guide.md").isFile)
        compose.onNodeWithText("Remove", substring = false).performClick()
        compose.waitUntil(10_000) { !root.resolve(".droide/skills/review-code").exists() }
        compose.waitUntil(5000) { compose.onAllNodesWithText("audio", substring = false).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("audio", substring = false).performScrollTo().performClick()
        awaitDialog()
        compose.onNodeWithText("Built into Droide", substring = true).assertExists()
        compose.onAllNodesWithText("Remove skill", substring = false).assertCountEquals(0)
        compose.onAllNodesWithText("Save", substring = false).assertCountEquals(0)
    }
}
