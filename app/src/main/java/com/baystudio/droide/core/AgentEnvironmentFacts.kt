package com.baystudio.droide.core

import android.os.Build
import java.io.File
import java.time.LocalDate

/** What a new conversation needs to know about this phone. Nothing here runs a command. */
internal object AgentEnvironmentFacts {
    fun describe(terminal: ITerminalSession, workDir: File, today: LocalDate = LocalDate.now()): String {
        val session = (terminal as? ExecutionTerminalRouter)?.bindCommandSession() ?: terminal
        return describe((session as? TerminalEnvironmentIdentitySession)?.environmentProfile, workDir, today,
            Build.VERSION.RELEASE.orEmpty(), Build.SUPPORTED_ABIS?.firstOrNull().orEmpty())
    }

    fun describe(profile: TerminalManager.Profile?, workDir: File, today: LocalDate, android: String, abi: String): String =
        "\n\nENVIRONMENT: Today is $today. This is an Android${android.prefixed()} phone or tablet${if (abi.isEmpty()) "" else " with $abi"}. " +
            "Project folder: ${workDir.absolutePath}. Selected terminal: ${terminal(profile)}"

    private fun terminal(profile: TerminalManager.Profile?): String = when (profile) {
        TerminalManager.Profile.LOCAL_LINUX_ARM64 ->
            "Ubuntu ${GuestRuntimeProfiles.UBUNTU_24_04_GLIBC_ARM64.distributionVersion} ARM64 in PRoot, with glibc, bash and apt. Use linux-arm64/aarch64 downloads, not x86_64. " +
                "There is no systemd, kernel module or Docker daemon, and ports below 1024 are unavailable."
        TerminalManager.Profile.LOCAL -> "Android shell with bionic libc and toybox. Ordinary Linux binaries and apt are unavailable here."
        TerminalManager.Profile.LOCAL_QEMU -> "Alpine Linux guest with musl and apk."
        TerminalManager.Profile.DEVICE_ADB -> "shell of a connected Android device. Project files on this device are not there."
        null -> "none. Commands need an open Ubuntu terminal."
    }

    private fun String.prefixed() = if (isEmpty()) "" else " $this"
}
