package com.baystudio.droide.core

/**
 * The literal kind that owns a path value. Each kind has its own value boundaries and escaping.
 * [INCLUDE] is a language's own file reference such as `#include "…"`; [STRING] is any quoted string
 * that starts with `./` or `../`; [WORD] is an unquoted `./` or `../` argument or value.
 */
enum class PathCompletionSyntax { HTML_ATTRIBUTE, CSS_URL, CSS_IMPORT, MODULE, MARKDOWN_LINK, INCLUDE, STRING, WORD }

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
    /** File extensions the language leaves out, such as `.rb` for `require_relative`. */
    val dropExtensions: Set<String> = emptySet(),
    /** A leading `/` means the document folder, as after PHP's `__DIR__ .`, not the workspace root. */
    val rootedFromDocument: Boolean = false,
    /** Unquoted shell words escape spaces and shell syntax with a backslash. */
    val escapeShell: Boolean = false,
    /** `./` means the workspace root, as for GitHub Actions `uses: ./…`, not the document folder. */
    val relativeToWorkspaceRoot: Boolean = false,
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
 * module specifiers, Markdown links, language include directives, and any string or unquoted
 * value that starts with `./` or `../`. Values resolve against the document folder, or against
 * the workspace root when they start with `/`. Nothing resolves outside the workspace.
 */
object PathCompletion {
    const val MAX_SUGGESTIONS = 200
    private const val TAG_SCAN_ATTEMPTS = 12
    /** Line patterns read at most this much before the caret, so a minified or generated line stays cheap. */
    private const val MAX_LINE_SCAN = 2048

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

    /** Single quotes are not string delimiters here (lifetimes, primes, quoting) or prose apostrophes. */
    private val doubleQuoteOnly = setOf("rust", "clojure", "haskell")
    private val backtickStrings = setOf("javascript", "typescript", "react", "vue", "svelte", "html", "go", "shell")
    private val noGenericStrings = setOf("plaintext", "markdown", "latex")
    /** Backslash is a path separator or literal here: `"C:\dir\"` must not keep the string open. */
    private val noBackslashEscape = setOf("powershell", "batch", "sql", "vim")
    private val unquotedWordLanguages = setOf("shell", "yaml", "ini", "properties", "dockerfile", "makefile", "cmake", "powershell")
    private val headers = setOf(".h", ".hh", ".hpp", ".hxx", ".h++", ".inc", ".inl", ".ipp", ".tpp")
    private const val WORD_STOPS = "\"'`,;|&<>()[]{}#"

