package com.baystudio.droide.core

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import java.io.File
import java.nio.file.Files
import java.util.Base64
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BrowserScreenshotPreviewTest {
    private val root = Files.createTempDirectory("browser-preview-").toFile()

    @After fun tearDown() {
        PathSecurity.deleteTreeNoFollow(ChatMediaStoragePaths.directory(root))
        PathSecurity.deleteTreeNoFollow(root)
    }

    private fun png(name: String, draw: (Canvas, Bitmap) -> Unit): File {
        val bitmap = Bitmap.createBitmap(1280, 800, Bitmap.Config.ARGB_8888)
        draw(Canvas(bitmap), bitmap)
        return root.resolve(name).also { file -> file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } }
            .also { bitmap.recycle() }
    }

    private fun busyPage(canvas: Canvas) {
        canvas.drawColor(Color.WHITE)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 15f }
        val random = Random(11)
        for (row in 0 until 44) {
            paint.color = Color.rgb(random.nextInt(200), random.nextInt(200), random.nextInt(200))
            canvas.drawRect(8f, row * 18f + 4, 8f + random.nextInt(60, 180), row * 18f + 16, paint)
            paint.color = Color.DKGRAY
            canvas.drawText("Row $row · upload settings, visibility, title and description text ${"x".repeat(row % 40)}", 200f, row * 18f + 16, paint)
        }
    }

    @Test fun capturesShrinkUntilTheyFitOneMcpResponse() {
        val plain = BrowserScreenshotPreview.encode(png("plain.png") { canvas, _ -> canvas.drawColor(Color.MAGENTA) })
        assertEquals("A simple page keeps its full size", 1280, plain.width)
        assertEquals(800, plain.height)
        assertEquals(80, plain.quality)

        val busy = BrowserScreenshotPreview.encode(png("busy.png") { canvas, _ -> busyPage(canvas) })
        assertTrue(busy.bytes.size <= BrowserScreenshotPreview.MAX_BYTES)
        val decoded = requireNotNull(BitmapFactory.decodeByteArray(busy.bytes, 0, busy.bytes.size))
        assertEquals(busy.width, decoded.width)
        assertEquals(busy.height, decoded.height)
        assertEquals(1.6, busy.width.toDouble() / busy.height, 0.01)
        assertEquals(0xFF, busy.bytes[0].toInt() and 0xFF)
        assertEquals(0xD8, busy.bytes[1].toInt() and 0xFF)

        val noise = png("noise.png") { _, bitmap ->
            val random = Random(3)
            bitmap.setPixels(IntArray(1280 * 800) { random.nextInt() or (0xFF shl 24) }, 0, 1280, 0, 0, 1280, 800)
        }
        // Incompressible input either fits or fails; it is never cut short.
        runCatching { BrowserScreenshotPreview.encode(noise) }.onSuccess {
            assertTrue(it.bytes.size <= BrowserScreenshotPreview.MAX_BYTES)
        }.onFailure { assertTrue(it is IllegalStateException) }
        assertTrue(runCatching { BrowserScreenshotPreview.encode(noise, maxBytes = 200) }.exceptionOrNull() is IllegalStateException)
    }

    @Test fun acpScreenshotBecomesAnImageAndReleasesItsCopy() = runBlocking {
        val owner = "acp-browser-fixture"
        val file = png("capture.png") { canvas, _ -> busyPage(canvas) }
        val store = ChatMediaStore(root)
        val media = file.inputStream().use { store.import(owner, "browser-screenshot.png", "image/png", it) }
        val text = buildJsonObject {
            put("success", true); put("kind", "browser_screenshot"); put("path", media.path); put("url", "https://example.test/")
            put("note", "Use view_image on this path")
        }.toString()
        val result = AcpBrowserScreenshot.result(root, owner, text, media)
        val image = requireNotNull(result.image)
        assertEquals("image/jpeg", image.mimeType)
        val bytes = Base64.getDecoder().decode(image.base64)
        assertTrue(bytes.size <= BrowserScreenshotPreview.MAX_BYTES)
        val payload = Json.parseToJsonElement(result.text).jsonObject
        assertFalse("A Droide-internal path is useless to the CLI", result.text.contains(media.path))
        assertEquals(JsonPrimitive(true), payload.getValue("image").jsonObject["attached"])
        assertEquals(JsonPrimitive(bytes.size), payload.getValue("image").jsonObject["bytes"])
        assertEquals(JsonPrimitive("https://example.test/"), payload["url"])
        assertTrue(store.ownerRefs(owner).isEmpty())

        val missing = AcpBrowserScreenshot.result(root, owner, text, media)
        assertNull(missing.image)
        assertTrue(missing.text.startsWith("ERROR:"))
        assertTrue(missing.text.contains("could not be attached"))
        assertFalse(missing.text.contains(media.path))
    }

    @Test fun mcpResultsCarryImagesAndOmitOversizedOnes() {
        ApplicationWorkAdmission.initialize(RuntimeEnvironment.getApplication())
        ApplicationWorkAdmission.reopenFromUser()
        var size = 1_000
        val binding = ExternalIdeToolRegistry.bind("image-result-fixture", root, object : ExternalIdeToolRegistry.Provider {
            override val definitions = JsonArray(emptyList())
            override suspend fun call(name: String, arguments: JsonObject) = "text only"
            override suspend fun callResult(name: String, arguments: JsonObject) =
                ExternalIdeToolResult("{\"kind\":\"fixture\"}", ExternalIdeImage("image/jpeg", "A".repeat(size)))
        })
        try {
            fun call() = Json.parseToJsonElement(runBlocking {
                ExternalIdeProtocol.rpc(binding.workspaceId, binding.token,
                    """{"jsonrpc":"2.0","id":7,"method":"tools/call","params":{"name":"fixture","arguments":{}}}""")
            }).jsonObject.getValue("result").jsonObject
            val content = call().getValue("content").jsonArray.map { it.jsonObject }
            assertEquals(listOf("text", "image"), content.map { it.getValue("type").jsonPrimitive.content })
            assertEquals("image/jpeg", content[1].getValue("mimeType").jsonPrimitive.content)
            assertEquals(1_000, content[1].getValue("data").jsonPrimitive.content.length)
            size = 70_000
            val oversized = call()
            assertEquals(JsonPrimitive(true), oversized["isError"])
            val only = oversized.getValue("content").jsonArray.single().jsonObject
            assertTrue(only.getValue("text").jsonPrimitive.content.contains("exceeded the MCP response limit"))
            assertEquals("Text-only CLI calls are unchanged", "text only", runBlocking {
                ExternalIdeToolRegistry.call(binding.workspaceId, binding.token, "fixture", JsonObject(emptyMap()))
            })
        } finally { ExternalIdeToolRegistry.unbind(binding) }
    }
}
