package com.baystudio.droide.core

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class AgentWebSourcesTest {
    private fun apply(frame: String, base: AgentStreamPart = AgentStreamPart("external:tool:abc", 0,
        AgentStreamPartKind.TOOL, AgentStreamPartState.PENDING)): AgentStreamPart {
        val obj = Json.parseToJsonElement(frame).jsonObject
        return requireNotNull(ExternalAgentToolUpdate.fromAcp(obj)).applyTo(base)
    }

    @Test fun openCodeStreamsTextAndRetitlesTheSameSearch() {
        val pending = apply("""{"toolCallId":"abc","kind":"other","title":"websearch","rawInput":{"query":"android"}}""")
        val first = apply("""{"toolCallId":"abc","status":"in_progress","content":[{"type":"content","content":{"type":"text","text":"Title: Article\nURL: https://site.org/a"}}]}""", pending)
        val complete = apply("""{"toolCallId":"abc","status":"completed","title":"Exa Web Search: android","content":[{"type":"content","content":{"type":"text","text":"URL: https://site.org/a\nText: A snippet with [another page](https://not-a-hit.org/)\nTitle: Other\nURL: https://site.org/wiki/A_(B)"}}]}""", first)
        assertEquals(emptyList<String>(), pending.webSearchSources)
        assertEquals(listOf("https://site.org/a"), first.webSearchSources)
        assertEquals(listOf("https://site.org/a", "https://site.org/wiki/A_(B)"), complete.webSearchSources)
        val restored = Json.decodeFromString<AgentStreamPart>(Json.encodeToString(AgentStreamPart.serializer(), complete))
        assertEquals(complete, restored)
        val statusOnly = apply("""{"toolCallId":"abc","status":"completed","rawOutput":null}""", restored)
        assertEquals(complete.output, statusOnly.output)
        assertEquals(complete.webSearchSources, statusOnly.webSearchSources)
    }

    @Test fun structuredResultsAndResourceLinksSurviveAnUnrelatedDisplaySummary() {
        val web = apply("""{"toolCallId":"abc","kind":"fetch","name":"WebSearch","title":"Find docs","rawInput":{"query":"docs"}}""")
        val done = apply("""{"toolCallId":"abc","content":[{"type":"content","content":{"type":"resource_link","uri":"https://site.org/r?q=A%2BB#s"}},{"type":"content","content":{"type":"text","text":"Done"}}],"rawOutput":{"results":[{"content":[{"url":"https://site.org/a"}]}],"sources":[{"web":{"uri":"https://site.org/b"}}],"browser_fallbacks":["https://wrong.org/"]}}""", web)
        assertEquals(listOf("https://site.org/a","https://site.org/b","https://site.org/r?q=A%2BB#s"), done.webSearchSources)
        assertEquals("Done", done.output)
    }

    @Test fun realAdapterShapesCanReportOnlyAQueryOrCorrectTheAction() {
        val web = apply("""{"toolCallId":"abc","kind":"fetch","title":"Searching the Web"}""")
        val search = apply("""{"toolCallId":"abc","status":"in_progress","title":"Searching for: samples","rawInput":{"action":{"type":"search"},"query":"samples https://input.org/"}}""", web)
        assertEquals(emptyList<String>(), search.webSearchSources)
        val page = apply("""{"toolCallId":"abc","title":"Opening: https://site.org/page","rawInput":{"action":{"type":"open_page","url":"https://site.org/page"}}}""", web)
        assertNull(page.webSearchSources)
        val claude = apply("""{"toolCallId":"abc","kind":"fetch","title":"Search \"sample\"","rawInput":{"query":"sample"}}""")
        assertNotNull(claude.webSearchSources)
        assertEquals(listOf("https://s.org/ok"), apply("""{"toolCallId":"abc","rawOutput":{"output":"Example (https://s.org/ok)"}}""", claude).webSearchSources)
    }

    @Test fun terminalFileSearchAndGenericFetchKeepTheirOwnCards() {
        for ((kind, title) in listOf("execute" to "websearch", "search" to "grep", "read" to "web_search", "fetch" to "Open URL")) {
            val tool = apply("""{"toolCallId":"abc","kind":"$kind","title":"$title","rawOutput":{"results":[{"url":"https://site.org/"}]}}""")
            assertNull(tool.webSearchSources)
            assertNull(AgentWebSources.fromHistory(tool))
        }
        for (initial in listOf("""{"toolCallId":"abc","kind":"execute","title":"Shell"}""",
                """{"toolCallId":"abc","kind":"fetch","name":"WebFetch","title":"Fetch"}""")) {
            val relabeled = apply("""{"toolCallId":"abc","title":"WebSearch","rawOutput":"https://site.org/"}""", apply(initial))
            assertNull(relabeled.webSearchSources)
            assertNull(AgentWebSources.fromHistory(relabeled))
        }
        val wrapper = apply("""{"toolCallId":"abc","name":"mcp__droide__web","kind":"other","title":"Droide","rawInput":{"operation":"search"}}""")
        assertNotNull(wrapper.webSearchSources)
        val open = apply("""{"toolCallId":"abc","rawInput":{"operation":"open","url":"https://site.org/"}}""", wrapper)
        assertNull(open.webSearchSources)
    }

    @Test fun nativeLegacyBatchesExcludeSnippetsFallbacksAndFailedEntries() {
        val output = """{"kind":"search_batch","searches":[{"results":[{"url":"https://real.org/1","snippet":"See [bad](https://wrong.org/)"}]},{"error":"blocked","browser_fallbacks":["https://wrong.org/search"]},{"results":[{"url":"https://real.org/1"},{"url":"https://real.org/2"}]}]}"""
        val part = AgentStreamPart("old", 0, AgentStreamPartKind.TOOL, AgentStreamPartState.COMPLETED,
            toolName = "web", input = """{"operation":"search","queries":["first","second"]}""", output = output)
        assertEquals(listOf("https://real.org/1", "https://real.org/2"), AgentWebSources.fromHistory(part))
        assertEquals("first · second", AgentWebSources.query(part.input))
        assertNull(AgentWebSources.fromHistory(part.copy(input = """{"operation":"open"}""")))
        assertTrue(AgentWebSources.textUrls("""{"kind":"search","snippet":"A [quote](https://not-a-hit.org/)""").isEmpty())
    }

    @Test fun displayedLinksAreHttpPagesAndRetainedWholeWithinBudgets() {
        val urls = AgentWebSources.textUrls("[A](https://site.org/wiki/A_(B_(C)))[B](https://site.org/b?x=1%2F2#here)")
        assertEquals(listOf("https://site.org/wiki/A_(B_(C))","https://site.org/b?x=1%2F2#here"), urls)
        for (bad in listOf("javascript:confirm(1)", "file:///sdcard/a", "https://u:p@site.org/", "https://@site.org",
                "https:///missing", "https://127.0.0.1/test", "https://localhost/index", "https://site.org/a\nb", "https://site.org/\\@bad.test/")) {
            assertNull(bad, AgentWebSources.sourceUrl(bad))
        }
        val huge = (1..100).joinToString("\n") { "URL: https://pages.org/$it" }
        assertEquals(60, AgentWebSources.textUrls(huge).size)
        val long = buildJsonObject { put("results", buildJsonArray {
            repeat(20) { add(buildJsonObject { put("url", "https://a.org/$it/" + "x".repeat(1_800)) }) }
        }) }
        val retained = AgentWebSources.resultUrls(long)
        assertTrue(retained.sumOf { it.length } <= 24_000)
        assertTrue(retained.all { it.endsWith("x".repeat(1_800)) })
    }

    @Test fun errorHelpLinksAreNeverSourcesAndEarlierHitsSurviveFailure() {
        val error = "See [account settings](https://provider.org/account)"
        assertTrue(AgentWebSources.nativeOutput(error).isEmpty())
        val started = apply("""{"toolCallId":"abc","name":"WebSearch","rawOutput":{"results":[{"url":"https://docs.org/source"}]}}""")
        val failed = apply("""{"toolCallId":"abc","status":"failed","rawOutput":"$error"}""", started)
        assertEquals(AgentStreamPartState.ERROR, failed.state)
        assertEquals(listOf("https://docs.org/source"), failed.webSearchSources)
    }
}
