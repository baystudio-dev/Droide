package com.baystudio.droide.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import androidx.core.content.ContextCompat
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.filled.Folder
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.VectorGroup
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.graphics.vector.toPath
import com.baystudio.droide.R
import com.baystudio.droide.core.ThemeAssetSource
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * File and folder icons for path suggestions, resolved like the Explorer: the active theme's
 * icon pack first, then Droide's file-type icons, then the generic file and folder glyphs.
 * Runs on the completion worker. Theme icons not yet decoded are waited for only until
 * [deadlineNanos] of the request; later rows fall back and get the theme icon once it is cached.
 */
internal class DroideCompletionIcons(
    private val context: Context,
    private val art: () -> WorkbenchArt?,
) {
    fun icon(name: String, isDirectory: Boolean, deadlineNanos: Long = Long.MAX_VALUE): Drawable? {
        val current = art()
        val pack = current?.icons
        val themed = pack?.let { if (isDirectory) it.folderIcon(false, name) else it.fileIcon(name) }
        if (current != null && pack != null && themed != null) {
            val tint = if (isDirectory) DroideColors.Warning else DroideColors.Muted
            themedIcon(current, pack.assets, themed, tint.toArgb(), deadlineNanos)?.let { return it }
        }
        if (isDirectory) return MaterialGlyphDrawable(folderGlyph, DroideColors.Warning.toArgb())
        val resource = fileTypeResource(name)
            ?: return MaterialGlyphDrawable(fileGlyph, DroideColors.Muted.toArgb())
        val drawable = ContextCompat.getDrawable(context, resource)?.mutate() ?: return null
        // The Goose icon is monochrome and follows the text color, as in the Explorer.
        if (resource == R.drawable.filetype_goose) drawable.setTint(DroideColors.Text.toArgb())
        return drawable
    }

    private fun themedIcon(art: WorkbenchArt, assets: ThemeAssetSource, path: String, tint: Int, deadlineNanos: Long): Drawable? {
        val cached = art.loader.cachedIcon(assets, path)
        val image = if (cached != null) cached.image ?: return null else {
            val waitMs = minOf(THEME_ICON_WAIT_MS, (deadlineNanos - System.nanoTime()) / 1_000_000)
            if (waitMs <= 0) return null
            runBlocking { withTimeoutOrNull(waitMs) { art.loader.icon(assets, path) } } ?: return null
        }
        return BitmapDrawable(context.resources, image.image.asAndroidBitmap()).apply {
            if (image.monochrome) colorFilter = PorterDuffColorFilter(tint, PorterDuff.Mode.SRC_IN)
        }
    }

    private companion object {
        const val THEME_ICON_WAIT_MS = 250L
        // Parsed once: every row draws the same read-only outlines.
        val folderGlyph by lazy { GlyphShape(Icons.Default.Folder) }
        val fileGlyph by lazy { GlyphShape(Icons.AutoMirrored.Outlined.InsertDriveFile) }
    }
}

/** The outlines of a Material icon, converted once and shared by every drawable that draws it. */
internal class GlyphShape(vector: ImageVector) {
    val viewportWidth = vector.viewportWidth
    val viewportHeight = vector.viewportHeight
    val paths: List<android.graphics.Path> = ArrayList<android.graphics.Path>().also { collect(vector.root, it) }

    private fun collect(group: VectorGroup, out: MutableList<android.graphics.Path>) {
        for (node in group) when (node) {
            is VectorPath -> out += node.pathData.toPath().asAndroidPath().apply {
                fillType = if (node.pathFillType == PathFillType.EvenOdd) android.graphics.Path.FillType.EVEN_ODD
                else android.graphics.Path.FillType.WINDING
            }
            is VectorGroup -> collect(node, out)
        }
    }
}

/** Draws a Material icon the app already ships for Compose, sized to the drawable bounds. */
internal class MaterialGlyphDrawable(private val shape: GlyphShape, color: Int) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        this.color = color
    }

    override fun draw(canvas: Canvas) {
        val area = bounds
        if (area.isEmpty || shape.viewportWidth <= 0f || shape.viewportHeight <= 0f) return
        val save = canvas.save()
        canvas.translate(area.left.toFloat(), area.top.toFloat())
        canvas.scale(area.width() / shape.viewportWidth, area.height() / shape.viewportHeight)
        shape.paths.forEach { canvas.drawPath(it, paint) }
        canvas.restoreToCount(save)
    }

    override fun setAlpha(alpha: Int) { paint.alpha = alpha }

    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