    private val schemePrefix = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")
    private val cInclude = Regex("""^\s*#\s*(?:include|import)\s*"([^"\r\n]*)$""")
    private val dartDirective = Regex("""^\s*(?:import|export|part(?:\s+of)?)\s+(['"])([^'"\r\n]*)$""")
    private val rubyRelative = Regex("""\brequire_relative\s*\(?\s*(['"])([^'"\r\n]*)$""")
    private val rustInclude = Regex("""\binclude(_str|_bytes)?!\s*\(\s*"([^"\r\n]*)$""")
    private val rustPath = Regex("""#\[\s*path\s*=\s*"([^"\r\n]*)$""")
    private val phpInclude = Regex("""\b(?:include|require)(?:_once)?\b\s*\(?\s*(__DIR__\s*\.\s*)?(['"])([^'"\r\n]*)$""", RegexOption.IGNORE_CASE)
    private val latexInclude = Regex("""\\(input|include|includeonly|subfile|includegraphics|includepdf|includesvg|lstinputlisting|verbatiminput|bibliography|addbibresource)\*?(?:\[[^\]\r\n]*])?\{([^{}\r\n]*)$""")
    private val shellSource = Regex("""(?:^|[;&|(]|\bthen|\bdo|\belse)\s*(?:source|\.)\s+(['"]?)([^\s'";&|<>()]*)$""")
    private val dockerCopy = Regex("""^\s*(?:COPY|ADD)\s+""", RegexOption.IGNORE_CASE)
    private val luauRequire = Regex("""\brequire\s*\(?\s*(['"])(\.{1,2}/[^'"\r\n]*)$""")
    private val zigEmbed = Regex("""@embedFile\(\s*"([^"\r\n]*)$""")
    private val makeInclude = Regex("""^\s*-?s?include\s+(?:.*\s)?(\S*)$""")
    private val unquotedRelative = Regex("""(?:^|[\s=:,\[(])(\.\.?/[^\s'"`,;|&<>()\[\]{}#]*)$""")
    private val moduleSpecifier = Regex("""(?:\bfrom|\bimport(?:\s*\()?|\brequire\s*\()\s*(['"`])([^'"`\r\n]*)$""")
    private val cssUrl = Regex("""\burl\(\s*(['"]?)([^'"()\r\n]*)$""", RegexOption.IGNORE_CASE)
    private val cssImport = Regex("""@(?:import|use|forward)\s+(['"])([^'"\r\n]*)$""")
    private val markdownLinkTarget = Regex("""^\(\s*(<?)([^\s)>]*)$""")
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
    ): PathCompletionContext? = detectContext(languageId, documentPath, before, after, documentSample)?.ready()?.let { context ->
        // GitHub resolves `./` in workflow and action files against the repository root.
        val github = languageId.equals("yaml", ignoreCase = true) &&
            documentPath.replace('\\', '/').trimStart('/').startsWith(".github/")
        if (github && context.syntax in setOf(PathCompletionSyntax.STRING, PathCompletionSyntax.WORD))
            context.copy(relativeToWorkspaceRoot = true) else context
    }

    private fun detectContext(
        languageId: String,
        documentPath: String,
        before: String,
        after: String,
        documentSample: () -> String,
    ): PathCompletionContext? {
        val language = languageId.lowercase()
        val fullLine = before.substringAfterLast('\n')
        // Directives sit on short lines; a very long line is only read near the caret.
        val longLine = fullLine.length > MAX_LINE_SCAN
        val lineBefore = if (longLine) fullLine.takeLast(MAX_LINE_SCAN) else fullLine
        val lineAfter = after.substringBefore('\n').removeSuffix("\r")
        if (language !in markupLanguages && !longLine && DroideSyntaxSemanticEngine.endsInComment(lineBefore, language)) return null
        if (language in markupLanguages) {
            htmlAttribute(before, after)?.let { return it }
        }
        if (language in cssLanguages || language in markupLanguages) {
            cssContext(language, lineBefore, lineAfter)?.let { return it }
        }
        if (language in moduleLanguages) {
            moduleContext(language, documentPath, lineBefore, lineAfter, documentSample)?.let { return it }
        }
        if (language == "markdown") markdownContext(lineBefore, lineAfter, references = !longLine)?.let { return it }
        if (!longLine) includeContext(language, lineBefore, lineAfter)?.let { return it }
        // The quote state depends on the whole line, so this scan alone reads all of it (one linear pass).
        val string = openString(language, fullLine)
        if (string != null) {
            return if (language in noGenericStrings) null else stringContext(string.first, string.second, lineAfter)
        }
        if (language in unquotedWordLanguages) wordContext(language, lineBefore, lineAfter)?.let { return it }
        return null
    }

    /** A lone `.` or `..` is not a folder yet; VS Code waits for the `/` as well. */
    private fun PathCompletionContext.ready(): PathCompletionContext? =
        takeIf { valueBeforeCursor != "." && valueBeforeCursor != ".." }

    /** File references each language resolves against the including file's folder. */
    private fun includeContext(language: String, lineBefore: String, lineAfter: String): PathCompletionContext? {
        fun quoted(value: String, quote: Char, preferred: Set<String> = emptySet(), drop: Set<String> = emptySet(),
                   rootedFromDocument: Boolean = false): PathCompletionContext? =
            if (!isPlainPath(value)) null else PathCompletionContext(
                PathCompletionSyntax.INCLUDE, value, valueRest(lineAfter, quote, ""), quote,
                preferredExtensions = preferred, dropExtensions = drop, rootedFromDocument = rootedFromDocument,
            ).ready()
        fun word(value: String, preferred: Set<String> = emptySet(), drop: Set<String> = emptySet(), stops: String = WORD_STOPS,
                 rootedFromDocument: Boolean = false) =
            if (!isPlainPath(value)) null else PathCompletionContext(
                PathCompletionSyntax.INCLUDE, value, lineAfter.takeWhile { !it.isWhitespace() && it !in stops }, null,
                preferredExtensions = preferred, dropExtensions = drop, escapeShell = language == "shell",
                rootedFromDocument = rootedFromDocument,
            ).ready()
        return when (language) {
            "c", "cpp", "objectivec" -> cInclude.find(lineBefore)?.let { quoted(it.groupValues[1], '"', headers) }
            // Until a `/` is typed the Dart analysis server's `package:` suggestions stay in charge.
            "dart" -> dartDirective.find(lineBefore)?.takeIf { '/' in it.groupValues[2] }
                ?.let { quoted(it.groupValues[2], it.groupValues[1].first(), setOf(".dart")) }
            "ruby" -> rubyRelative.find(lineBefore)?.let { quoted(it.groupValues[2], it.groupValues[1].first(), setOf(".rb"), setOf(".rb")) }
            // Luau resolves the extension itself and rejects a path that spells it out.
            "luau" -> luauRequire.find(lineBefore)?.let {
                quoted(it.groupValues[2], it.groupValues[1].first(), setOf(".luau", ".lua"), setOf(".luau", ".lua"))
            }
            "rust" -> rustInclude.find(lineBefore)?.let { quoted(it.groupValues[2], '"', if (it.groupValues[1].isEmpty()) setOf(".rs") else emptySet()) }
                ?: rustPath.find(lineBefore)?.let { quoted(it.groupValues[1], '"', setOf(".rs")) }
            "php" -> phpInclude.find(lineBefore)?.let {
                quoted(it.groupValues[3], it.groupValues[2].first(), setOf(".php", ".inc", ".phtml"),
                    rootedFromDocument = it.groupValues[1].isNotEmpty())
            }
            "latex" -> latexInclude.find(lineBefore)?.let { match ->
                val command = match.groupValues[1]
                val value = match.groupValues[2].substringAfterLast(',').trimStart()
                when (command) {
                    "includegraphics", "includesvg", "includepdf" -> word(value, images + ".pdf" + ".eps", stops = "},")
                    "bibliography" -> word(value, setOf(".bib"), setOf(".bib"), stops = "},")
                    "addbibresource" -> word(value, setOf(".bib"), stops = "},")
                    "lstinputlisting", "verbatiminput" -> word(value, stops = "},")
                    else -> word(value, setOf(".tex"), setOf(".tex"), stops = "},")
                }
            }
            "shell" -> shellSource.find(lineBefore)?.let { match ->
                val quote = match.groupValues[1].firstOrNull()
                if (quote != null) quoted(match.groupValues[2], quote, setOf(".sh", ".bash", ".zsh"))
                else word(match.groupValues[2], setOf(".sh", ".bash", ".zsh"))
            }
            // Sources come from the build context, usually the Dockerfile's folder, where `/` is that folder too.
            // `--from` copies out of another image or stage, which is not in the workspace.
            "dockerfile" -> dockerSource(lineBefore)?.let { word(it, rootedFromDocument = true) }
            "zig" -> zigEmbed.find(lineBefore)?.let { quoted(it.groupValues[1], '"') }
            "makefile" -> makeInclude.find(lineBefore)?.let { word(it.groupValues[1], setOf(".mk", ".mak")) }
            else -> null
        }
    }

    /**
     * The first source of `COPY` or `ADD` when the caret is in it. Flags come first; `--from` reads
     * another image or stage and the JSON form `["…"]` is a string, so neither is a workspace word.
     */
    private fun dockerSource(lineBefore: String): String? {
        val instruction = dockerCopy.find(lineBefore) ?: return null
        val tokens = lineBefore.substring(instruction.range.last + 1).split(' ', '\t')
        val value = tokens.last()
        for (token in tokens.dropLast(1)) {
            if (token.isEmpty()) continue
            if (!token.startsWith("--") || token.startsWith("--from", ignoreCase = true)) return null
        }
        return value.takeUnless { it.startsWith("--") || it.startsWith("[") || it.any { c -> c == '"' || c == '\'' } }
    }

    /** The string the caret is in on this line, as its quote and the text from the quote to the caret. */
    private fun openString(language: String, lineBefore: String): Pair<Char, String>? {
        val quotes = when (language) {
            in doubleQuoteOnly -> "\""
            in backtickStrings -> "\"'`"
            else -> "\"'"
        }
        var quote: Char? = null
        var start = 0
        var index = 0
        while (index < lineBefore.length) {
            val c = lineBefore[index]
            if (quote == null) {
                if (c in quotes) { quote = c; start = index + 1 }
            } else if (c == escapeFor(language, quote)) {
                index++
            } else if (c == quote) {
                quote = null
            }
            index++
        }
        return quote?.let { it to lineBefore.substring(start) }
    }

    /** The character that escapes the next one inside a [quote] string, or null when none does. */
    private fun escapeFor(language: String, quote: Char): Char? = when {
        language == "powershell" -> if (quote == '"') '`' else null
        language in noBackslashEscape -> null
        language == "shell" && quote == '\'' -> null
        else -> '\\'
    }

    /** Any quoted string that starts with `./` or `../`, as the Path Intellisense extension does. */
    private fun stringContext(quote: Char, value: String, lineAfter: String): PathCompletionContext? {
        if (!(value.startsWith("./") || value.startsWith("../")) || !isPlainPath(value)) return null
        return PathCompletionContext(PathCompletionSyntax.STRING, value, valueRest(lineAfter, quote, ""), quote)
    }

    /** An unquoted `./` or `../` value or argument in shell scripts and configuration files. */
    private fun wordContext(language: String, lineBefore: String, lineAfter: String): PathCompletionContext? {
        val value = unquotedRelative.find(lineBefore)?.groupValues?.get(1) ?: return null
        if (!isPlainPath(value)) return null
        return PathCompletionContext(
            PathCompletionSyntax.WORD, value, lineAfter.takeWhile { !it.isWhitespace() && it !in WORD_STOPS }, null,
            escapeShell = language == "shell",
        )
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

    private fun markdownContext(lineBefore: String, lineAfter: String, references: Boolean): PathCompletionContext? {
        val (image, angle, value) = markdownLink(lineBefore)
            ?: markdownReference.takeIf { references }?.find(lineBefore)?.let { Triple(false, it.groupValues[1] == "<", it.groupValues[2]) }
            ?: return null
        if (!isWorkspacePath(value) || value.startsWith("#")) return null
        val stops = if (angle) ">" else ")"
        val rest = lineAfter.takeWhile { !it.isWhitespace() && it !in stops }
        return PathCompletionContext(
            PathCompletionSyntax.MARKDOWN_LINK, value, rest, quote = null,
            preferredExtensions = if (image) images else setOf(".md", ".markdown", ".mdx"),
        )
    }

    /**
     * `[text](target` or `![alt](target` ending at the caret, found from the last `](` in one pass;
     * a pattern that tried every `[` would be quadratic on a line of unclosed brackets.
     */
    private fun markdownLink(lineBefore: String): Triple<Boolean, Boolean, String>? {
        val close = lineBefore.lastIndexOf("](")
        if (close < 0) return null
        val target = markdownLinkTarget.find(lineBefore.substring(close + 1)) ?: return null
        val open = lineBefore.lastIndexOf('[', close - 1)
        if (open < 0 || lineBefore.indexOf(']', open + 1) != close) return null
        val image = open > 0 && lineBefore[open - 1] == '!'
        return Triple(image, target.groupValues[1] == "<", target.groupValues[2])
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
     * Values outside markup and CSS are often built at run time: `$dir/`, `~/`, `{name}/` or a glob
     * name no folder in the workspace, so they get no suggestions.
     */
    private fun isPlainPath(value: String): Boolean =
        isWorkspacePath(value) && !value.startsWith("~") && value.none { it in "\$*{}`" }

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
        val urlSyntax = context.syntax in setOf(PathCompletionSyntax.HTML_ATTRIBUTE, PathCompletionSyntax.CSS_URL,
            PathCompletionSyntax.CSS_IMPORT, PathCompletionSyntax.MARKDOWN_LINK)
        val part = if (urlSyntax) percentDecode(raw) ?: return null else raw
        if ('\u0000' in part || '\\' in part) return null
        val segments = ArrayList<String>()
        if ((!part.startsWith("/") || context.rootedFromDocument) && !context.relativeToWorkspaceRoot) {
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
        // Hidden entries appear once the fragment itself starts with a dot, as in `./.github/`.
        val showHidden = fragment.startsWith('.')
        val escapes = context.escapeShell || (context.syntax == PathCompletionSyntax.CSS_URL && context.quote == null)
        return entries.asSequence()
            .filter { it.name.isNotEmpty() && (showHidden || !it.name.startsWith('.')) }
            .filter { context.quote != null || escapes || it.name.none(Char::isWhitespace) }
            .filter { it.isDirectory || (if (directory.isEmpty()) it.name else "$directory/${it.name}") != self }
            .filter { entry -> entry.name.none { it == '\n' || it == '\r' || it == context.quote || (it == '\\' && !context.escapeShell) } }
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
            else -> context.dropExtensions.firstOrNull { name.endsWith(it, ignoreCase = true) && name.length > it.length }
                ?.let { name.dropLast(it.length) } ?: name
        }
        return escape(context, text)
    }

    // Onok sing ngomong .mts kebaca .ts. Gak cok, titike kudu nang ngarep. Wes tak cek ping telu,
    // aman. Ojo dibongkar maneh, mumet.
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

    /** Unquoted CSS `url()` values and shell words escape the characters that would end them. */
    private fun escape(context: PathCompletionContext, text: String): String = when {
        context.syntax == PathCompletionSyntax.CSS_URL && context.quote == null ->
            text.replace(Regex("""([\s(),"'])"""), "\\\\$1")
        context.escapeShell && context.quote == null -> text.replace(Regex("""([\s'"\\`&;|<>()*?!#~{}\[\]$])"""), "\\\\$1")
        else -> text
    }

    /**
     * Lower is better; null hides the entry. Mirrors the editor's prefix, word and subsequence
     * matching. The chat composer's `@path` mentions rank names the same way.
     */
    internal fun matchScore(fragment: String, name: String): Int? {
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
