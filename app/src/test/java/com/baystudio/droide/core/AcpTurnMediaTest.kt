package com.baystudio.droide.core

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

/** Which images of a CLI reply reach the chat, and how much image data may wait in memory. */
class AcpTurnMediaTest {
    private val media = AcpTurnMedia()

    private fun image(data: String) = buildJsonObject { put("type", "image"); put("mimeType", "image/png"); put("data", data) }
    private fun update(id: String, kind: String?, vararg blocks: JsonObject) = buildJsonObject {
        put("toolCallId", id); kind?.let { put("kind", it) }
        put("content", buildJsonArray { blocks.forEach { add(buildJsonObject { put("type", "content"); put("content", it) }) } })
    }

    @Test fun aProducedImageIsShownOnceAlthoughEveryUpdateRepeatsIt() {
        val shot = image("AAAA")
        assertEquals(listOf(shot), media.fromTool(update("shot", "execute", shot)))
        assertTrue(media.fromTool(update("shot", null, shot)).isEmpty())
        assertNull("The message repeats the tool's image", media.fromMessage(shot))
        assertEquals(listOf(image("BBBB")), media.fromTool(update("shot", null, shot, image("BBBB"))))
        val link = buildJsonObject { put("type", "resource_link"); put("uri", "file:///a.zip") }
        assertEquals(link, media.fromMessage(link))
    }

    @Test fun imagesThatAToolOnlyReadStayOutOfTheChat() {
        assertTrue(media.fromTool(update("look", "read")).isEmpty())
        assertTrue("Later updates omit the kind", media.fromTool(update("look", null, image("AAAA"))).isEmpty())
        assertEquals(1, media.fromTool(update("draw", "other", image("AAAA"))).size)
    }

    @Test fun malformedUpdatesAreIgnored() {
        assertTrue(media.fromTool(JsonObject(emptyMap())).isEmpty())
        assertTrue(media.fromTool(buildJsonObject { put("toolCallId", "x"); put("content", "text") }).isEmpty())
        assertTrue(media.fromTool(buildJsonObject { put("toolCallId", 5); put("content", buildJsonArray { add(1) }) }).isEmpty())
        assertTrue(media.fromTool(update("x", "other", buildJsonObject { put("type", "text"); put("text", "hi") })).isEmpty())
    }

    @Test fun toolImagesLeaveRoomForTheFilesThatTheAgentSends() {
        val shown = (1..30).sumOf { media.fromTool(update("t$it", "other", image("data$it"))).onEach { block -> assertTrue(media.admit(block)) }.size }
        assertEquals(AcpTurnMedia.MAX_TOOL_IMAGES, shown)
        repeat(AcpTurnMedia.MAX_ITEMS - shown) { assertTrue(media.reserve()) }
        assertFalse(media.reserve())
        assertFalse(media.admit(image("late")))
        media.giveBack()
        assertTrue("A failed send does not use up the reply", media.reserve())
    }

    @Test fun waitingImageDataIsBoundedAndFreedAfterImport() {
        assertFalse(media.admit(image("A".repeat((VisionSupport.MAX_IMAGE_BYTES / 3 * 4 + 8).toInt()))))
        val big = image("A".repeat((VisionSupport.MAX_IMAGE_BYTES / 3 * 4 - 8).toInt()))
        assertTrue(media.admit(big)); assertTrue(media.admit(big))
        assertFalse("Eight MiB are already waiting", media.admit(big))
        media.done(big, shown = true)
        assertTrue(media.admit(big))
        assertTrue(media.firstNotice()); assertFalse(media.firstNotice())
    }
}
