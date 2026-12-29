package com.baystudio.droide.core

/** Reads shell the way a shell splits it: a command, its options and arguments, and code nested inside text. */
internal class ShellHighlighting(private val lines: List<String>) {
    private enum class Open { CODE, TEST, MATH, ARRAY, TEXT, VARIABLE }
    /** What the next word means. */
    private enum class Role { COMMAND, ARGUMENT, FUNCTION, DECLARE, UNTIL_IN }
    private class Level(val open: Open, val end: String) {
        var role = Role.COMMAND
        var kind = DroideHighlightKind.NORMAL
        var casing = false
        var cases = 0
        /** Between `in` or `;;` and `)`, where words are patterns of a `case`. */
        var pattern = false
        var depth = 0
    }
    private class Heredoc(val end: String, val indented: Boolean, val quoted: Boolean)

    private val levels = ArrayDeque<Level>().apply { add(Level(Open.CODE, "")) }
    private val heredocs = ArrayDeque<Heredoc>()
    private val unfinished = HashSet<String>()
    private val brackets = BracketPairs()
    private var quote = false
    private var quoteEscapes = false
    private var fresh = true
    private var redirect = false
    private lateinit var line: String
    private var row = 0
    private lateinit var out: MutableList<DroideHighlightSpan>

    fun scan(line: String, row: Int, out: MutableList<DroideHighlightSpan>) {
        this.line = line; this.row = row; this.out = out
        val body = heredocs.firstOrNull()
        if (body != null) { scanHeredoc(body); return }
        var i = 0
        if (quote) {
            i = closeQuote(0)
            if (quote) return
        }
        while (i < line.length) {
            val level = levels.last()
            i = when (level.open) {
                Open.TEXT -> scanText(level, i)
                Open.VARIABLE -> scanVariable(i)
                Open.MATH -> scanMath(level, i)
                else -> scanCode(level, i)
            }
        }
        endLine()
    }

    private fun endLine() {
        while (levels.last().open == Open.VARIABLE) levels.removeLast()
        val level = levels.last()
        if (level.open == Open.TEXT || quote) return
        fresh = true; redirect = false
        if (level.open == Open.CODE && !level.pattern && !continues()) level.role = Role.COMMAND
    }

    private fun continues(): Boolean = line.trimEnd('\r').let { text -> text.length - text.trimEnd('\\').length } % 2 == 1

    private fun add(start: Int, end: Int, kind: DroideHighlightKind) {
        if (end <= start || kind == DroideHighlightKind.NORMAL) return
        // Words next to each other share one span, which keeps long scripts light.
        val last = out.lastOrNull()
        if (kind == DroideHighlightKind.STRING && last?.kind == kind && last.line == row && last.end <= start && (last.end until start).all { line[it] == ' ' })
            out[out.lastIndex] = last.copy(end = end)
        else out += DroideHighlightSpan(row, start, end, kind)
    }

    private fun bracket(at: Int, char: Char = line[at]) { brackets.kind(char)?.let { add(at, at + 1, it) } }

    private fun open(kind: Open, end: String) { if (levels.size < MAX_LEVELS) levels.addLast(Level(kind, end)) }

    private fun close() { if (levels.size > 1) levels.removeLast(); fresh = false }

    private fun scanCode(level: Level, i: Int): Int {
        val ch = line[i]
        val test = level.open == Open.TEST
        when {
            ch.isWhitespace() -> { if (!fresh) redirect = false; fresh = true; return i + 1 }
            ch == '#' && fresh && !test -> { add(i, line.length, DroideHighlightKind.COMMENT); return line.length }
            ch == '\'' -> { begin(level); return singleQuote(i, i + 1, false) }
            ch == '"' -> { begin(level); add(i, i + 1, DroideHighlightKind.STRING); open(Open.TEXT, "\""); return i + 1 }
            ch == '$' -> { begin(level); return dollar(i, level.kind) }
            ch == '`' -> {
                add(i, i + 1, DroideHighlightKind.OPERATOR)
                if (level.end == "`") close() else { begin(level); open(Open.CODE, "`"); fresh = true }
                return i + 1
            }
            test -> return scanTest(level, i)
            ch == ')' -> {
                if (level.pattern) { level.pattern = false; level.role = Role.COMMAND; fresh = true }
                else if (level.end == ")") { bracket(i); close() }
                else bracket(i)
                return i + 1
            }
            level.open == Open.ARRAY && ch == '[' && fresh -> {
                val key = line.indexOf("]=", i)
                if (key > 0) { add(i + 1, key, DroideHighlightKind.ATTRIBUTE); level.kind = DroideHighlightKind.STRING; fresh = false; return key + 2 }
            }
            ch == '(' -> {
                if (level.pattern) return i + 1
                bracket(i)
                if (line.startsWith("((", i) && fresh && level.role != Role.ARGUMENT) { bracket(i + 1); level.role = Role.COMMAND; open(Open.MATH, "))"); return i + 2 }
                val argument = level.role == Role.ARGUMENT
                level.role = Role.ARGUMENT
                open(Open.CODE, ")"); fresh = true
                if (argument) levels.last().role = Role.ARGUMENT
                return i + 1
            }
            ch == ';' -> {
                var j = i + 1; while (j < line.length && line[j] in ";&") j++
                fresh = true; redirect = false
                if (level.cases > 0 && j > i + 1) { level.pattern = true; level.role = Role.ARGUMENT } else level.role = Role.COMMAND
                return j
            }
            ch == '<' || ch == '>' || ch == '&' && line.getOrNull(i + 1) == '>' -> return redirection(level, i)
            ch == '&' || ch == '|' -> { fresh = true; redirect = false; if (!level.pattern) level.role = Role.COMMAND; return i + 1 }
        }
        return word(level, i)
    }

