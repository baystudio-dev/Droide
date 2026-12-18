package com.baystudio.droide.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The bands around the inset host's padded content continue the panel beside them; layout is unchanged. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w360dp-h640dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SafeAreaBandsTest {
    @get:Rule val compose = createComposeRule()

    private class Insets(val left: Int = 0, val top: Int = 0, val right: Int = 0, val bottom: Int = 0) : WindowInsets {
        override fun getLeft(density: Density, layoutDirection: LayoutDirection) = left
        override fun getTop(density: Density) = top
        override fun getRight(density: Density, layoutDirection: LayoutDirection) = right
        override fun getBottom(density: Density) = bottom
    }

    private val root = Color(0xFF000000)
    private val header = Color(0xFFFF0000)
    private val footer = Color(0xFF0000FF)
    private val rail = Color(0xFF00FF00)
    private val wallpaper = Color(0xFFFFFF00)
    private var contentBounds = Rect.Zero
    private var bands: SafeAreaBands? = null
    private lateinit var view: View

    // Geometry ---------------------------------------------------------------------------------

    private val portraitOuter = Rect(0f, 0f, 360f, 640f)
    private val portraitContent = Rect(0f, 24f, 360f, 616f)
    private val landscapeOuter = Rect(0f, 0f, 640f, 360f)
    private val landscapeContent = Rect(30f, 0f, 640f, 340f)

    @Test fun headerContinuesUnderTheStatusBarAcrossTheFullWidth() {
        val headerPanel = Rect(0f, 24f, 360f, 80f)
        assertEquals(Rect(0f, 0f, 360f, 24f),
            SafeAreaBandGeometry.segment(portraitOuter, portraitContent, headerPanel, SafeAreaEdge.TOP))
        assertNull(SafeAreaBandGeometry.segment(portraitOuter, portraitContent, headerPanel, SafeAreaEdge.BOTTOM))
        assertEquals(Rect(0f, 0f, 360f, 48f),
            SafeAreaBandGeometry.withOverlap(Rect(0f, 0f, 360f, 24f), headerPanel, SafeAreaEdge.TOP))
    }

    @Test fun landscapePanelsShareTheNavigationBandAndTheRailFillsTheCutoutCorner() {
        val railPanel = Rect(30f, 40f, 82f, 340f)
        val explorer = Rect(82f, 40f, 330f, 340f)
        val terminal = Rect(330f, 200f, 640f, 340f)
        assertEquals(Rect(0f, 40f, 30f, 340f),
            SafeAreaBandGeometry.segment(landscapeOuter, landscapeContent, railPanel, SafeAreaEdge.LEFT))
        assertEquals(Rect(0f, 340f, 82f, 360f),
            SafeAreaBandGeometry.segment(landscapeOuter, landscapeContent, railPanel, SafeAreaEdge.BOTTOM))
        assertEquals(Rect(82f, 340f, 330f, 360f),
            SafeAreaBandGeometry.segment(landscapeOuter, landscapeContent, explorer, SafeAreaEdge.BOTTOM))
        assertEquals(Rect(330f, 340f, 640f, 360f),
            SafeAreaBandGeometry.segment(landscapeOuter, landscapeContent, terminal, SafeAreaEdge.BOTTOM))
        assertNull(SafeAreaBandGeometry.segment(landscapeOuter, landscapeContent, explorer, SafeAreaEdge.LEFT))
        // No band on the right: the content reaches the window edge.
        assertNull(SafeAreaBandGeometry.segment(landscapeOuter, landscapeContent, terminal, SafeAreaEdge.RIGHT))
    }

    @Test fun panelsAwayFromTheEdgesAndEmptyPanelsPaintNothing() {
        val middle = Rect(40f, 200f, 300f, 400f)
        SafeAreaEdge.entries.forEach {
            assertNull(SafeAreaBandGeometry.segment(portraitOuter, portraitContent, middle, it))
            assertNull(SafeAreaBandGeometry.segment(portraitOuter, portraitContent, Rect.Zero, it))
        }
    }

    @Test fun barIconsTurnDarkOnlyOverLightBands() {
        assertTrue(SafeAreaBandGeometry.prefersDarkIcons(Color.White))
        assertTrue(SafeAreaBandGeometry.prefersDarkIcons(Color(0xFFF3F3F3)))
        assertFalse(SafeAreaBandGeometry.prefersDarkIcons(Color(0xFF161B22)))
        assertFalse(SafeAreaBandGeometry.prefersDarkIcons(Color(0xFF0A0815)))
        assertFalse(SafeAreaBandGeometry.prefersDarkIcons(Color.Unspecified))
    }

    // Host painting ------------------------------------------------------------------------------

    private val status = Insets(top = 100)
    private val navigation = Insets(bottom = 20)
    private val noInsets = Insets()
    private val leftCutout = Insets(left = 30)

    private fun mount(cutout: WindowInsets = noInsets, statusBar: WindowInsets = status, content: @Composable () -> Unit) {
        compose.setContent {
            Box(Modifier.size(320.dp, 560.dp).background(root)) {
                val registry = rememberSafeAreaBands()
                val composeView = LocalView.current
                SideEffect { bands = registry; view = composeView }
                StatusBarInsetsHost(
                    status = statusBar,
                    shownStatus = statusBar,
                    system = statusBar.union(navigation),
                    navigation = navigation,
                    caption = noInsets,
                    cutout = cutout,
                    ime = noInsets,
                    legacyImeResize = false,
                    statusBarRequestedHidden = false,
                    metricsKey = "bands",
                    motionEnabled = false,
                    bands = registry,
                ) {
                    Box(Modifier.fillMaxSize().onGloballyPositioned {
                        contentBounds = Rect(it.positionInRoot(), Size(it.size.width.toFloat(), it.size.height.toFloat()))
                    }) { content() }
                }
            }
        }
        compose.waitForIdle()
    }

    /** Software-draws the window content, as the device compositor would show it, and samples one pixel. */
    private fun pixel(x: Int, y: Int): Int = compose.runOnIdle {
        val image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        try {
            view.draw(Canvas(image))
            image.getPixel(x, y)
        } finally {
            image.recycle()
        }
    }

    @Test fun statusAndNavigationBandsContinueTheHeaderAndBottomBarWithoutMovingContent() {
        mount {
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxWidth().height(40.dp).background(header).safeAreaBand(header))
                Box(Modifier.fillMaxWidth().weight(1f))
                Box(Modifier.fillMaxWidth().height(40.dp).background(footer).safeAreaBand(footer))
            }
        }
        // The padding is exactly the injected insets, as without band painting.
        assertEquals(Rect(0f, 100f, 320f, 540f), contentBounds)
        assertEquals(header.toArgb(), pixel(160, 50))
        assertEquals(header.toArgb(), pixel(2, 2))
        assertEquals(footer.toArgb(), pixel(160, 550))
        assertEquals(footer.toArgb(), pixel(318, 558))
        // Untagged content keeps whatever is behind it; the painter never covers the content area.
        assertEquals(root.toArgb(), pixel(160, 300))
        assertEquals(header, bands!!.colorAt(SafeAreaEdge.TOP))
        assertEquals(footer, bands!!.colorAt(SafeAreaEdge.BOTTOM))
    }

    @Test fun cutoutAndNavigationBandsFollowEachPanelAlongTheEdge() {
        mount(cutout = leftCutout, statusBar = noInsets) {
            Row(Modifier.fillMaxSize()) {
                Box(Modifier.width(52.dp).fillMaxHeight().background(rail).safeAreaBand(rail))
                Box(Modifier.weight(1f).fillMaxHeight().background(footer).safeAreaBand(footer))
            }
        }
        assertEquals(Rect(30f, 0f, 320f, 540f), contentBounds)
        assertEquals(rail.toArgb(), pixel(10, 280))
        assertEquals(rail.toArgb(), pixel(10, 550))
        assertEquals(rail.toArgb(), pixel(60, 550))
        assertEquals(footer.toArgb(), pixel(200, 550))
        assertEquals(rail, bands!!.colorAt(SafeAreaEdge.LEFT))
    }

    @Test fun aNestedEdgePanelPaintsOverItsContainerAndHiddenRetainedPanelsDoNot() {
        var headerPresented by mutableStateOf(false)
        mount {
            Box(Modifier.fillMaxSize().background(footer).safeAreaBand(footer)) {
                RetainedWorkspaceContent(headerPresented, modifier = Modifier.fillMaxWidth().height(40.dp)) {
                    Box(Modifier.fillMaxSize().background(header).safeAreaBand(header))
                }
                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(40.dp).background(rail).safeAreaBand(rail))
            }
        }
        assertEquals(footer.toArgb(), pixel(160, 50))
        assertEquals(rail.toArgb(), pixel(160, 550))
        headerPresented = true
        compose.waitForIdle()
        assertEquals(header.toArgb(), pixel(160, 50))
        assertEquals(header, bands!!.colorAt(SafeAreaEdge.TOP))
    }

    @Test fun aPanelUnderAHiddenRetainingAncestorKeepsNoBandWhileANearerOneIsPresented() {
        var outerPresented by mutableStateOf(true)
        mount {
            Box(Modifier.fillMaxSize().background(footer).safeAreaBand(footer)) {
                RetainedWorkspaceContent(outerPresented) {
                    RetainedWorkspaceContent(true, modifier = Modifier.fillMaxWidth().height(40.dp)) {
                        Box(Modifier.fillMaxSize().background(header).safeAreaBand(header))
                    }
                }
            }
        }
        assertEquals(header.toArgb(), pixel(160, 50))
        // The outer owner stops placing its content: the inner header's last bounds must not linger.
        outerPresented = false
        compose.waitForIdle()
        assertEquals(footer.toArgb(), pixel(160, 50))
        assertEquals(footer, bands!!.colorAt(SafeAreaEdge.TOP))
    }

    @Test fun aWallpaperCropContinuesPastItsPanelOnlyWhereTheImageRuns() {
        mount {
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxWidth().height(40.dp).background(header).safeAreaBand(header).overflowingArt())
            }
        }
        // The art runs 1000px above the panel: the status band shows it over the header color.
        assertEquals(wallpaper.toArgb(), pixel(160, 50))
        // Inside the panel, only the panel's own drawing shows; the band painter stays outside it.
        assertEquals(header.toArgb(), pixel(160, 120))
        // Icon contrast follows the opaque panel color, not the art.
        assertEquals(header, bands!!.colorAt(SafeAreaEdge.TOP))
    }

    /** Registers a crop that extends above the panel, as a cover-fit wallpaper does in a wide header. */
    @Composable
    private fun Modifier.overflowingArt(): Modifier {
        val entry = rememberSafeAreaBandEntry(SafeAreaBandEntry.BACKDROP) ?: return this
        SideEffect {
            entry.backdrop = { panel -> drawRect(wallpaper, Offset(0f, -1000f), Size(panel.width, 1000f + panel.height / 2)) }
        }
        return then(entry.positioned)
    }
}
