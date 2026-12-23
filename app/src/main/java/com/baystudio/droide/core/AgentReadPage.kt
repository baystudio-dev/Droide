package com.baystudio.droide.core

/** How much text one read returns. Small and unknown models keep the original page. */
internal object AgentReadPage {
    const val MIN_CHARS = 10_000
    const val MAX_CHARS = 60_000
    const val MAX_LINES = 2_000
    /** Line numbers are not part of a page; the headers and the end marker need little room. */
    const val MAX_RESULT_CHARS = MAX_CHARS + 24 * MAX_LINES
    private val tools = setOf("read_file", "read")

    fun isRead(tool: String) = tool in tools

    /** One read uses at most an eighth of the input window; reads made together share a quarter of it. */
    fun chars(inputTokens: Int?, readsTogether: Int = 1): Int =
        if (inputTokens == null) MIN_CHARS else (inputTokens / maxOf(2, readsTogether)).coerceIn(MIN_CHARS, MAX_CHARS)
}

/** Editor versions this conversation has read or written, so that a model need not copy them. */
internal class AgentLiveVersions {
    private var session: String? = null
    private val versions = LinkedHashMap<String, WorkspaceDocumentVersion>()

    @Synchronized fun record(session: String?, path: String, version: WorkspaceDocumentVersion) {
        if (session != this.session) { versions.clear(); this.session = session }
        versions.remove(path)
        versions[path] = version
        if (versions.size > MAX_PATHS) versions.remove(versions.keys.first())
    }

    @Synchronized fun find(session: String?, path: String): WorkspaceDocumentVersion? =
        if (session == this.session) versions[path] else null

    private companion object { const val MAX_PATHS = 256 }
}
