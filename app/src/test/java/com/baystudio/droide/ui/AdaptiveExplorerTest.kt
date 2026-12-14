package com.baystudio.droide.ui

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.baystudio.droide.core.FileRepository
import com.baystudio.droide.core.FileEntry
import com.baystudio.droide.core.ThemeAssetSource
import com.baystudio.droide.core.ThemeFileIcons
import com.baystudio.droide.core.ThemeManager
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w800dp-h900dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AdaptiveExplorerTest {
    @get:Rule val compose = createComposeRule()
    private val root = Files.createTempDirectory("adaptive-explorer-").toFile()
    private val width = mutableStateOf(240.dp)
    private val scale = mutableStateOf(1f)
    @After fun cleanup() { root.deleteRecursively() }

    private fun mount(state: ExplorerWorkspaceState = ExplorerWorkspaceState(), onSaveAll: (() -> Unit)? = null) {
        val files = FileRepository(root)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, scale.value)) {
                DroideTheme { Box(Modifier.size(width.value, 600.dp)) {
                    compose.TestFileExplorer(files, state, onOpen = {}, onSaveAll = onSaveAll)
                } }
            }
        }
    }

    @Test fun canExpandAndOpenAFileWhileThemeIconsAreStillLoading() {
        root.resolve("src").mkdir()
        root.resolve("src/main.css").writeText("body {}")
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val manifest = object : Map<String, String> by emptyMap() {
            override fun containsKey(key: String): Boolean {
                started.countDown()
                check(release.await(10, TimeUnit.SECONDS))
                return false
            }
        }
        val icons = ThemeFileIcons("slow", ThemeAssetSource(root, manifest), emptyMap(), emptyMap(),
            emptyMap(), "icon.svg", "icon.svg", null, emptyMap(), emptyMap())
        val theme = ThemeManager(root).snapshot().copy(fileIcons = icons)
        val files = FileRepository(root)
        val state = ExplorerWorkspaceState()
        var opened: String? = null
        try {
            compose.setContent {
                WorkbenchTheme(theme) {
                    Box(Modifier.size(320.dp, 600.dp)) {
                        compose.TestFileExplorer(files, state, onOpen = { opened = it })
                    }
                }
            }
            compose.waitUntil(5_000) { started.count == 0L }
            compose.onNodeWithText("src").assertIsDisplayed().performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithText("main.css").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("main.css").assertIsDisplayed().performClick()
            compose.runOnIdle { assertEquals("src/main.css", opened) }
        } finally {
            release.countDown()
        }
    }

    @Test fun overflowSavesEveryDirtyEditorAtBothPhoneAndWideWidths() {
        val files = FileRepository(root)
        val editors = EditorWorkspaceState()
        val paths = listOf("a.kt", "b.kt")
        for (path in paths) root.resolve(path).writeText("initial")
        kotlinx.coroutines.runBlocking { for (path in paths) editors.document(path).ensureLoaded(files) }
        val saves = EditorSaveCoordinator(editors, files, ActiveEditorBridge())
        var calls = 0
        mount(onSaveAll = {
            calls++
            kotlinx.coroutines.runBlocking { assertTrue(saves.saveAllBefore {}.ready) }
        })
        for (paneWidth in listOf(240.dp, 600.dp)) {
            compose.runOnIdle {
                width.value = paneWidth
                for (path in paths) editors.document(path).capture("$path/$paneWidth")
            }
            compose.onNodeWithContentDescription("Explorer options").performClick()
            compose.onNodeWithText("Save All").performScrollTo().performClick()
            for (path in paths) {
                assertEquals("$path/$paneWidth", root.resolve(path).readText())
                assertFalse(editors.document(path).dirty)
            }
        }
        assertEquals(2, calls)
    }

    @Test fun narrowToolbarKeepsCreationImportAndRefreshInItsExistingMenu() {
        mount()
        for (font in listOf(1f, 2f)) {
            compose.runOnIdle { scale.value = font }
            compose.onNodeWithContentDescription("Explorer options").performClick()
            for (action in listOf("Import file", "New file", "New folder", "Refresh Explorer and linked folder")) {
                compose.onNodeWithText(action).performScrollTo().assertIsDisplayed()
            }
            compose.onNodeWithText("New file").performScrollTo().performClick()
            compose.onNodeWithText("Cancel").performClick()
        }
        compose.runOnIdle { scale.value = 1f; width.value = 600.dp }
        compose.onNodeWithContentDescription("New file").assertIsDisplayed()
        compose.onNodeWithContentDescription("New folder").assertIsDisplayed()
    }

    @Test fun deepTreeKeepsTheFilenameAndItsActionsInsideThePane() {
        scale.value = 2f
        val direction = mutableStateOf(LayoutDirection.Ltr)
        val portrait = mutableStateOf(true)
        var actions = 0
        val entry = FileEntry("d/".repeat(18) + "leaf.kt", false, 7, 0)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, scale.value),
                LocalLayoutDirection provides direction.value) {
                DroideTheme { BoxWithConstraints(Modifier.size(width.value, 160.dp)) {
                    ExplorerEntryRow(entry, 18, expanded = false, selected = false,
                        style = explorerEntryStyle(portrait.value, maxWidth), onOpen = {}, onActions = { actions++ })
                } }
            }
        }
        for (paneWidth in listOf(240.dp, 360.dp, 600.dp)) {
            for (rtl in listOf(false, true)) {
                for (tall in listOf(false, true)) {
                    compose.runOnIdle {
                        width.value = paneWidth
                        direction.value = if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr
                        portrait.value = tall
                    }
                    val name = compose.onNodeWithText("leaf.kt", useUnmergedTree = true)
                        .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                    assertTrue("Filename must retain usable width", name.width >= 70f)
                    assertTrue(name.left >= 0f && name.right <= paneWidth.value)
                    val action = compose.onNodeWithContentDescription("File actions").assertIsDisplayed()
                    val bounds = action.fetchSemanticsNode().boundsInRoot
                    assertTrue(bounds.left >= 0f && bounds.right <= paneWidth.value)
                    action.performClick()
                }
            }
        }
        assertEquals(12, actions)
    }
}