    /** Fixes the color of a word when it starts, so its later pieces match. */
    private fun begin(level: Level) {
        if (!fresh) return
        fresh = false
        if (redirect) { level.kind = DroideHighlightKind.STRING; return }
        level.kind = when (level.role) {
            Role.COMMAND -> { level.role = Role.ARGUMENT; DroideHighlightKind.PARAMETER }
            Role.ARGUMENT -> DroideHighlightKind.STRING
            else -> DroideHighlightKind.NORMAL
        }
        if (level.open == Open.TEST) level.kind = DroideHighlightKind.NORMAL
    }

    private fun wordEnd(from: Int): Int {
        var j = from
        while (j < line.length && !line[j].isWhitespace() && line[j] !in ";&|()<>\"'$`") j += if (line[j] == '\\') 2 else 1
        return minOf(j, line.length)
    }

    private fun word(level: Level, i: Int): Int {
        val end = wordEnd(i)
        if (!fresh || redirect) { begin(level); add(i, end, level.kind); return end }
        val text = line.substring(i, end)
        val whole = end == line.length || line[end].isWhitespace() || line[end] in ";&|()<>"
        if (level.open == Open.ARRAY) level.role = Role.ARGUMENT
        if (whole && end < line.length && line[end] in "<>" && text.all(Char::isDigit)) { fresh = false; level.kind = DroideHighlightKind.NORMAL; return end }
        if (level.role == Role.COMMAND || level.role == Role.DECLARE) {
            val assigned = assignment.matchAt(line, i)
            if (assigned != null) {
                val value = assigned.range.last + 1
                fresh = false; level.kind = DroideHighlightKind.STRING
                if (line.getOrNull(value) == '(') { bracket(value); open(Open.ARRAY, ")"); fresh = true; return value + 1 }
                val valueEnd = wordEnd(value)
                add(value, valueEnd, literal(value, valueEnd) ?: DroideHighlightKind.STRING)
                return valueEnd
            }
        }
        val role = level.role
        begin(level)
        when (role) {
            Role.COMMAND -> return command(level, i, end, text, whole)
            Role.FUNCTION -> { add(i, end, DroideHighlightKind.FUNCTION); level.role = Role.COMMAND }
            Role.UNTIL_IN -> if (whole && text == "in") {
                add(i, end, DroideHighlightKind.CONTROL)
                level.role = Role.ARGUMENT
                if (level.casing) { level.casing = false; level.cases++; level.pattern = true }
            } else if (whole && text == "do") { add(i, end, DroideHighlightKind.CONTROL); level.role = Role.COMMAND }
            Role.DECLARE -> if (text.startsWith("-")) add(i, end, DroideHighlightKind.LANGUAGE)
            Role.ARGUMENT -> {
                if (level.pattern && whole && text == "esac") {
                    add(i, end, DroideHighlightKind.CONTROL); level.pattern = false; level.cases--; level.role = Role.COMMAND
                } else if (text.length > 1 && text[0] == '-' && !level.pattern && level.open == Open.CODE) {
                    val name = text.indexOf('=').let { if (it < 0) end else i + it }
                    add(i, name, DroideHighlightKind.LANGUAGE); add(name, end, DroideHighlightKind.STRING)
                } else add(i, end, literal(i, end).takeIf { whole } ?: DroideHighlightKind.STRING)
            }
        }
        return end
    }

    private fun literal(start: Int, end: Int): DroideHighlightKind? =
        DroideHighlightKind.NUMBER.takeIf { end > start && number.matchAt(line, start)?.range?.last == end - 1 }

