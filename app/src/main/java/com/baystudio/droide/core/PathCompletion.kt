package com.baystudio.droide.core

/** The literal kind that owns a path value. Each kind has its own value boundaries and escaping. */
enum class PathCompletionSyntax { HTML_ATTRIBUTE, CSS_URL, CSS_IMPORT, MODULE, MARKDOWN_LINK }

/** How a module specifier names a script file: as listed, without script extensions, or with emitted `.js`. */
enum class ModuleSpecifierEnding { KEEP, MINIMAL, JS }

/**
 * A path value at the caret. [valueBeforeCursor] runs from the value start to the caret.
 * Accepting a suggestion replaces the fragment after the last `/` and [valueAfterCursor].
 */
data class PathCompletionContext(
    val syntax: PathCompletionSyntax,
    val valueBeforeCursor: String,
    val valueAfterCursor: String,
    val quote: Char?,
    val preferredExtensions: Set<String> = emptySet(),
    val moduleEnding: ModuleSpecifierEnding = ModuleSpecifierEnding.KEEP,
    val scssPartials: Boolean = false,
) {
    val directoryPart: String get() = valueBeforeCursor.substring(0, valueBeforeCursor.lastIndexOf('/') + 1)
    val fragment: String get() = valueBeforeCursor.substring(valueBeforeCursor.lastIndexOf('/') + 1)
}

data class PathEntry(val name: String, val isDirectory: Boolean)

/** [label] is the listed name; [insertText] is what the value receives. */
data class PathSuggestion(
    val label: String,
    val insertText: String,
    val isDirectory: Boolean,
    val preferred: Boolean,
)

/**
 * Workspace path suggestions for HTML path attributes, CSS `url()` and `@import`, relative
 * module specifiers and Markdown links. Values resolve against the document folder, or against
 * the workspace root when they start with `/`. Nothing resolves outside the workspace.
 */
object PathCompletion {
    const val MAX_SUGGESTIONS = 200
    private const val TAG_SCAN_ATTEMPTS = 12

    private val markupLanguages = setOf("html", "vue", "svelte", "php", "markdown")
    private val cssLanguages = setOf("css", "scss", "less")
    private val moduleLanguages = setOf("javascript", "typescript", "react", "vue", "svelte", "html", "markdown")

    private val images = setOf(".png", ".jpg", ".jpeg", ".gif", ".svg", ".webp", ".avif", ".bmp", ".ico")
    private val videos = setOf(".mp4", ".webm", ".ogg", ".ogv", ".mov", ".m4v")
    private val audios = setOf(".mp3", ".wav", ".ogg", ".oga", ".m4a", ".aac", ".flac", ".opus")
    private val scripts = setOf(".js", ".mjs", ".cjs", ".jsx", ".ts", ".tsx", ".mts", ".cts")
    private val styles = setOf(".css", ".scss", ".sass", ".less")
    private val pages = setOf(".html", ".htm", ".xhtml", ".php")

    /** Attributes besides `src` and `href` that hold a URL, per tag. */
    private val pathAttributes: Map<String, Set<String>> = mapOf(
        "a" to setOf("href"), "area" to setOf("href"), "body" to setOf("background"),
        "blockquote" to setOf("cite"), "del" to setOf("cite"), "ins" to setOf("cite"), "q" to setOf("cite"),
        "form" to setOf("action"), "frame" to setOf("src", "longdesc"), "iframe" to setOf("src", "longdesc"),
        "img" to setOf("src", "longdesc"), "link" to setOf("href"), "object" to setOf("data"),
        "script" to setOf("src"), "audio" to setOf("src"), "button" to setOf("formaction"),
        "command" to setOf("icon"), "embed" to setOf("src"), "html" to setOf("manifest"),
        "input" to setOf("src", "formaction"), "source" to setOf("src"), "track" to setOf("src"),
        "video" to setOf("src", "poster"), "image" to setOf("href", "xlink:href"), "use" to setOf("href", "xlink:href"),
    )

