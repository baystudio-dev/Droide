package com.baystudio.droide.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.AnimatedImageDrawable
import android.util.Xml
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.PathParser
import com.baystudio.droide.core.ThemeAssetSource
import com.baystudio.droide.core.ThemeVisualParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import java.nio.ByteBuffer

internal class WallpaperImage(val still: Bitmap, val encodedAnimation: ByteArray?)
internal data class ThemeIconImage(val image: ImageBitmap, val monochrome: Boolean)

/** Owned by one selected theme. No global bitmap cache or work after the requesting UI leaves. */
internal class ThemeArtLoader(private val lowMemory: Boolean) {
    private data class Key(val source: ThemeAssetSource, val path: String)
    // A failed asset is a cache hit too. Recycled rows need no coroutine for either result.
    class IconResult(val image: ThemeIconImage?)
    private val icons = LinkedHashMap<Key, IconResult>(16, .75f, true)
    private val lock = Mutex()
    private val iconSize = if (lowMemory) 40 else 64
    private val pixels by lazy { IntArray(iconSize * iconSize) }

    // Lazy rows can reuse a decoded icon immediately. Never hold this monitor during I/O or drawing.
    fun cachedIcon(source: ThemeAssetSource, path: String): IconResult? =
        synchronized(icons) { icons[Key(source, path)] }

    suspend fun icon(source: ThemeAssetSource, path: String): ThemeIconImage? = lock.withLock {
        val key = Key(source, path)
        synchronized(icons) { icons[key] }?.let { return@withLock it.image }
        val image = withContext(Dispatchers.IO) {
            optional {
                val bytes = source.read(path, icon = true)
                currentCoroutineContext().ensureActive()
                if (path.endsWith(".svg", true)) svg(bytes)
                else visibleIcon(raster(bytes, iconSize), false)
            }
        }
        synchronized(icons) {
            if (icons.size >= (if (lowMemory) 48 else 128)) icons.remove(icons.keys.first())
            icons[key] = IconResult(image)
        }
        image
    }

    suspend fun wallpaper(source: ThemeAssetSource, path: String, animate: Boolean): WallpaperImage? =
        withContext(Dispatchers.IO) {
            optional {
                val bytes = source.read(path, icon = false)
                val play = animate && !lowMemory && bytes.size <= 512 * 1024 &&
                    (path.endsWith(".gif", true) || path.endsWith(".webp", true))
                currentCoroutineContext().ensureActive()
                WallpaperImage(raster(bytes, if (lowMemory || play) 512 else 1024), bytes.takeIf { play })
            }
        }

    // Keep the native decoder scoped to the visible playback owner, never to the entire workspace.
    suspend fun playback(image: WallpaperImage): AnimatedImageDrawable? = withContext(Dispatchers.IO) {
        val bytes = image.encodedAnimation ?: return@withContext null
        optional {
            ImageDecoder.decodeDrawable(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
                require(info.isAnimated && info.size.width <= 1024 && info.size.height <= 1024)
                decoder.setTargetSize(image.still.width, image.still.height)
            } as? AnimatedImageDrawable
        }
    }

    private fun raster(bytes: ByteArray, maxSide: Int): Bitmap {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        require(options.outMimeType in setOf("image/png", "image/jpeg", "image/webp", "image/gif"))
        require(options.outWidth in 1..4096 && options.outHeight in 1..4096)
        options.inJustDecodeBounds = false
        options.inSampleSize = 1
        options.inPreferredConfig = Bitmap.Config.ARGB_8888
        options.inPreferredColorSpace = android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB)
        val side = maxOf(options.outWidth, options.outHeight)
        while (side > maxSide * options.inSampleSize) options.inSampleSize *= 2
        return requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)).also {
            require(it.width <= maxSide && it.height <= maxSide && it.allocationByteCount <= maxSide * maxSide * 4)
        }
    }

    // The VS Code Modern Icons set uses viewBox + filled paths. No web renderer, styles, references or XML entities.
    private fun svg(bytes: ByteArray): ThemeIconImage {
        val xml = bytes.decodeToString(throwOnInvalidSequence = true)
        require("<!" !in xml && '&' !in xml)
        val parser = Xml.newPullParser().apply { setInput(xml.reader()) }
        require(parser.nextTag() == XmlPullParser.START_TAG && parser.name == "svg")
        fun attr(name: String) = parser.getAttributeValue(null, name)
        val box = requireNotNull(attr("viewBox")).trim().split(Regex("[,\\s]+")).map { it.toFloat() }
        require(box.size == 4 && box.all { it in -8192f..8192f } && box[2] >= 1 && box[3] >= 1)
        val bitmap = Bitmap.createBitmap(iconSize, iconSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val scale = iconSize / maxOf(box[2], box[3])
        canvas.translate((iconSize - box[2] * scale) / 2, (iconSize - box[3] * scale) / 2)
        canvas.scale(scale, scale)
        canvas.translate(-box[0], -box[1])
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val defaultFill = attr("fill") ?: "currentColor"
        var monochrome = true
        var count = 0
        while (parser.nextTag() == XmlPullParser.START_TAG) {
            require(parser.name == "path" && ++count <= 64 && attr("transform") == null && attr("style") == null)
            val data = requireNotNull(attr("d"))
            require(data.length in 1..32768 && data.all { it in "MmLlHhVvCcSsQqTtZz0123456789.,-+ \n\r\t" })
            val nodes = requireNotNull(PathParser.createNodesFromPathData(data))
            require(nodes.size in 1..2048 && nodes.first().type in "Mm" &&
                nodes.all { node -> node.params.all { it in -16384f..16384f } })
            val path = Path()
            PathParser.nodesToPath(nodes, path)
            if (attr("fill-rule") == "evenodd") path.fillType = Path.FillType.EVEN_ODD
            val fill = attr("fill") ?: defaultFill
            if (fill != "currentColor") monochrome = false
            paint.color = if (fill == "currentColor") Color.WHITE else requireNotNull(ThemeVisualParser.color(fill))
            canvas.drawPath(path, paint)
            require(parser.nextTag() == XmlPullParser.END_TAG)
        }
        require(count != 0 && parser.name == "svg")
        return visibleIcon(bitmap, monochrome)
    }

    // An empty path or fully transparent asset would leave a clickable button with no visible glyph.
    private fun visibleIcon(bitmap: Bitmap, monochrome: Boolean): ThemeIconImage {
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        require((0 until bitmap.width * bitmap.height).any { Color.alpha(pixels[it]) > 0 })
        return ThemeIconImage(bitmap.asImageBitmap(), monochrome)
    }

    private inline fun <T> optional(load: () -> T): T? = try { load() }
    catch (cancelled: CancellationException) { throw cancelled }
    catch (_: Exception) { null }
    catch (_: OutOfMemoryError) { null } // Decorative assets can be dropped under memory pressure.
}