    private fun command(level: Level, i: Int, end: Int, text: String, whole: Boolean): Int {
        if (whole) when (text) {
            "if", "then", "else", "elif", "fi", "while", "until", "do", "done", "esac", "time", "!", "coproc" -> {
                add(i, end, if (text == "!") DroideHighlightKind.OPERATOR else DroideHighlightKind.CONTROL)
                if (text == "esac" && level.cases > 0) level.cases--
                level.role = Role.COMMAND
                return end
            }
            "for", "select", "case" -> { add(i, end, DroideHighlightKind.CONTROL); level.role = Role.UNTIL_IN; level.casing = text == "case"; return end }
            "function" -> { add(i, end, DroideHighlightKind.KEYWORD); level.role = Role.FUNCTION; return end }
            "alias" -> { add(i, end, DroideHighlightKind.KEYWORD); level.role = Role.DECLARE; return end }
            "export", "declare", "typeset", "local", "readonly" -> { add(i, end, DroideHighlightKind.LANGUAGE); level.role = Role.DECLARE; return end }
            "{", "}" -> { bracket(i); level.role = if (text == "{") Role.COMMAND else Role.ARGUMENT; return end }
            "[", "[[" -> {
                bracket(i)
                open(Open.TEST, if (text == "[") "]" else "]]"); fresh = true
                return end
            }
        }
        val call = functionCall.matchAt(line, end)
        if (call != null) {
            add(i, end, DroideHighlightKind.FUNCTION)
            bracket(line.indexOf('(', end)); bracket(call.range.last)
            level.role = Role.COMMAND; fresh = true
            return call.range.last + 1
        }
        add(i, end, if (whole && text in builtins) DroideHighlightKind.FUNCTION else level.kind)
        return end
    }

    private fun scanTest(level: Level, i: Int): Int {
        if (fresh && line.startsWith(level.end, i) && line.getOrNull(i + level.end.length)?.let { it.isWhitespace() || it in ";&|)" } != false) {
            bracket(i); close(); return i + level.end.length
        }
        if (line[i] in ";&|()<>") { fresh = true; return i + 1 }
        val end = wordEnd(i)
        if (fresh) literal(i, end)?.let { add(i, end, it) }
        fresh = false
        return end
    }

    private fun scanMath(level: Level, i: Int): Int {
        val ch = line[i]
        when {
            ch == '$' -> return dollar(i, DroideHighlightKind.NORMAL)
            ch == '(' -> { level.depth++; bracket(i) }
            ch == ')' && level.depth > 0 -> { level.depth--; bracket(i) }
            ch == ')' -> { bracket(i); if (line.getOrNull(i + 1) == ')') { bracket(i + 1); close(); return i + 2 } }
            ch.isDigit() -> number.matchAt(line, i)?.let { add(i, it.range.last + 1, DroideHighlightKind.NUMBER); return it.range.last + 1 }
            ch.isLetter() || ch == '_' -> { var j = i; while (j < line.length && isName(line[j])) j++; return j }
        }
        return i + 1
    }

    private fun scanText(level: Level, i: Int): Int {
        var j = i
        while (j < line.length) {
            when (line[j]) {
                '"' -> { add(i, j + 1, DroideHighlightKind.STRING); close(); return j + 1 }
                '\\' -> { j += 2; continue }
                '`' -> { add(i, j, DroideHighlightKind.STRING); add(j, j + 1, DroideHighlightKind.OPERATOR); open(Open.CODE, "`"); fresh = true; return j + 1 }
                '$' -> if (startsVariable(j)) {
                    add(i, j, DroideHighlightKind.STRING)
                    level.kind = DroideHighlightKind.STRING
                    return dollar(j, DroideHighlightKind.CONSTANT)
                }
            }
            j++
        }
        add(i, line.length, DroideHighlightKind.STRING)
        return line.length
    }

    private fun startsVariable(at: Int): Boolean = line.getOrNull(at + 1)?.let { isName(it) || it in "({@*#?!$-" } == true

    /** `$name`, `$1`, `${...}`, `$(...)` or `$((...))`. [kind] colors the parameters of a script, such as `$1` and `$@`. */
    private fun dollar(i: Int, kind: DroideHighlightKind): Int {
        val next = line.getOrNull(i + 1)
        val special = if (kind == DroideHighlightKind.CONSTANT) kind else DroideHighlightKind.PARAMETER
        when {
            next == '(' -> {
                bracket(i + 1)
                if (line.getOrNull(i + 2) == '(') { bracket(i + 2); open(Open.MATH, "))"); return i + 3 }
                open(Open.CODE, ")"); fresh = true
                return i + 2
            }
            next == '{' -> {
                val end = parameter.matchAt(line, i)?.range?.last
                if (end != null) { add(i, end + 1, special); return end + 1 }
                open(Open.VARIABLE, "}")
                return i + 2
            }
            next == '\'' && kind != DroideHighlightKind.CONSTANT -> return singleQuote(i, i + 2, true)
            next == null -> return i + 1
            next.isDigit() || next in "@*#?!$-" -> { add(i, i + 2, special); return i + 2 }
        }
        var j = i + 1; while (j < line.length && isName(line[j])) j++
        return j
    }

