package com.baystudio.droide.core

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class ToolCallArgumentsTest {
    private fun streamed(raw: String, size: Int): String {
        val out = StringBuilder()
        ToolCallArguments { out.append(it) }.run { raw.chunked(size).forEach(::append); finish() }
        return out.toString()
    }

    @Test fun validDocumentsStayByteForByteAtEveryFragmentSize() {
        val valid = listOf("{}", "{ }", " {\"a\":1}", "{\"path\":\"a\\\\\",\"content\":\"x\\n\\\"}{\"}", "{\"a\":{}, \"b\":[{}]}", "{\"e\":\"\uD83D\uDE00\"}")
        for (raw in valid) {
            assertEquals(raw, ToolCallArguments.complete(raw))
            for (size in 1..7) assertEquals(raw.trim(), streamed(raw, size).trim())
        }
    }

    @Test fun onlyUnambiguousDamageIsRepaired() {
        val expected = Json.parseToJsonElement("{\"content\":\"one\\ntwo\\tend\\\\\"}")
        for (size in 1..9) {
            for (raw in listOf("", "  ", "null", "{}")) assertEquals("{}", streamed(raw, size))
            assertEquals("{\"path\":\"a\"}", streamed("{}{\"path\":\"a\"}", size))
            assertEquals(expected, Json.parseToJsonElement(streamed("{\n\"content\":\"one\ntwo\tend\\\\\"\n}", size)))
        }
    }

    @Test fun otherDamageIsExplainedInsideAValidObjectAndCannotLookLikeRealArguments() {
        for (raw in listOf("{broken", "[]", "17", "{\"a\":1,}", "{\"a\":\"it\\'s\"}", "```json\n{}\n```", "{\"a\":1} extra", "{\"a\":\"\\\n\"}")) {
            val wrapped = Json.parseToJsonElement(ToolCallArguments.complete(raw)).jsonObject
            assertNotNull(raw, ToolCallArguments.invalidReason(wrapped))
        }
        val cut = ToolCallArguments.invalidReason(Json.parseToJsonElement(ToolCallArguments.complete("{\"content\":\"" + "x".repeat(9000))).jsonObject)!!
        assertTrue(cut, cut.startsWith("JSON ended after 9012 characters") && cut.length < 300)
        assertNull(ToolCallArguments.invalidReason(Json.parseToJsonElement("{\"INVALID_JSON\":\"x\",\"path\":\"a\"}").jsonObject))
        for (tail in listOf("\uD83D", "\uDE00")) assertNotNull(ToolCallArguments.complete("{\"a\":\"" + tail).encodeToByteArray(throwOnInvalidSequence = true))
    }

    @Test fun plannerRefusesTheReportedCallWithItsReasonAndKeepsTheSibling() {
        val prepared = AgentToolTurnPlanner.prepare(buildJsonArray {
            for ((id, raw) in listOf("bad" to "{\"path\":", "good" to "{\"path\":\"a\"}")) add(buildJsonObject {
                put("id", id); put("function", buildJsonObject { put("name", "read_file"); put("arguments", ToolCallArguments.complete(raw)) })
            })
        }, Json, 1, 128_000, "", 0)
        assertTrue(prepared[0].argumentError.orEmpty(), prepared[0].argumentError.orEmpty().contains("INVALID_TOOL_ARGUMENTS") &&
            prepared[0].argumentError.orEmpty().contains("before the object was complete"))
        assertNull(prepared[1].argumentError)
    }

    @Test fun responsesAndLegacyChatRoutesReplayTheSameReadableArguments() {
        fun arguments(message: JsonObject) = message.getValue("tool_calls").jsonArray.map { it.jsonObject.getValue("function").jsonObject.getValue("arguments").jsonPrimitive.content }
        fun message(body: String) = Json.parseToJsonElement(body).jsonObject.getValue("choices").jsonArray.single().jsonObject.getValue("message").jsonObject
        val calls = listOf("a" to "{\"path\":\"cut", "b" to "", "c" to "{\"path\":\"x\"}")
        val responses = message(OpenAiResponsesAdapter.normalizeBuffered(buildJsonObject {
            put("id", "r"); put("status", "completed"); put("output", buildJsonArray { calls.forEach { (id, raw) -> add(buildJsonObject {
                put("type", "function_call"); put("id", "f$id"); put("call_id", id); put("name", "read_file"); put("arguments", raw)
            }) } })
        }.toString(), Json))
        assertNotNull(OpenAiResponsesAdapter.validatedNativeContent(responses, Json))
        val chat = message(OpenAiChatStreamAccumulator(Json).run {
            calls.forEachIndexed { index, (id, raw) -> accept(buildJsonObject { put("choices", buildJsonArray { add(buildJsonObject { put("delta", buildJsonObject {
                put("tool_calls", buildJsonArray { add(buildJsonObject { put("index", index); put("id", id); put("function", buildJsonObject { put("name", "read_file"); put("arguments", raw) }) }) })
            }) }) }) }.toString()) }
            accept("""{"choices":[{"delta":{},"finish_reason":"tool_calls"}]}"""); completedResponse()
        })
        for (sent in listOf(arguments(responses), arguments(chat))) {
            assertNotNull(ToolCallArguments.invalidReason(Json.parseToJsonElement(sent[0]).jsonObject))
            assertEquals(listOf("{}", "{\"path\":\"x\"}"), sent.drop(1))
        }
    }
}
