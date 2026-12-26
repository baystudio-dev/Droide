package com.baystudio.droide.core

import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test

class AcpSessionTitleTest {
    private fun update(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject

    @Test fun onlyATitleFieldOfASessionInfoUpdateChangesTheTitle() {
        assertNull(AcpSessionTitle.parse(update("""{"sessionUpdate":"agent_message_chunk","title":"No"}""")))
        assertNull(AcpSessionTitle.parse(update("""{"sessionUpdate":"session_info_update","_meta":{"archived":true}}""")))
        assertNull(AcpSessionTitle.parse(update("""{"sessionUpdate":"session_info_update","title":42}""")))
        assertNull(AcpSessionTitle.parse(update("""{"sessionUpdate":"session_info_update","title":{"text":"x"}}""")))
        assertEquals(AcpSessionTitle.Change("Fix login"), AcpSessionTitle.parse(update("""{"sessionUpdate":"session_info_update","title":"Fix login"}""")))
        assertEquals(AcpSessionTitle.Change(null), AcpSessionTitle.parse(update("""{"sessionUpdate":"session_info_update","title":null}""")))
        assertEquals(AcpSessionTitle.Change(null), AcpSessionTitle.parse(update("""{"sessionUpdate":"session_info_update","title":"  \n "}""")))
    }

    @Test fun titlesBecomeOneCleanLine() {
        assertEquals("Fix the login redirect", AcpSessionTitle.clean("  Fix the\nlogin\t\tredirect \r\n"))
        assertEquals("Safe title", AcpSessionTitle.clean("Safe\u0000 \u202Etitle\u200B"))
        assertEquals("Keluarga 👨\u200D👩\u200D👧", AcpSessionTitle.clean("Keluarga 👨\u200D👩\u200D👧"))
        assertEquals("Ok", AcpSessionTitle.clean("O\uD800k"))
        assertNull(AcpSessionTitle.clean("\u202E\u200B \n"))
    }

    @Test fun longTitlesAreCutWithoutSplittingACharacter() {
        val exact = "a".repeat(AcpSessionTitle.MAX_CHARS)
        assertEquals(exact, AcpSessionTitle.clean(exact))
        assertEquals(exact, AcpSessionTitle.clean("$exact   \n"))
        val long = AcpSessionTitle.clean("a".repeat(118) + "😀😀😀")
        assertEquals("a".repeat(118) + "…", long)
        val emoji = requireNotNull(AcpSessionTitle.clean("😀".repeat(200)))
        assertTrue(emoji.length <= AcpSessionTitle.MAX_CHARS)
        assertTrue(emoji.endsWith("…"))
        assertFalse(Character.isHighSurrogate(emoji[emoji.length - 2]))
        val huge = requireNotNull(AcpSessionTitle.clean("word ".repeat(1_000_000)))
        assertTrue(huge.length <= AcpSessionTitle.MAX_CHARS && huge.endsWith("…"))
        assertNull(AcpSessionTitle.clean(" ".repeat(1_000_000)))
    }

    @Test fun theLatestTitleIsReplayedOnlyToItsOwnSession() {
        val delivery = AcpSessionTitleDelivery()
        val seen = CopyOnWriteArrayList<String?>()
        delivery.observe("other", update("""{"sessionUpdate":"session_info_update","title":"Other"}"""))
        delivery.observe("mine", update("""{"sessionUpdate":"session_info_update","title":"Loaded title"}"""))
        delivery.observe("mine", update("""{"sessionUpdate":"agent_message_chunk","content":{"type":"text","text":"x"}}"""))
        delivery.install("mine") { seen += it }
        assertEquals(listOf<String?>("Loaded title"), seen.toList())
        delivery.observe("mine", update("""{"sessionUpdate":"session_info_update","title":null}"""))
        delivery.observe("other", update("""{"sessionUpdate":"session_info_update","title":"Ignored"}"""))
        assertEquals(listOf("Loaded title", null), seen.toList())
        val late = CopyOnWriteArrayList<String?>()
        delivery.install("fresh") { late += it }
        assertTrue(late.isEmpty())
    }
}
