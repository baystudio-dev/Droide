package com.baystudio.droide.core

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class WorkspaceRegexSearchTest {
    private fun fixture(body: suspend (File, FileRepository) -> Unit) = runBlocking {
        val root = Files.createTempDirectory("droide-regex-search-").toRealPath().toFile()
        try { body(root, FileRepository(root)) } finally { PathSecurity.deleteTreeNoFollow(root) }
    }
    private val regex = TextSearchOptions(regex = true)

    @Test fun oneExpressionFindsSeveralWordsAndReportsCharacterColumns() = fixture { root, files ->
        root.resolve("a.kt").writeText("héllo ✓ fun load(id: Int)\nclass Store\nval other = 1\n")
        assertEquals(listOf(1 to 9, 2 to 1), files.searchPage("fun\\s+\\w+\\(|^class\\b", options = regex).hits.map { it.line to it.column })
        assertEquals("Case is ignored unless requested", 1, files.searchPage("STORE$", options = regex).hits.size)
        assertTrue(files.searchPage("STORE$", options = regex.copy(caseSensitive = true)).hits.isEmpty())
        assertTrue("Literal search keeps its meaning", files.searchPage("fun\\s+").hits.isEmpty())
        assertEquals(listOf(5), files.searchPage("oth?er|other", options = regex.copy(wholeWord = true)).hits.map { it.column })
    }

    @Test fun unsavedTextWinsOverTheFileOnDisk() = fixture { root, files ->
        root.resolve("a.kt").writeText("item1\n")
        val editor = AgentWorkflowDocuments(agentWorkflowSnapshot("a.kt", "none\nitem22\n"))
        assertEquals(listOf("item22"), files.searchPage("item\\d+", options = regex, documents = editor).hits.map { it.excerpt })
    }

    @Test fun anExpressionThatWouldRunForeverStopsAtTheDeadline() = fixture { root, files ->
        root.resolve("a.txt").writeText("a".repeat(60) + "!\n")
        val started = System.nanoTime()
        val page = files.searchPageBounded("(a+)+$", options = regex, limits = WorkspaceSearchLimits(durationNanos = 300_000_000L))
        assertTrue(page.scanLimitReached && WorkspaceSearchStopReason.DEADLINE in page.searchStopReasons)
        assertTrue("Stopped after ${(System.nanoTime() - started) / 1_000_000} ms", System.nanoTime() - started < 3_000_000_000L)
    }

    @Test fun contextShowsEveryNearbyLineOnceAndReadsNoFileAgain() = fixture { root, files ->
        root.resolve("a.txt").writeText((1..20).joinToString("\n") { if (it in setOf(5, 7, 15)) "hit $it" else "line $it" })
        val page = files.searchPage("hit", options = TextSearchOptions(contextLines = 2))
        assertEquals(listOf(3, 4), page.hits[0].before.map { it.number }); assertEquals(listOf(6), page.hits[0].after.map { it.number })
        assertEquals(emptyList<Int>(), page.hits[1].before.map { it.number }); assertEquals(listOf(8, 9), page.hits[1].after.map { it.number })
        assertEquals(listOf("line 13", "line 14"), page.hits[2].before.map { it.text })
        val plain = files.searchPage("hit")
        assertEquals("Context costs no further read", plain.searchStats.sourceOpens, page.searchStats.sourceOpens)
        val limited = files.searchPage("hit", maxResults = 1, options = TextSearchOptions(contextLines = 2))
        assertEquals("The last match still gets its lines", listOf(6, 7), limited.hits.single().after.map { it.number })
        assertTrue(limited.resultLimitReached)
    }

    @Test fun theAgentToolAcceptsBothOptionsAndExplainsMistakes() = fixture { root, _ ->
        root.resolve("a.kt").writeText("before\nfun load()\nafter\n")
        val context = agentWorkflowContext(root)
        suspend fun search(tool: String, query: String, more: JsonObjectBuilder.() -> Unit = {}) =
            AgentTools.execute(tool, buildJsonObject { put("query", query); more() }, context)
        val found = search("grep", "fun|class") { put("regex", true); put("context_lines", 1) }
        assertTrue(found, found.contains("  1- before\na.kt:2: fun load() [column=1]\n  3- after"))
        assertTrue(search("search_files", "fun|class").contains("set regex=true"))
        assertFalse(search("search_files", "missing").contains("regex"))
        val invalid = search("search_files", "load(") { put("regex", true) }
        assertTrue(invalid, invalid.contains("Invalid regular expression") && AgentToolResultSemantics.classify("search_files", invalid).isFailure)
        for (name in listOf("search_files", "grep")) {
            val schema = AgentToolCatalog.definitions.map { it.jsonObject.getValue("function").jsonObject }.single { it["name"] == JsonPrimitive(name) }
            assertTrue(schema.toString().contains("\"regex\"") && schema.toString().contains("\"context_lines\""))
        }
    }

    @Test fun longContextIsPagedWithoutLosingAMatch() = fixture { root, _ ->
        root.resolve("a.txt").writeText((1..400).joinToString("\n") { if (it % 10 == 0) "needle $it" else "x".repeat(300) })
        val context = agentWorkflowContext(root)
        val lines = mutableListOf<Int>()
        var output = AgentTools.execute("search_files", buildJsonObject { put("query", "needle"); put("context_lines", 4) }, context)
        while (true) {
            assertTrue(output.length < 10_000)
            lines += Regex("(?m)^a\\.txt:(\\d+):").findAll(output).map { it.groupValues[1].toInt() }
            val page = searchPageMetadata(output)
            if (!page.getValue("more_output").jsonPrimitive.boolean) break
            output = AgentTools.execute("search_files", buildJsonObject {
                put("query", "needle"); put("context_lines", 4)
                put("result_id", page.getValue("result_id")); put("offset", page.getValue("next_offset"))
            }, context)
        }
        assertEquals((10..400 step 10).toList(), lines)
    }
}
