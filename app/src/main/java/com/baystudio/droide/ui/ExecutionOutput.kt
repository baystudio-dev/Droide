package com.baystudio.droide.ui

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.baystudio.droide.core.AndroidDevelopmentManager
import com.baystudio.droide.core.BuildDiagnostic
import com.baystudio.droide.core.BuildRunDebugCoordinator
import com.baystudio.droide.core.RunnerExecutionResult
import com.baystudio.droide.core.runSuspendCatching
import java.io.File

/** Latest Run, Build and Lint result of one workspace. Work that outlives its screen still reports here. */
@Stable
internal class ExecutionOutput {
    enum class Show { OUTPUT_PANEL, PROBLEMS, DEBUGGER }
    class Outcome(val message: String?, val show: Show? = null)

    var title by mutableStateOf("Android Output")
    var text by mutableStateOf("")
    var diagnostics by mutableStateOf<List<BuildDiagnostic>>(emptyList())
    var apk by mutableStateOf<File?>(null)
    var runText by mutableStateOf<String?>(null)
    var runPath by mutableStateOf<String?>(null)
    var sheetOpen by mutableStateOf(false)

    /** Still has to be announced; whichever screen is current takes it once. */
    var outcome by mutableStateOf<Outcome?>(null)

    suspend fun build(title: String, action: suspend () -> AndroidDevelopmentManager.BuildResult) {
        runSuspendCatching { action() }.onSuccess { result ->
            publish(title, result)
            outcome = if (result.success) {
                val artifacts = if (result.localArtifacts.isEmpty()) "" else " · ${result.localArtifacts.size} artifact(s)"
                Outcome("$title succeeded in ${"%.1f".format(result.durationMs / 1000.0)}s$artifacts")
            } else failedBuild(result, "$title failed (exit ${result.exitCode}) · ${result.diagnostics.size} problem(s)")
        }.onFailure { error ->
            show(title, error.stackTraceToString().takeLast(300_000))
            outcome = Outcome("$title failed: ${error.userMessage()}")
        }
    }

    suspend fun runFile(path: String, inSheet: Boolean, action: suspend () -> RunnerExecutionResult) {
        runSuspendCatching { action() }.onSuccess { result ->
            val status = when {
                result.timedOut -> "Timed out"
                result.exitCode != null -> "Exit ${result.exitCode}"
                else -> "Could not start"
            }
            runText = result.output
            runPath = path
            title = "Run: ${path.substringAfterLast('/')} · $status"
            text = result.output
            if (inSheet) sheetOpen = true else outcome = Outcome(null, Show.OUTPUT_PANEL)
        }.onFailure { outcome = Outcome("Run failed: ${it.message}") }
    }

    suspend fun lint(path: String, action: suspend () -> RunnerExecutionResult) {
        runSuspendCatching { action() }.onSuccess { result ->
            show(if (path.endsWith(".go", true)) "Go vet: ${path.substringBeforeLast('/', ".")}"
                else "Lint: ${path.substringAfterLast('/')}", result.output)
        }.onFailure { outcome = Outcome("Lint failed: ${it.message}") }
    }

    suspend fun debug(action: suspend () -> BuildRunDebugCoordinator.AndroidDebugResult) {
        runSuspendCatching { action() }.onSuccess { result ->
            publish("Android: Debug App", result.build)
            apk = result.apk
            outcome = Outcome("Attached ${result.configuration.name} to PID ${result.launch.pid}", Show.DEBUGGER)
        }.onFailure {
            outcome = Outcome("Android debug failed: ${it.message}",
                Show.DEBUGGER.takeIf { _ -> it.message?.contains("DAP adapter", ignoreCase = true) == true })
        }
    }

    suspend fun installAndRun(action: suspend () -> BuildRunDebugCoordinator.AndroidRunResult) {
        runSuspendCatching { action() }.onSuccess { result ->
            val build = result.build
            if (build != null) publish("Android: Install & Run", build)
            result.apk?.let { apk = it }
            outcome = when {
                result.launchMessage != null -> Outcome(result.launchMessage)
                build?.success == false -> failedBuild(build, "Install/Run stopped because the debug build failed")
                else -> Outcome("No installable debug APK was produced")
            }
        }.onFailure { outcome = Outcome("Install/Run failed: ${it.message}") }
    }

    fun show(title: String, text: String) {
        this.title = title
        this.text = text
        sheetOpen = true
    }

    private fun publish(title: String, result: AndroidDevelopmentManager.BuildResult) {
        this.title = title
        text = result.output
        diagnostics = result.diagnostics
        result.localArtifacts.firstOrNull { it.extension.equals("apk", ignoreCase = true) }?.let { apk = it }
    }

    private fun failedBuild(result: AndroidDevelopmentManager.BuildResult, message: String): Outcome {
        sheetOpen = result.diagnostics.isEmpty()
        return Outcome(message, Show.PROBLEMS.takeIf { result.diagnostics.isNotEmpty() })
    }
}
