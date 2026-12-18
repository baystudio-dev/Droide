package com.baystudio.droide.ui

import com.baystudio.droide.core.AgentMentionTarget
import com.baystudio.droide.core.PathCompletion

internal enum class AgentComposerCommand(val token: String, val description: String) {
    SKILLS("/skills", "Manage skills"),
    MCP("/mcp", "Manage MCP servers"),
    PLUGINS("/plugins", "Manage installed plugins"),
    COMPACT("/compact", "Compact this conversation"),
    RESULTS("/results", "Open this session's files and media"),
    WORKFLOWS("/workflows", "Choose a reusable task plan"),
    RESUME("/resume", "Review and continue an unfinished task"),
}

internal data class AgentComposerQuery(val start: Int, val end: Int, val token: String) {
    val isMention: Boolean get() = token.startsWith('@')
}

/**
 * One suggestion. A project [path] shows its file or folder icon; picking a folder keeps the
 * mention open so its contents can be picked next.
 */
internal data class AgentComposerChoice(
    val token: String,
    val title: String,
    val detail: String,
    val command: Boolean = false,
    val path: String? = null,
    val isDirectory: Boolean = false,
) {
    val continues: Boolean get() = path != null && isDirectory
}

/** A suggestion with its match quality: lower [score] first, then lower [group]. */
internal data class AgentRankedChoice(val score: Int, val group: Int, val choice: AgentComposerChoice)

internal object AgentComposerShortcuts {
    /** A token longer than this is not a shortcut; project paths fit well within it. */
    const val MAX_TOKEN_CHARS = 256
    const val MAX_CATALOG_CHOICES = 8
    /** File-name characters a mention accepts besides letters, digits and `._-/:`. */
    private const val MENTION_PATH_CHARACTERS = "+@~#$%&=()[]{}"

    /** True when [char] can appear in an unquoted mention; any other character needs `@"…"`. */
    fun isMentionChar(char: Char): Boolean =
        char.isLetterOrDigit() || char in "._-/:" || char in MENTION_PATH_CHARACTERS

    fun query(text: String, caret: Int, selectionCollapsed: Boolean = true): AgentComposerQuery? {
        if (!selectionCollapsed || caret !in 1..text.length) return null
        // Editing the middle of an existing identifier must not leave a duplicated suffix.
        if (caret < text.length && !text[caret].isWhitespace()) return null
        val query = quotedMention(text, caret) ?: plainToken(text, caret) ?: return null
        // Only a possible shortcut needs the surrounding Markdown context.
        if (text.lastIndexOf('`', query.start - 1) >= 0) {
            val prefix = text.substring(0, caret)
            if (prefix.split("```").size % 2 == 0 || prefix.substringAfterLast('\n').count { it == '`' } % 2 != 0) return null
        }
        return query
    }

    private fun plainToken(text: String, caret: Int): AgentComposerQuery? {
        var start = caret
        while (start > 0 && !text[start - 1].isWhitespace()) {
            start--
            if (caret - start > MAX_TOKEN_CHARS) return null
        }
        if (start == caret || (text[start] != '/' && text[start] != '@')) return null
        if (text[start] == '/' && (start != 0 || caret != text.length)) return null
        val mention = text[start] == '@'
        for (i in start + 1 until caret) {
            val char = text[i]
            if (if (mention) !isMentionChar(char) else !char.isLetterOrDigit() && char !in "._-/:") return null
        }
        return AgentComposerQuery(start, caret, text.substring(start, caret))
    }

    // Folder jenenge onok spasine iki lho cokk. Petike ngglawor gak ditutup, ketikanmu melu kesedot
    // mlebu path kabeh. Mumet ndasku. Wes, saiki langsung tak tutup, ben gak rewel.
    /**
     * `@"…` before its closing quote: a project path with spaces, still being typed on this line.
     * Also a picked folder, `@"My Folder/"`, which is closed at once so prose typed after it leaves
     * a whole mention; a name typed straight after its quote, `@"My Folder/"no`, filters its contents.
     */
    private fun quotedMention(text: String, caret: Int): AgentComposerQuery? {
        val stop = maxOf(0, caret - MAX_TOKEN_CHARS - 3)
        var index = caret - 1
        var spaced = false
        while (index >= stop) {
            when (text[index]) {
                '\n', '\r' -> return null
                '"' -> {
                    val at = index - 1
                    if (at >= 0 && text[at] == '@') {
                        return if (at > 0 && !text[at - 1].isWhitespace()) null else AgentComposerQuery(at, caret, text.substring(at, caret))
                    }
                    if (spaced || at < 0 || text[at] != '/' || !text.substring(index + 1, caret).all(::isMentionChar)) return null
                    val open = text.lastIndexOf('"', at)
                    val start = open - 1
                    if (open < 1 || open < stop || text[start] != '@' || (start > 0 && !text[start - 1].isWhitespace()) ||
                        text.substring(open, at).any { it == '\n' || it == '\r' }) return null
                    return AgentComposerQuery(start, caret, text.substring(start, caret))
                }
                else -> if (text[index].isWhitespace()) spaced = true
            }
            index--
        }
        return null
    }

    /**
     * Commands for `/`, and skills, plugins and MCP servers for `@`, in catalog order. [paths] are
     * project files and folders for an `@` mention: they join the catalog by match quality.
     */
    fun choices(
        query: AgentComposerQuery,
        commands: List<AgentComposerCommand>,
        mentions: List<AgentMentionTarget>,
        paths: List<AgentRankedChoice> = emptyList(),
    ): List<AgentComposerChoice> {
        val candidates = if (query.isMention) mentions.map { AgentComposerChoice(it.token, it.title, it.detail) }
        else commands.map { AgentComposerChoice(it.token, it.token, it.description, command = true) } +
            mentions.filter { it.token.startsWith("@skill/") }.map { AgentComposerChoice(it.token.replaceFirst('@', '/'), it.title, it.detail) }
        val filter = query.token.drop(1)
        val catalog = candidates.filter { it.token.drop(1).contains(filter, true) || it.title.contains(filter, true) }
            .take(MAX_CATALOG_CHOICES)
        if (paths.isEmpty()) return catalog
        val ranked = catalog.map { choice ->
            val score = listOfNotNull(PathCompletion.matchScore(filter, choice.token.drop(1)),
                PathCompletion.matchScore(filter, choice.title)).minOrNull() ?: AgentPathMentions.WEAK_MATCH
            AgentRankedChoice(score, AgentPathMentions.GROUP_CATALOG, choice)
        }
        // Stable: each group keeps its own order among equally good matches.
        return (paths + ranked).sortedWith(compareBy<AgentRankedChoice>({ it.score }, { it.group })).map { it.choice }
    }

    fun command(
        text: String,
        hasAttachments: Boolean,
        commands: List<AgentComposerCommand> = AgentComposerCommand.entries,
    ): AgentComposerCommand? = if (hasAttachments) null else commands.firstOrNull { it.token == text.trim() }

    fun insert(text: String, query: AgentComposerQuery, choice: AgentComposerChoice): Pair<String, Int> {
        require(query.start in 0..query.end && query.end <= text.length && text.substring(query.start, query.end) == query.token) {
            "The draft changed. Select the suggestion again."
        }
        // A folder stays open for its contents; anything else ends the mention with a space.
        val suffix = if (!choice.continues && (query.end == text.length || !text[query.end].isWhitespace())) " " else ""
        val replacement = choice.token + suffix
        return text.replaceRange(query.start, query.end, replacement) to (query.start + replacement.length)
    }
}
