package com.baystudio.droide.core

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * A JPEG copy of a browser capture small enough for one MCP response. Base64 grows the image by a third, and
 * the stdio bridge carries at most 64,000 bytes per JSON-RPC frame, so the image itself stays under 42,000 bytes.
 */
internal object BrowserScreenshotPreview {
    const val MAX_BYTES = 42_000
    const val MAX_EDGE = 1280
    private val EDGES = listOf(MAX_EDGE, 1024, 880, 760, 640, 540, 460, 380, 320)
    private val QUALITIES = listOf(80, 66, 54, 42)

    class Encoded(val bytes: ByteArray, val width: Int, val height: Int, val quality: Int)

    fun encode(file: File, maxBytes: Int = MAX_BYTES): Encoded {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        require(bounds.outWidth > 0 && bounds.outHeight > 0) { "Screenshot could not be read" }
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= EDGES.first()) sample *= 2
        val source = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: throw IllegalArgumentException("Screenshot could not be read")
        try {
            val longest = max(source.width, source.height)
            val sizes = EDGES.map { edge ->
                val scale = min(1f, edge.toFloat() / longest)
                max(1, (source.width * scale).roundToInt()) to max(1, (source.height * scale).roundToInt())
            }.distinct()
            for ((width, height) in sizes) {
                val scaled = if (width == source.width && height == source.height) source
                    else Bitmap.createScaledBitmap(source, width, height, true)
                try {
                    for (quality in QUALITIES) {
                        val output = ByteArrayOutputStream()
                        check(scaled.compress(Bitmap.CompressFormat.JPEG, quality, output)) { "Screenshot could not be encoded" }
                        if (output.size() <= maxBytes) return Encoded(output.toByteArray(), width, height, quality)
                    }
                } finally { if (scaled !== source) scaled.recycle() }
            }
        } finally { source.recycle() }
        throw IllegalStateException("Screenshot preview exceeds the MCP response limit")
    }
}