    private val schemePrefix = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")
    private val moduleSpecifier = Regex("""(?:\bfrom|\bimport(?:\s*\()?|\brequire\s*\()\s*(['"`])([^'"`\r\n]*)$""")
    private val cssUrl = Regex("""\burl\(\s*(['"]?)([^'"()\r\n]*)$""", RegexOption.IGNORE_CASE)
    private val cssImport = Regex("""@(?:import|use|forward)\s+(['"])([^'"\r\n]*)$""")
    private val markdownLink = Regex("""(!?)\[[^\]\r\n]*]\(\s*(<?)([^\s)>]*)$""")
    private val markdownReference = Regex("""^\s{0,3}\[[^\]\r\n]+]:\s*(<?)(\S*)$""")
    private val attributePattern = Regex("""([^\s"'=<>/]+)\s*=\s*("([^"]*)"|'([^']*)'|([^\s"'=<>`]+))""")
    private val existingRelativeSpecifier =
        Regex("""(?:\bfrom|\bimport(?:\s*\()?|\brequire\s*\()\s*['"](\.{1,2}/[^'"\r\n]*)['"]""")

    /**
     * [before] ends at the caret and may span earlier lines; [after] starts at the caret.
     * [documentSample] is scanned for the module specifier style already in use. It must leave out
     * the caret line, whose unfinished specifier says nothing about that style.
     */
    fun detect(
        languageId: String,
        documentPath: String,
        before: String,
        after: String,
        documentSample: () -> String = { "" },
    ): PathCompletionContext? {
        val language = languageId.lowercase()
        val lineBefore = before.substringAfterLast('\n')
        val lineAfter = after.substringBefore('\n').removeSuffix("\r")
        if (language in markupLanguages) {
            htmlAttribute(before, after)?.let { return it }
        }
        if (language in cssLanguages || language in markupLanguages) {
            cssContext(language, lineBefore, lineAfter)?.let { return it }
        }
        if (language in moduleLanguages) {
            moduleContext(language, documentPath, lineBefore, lineAfter, documentSample)?.let { return it }
        }
        if (language == "markdown") markdownContext(lineBefore, lineAfter)?.let { return it }
        return null
    }

    private class OpenAttribute(val tag: String, val attribute: String, val quote: Char?, val valueStart: Int,
                                val attributes: Map<String, String>)

    private fun htmlAttribute(before: String, after: String): PathCompletionContext? {
        var search = before.length
        repeat(TAG_SCAN_ATTEMPTS) {
            val open = before.lastIndexOf('<', search - 1)
            if (open < 0) return null
            if (open + 1 < before.length && before[open + 1].isLetter()) {
                val attribute = openAttribute(before, open) ?: return null
                val value = before.substring(attribute.valueStart)
                val rest = valueRest(after, attribute.quote, unquotedStops = "\"'<>=`")
                val trailing = if (attribute.quote != null) {
                    after.indexOf(attribute.quote).let { if (it < 0) "" else after.substring(it + 1) }
                } else after.dropWhile { !it.isWhitespace() && it != '>' }
                val attributes = attribute.attributes + trailingAttributes(trailing)
                if (!isPathAttribute(attribute.tag, attribute.attribute) || !isWorkspacePath(value)) return null
                return PathCompletionContext(
                    PathCompletionSyntax.HTML_ATTRIBUTE, value, rest, attribute.quote,
                    preferredExtensions = preferredForElement(attribute.tag, attribute.attribute, attributes),
                )
            }
            search = open
            if (search <= 0) return null
        }
        return null
    }

    /** Parses a start tag from [start] to the end of [text]; non-null only when the caret sits in a value. */
    private fun openAttribute(text: String, start: Int): OpenAttribute? {
        var index = start + 1
        val tagStart = index
        while (index < text.length && (text[index].isLetterOrDigit() || text[index] in ":-_.")) index++
        val tag = text.substring(tagStart, index).lowercase()
        val attributes = LinkedHashMap<String, String>()
        while (true) {
            while (index < text.length && text[index].isWhitespace()) index++
            if (index >= text.length) return null
            val c = text[index]
            if (c == '>' || c == '<') return null
            if (c == '/') { index++; continue }
            val nameStart = index
            while (index < text.length && !text[index].isWhitespace() && text[index] !in "=></\"'") index++
            if (index == nameStart) { index++; continue }
            val name = text.substring(nameStart, index).lowercase()
            var probe = index
            while (probe < text.length && text[probe].isWhitespace()) probe++
            if (probe >= text.length) return null
            if (text[probe] != '=') { attributes[name] = ""; index = probe; continue }
            probe++
            while (probe < text.length && text[probe].isWhitespace()) probe++
            if (probe >= text.length) return null
            val quote = text[probe]
            if (quote == '"' || quote == '\'') {
                val close = text.indexOf(quote, probe + 1)
                if (close < 0) return OpenAttribute(tag, name, quote, probe + 1, attributes)
                attributes[name] = text.substring(probe + 1, close)
                index = close + 1
            } else {
                var end = probe
                while (end < text.length && !text[end].isWhitespace() && text[end] != '>') end++
                if (end >= text.length) return OpenAttribute(tag, name, null, probe, attributes)
                attributes[name] = text.substring(probe, end)
                index = end
            }
        }
    }

