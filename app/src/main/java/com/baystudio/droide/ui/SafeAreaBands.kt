package com.baystudio.droide.ui

import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalView
import kotlin.math.abs

/** An edge of the inset host's padded content, and the system-bar or cutout band beyond it. */
internal enum class SafeAreaEdge { TOP, BOTTOM, LEFT, RIGHT }

/**
 * Where the bands the inset host leaves around its content continue a panel. Corners belong to the
 * top and bottom bands: a panel that also touches a side edge carries its segment into that corner.
 * All rectangles share one coordinate space (the window).
 */
internal object SafeAreaBandGeometry {
    /** Panels touch an edge when they end within this distance of it, absorbing pixel rounding. */
    const val EDGE_TOLERANCE_PX = 1f

    fun touches(panel: Rect, content: Rect, edge: SafeAreaEdge): Boolean = when (edge) {
        SafeAreaEdge.TOP -> abs(panel.top - content.top) <= EDGE_TOLERANCE_PX
        SafeAreaEdge.BOTTOM -> abs(panel.bottom - content.bottom) <= EDGE_TOLERANCE_PX
        SafeAreaEdge.LEFT -> abs(panel.left - content.left) <= EDGE_TOLERANCE_PX
        SafeAreaEdge.RIGHT -> abs(panel.right - content.right) <= EDGE_TOLERANCE_PX
    }

    /** The part of [edge]'s band beside [panel], or null when the panel does not reach that band. */
    fun segment(outer: Rect, content: Rect, panel: Rect, edge: SafeAreaEdge): Rect? {
        if (outer.isEmpty || content.isEmpty || panel.isEmpty || !touches(panel, content, edge)) return null
        val band = when (edge) {
            SafeAreaEdge.TOP, SafeAreaEdge.BOTTOM -> {
                val left = if (touches(panel, content, SafeAreaEdge.LEFT)) outer.left else maxOf(panel.left, outer.left)
                val right = if (touches(panel, content, SafeAreaEdge.RIGHT)) outer.right else minOf(panel.right, outer.right)
                if (edge == SafeAreaEdge.TOP) Rect(left, outer.top, right, content.top)
                else Rect(left, content.bottom, right, outer.bottom)
            }
            SafeAreaEdge.LEFT, SafeAreaEdge.RIGHT -> {
                val top = maxOf(panel.top, content.top)
                val bottom = minOf(panel.bottom, content.bottom)
                if (edge == SafeAreaEdge.LEFT) Rect(outer.left, top, content.left, bottom)
                else Rect(content.right, top, outer.right, bottom)
            }
        }
        return band.takeUnless { it.isEmpty }
    }

    /**
     * A flat segment also covers an equally thick strip under its own opaque panel, so a band that
     * moves one frame before or after its panel never shows the root surface between them.
     */
    fun withOverlap(segment: Rect, panel: Rect, edge: SafeAreaEdge): Rect = when (edge) {
        SafeAreaEdge.TOP -> segment.copy(bottom = maxOf(segment.bottom, minOf(panel.bottom, segment.bottom + segment.height)))
        SafeAreaEdge.BOTTOM -> segment.copy(top = minOf(segment.top, maxOf(panel.top, segment.top - segment.height)))
        SafeAreaEdge.LEFT -> segment.copy(right = maxOf(segment.right, minOf(panel.right, segment.right + segment.width)))
        SafeAreaEdge.RIGHT -> segment.copy(left = minOf(segment.left, maxOf(panel.left, segment.left - segment.width)))
    }

    /** Light bars need dark icons. Where no panel continues, the root stays dark with light icons. */
    fun prefersDarkIcons(color: Color): Boolean = color.isSpecified && color.luminance() > .5f
}

/** One panel at a window edge: its opaque color, or the wallpaper crop drawn over that color. */
@Stable
internal class SafeAreaBandEntry(val layer: Int) {
    /** Clipped bounds: which edges the visible panel touches and how far along them. */
    var visible by mutableStateOf(Rect.Zero)
        private set
    /** Unclipped layout rectangle: the wallpaper crop is computed from the panel's full size. */
    var frame by mutableStateOf(Rect.Zero)
        private set
    var color by mutableStateOf(Color.Unspecified)
    var backdrop by mutableStateOf<(DrawScope.(panel: Size) -> Unit)?>(null)

    val positioned: Modifier = Modifier.onGloballyPositioned(::update)

    private fun update(coordinates: LayoutCoordinates) {
        visible = coordinates.boundsInWindow()
        frame = Rect(coordinates.positionInWindow(),
            Size(coordinates.size.width.toFloat(), coordinates.size.height.toFloat()))
    }

    companion object {
        const val COLOR = 0
        const val BACKDROP = 1
    }
}

/**
 * The status bar, navigation bar and display cutout keep their own space: the inset host pads its
 * content away from them. Android 15 draws those bars transparently (Droide clears their color on
 * older releases), so the padding showed the root surface, a fixed color beside a themed UI.
 * Panels at a window edge register here and the host paints each band with the panel it continues,
 * like an edge-to-edge app. Layout, inset consumption and status-bar hiding are not involved.
 */
