package com.baystudio.droide.core

import kotlinx.serialization.json.*
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Presentation metadata only. A result link never authorizes a fetch or proves that a page was read. */
internal object AgentWebSources {
    private const val MAX_LINKS = 60 // Three native searches with up to twenty hits each.
    private const val MAX_URL_CHARS = 8_192
    private const val MAX_RETAINED_CHARS = 24_000
    private const val MAX_TEXT = 32_000
    private val searchNames = setOf("websearch", "web_search", "google_web_search", "brave_web_search",
        "web_search_exa", "tavily_search", "search_web")
    private val searchTitles = setOf("web search", "search the web", "searching the web", "searching the web for",
        "exa web search", "parallel web search", "google search", "googlesearch")
    private val localKinds = setOf("execute", "read", "edit", "delete", "move", "think", "switch_mode",
        "run_command", "read_file", "edit_file", "delete_file", "move_file")
    private val urlLine = Regex("""^(?:[-*]\s+|\d+[.)]\s+)?(URL:\s*)?(https?://\S+)$""", RegexOption.IGNORE_CASE)
    // Claude emits "Title (url)", Markdown emits "[title](url)".
    private val linkStart = Regex("""(?:\]|\s)\((?=https?://)""", RegexOption.IGNORE_CASE)

    private fun JsonObject.string(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun json(value: String): JsonElement? = if (value.length <= MAX_TEXT && value.trimStart().firstOrNull() in listOf('{', '['))
        runCatching { Json.parseToJsonElement(value) }.getOrNull() else null

    fun native(tool: String, args: JsonObject?) = tool == "websearch" || tool == "web" && args?.string("operation") == "search"

    private fun toolSuffix(value: String) = value.lowercase().substringAfterLast("__").replace('-', '_')

    fun sparseWebOperation(name: String?, input: String?): Boolean? {
        if (input == null || name == null || toolSuffix(name) !in setOf("web", "droide_web")) return null
        return (json(input) as? JsonObject)?.string("operation")?.let { it == "search" }
    }

    /** ACP kinds describe broad categories. File search, generic fetch, and commands may also contain URLs. */
    fun acpIdentity(name: String?, kind: String?, title: String?, input: JsonObject?): Boolean? {
        if (kind in localKinds) return false
        val action = (input?.get("action") as? JsonObject)?.string("type")
        if (action in setOf("open_page", "find_in_page")) return false
        val tool = name?.let(::toolSuffix)
        if (tool == "web" || tool == "droide_web") return input?.string("operation")?.let { it == "search" }
        if (tool != null) return tool in searchNames
        val label = title?.substringBefore(':')?.substringBefore(" \"")?.trim()?.lowercase().orEmpty()
        if (toolSuffix(label) in searchNames || label in searchTitles) return true
        if ((label == "web" || label == "droide_web") && input?.string("operation") == "search") return true
        if ((kind == null || kind == "fetch" || kind == "search") && action == "search") return true
        if (kind == "fetch" && title?.startsWith("Search \"", ignoreCase = true) == true && input?.string("query") != null) return true
        return null
    }

    /** Pure structural checks; DNS and icon loading never run in a transcript reducer. */
    fun sourceUrl(value: String): HttpUrl? {
        if (value.length !in 8..MAX_URL_CHARS || !value.startsWith("http", true) ||
            value.any { it.isWhitespace() || it.isISOControl() || it == '\\' } ||
            !(value.startsWith("https://", true) || value.startsWith("http://", true))) return null
        val authority = runCatching { java.net.URI(value).rawAuthority }.getOrNull()
        if (authority.isNullOrEmpty() || '@' in authority) return null
        val url = value.toHttpUrlOrNull() ?: return null
        if (url.username.isNotEmpty() || url.password.isNotEmpty()) return null
        return runCatching {
            NetworkSecurity.validatePublicHttpsUrl(url.newBuilder().scheme("https").fragment(null).build().toString())
            url.takeIf { it.toString().length <= MAX_URL_CHARS }
        }.getOrNull()
    }

    private class Links {
        private val urls = linkedSetOf<HttpUrl>()
        private var size = 0
        private var inspected = 0
        val full get() = urls.size >= MAX_LINKS || size >= MAX_RETAINED_CHARS || inspected >= 320
        fun add(raw: String?) {
            if (raw == null || full || ++inspected > 320 || raw.length > MAX_RETAINED_CHARS - size) return
            val url = sourceUrl(raw) ?: return
            val length = url.toString().length
            if (length <= MAX_RETAINED_CHARS - size && urls.add(url)) size += length
        }
        fun result() = urls.map(HttpUrl::toString)
        fun pages() = urls.toList()

        fun records(array: JsonArray?) {
            if (array == null) return
            for (entry in array.take(MAX_LINKS)) {
                if (full) break
                when (entry) {
                    is JsonPrimitive -> if (entry.isString) add(entry.content)
                    is JsonObject -> {
                        add(entry.string("url") ?: entry.string("uri") ?: entry.string("link")
                            ?: (entry["web"] as? JsonObject)?.string("uri"))
                        // Claude WebSearchOutput groups hits in a result's content array.
                        (entry["content"] as? JsonArray)?.take(MAX_LINKS)?.forEach { hit -> add((hit as? JsonObject)?.string("url")) }
                    }
                    else -> Unit
                }
            }
        }

        fun structured(value: JsonElement?) {
            when (value) {
                is JsonArray -> records(value)
                is JsonObject -> {
                    if (value.string("kind") == "search_batch") {
                        (value["searches"] as? JsonArray)?.take(3)?.forEach { records((it as? JsonObject)?.get("results") as? JsonArray) }
                    } else {
                        for (key in listOf("results", "sources", "links", "citations", "groundingChunks")) records(value[key] as? JsonArray)
                    }
                }
                else -> Unit
            }
        }

        fun text(output: String) {
            val preview = if (output.length <= MAX_TEXT) output else output.take(MAX_TEXT).substringBeforeLast('\n', "")
            val text = AgentToolResultSemantics.stripAnnotation(preview).trim()
            val parsed = json(text)
            if (parsed != null) {
                structured(parsed)
                val wrapped = (parsed as? JsonObject)?.string("output") ?: return
                val inner = json(wrapped)
                if (inner != null) structured(inner) else if (!wrapped.trimStart().startsWith('{')) lines(wrapped)
            } else if (!text.startsWith('{') && !text.startsWith("[{")) lines(text)
        }

        private fun lines(text: String) {
            // Exa's URL fields and Claude's Links array identify hits even when the snippets quote other pages.
            var hasSourceFields = false
            for (line in text.lineSequence().take(800)) {
                if (full) break
                val row = line.trim()
                if (row.startsWith("Links: [")) {
                    hasSourceFields = true
                    structured(json(row.substringAfter("Links: ")))
                } else {
                    val field = urlLine.matchEntire(row)
                    if (field?.groups?.get(1) != null) {
                        hasSourceFields = true
                        add(field.groupValues[2])
                    }
                }
            }
            if (hasSourceFields) return
            for (line in text.lineSequence().take(800)) {
                if (full) break
                val row = line.trim()
                val bare = urlLine.matchEntire(row)?.groupValues?.get(2)
                if (bare != null) add(bare) else linkedUrls(row)
            }
        }

        private fun linkedUrls(row: String) {
            var offset = 0
            while (!full && offset < row.length) {
                val start = (linkStart.find(row, offset) ?: break).range.last + 1
                var end = start
                var depth = 0
                while (end < row.length && !row[end].isWhitespace() && row[end] != '<' && row[end] != '>') {
                    when (row[end]) {
                        '(' -> depth++
                        ')' -> if (depth == 0) break else depth--
                    }
                    end++
                }
                if (row.getOrNull(end) == ')') add(row.substring(start, end))
                offset = end + 1
            }
        }
    }

    fun resultUrls(result: JsonObject) = Links().apply {
        if (result.string("kind") == "search_batch") structured(result) else records(result["results"] as? JsonArray)
    }.result()

    fun nativeOutput(output: String) = (json(AgentToolResultSemantics.stripAnnotation(output)) as? JsonObject)
        ?.let(::resultUrls).orEmpty()

    fun displayPages(sources: List<String>) = Links().apply {
        for (url in sources) {
            if (full) break
            add(url)
        }
    }.pages()

    /** These fields can arrive on an identity-less patch. Only a known web-search call consumes them. */
    fun acpUrls(raw: JsonElement?, content: JsonArray?, displayed: String, failed: Boolean): List<String> = Links().apply {
        structured(raw)
        val obj = raw as? JsonObject
        if (obj != null) {
            structured(obj["structuredContent"])
            structured(obj["action"])
            structured(obj["metadata"])
        }
        // A CLI may send only a status sentence for display but put its actual results in rawOutput.
        val rawText = (raw as? JsonPrimitive)?.takeIf { it.isString }?.content ?: obj?.string("output")
        if (!failed && rawText != null && rawText != displayed) text(rawText)
        content?.take(64)?.forEach { block ->
            val item = (block as? JsonObject)?.get("content") as? JsonObject
            if (item?.string("type") == "resource_link") add(item.string("uri"))
        }
    }.result()

    fun textUrls(output: String) = Links().apply { text(output) }.result()

    /** Preserve source order across partial updates without duplicating page URLs or truncating a link. */
    fun merge(existing: List<String>, fresh: List<String>): List<String> {
        if (fresh.isEmpty()) return existing
        val links = existing.toCollection(linkedSetOf())
        var chars = existing.sumOf(String::length)
        for (url in fresh) {
            if (links.size >= MAX_LINKS) break
            if (url.length <= MAX_RETAINED_CHARS - chars && links.add(url)) chars += url.length
        }
        return if (links.size == existing.size) existing else links.toList()
    }

    /** Older saved conversations have only the tool's input and output. */
    fun fromHistory(part: AgentStreamPart): List<String>? {
        val tool = part.toolName
        val search = when {
            tool == "websearch" -> true
            tool == "web" -> native(tool, json(part.input) as? JsonObject)
            part.id.startsWith("external:") && tool in setOf("fetch", "other", "tool") ->
                acpIdentity(part.acpToolName, tool, part.title, json(part.input) as? JsonObject) == true
            else -> false
        }
        if (!search) return null
        return if (part.state == AgentStreamPartState.ERROR) nativeOutput(part.output) else textUrls(part.output)
    }

    fun query(input: String): String? {
        val args = json(input) as? JsonObject ?: return null
        return args.string("query")?.takeIf { it.isNotBlank() }?.take(500)
            ?: (args["queries"] as? JsonArray)?.take(3)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.take(300) }
                ?.joinToString(" · ")?.takeIf { it.isNotBlank() }
    }

    fun resultDetail(part: AgentStreamPart): String {
        val output = AgentToolResultSemantics.stripAnnotation(part.output).trim()
        if (output.startsWith('{')) return (json(output) as? JsonObject)?.string("error")?.take(300) ?: part.detail
        return output.take(300).ifEmpty { part.detail }
    }
}