    /** Attributes after the edited value, up to the end of the start tag. */
    private fun trailingAttributes(after: String): Map<String, String> {
        var text = after
        var inQuote: Char? = null
        for ((i, c) in text.withIndex()) {
            if (inQuote != null) { if (c == inQuote) inQuote = null; continue }
            if (c == '"' || c == '\'') inQuote = c
            else if (c == '>' || c == '<') { text = text.substring(0, i); break }
        }
        return attributePattern.findAll(text).associate { match ->
            match.groupValues[1].lowercase() to (match.groups[3] ?: match.groups[4] ?: match.groups[5])!!.value
        }
    }

    private fun isPathAttribute(tag: String, attribute: String): Boolean =
        attribute == "src" || attribute == "href" || attribute == "xlink:href" || attribute in pathAttributes[tag].orEmpty()

    private fun preferredForElement(tag: String, attribute: String, attributes: Map<String, String>): Set<String> {
        val rel = attributes["rel"].orEmpty().lowercase().split(Regex("\\s+")).filter(String::isNotEmpty).toSet()
        return when {
            tag == "link" && "stylesheet" in rel -> styles
            tag == "link" && ("icon" in rel || "apple-touch-icon" in rel || "mask-icon" in rel) -> images
            tag == "link" && "manifest" in rel -> setOf(".webmanifest", ".json")
            tag == "link" && "modulepreload" in rel -> scripts
            tag == "script" && attribute == "src" -> scripts
            tag == "img" || tag == "image" || tag == "input" && attribute == "src" -> images
            tag == "video" && attribute == "poster" -> images
            tag == "video" -> videos
            tag == "audio" -> audios
            tag == "source" -> images + videos + audios
            tag == "track" -> setOf(".vtt", ".srt")
            tag == "iframe" || tag == "frame" || tag == "a" || tag == "area" || tag == "form" -> pages
            tag == "body" && attribute == "background" -> images
            else -> emptySet()
        }
    }

    private fun cssContext(language: String, lineBefore: String, lineAfter: String): PathCompletionContext? {
        cssUrl.find(lineBefore)?.let { match ->
            val quote = match.groupValues[1].firstOrNull()
            val value = match.groupValues[2]
            if (quote == null && value.any(Char::isWhitespace)) return null
            if (!isWorkspacePath(value)) return null
            val rest = valueRest(lineAfter, quote, unquotedStops = "\"'()")
            return PathCompletionContext(PathCompletionSyntax.CSS_URL, value, rest, quote)
        }
        val match = cssImport.find(lineBefore) ?: return null
        val value = match.groupValues[2]
        if (!isWorkspacePath(value)) return null
        val quote = match.groupValues[1].first()
        val preferred = when (language) {
            "scss" -> setOf(".scss", ".sass", ".css")
            "less" -> setOf(".less", ".css")
            else -> setOf(".css")
        }
        return PathCompletionContext(
            PathCompletionSyntax.CSS_IMPORT, value, valueRest(lineAfter, quote, ""), quote,
            preferredExtensions = preferred, scssPartials = language == "scss",
        )
    }

    private fun moduleContext(
        language: String,
        documentPath: String,
        lineBefore: String,
        lineAfter: String,
        documentSample: () -> String,
    ): PathCompletionContext? {
        val match = moduleSpecifier.find(lineBefore) ?: return null
        val value = match.groupValues[2]
        // Bare specifiers name packages, so only explicit relative or rooted paths list files.
        if (!(value.startsWith("./") || value.startsWith("../") || value.startsWith("/"))) return null
        if (value.startsWith("//")) return null
        val quote = match.groupValues[1].first()
        return PathCompletionContext(
            PathCompletionSyntax.MODULE, value, valueRest(lineAfter, quote, ""), quote,
            preferredExtensions = scripts + setOf(".json", ".vue", ".svelte"),
            moduleEnding = moduleEnding(language, documentPath, documentSample()),
        )
    }

