package com.baystudio.droide.core

import java.util.Locale

/** Explains why Ubuntu did not start: a frozen kernel, a time limit and a failed step need different help. */
internal object UbuntuGuestDiagnosis {
    const val FORK_LIMIT_MS = 10_000L
    private const val STEP = "droide-step="

    /** The checks print nothing when they fail, so each step is announced before it runs. */
    val BOOTSTRAP_CHECK = listOf(
        "shell" to "cd . && /bin/pwd -P >/dev/null",
        "apt-get" to "test -x /usr/bin/apt-get",
        "dpkg" to "test \"\$(/usr/bin/dpkg --print-architecture)\" = arm64",
        "certificates" to "test -s /etc/ssl/certs/ca-certificates.crt",
    ).joinToString(" && ") { (step, check) -> "echo $STEP$step && $check" }

    val kernel: String get() = System.getProperty("os.version").orEmpty().ifBlank { "unknown" }

    fun describe(result: ExecResult, elapsedMs: Long, kernel: String = this.kernel): String {
        val (steps, output) = result.output.lines().partition { it.startsWith(STEP) }
        val seconds = String.format(Locale.ROOT, "%.1f", elapsedMs / 1_000.0)
        return listOfNotNull(
            if (result.timedOut) "no answer after $seconds s" else "exit code ${result.exitCode} after $seconds s",
            steps.lastOrNull()?.let { "step ${it.removePrefix(STEP)}" },
            "kernel $kernel",
            output.joinToString("\n").trim().ifEmpty { null },
        ).joinToString(", ")
    }

    /**
     * Some 4.14 kernels restart fork forever under ptrace. A single program still runs there,
     * which tells them apart from a phone that is only slow. Returns what the frozen run printed.
     */
    suspend fun frozenFork(run: suspend (script: String) -> ExecResult): String? {
        val forked = run("echo one | cat")
        if (!forked.timedOut || run("echo one").exitCode != 0) return null
        return forked.output.trim()
    }
}
