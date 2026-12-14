package com.baystudio.droide.ui

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.os.PowerManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Save
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.baystudio.droide.core.PathSecurity
import com.baystudio.droide.core.ThemeAssetSource
import com.baystudio.droide.core.ThemeManager
import com.baystudio.droide.core.ThemeVisualParser
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WorkbenchThemeTest {
    @get:Rule val compose = createComposeRule()
    private val root = Files.createTempDirectory("workbench-theme").toFile().canonicalFile

    @After fun clean() { PathSecurity.deleteTreeNoFollow(root) }

    @Test fun buttonRetainsSemanticsBoundsAndWorkspaceStateAcrossThemeChanges() {
        val plain = ThemeManager(root).snapshot()
        val document = ThemeVisualParser.document("""{"droide":{"buttons":{
            "background":"#224477","radius":8,"pressScale":0.92,"icons":{"save":"missing.svg"}
        }}}""")
        val custom = plain.copy(visuals = requireNotNull(ThemeVisualParser.parse(ThemeAssetSource(root), "a.json", document)))
        val selected = mutableStateOf(plain)
        val enabled = mutableStateOf(true)
        var mounts = 0
        var clicks = 0
        assertEquals("save", actionSlot(Icons.Default.Save))
        assertNull(actionSlot(Icons.Default.Close))
        compose.setContent {
            WorkbenchTheme(selected.value) {
                remember { ++mounts }
                DroideIconButton(Icons.Default.Save, "Save", { clicks++ }, enabled.value, 48.dp)
            }
        }
        val save = compose.onNodeWithContentDescription("Save")
        for (theme in listOf(plain, custom, plain)) {
            compose.runOnIdle { selected.value = theme }
            save.assertWidthIsEqualTo(48.dp).assertHeightIsEqualTo(48.dp).assertIsEnabled().performClick()
        }
        compose.runOnIdle { selected.value = custom; enabled.value = false }
        save.assertIsNotEnabled()
        compose.runOnIdle { assertEquals(1, mounts); assertEquals(3, clicks) }
    }

    @Test fun simpleSvgIsCachedAndUnsupportedOrCorruptArtFallsBack() = runBlocking {
        val source = ThemeAssetSource(root)
        val loader = ThemeArtLoader(lowMemory = true)
        File(root, "icon.svg").writeText("""<svg viewBox="0 0 24 24"><path fill="currentColor" d="M1 1L23 1L12 22Z"/></svg>""")
        val icon = requireNotNull(loader.icon(source, "icon.svg"))
        assertTrue(icon.monochrome)
        assertEquals(40, icon.image.width)
        assertSame(icon, loader.cachedIcon(source, "icon.svg")?.image)
        File(root, "bad.svg").writeText("""<svg viewBox="0 0 24 24"><image href="remote.png"/></svg>""")
        File(root, "empty.svg").writeText("""<svg viewBox="0 0 24 24"><path d="M1 1Z"/></svg>""")
        File(root, "blank.png").outputStream().use {
            Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        File(root, "bad.webp").writeText("invalid image")
        assertNull(loader.cachedIcon(source, "bad.svg"))
        assertNull(loader.icon(source, "bad.svg"))
        val failed = requireNotNull(loader.cachedIcon(source, "bad.svg"))
        assertNull(failed.image)
        assertNull(loader.icon(source, "bad.svg"))
        assertSame(failed, loader.cachedIcon(source, "bad.svg"))
        assertNull(loader.icon(source, "empty.svg"))
        assertNull(loader.icon(source, "blank.png"))
        assertNull(loader.wallpaper(source, "bad.webp", true))
    }

    @Test fun hiddenPanelDefersLoadingAndRetainsTheStillAfterItIsShown() {
        val document = ThemeVisualParser.document("""{"droide":{"background":{"image":"bg.png","panels":["editor"]}}}""")
        val snapshot = ThemeManager(root).snapshot().copy(
            visuals = ThemeVisualParser.parse(ThemeAssetSource(root), "night.json", document))
        val presented = mutableStateOf(false)
        var owner: WorkbenchWallpaper? = null
        compose.setContent {
            WorkbenchTheme(snapshot) {
                owner = LocalWorkbenchArt.current?.background
                CompositionLocalProvider(LocalWorkspacePresented provides presented.value) {
                    Box(Modifier.size(100.dp).themeBackdrop("editor"))
                }
            }
        }
        compose.runOnIdle { assertNull(requireNotNull(owner).image) }
        File(root, "bg.png").outputStream().use {
            Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        compose.runOnIdle { presented.value = true }
        // Let Robolectric dispatch the recomposition and the return from Dispatchers.IO.
        compose.waitUntil(5000) { compose.runOnIdle { owner?.image != null } }
        val first = requireNotNull(owner?.image)
        compose.runOnIdle { presented.value = false }
        compose.runOnIdle { presented.value = true }
        compose.runOnIdle { assertSame(first, owner?.image) }
    }

    @Test fun missingPackCanBeResetWithoutColorLoss() {
        val manager = ThemeManager(root)
        com.baystudio.droide.core.ThemeSelectionPersistence(root).write("matrix", "missing")
        val snapshot = manager.snapshot()
        assertNull(snapshot.fileIcons)
        assertEquals("missing", snapshot.selectedIconTheme)
        manager.selectFileIcons(null)
        assertEquals("matrix", manager.snapshot().name)
        assertNull(manager.snapshot().selectedIconTheme)
    }

    @Test fun activeThemeRespondsToPowerSavingWithoutBeingReselected() {
        val app = RuntimeEnvironment.getApplication()
        val power = requireNotNull(app.getSystemService(PowerManager::class.java))
        val document = ThemeVisualParser.document("""{"droide":{"buttons":{"pressScale":0.92}}}""")
        val snapshot = ThemeManager(root).snapshot().copy(
            visuals = ThemeVisualParser.parse(ThemeAssetSource(root), "buttons.json", document))
        var motion = false
        compose.setContent {
            WorkbenchTheme(snapshot) { motion = LocalThemeMotion.current }
        }
        compose.runOnIdle { assertTrue(motion) }
        for (saving in listOf(true, false)) {
            compose.runOnIdle {
                shadowOf(power).setIsPowerSaveMode(saving)
                app.sendBroadcast(Intent(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED))
            }
            compose.waitUntil(5000) { compose.runOnIdle { motion == !saving } }
        }
    }
}