    private fun markdownContext(lineBefore: String, lineAfter: String): PathCompletionContext? {
        val link = markdownLink.find(lineBefore)
        val (image, angle, value) = when {
            link != null -> Triple(link.groupValues[1] == "!", link.groupValues[2] == "<", link.groupValues[3])
            else -> markdownReference.find(lineBefore)?.let { Triple(false, it.groupValues[1] == "<", it.groupValues[2]) }
                ?: return null
        }
        if (!isWorkspacePath(value) || value.startsWith("#")) return null
        val stops = if (angle) ">" else ")"
        val rest = lineAfter.takeWhile { !it.isWhitespace() && it !in stops }
        return PathCompletionContext(
            PathCompletionSyntax.MARKDOWN_LINK, value, rest, quote = null,
            preferredExtensions = if (image) images else setOf(".md", ".markdown", ".mdx"),
        )
    }

    /** The rest of a value after the caret, up to its closing quote (or terminator) and first whitespace. */
    private fun valueRest(after: String, quote: Char?, unquotedStops: String): String {
        val line = after.substringBefore('\n').removeSuffix("\r")
        return if (quote != null) {
            val close = line.indexOf(quote)
            if (close < 0) "" else line.substring(0, close).takeWhile { !it.isWhitespace() }
        } else line.takeWhile { !it.isWhitespace() && it !in unquotedStops && it != '>' }
    }

    private fun isWorkspacePath(value: String): Boolean {
        if (value.startsWith("//") || schemePrefix.containsMatchIn(value)) return false
        if (value.contains("{{") || value.contains("\${") || value.contains("<?") || value.contains("{%")) return false
        if (value.startsWith("#") || value.startsWith("?")) return false
        return '?' !in value && '#' !in value && '\\' !in value
    }

    /**
     * Follows the style of relative specifiers the document already uses. Without one, plain
     * JavaScript and inline scripts keep file names (valid for browser and Node modules), while
     * TypeScript and component files drop script extensions as bundlers resolve them.
     */
    fun moduleEnding(languageId: String, documentPath: String, documentSample: String): ModuleSpecifierEnding {
        var keepTs = 0
        var js = 0
        var minimal = 0
        existingRelativeSpecifier.findAll(documentSample).forEach { match ->
            val leaf = match.groupValues[1].substringAfterLast('/')
            if (leaf.isEmpty() || leaf == "." || leaf == "..") return@forEach
            val extension = leaf.substringAfterLast('.', "").lowercase()
            when {
                '.' !in leaf -> minimal++
                extension in setOf("ts", "tsx", "mts", "cts") -> keepTs++
                extension in setOf("js", "mjs", "cjs", "jsx") -> js++
            }
        }
        if (keepTs > 0 && keepTs >= js && keepTs >= minimal) return ModuleSpecifierEnding.KEEP
        if (js > minimal) return ModuleSpecifierEnding.JS
        if (minimal > js) return ModuleSpecifierEnding.MINIMAL
        val extension = documentPath.substringAfterLast('/').substringAfterLast('.', "").lowercase()
        return when {
            extension in setOf("mts", "cts") -> ModuleSpecifierEnding.JS
            extension in setOf("ts", "tsx", "jsx", "vue", "svelte") || languageId.lowercase() == "typescript" ->
                ModuleSpecifierEnding.MINIMAL
            else -> ModuleSpecifierEnding.KEEP
        }
    }

    /**
     * Resolves the folder part of a value (everything up to its last `/`) to a workspace-relative
     * folder: "" is the workspace root. Returns null for anything outside the workspace.
     */
    fun resolveDirectory(documentPath: String, context: PathCompletionContext): String? {
        val raw = context.directoryPart
        val part = if (context.syntax == PathCompletionSyntax.MODULE) raw else percentDecode(raw) ?: return null
        if ('\u0000' in part || '\\' in part) return null
        val segments = ArrayList<String>()
        if (!part.startsWith("/")) {
            documentPath.replace('\\', '/').trim('/').split('/').dropLast(1).filterTo(segments, String::isNotEmpty)
        }
        for (segment in part.split('/')) {
            when (segment) {
                "", "." -> Unit
                ".." -> if (segments.isEmpty()) return null else segments.removeAt(segments.lastIndex)
                else -> segments += segment
            }
        }
        return segments.joinToString("/")
    }

    private fun percentDecode(value: String): String? {
        if ('%' !in value) return value
        return runCatching { java.net.URLDecoder.decode(value.replace("+", "%2B"), "UTF-8") }.getOrNull()
    }