@Stable
internal class SafeAreaBands(internal val view: View?) {
    private var outer by mutableStateOf(Rect.Zero)
    private var content by mutableStateOf(Rect.Zero)
    private val entries = mutableStateListOf<SafeAreaBandEntry>()
    private val ordered = ArrayList<SafeAreaBandEntry>()

    /** Placed before the host's inset padding: records the host bounds and paints behind its content. */
    val hostModifier: Modifier = Modifier
        .onGloballyPositioned { outer = it.boundsInWindow() }
        .drawBehind { paint() }

    /** Placed after the host's inset padding: records the padded content bounds. */
    val contentModifier: Modifier = Modifier.onGloballyPositioned { content = it.boundsInWindow() }

    internal fun register(entry: SafeAreaBandEntry) { entries += entry }
    internal fun unregister(entry: SafeAreaBandEntry) { entries -= entry }

    /** Larger panels first, so a nested panel paints over its container; a panel's color before its wallpaper. */
    private fun paintOrder(): List<SafeAreaBandEntry> {
        ordered.clear()
        ordered.addAll(entries)
        ordered.sortWith(PaintOrder)
        return ordered
    }

    private fun DrawScope.paint() {
        val outer = outer
        val content = content
        if (outer.isEmpty || content.isEmpty || entries.isEmpty()) return
        val origin = -outer.topLeft
        for (entry in paintOrder()) {
            val panel = entry.visible
            val backdrop = entry.backdrop
            val color = entry.color
            if (panel.isEmpty || (backdrop == null && !color.isSpecified)) continue
            for (edge in SafeAreaEdge.entries) {
                val segment = SafeAreaBandGeometry.segment(outer, content, panel, edge) ?: continue
                if (backdrop == null) {
                    val strip = SafeAreaBandGeometry.withOverlap(segment, panel, edge).translate(origin)
                    drawRect(color, strip.topLeft, strip.size)
                } else {
                    // The same crop as the panel, without the panel's clip: the band shows the
                    // wallpaper that runs past the panel edge, and only the base color where it ends.
                    val band = segment.translate(origin)
                    val frame = entry.frame.translate(origin)
                    clipRect(band.left, band.top, band.right, band.bottom) {
                        translate(frame.left, frame.top) { backdrop(frame.size) }
                    }
                }
            }
        }
    }

    /** The color the host paints across [edge]'s band at its midpoint; Unspecified where no panel continues. */
    fun colorAt(edge: SafeAreaEdge): Color {
        val outer = outer
        val content = content
        if (outer.isEmpty || content.isEmpty) return Color.Unspecified
        var result = Color.Unspecified
        for (entry in paintOrder()) {
            val panel = entry.visible
            val color = entry.color
            if (entry.backdrop != null || !color.isSpecified || panel.isEmpty) continue
            if (!SafeAreaBandGeometry.touches(panel, content, edge)) continue
            // A hidden bar has a zero-thick band; its icons still appear over this panel when swiped in.
            val spans = when (edge) {
                SafeAreaEdge.TOP, SafeAreaEdge.BOTTOM -> {
                    val x = outer.center.x
                    (SafeAreaBandGeometry.touches(panel, content, SafeAreaEdge.LEFT) || panel.left <= x) &&
                        (SafeAreaBandGeometry.touches(panel, content, SafeAreaEdge.RIGHT) || panel.right >= x)
                }
                SafeAreaEdge.LEFT, SafeAreaEdge.RIGHT -> content.center.y in panel.top..panel.bottom
            }
            if (spans) result = color
        }
        return result
    }

    private companion object {
        val PaintOrder = Comparator<SafeAreaBandEntry> { a, b ->
            val area = (b.visible.width * b.visible.height).compareTo(a.visible.width * a.visible.height)
            if (area != 0) area else a.layer.compareTo(b.layer)
        }
    }
}

internal val LocalSafeAreaBands = staticCompositionLocalOf<SafeAreaBands?> { null }

@Composable
internal fun rememberSafeAreaBands(): SafeAreaBands {
    val view = LocalView.current
    return remember(view) { SafeAreaBands(view) }
}

/**
 * A panel registers while it is drawn in the host's window. Retained workspace content that an
 * ancestor does not place keeps no band, and a dialog or popup window has system bars of its own.
 */
@Composable
internal fun rememberSafeAreaBandEntry(layer: Int): SafeAreaBandEntry? {
    val bands = LocalSafeAreaBands.current ?: return null
    if (bands.view !== LocalView.current) return null
    if (!LocalWorkspaceDrawn.current) return null
    val entry = remember(bands) { SafeAreaBandEntry(layer) }
    DisposableEffect(bands, entry) {
        bands.register(entry)
        onDispose { bands.unregister(entry) }
    }
    return entry
}

/** Continues this panel's opaque [color] into the system-bar or cutout band it touches. Layout is unchanged. */
@Composable
internal fun Modifier.safeAreaBand(color: Color): Modifier {
    val entry = rememberSafeAreaBandEntry(SafeAreaBandEntry.COLOR) ?: return this
    SideEffect { entry.color = color }
    return then(entry.positioned)
}