    private fun scanVariable(i: Int): Int {
        when (line[i]) {
            '}' -> { levels.removeLast(); return i + 1 }
            '"' -> { add(i, i + 1, DroideHighlightKind.STRING); open(Open.TEXT, "\""); return i + 1 }
            '\'' -> {
                // An apostrophe is text here when the variable stands inside double quotes and nothing closes it.
                val end = line.indexOf('\'', i + 1)
                if (end > 0) { add(i, end + 1, DroideHighlightKind.STRING); return end + 1 }
            }
            '$' -> return dollar(i, DroideHighlightKind.PARAMETER)
            '\\' -> return minOf(i + 2, line.length)
        }
        return i + 1
    }

    private fun singleQuote(start: Int, from: Int, escapes: Boolean): Int {
        quoteEscapes = escapes
        return closeQuote(from, start)
    }

    private fun closeQuote(from: Int, start: Int = from): Int {
        var j = from
        while (j < line.length && line[j] != '\'') j += if (quoteEscapes && line[j] == '\\') 2 else 1
        quote = j >= line.length
        val end = if (quote) line.length else j + 1
        add(start, end, DroideHighlightKind.STRING)
        fresh = false
        return end
    }

    private fun redirection(level: Level, i: Int): Int {
        val here = heredoc.matchAt(line, i)
        if (here != null && openHeredoc(here)) { fresh = false; level.kind = DroideHighlightKind.NORMAL; return here.range.last + 1 }
        var j = i; while (j < line.length && line[j] in "<>&|") j++
        if (line.getOrNull(j) == '(') { bracket(j); begin(level); open(Open.CODE, ")"); fresh = true; return j + 1 }
        if (line[j - 1] == '&') { while (j < line.length && (line[j].isDigit() || line[j] == '-')) j++; fresh = true; return j }
        fresh = true; redirect = true
        return j
    }

    private fun openHeredoc(match: MatchResult): Boolean {
        val end = match.groupValues[3]
        if (end in unfinished || unfinished.size >= 32) return false
        val body = Heredoc(end, match.groupValues[1].isNotEmpty(), match.groupValues[2].isNotEmpty())
        for (next in row + 1 until lines.size) if (ends(lines[next], body)) { heredocs += body; return true }
        unfinished += end
        return false
    }

    private fun ends(line: String, body: Heredoc): Boolean = (if (body.indented) line.trimStart('\t', ' ') else line).trimEnd() == body.end

    private fun scanHeredoc(body: Heredoc) {
        if (ends(line, body)) { heredocs.removeFirst(); return }
        var from = 0
        var j = 0
        while (!body.quoted && j < line.length) {
            if (line[j] == '\\') { j += 2; continue }
            val end = if (line[j] == '$') plainVariable.matchAt(line, j)?.range?.last else null
            if (end == null) { j++; continue }
            add(from, j, DroideHighlightKind.STRING)
            j = end + 1; from = j
        }
        add(from, line.length, DroideHighlightKind.STRING)
    }

    private fun isName(char: Char) = char == '_' || char.isLetterOrDigit()

    private companion object {
        const val MAX_LEVELS = 64
        val assignment = Regex("""[A-Za-z_][\w-]*(?:\[[^]\s]*])?\+?=""")
        val number = Regex("""0[xX][0-9a-fA-F]+|[0-9]+(?:\.[0-9]+)*""")
        val functionCall = Regex("""[ \t]*\([ \t]*\)""")
        val parameter = Regex("""\$\{(?:[0-9]+|[@*#?!$-])}""")
        val plainVariable = Regex("""\$(?:\w+|\{\w+})""")
        val heredoc = Regex("""(?<!<)<<(-?)[ \t]*(["'\\]?)([A-Za-z_][\w.-]*)["']?""")
        val builtins = setOf(".", ":", "bg", "bind", "break", "builtin", "cd", "command", "compgen", "complete", "continue", "dirs", "disown", "echo", "enable", "eval", "exec",
            "exit", "false", "fc", "fg", "getopts", "hash", "help", "history", "jobs", "kill", "let", "logout", "popd", "printf", "pushd", "pwd", "read", "return", "set",
            "shift", "shopt", "source", "suspend", "test", "times", "trap", "true", "type", "ulimit", "umask", "unalias", "unset", "wait")
    }
}