    /** Filters [entries] of the resolved folder by the typed fragment and orders them for display. */
    fun suggestions(
        context: PathCompletionContext,
        documentPath: String,
        directory: String,
        entries: List<PathEntry>,
    ): List<PathSuggestion> {
        val fragment = context.fragment
        val self = documentPath.replace('\\', '/').trim('/')
        return entries.asSequence()
            .filter { it.name.isNotEmpty() && !it.name.startsWith('.') }
            .filter { it.isDirectory || (if (directory.isEmpty()) it.name else "$directory/${it.name}") != self }
            .filter { entry -> entry.name.none { it == '\n' || it == '\r' || it == context.quote } }
            .mapNotNull { entry ->
                val insert = insertText(context, entry)
                val score = listOf(matchScore(fragment, entry.name), matchScore(fragment, insert.removeSuffix("/")))
                    .filterNotNull().minOrNull() ?: return@mapNotNull null
                val preferred = !entry.isDirectory && context.preferredExtensions.any { entry.name.endsWith(it, ignoreCase = true) }
                Triple(score, PathSuggestion(if (entry.isDirectory) entry.name + "/" else entry.name, insert, entry.isDirectory, preferred), entry)
            }
            .sortedWith(compareBy<Triple<Int, PathSuggestion, PathEntry>> { it.first }
                .thenBy { if (it.second.preferred) 0 else if (it.second.isDirectory) 1 else 2 }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.third.name }
                .thenBy { it.third.name })
            .map { it.second }
            .distinctBy { it.insertText to it.isDirectory }
            .take(MAX_SUGGESTIONS)
            .toList()
    }

    private fun insertText(context: PathCompletionContext, entry: PathEntry): String {
        if (entry.isDirectory) return escape(context, entry.name) + "/"
        val name = entry.name
        val text = when (context.syntax) {
            PathCompletionSyntax.CSS_IMPORT ->
                if (context.scssPartials && name.startsWith("_") && name.endsWith(".scss", ignoreCase = true) && name.length > 6)
                    name.substring(1, name.length - 5) else name
            PathCompletionSyntax.MODULE -> moduleName(name, context.moduleEnding)
            else -> name
        }
        return escape(context, text)
    }

    private fun moduleName(name: String, ending: ModuleSpecifierEnding): String {
        val lower = name.lowercase()
        return when (ending) {
            ModuleSpecifierEnding.KEEP -> name
            ModuleSpecifierEnding.MINIMAL -> when {
                lower.endsWith(".d.ts") -> name.dropLast(5)
                listOf(".js", ".jsx", ".ts", ".tsx").any { lower.endsWith(it) } -> name.substringBeforeLast('.')
                else -> name
            }
            ModuleSpecifierEnding.JS -> when {
                lower.endsWith(".d.ts") -> name.dropLast(5) + ".js"
                lower.endsWith(".tsx") || lower.endsWith(".ts") -> name.substringBeforeLast('.') + ".js"
                lower.endsWith(".mts") -> name.dropLast(4) + ".mjs"
                lower.endsWith(".cts") -> name.dropLast(4) + ".cjs"
                else -> name
            }
        }
    }

    /** Unquoted CSS `url()` values escape the characters that would end them. */
    private fun escape(context: PathCompletionContext, text: String): String =
        if (context.syntax == PathCompletionSyntax.CSS_URL && context.quote == null)
            text.replace(Regex("""([\s(),"'])"""), "\\\\$1") else text

    /** Lower is better; null hides the entry. Mirrors the editor's prefix, word and subsequence matching. */
    private fun matchScore(fragment: String, name: String): Int? {
        if (fragment.isEmpty()) return 0
        return when {
            name.startsWith(fragment) -> 0
            name.startsWith(fragment, ignoreCase = true) -> 1
            wordStartMatches(fragment, name) -> 2
            name.contains(fragment, ignoreCase = true) -> 3
            subsequence(fragment, name) -> 4
            else -> null
        }
    }

    private fun wordStartMatches(query: String, value: String): Boolean {
        val initials = buildString {
            value.forEachIndexed { index, c ->
                if (index == 0 || c.isUpperCase() || !value[index - 1].isLetterOrDigit()) append(c)
            }
        }
        return initials.startsWith(query, ignoreCase = true)
    }

    private fun subsequence(query: String, value: String): Boolean {
        var q = 0
        for (c in value) {
            if (c.equals(query[q], ignoreCase = true) && ++q == query.length) return true
        }
        return false
    }
}
