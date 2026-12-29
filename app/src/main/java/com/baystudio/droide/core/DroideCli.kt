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
                } else withScriptOptions(plan, f, rel)
                Result.Run(configured)
            }
            "pkg", "plugin", "runtime", "process", "file", "ide", "send" -> {
                Result.Pkg(argv)
            }
            else -> Result.Err("unknown command: ${argv[0]} (open|run|pkg|plugin|runtime|process|file|ide|send)")
        }
    }

    private fun withScriptOptions(plan: RunPlan, file: File, path: String): RunPlan {
        val step = plan.steps.singleOrNull() ?: return plan
        val default = step.firstOrNull() ?: return plan
        if (default != "sh" && default != "bash" && default != "zsh") return plan
        val declared = runCatching { declaredShell(file) }.getOrNull() ?: return plan
        // A .sh file may select a supported interpreter. Explicit .bash/.zsh extensions
        // keep their own interpreter, but still honor the matching interpreter's options.
        if (default != "sh" && default != declared.first()) return plan
        return plan.copy(steps = listOf(declared + step.drop(1)), display = "${declared.joinToString(" ")} $path")
    }

    /** Read only a bounded prefix. Never evaluate the first line or interpolate the script path. */
    private fun declaredShell(file: File): List<String>? {
        val head = file.inputStream().use { input -> ByteArray(256).let { String(it, 0, input.read(it).coerceAtLeast(0), Charsets.ISO_8859_1) } }
        if (!head.startsWith("#!")) return null
        var words = head.drop(2).lineSequence().first().trim().split(' ', '\t').filter { it.isNotEmpty() }
        if (words.firstOrNull()?.substringAfterLast('/') == "env") {
            words = words.drop(if (words.getOrNull(1) == "-S") 2 else 1)
        }
        val shell = words.firstOrNull()?.substringAfterLast('/')?.takeIf { it in DECLARED_SHELLS } ?: return null
        val command = mutableListOf(shell)
        var index = 1
        while (index < words.size) {
            val flag = words[index++]
            if (flag == "--") { command += flag; break }
            if (flag.startsWith("--")) {
                if (flag !in SHELL_SWITCHES) break
            } else {
                if (flag.length < 2 || flag.first() !in "-+" || !flag.drop(1).all { it in "abefhiklmnoprtuvxBCEHOPT" }) break
                // -o takes an operand, including when grouped with other flags (-euo pipefail).
                if ('o' in flag || 'O' in flag) {
                    val option = words.getOrNull(index)
                    if (flag.indexOfAny(charArrayOf('o', 'O')) != flag.lastIndex || option == null || !SHELL_OPTION.matches(option)) break
                    command += flag
                    command += option
                    index++
                    continue
                }
            }
            command += flag
        }
        return command
    }
    private val SHELL_OPTION = Regex("[a-zA-Z][a-zA-Z0-9_-]*")
    private val SHELL_SWITCHES = setOf("--noprofile", "--norc", "--posix", "--restricted", "--verbose", "--login")
    private val DECLARED_SHELLS = setOf("sh", "bash", "zsh", "ksh", "mksh", "dash", "ash")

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
