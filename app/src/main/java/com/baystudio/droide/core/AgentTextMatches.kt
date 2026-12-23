package com.baystudio.droide.core

/** Tells the model where its text was found, so that it can correct the edit without another read. */
internal object AgentTextMatches {
    private const val MAX_LINES = 8

    fun error(path: String, content: String, search: String, occurrences: Int): String =
        "ERROR: search must match exactly once in $path (found $occurrences" +
            (if (occurrences == 0) "). The text must match the current file exactly, including indentation and line breaks; read that part again."
            else ", at lines ${lines(content, search, occurrences)}). Add surrounding lines to select one place, or set replace_all=true to change them all.")

    private fun lines(content: String, search: String, occurrences: Int): String {
        val found = ArrayList<Int>()
        var line = 1
        var at = 0
        var next = content.indexOf(search)
        while (next >= 0 && found.size < MAX_LINES) {
            while (at < next) if (content[at++] == '\n') line++
            found += line
            next = content.indexOf(search, next + search.length)
        }
        return found.joinToString(", ") + if (occurrences > found.size) ", …" else ""
    }
}
