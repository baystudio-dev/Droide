package com.baystudio.droide.ui

import com.baystudio.droide.core.AgentService
import com.baystudio.droide.core.PathCompletion
import com.baystudio.droide.core.PathEntry
import com.baystudio.droide.core.QuickOpenMatcher

/** Read-only project access for `@path` mentions in the chat composer. Both calls are bounded. */
internal interface AgentComposerPaths {
    /** The entries of one project folder ("" is the project root), filtered like the Explorer. */
    suspend fun list(directory: String): List<PathEntry>

    /** Project files whose name or path matches [query], best first, ranked like Quick Open. */
    suspend fun find(query: String): List<String>
}

/** The agent's own project: the built-in agent and external CLIs share it and this composer. */
internal class AgentWorkspaceComposerPaths(private val agent: AgentService) : AgentComposerPaths {
    override suspend fun list(directory: String): List<PathEntry> = agent.mentionFolder(directory)
    override suspend fun find(query: String): List<String> = agent.mentionFiles(query)
}

/**
 * A project path typed after `@`: `@src/ma` lists `src` and keeps the names matching `ma`.
 * A path with spaces or other separators is quoted, `@"My Folder/no`, so it stays one mention.
 */
internal data class AgentPathMentionQuery(val directory: String, val fragment: String) {
    /** A bare `@name` also searches the whole project by file name. */
    val searchesProject: Boolean get() = directory.isEmpty() && fragment.isNotEmpty()
}

/**
 * Files and folders for `@` mentions. Only the path is inserted: the agent reads the file itself
 * with its own tools, so a mention never copies file contents into the message.
 */
internal object AgentPathMentions {
    const val MAX_FOLDER_CHOICES = 40
    const val MAX_FOUND_CHOICES = 20
    const val GROUP_FOLDER = 0
    const val GROUP_CATALOG = 1
    const val GROUP_FOUND = 2
    /** Below every name match: a project search hit whose path, not name, matched. */
    const val WEAK_MATCH = 5

    /** The folder and fragment a mention token names, or null when it cannot name a project path. */
    fun parse(token: String): AgentPathMentionQuery? {
        if (!token.startsWith('@')) return null
        val body = if (!token.startsWith("@\"")) token.substring(1) else token.substring(2).let { quoted ->
            val close = quoted.indexOf('"')
            when {
                close < 0 -> quoted
                // A picked folder, `@"My Folder/"no`: what follows its quote names an entry inside it.
                close > 0 && quoted[close - 1] == '/' -> quoted.removeRange(close, close + 1)
                else -> return null
            }
        }
        if (body.any(::unrepresentable)) return null
        // `@./src` and `@/src` both start at the project root, as the agent reads them.
        val path = body.removePrefix("./").trimStart('/')
        val segments = path.substringBeforeLast('/', "").split('/').filter { it.isNotEmpty() && it != "." }
        if (segments.any { it == ".." }) return null
        return AgentPathMentionQuery(segments.joinToString("/"), path.substringAfterLast('/'))
    }

    /**
     * The mention for [path]. A quoted folder is closed too, so prose typed after it cannot run
     * into the path; the composer still lists its contents next.
     */
    fun token(path: String, isDirectory: Boolean): String = when {
        path.all(AgentComposerShortcuts::isMentionChar) -> "@" + path + if (isDirectory) "/" else ""
        isDirectory -> "@\"$path/\""
        else -> "@\"$path\""
    }

    /**
     * [folder] holds the entries of [query]'s folder; [found] the project-wide matches of a bare
     * `@name`. Hidden names appear once the fragment starts with a dot, as in the editor.
     */
    fun candidates(query: AgentPathMentionQuery, folder: List<PathEntry>?, found: List<String>?): List<AgentRankedChoice> {
        val fragment = query.fragment
        val showHidden = fragment.startsWith('.')
        val listed = folder.orEmpty().asSequence()
            .filter { it.name.isNotEmpty() && '/' !in it.name && (showHidden || !it.name.startsWith('.')) && it.name.none(::unrepresentable) }
            .mapNotNull { entry -> PathCompletion.matchScore(fragment, entry.name)?.let { entry to it } }
            .sortedWith(compareBy<Pair<PathEntry, Int>>({ it.second }, { !it.first.isDirectory })
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.first.name }.thenBy { it.first.name })
            .take(MAX_FOLDER_CHOICES)
            .map { (entry, score) ->
                val path = if (query.directory.isEmpty()) entry.name else query.directory + "/" + entry.name
                AgentRankedChoice(score, GROUP_FOLDER, choice(path, entry.isDirectory))
            }
            .toList()
        if (!query.searchesProject) return listed
        val shown = listed.mapTo(HashSet()) { it.choice.path }
        val searched = found.orEmpty().asSequence()
            .filter { it.isNotEmpty() && it !in shown && it.none(::unrepresentable) }
            .mapNotNull { path ->
                val score = PathCompletion.matchScore(fragment, path.substringAfterLast('/'))
                    ?: QuickOpenMatcher.score(fragment, path)?.let { WEAK_MATCH } ?: return@mapNotNull null
                AgentRankedChoice(score, GROUP_FOUND, choice(path, isDirectory = false))
            }
            .take(MAX_FOUND_CHOICES)
            .toList()
        return listed + searched
    }

    private fun choice(path: String, isDirectory: Boolean): AgentComposerChoice {
        val name = path.substringAfterLast('/')
        return AgentComposerChoice(token(path, isDirectory), if (isDirectory) "$name/" else name,
            path.substringBeforeLast('/', ""), path = path, isDirectory = isDirectory)
    }

    /** A quoted mention cannot hold these, and the agent could not read the path back reliably. */
    private fun unrepresentable(char: Char): Boolean = char == '"' || char == '\\' || char.isISOControl()
}
