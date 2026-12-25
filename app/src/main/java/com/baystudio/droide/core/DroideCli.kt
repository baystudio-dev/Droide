package com.baystudio.droide.core

import java.io.File

object DroideCli {
    sealed interface Result {
        data class Open(val relativePath: String) : Result
        data class Run(val plan: RunPlan) : Result
        data class Pkg(val args: List<String>) : Result
        data class Err(val msg: String, val contributedFallbackAllowed: Boolean = true) : Result
    }

    fun handle(argv: List<String>, workDir: File): Result {
        if (argv.isEmpty()) return Result.Err("usage: droide open <path> | droide run <path> | droide pkg <cmd>")
        return when (argv[0]) {
            "open" -> {
                val rel = argv.getOrNull(1) ?: return Result.Err("droide open: path required")
                runCatching { PathSecurity.resolveWithin(workDir, rel) }.getOrElse { return Result.Err(it.message ?: "invalid path") }
                Result.Open(rel)
            }
            "run" -> {
                val rel = argv.getOrNull(1) ?: return Result.Err("droide run: path required")
                val f = runCatching { PathSecurity.resolveWithin(workDir, rel) }.getOrElse { return Result.Err(it.message ?: "invalid path") }
                if (!f.isFile) return Result.Err("droide run: file not found: $rel")
                val plan = runCatching { LanguageRegistry.runPlanFor(rel) }.getOrElse {
                    return Result.Err("droide run: ${it.message ?: "invalid source path"}")
                }
                    ?: return Result.Err("No safe runner for .${rel.substringAfterLast('.', "")} on Android")
                val configured = if (plan.pythonConfigurationIdentity != null) {
                    val selected = runCatching { ProjectPythonConfiguration.load(workDir) }.getOrElse {
                        return Result.Err("droide run: ${it.message}", contributedFallbackAllowed = false)
                    }
                    selected?.let {
                        plan.copy(steps = listOf(it.runArgv(rel)), display = "${it.interpreter} $rel",
                            pythonConfigurationIdentity = "sha256:${it.configSha256}")
                    } ?: plan
                } else if (plan.steps.singleOrNull()?.firstOrNull() == "sh") runCatching { declaredShell(f) }.getOrNull()?.let {
                    plan.copy(steps = listOf(it + plan.steps.single().drop(1)), display = "${it.joinToString(" ")} $rel")
                } ?: plan else plan
                Result.Run(configured)
            }
            "pkg", "plugin", "runtime", "process", "file", "ide" -> {
                Result.Pkg(argv)
            }
            else -> Result.Err("unknown command: ${argv[0]} (open|run|pkg|plugin|runtime|process|file|ide)")
        }
    }

    /** The shell and flags a script names in its first line, when it names one other than sh. */
    private fun declaredShell(file: File): List<String>? {
        val head = file.inputStream().use { input -> ByteArray(256).let { String(it, 0, input.read(it).coerceAtLeast(0), Charsets.ISO_8859_1) } }
        if (!head.startsWith("#!")) return null
        var words = head.drop(2).lineSequence().first().trim().split(' ', '\t').filter { it.isNotEmpty() }
        if (words.firstOrNull()?.substringAfterLast('/') == "env") words = words.drop(1).filterNot { it == "-S" }
        val shell = words.firstOrNull()?.substringAfterLast('/')?.takeIf { it in DECLARED_SHELLS } ?: return null
        return listOf(shell) + words.drop(1).filter { it.startsWith("-") }
    }
    private val DECLARED_SHELLS = setOf("bash", "zsh", "ksh", "mksh", "dash", "ash")

    fun parse(cmdline: String): List<String> {
        require(cmdline.length <= 16_384 && cmdline.none { it == '\u0000' || it == '\n' || it == '\r' }) { "Invalid CLI command" }
        val words = mutableListOf<String>()
        val word = StringBuilder()
        var quote: Char? = null
        var escaped = false
        var started = false
        fun finishWord() {
            if (!started) return
            require(words.size < 128 && word.length <= 4_096) { "CLI argument limit exceeded" }
            words += word.toString()
            word.setLength(0)
            started = false
        }
        for (character in cmdline) {
            when {
                escaped -> { word.append(character); escaped = false; started = true }
                character == '\\' && quote != '\'' -> { escaped = true; started = true }
                quote != null -> if (character == quote) quote = null else word.append(character)
                character == '\'' || character == '"' -> { quote = character; started = true }
                character.isWhitespace() -> finishWord()
                else -> { word.append(character); started = true }
            }
        }
        require(!escaped && quote == null) { "Unclosed CLI quote or escape" }
        finishWord()
        return if (words.firstOrNull() == "droide") words.drop(1) else words
    }
}
