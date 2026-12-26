package com.baystudio.droide.core

import android.os.SystemClock
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE

/** A private backing store outside the guest rootfs; Android's /dev has no usable POSIX shm. */
internal object UbuntuRuntimeFilesystem {
    private const val SHARED_MEMORY = "runtime-shm"
    private const val CPU_STATISTICS = "runtime-proc-stat"
    private const val ALREADY_EXISTS = 17
    private val descriptorAliases = listOf(
        "/proc/self/fd" to "/dev/fd",
        "/proc/self/fd/0" to "/dev/stdin",
        "/proc/self/fd/1" to "/dev/stdout",
        "/proc/self/fd/2" to "/dev/stderr",
    )

    fun bindings(
        appFiles: File, missingStatistics: () -> String? = ::missingStatistics,
        hostPathExists: (String) -> Boolean = { File(it).exists() },
    ): List<String> {
        require(':' !in appFiles.absolutePath) { "Runtime path cannot be represented by a PRoot bind" }
        AnchoredWorkspaceFiles(appFiles).use { root ->
            if (root.kind(SHARED_MEMORY) == AnchoredWorkspaceFiles.Kind.ABSENT) {
                val created = root.createDirectory(SHARED_MEMORY)
                check(created.durable || created.error == ALREADY_EXISTS) { "Cannot prepare Linux shared-memory storage" }
            }
            check(root.kind(SHARED_MEMORY) == AnchoredWorkspaceFiles.Kind.DIRECTORY) {
                "Linux shared-memory storage is not a private directory"
            }
        }
        return buildList {
            addAll(listOf("-b", "${File(appFiles, SHARED_MEMORY).absolutePath}:/dev/shm"))
            // Both devices use the kernel CSPRNG; avoid legacy entropy-pool waits in guest clients.
            addAll(listOf("-b", "/dev/urandom:/dev/random"))
            missingStatistics()?.let { text ->
                val file = File(appFiles, CPU_STATISTICS)
                if (publish(file, text)) addAll(listOf("-b", "${file.absolutePath}:/proc/stat"))
            }
            descriptorAliases.forEach { (source, destination) ->
                if (!hostPathExists(destination)) addAll(listOf("-b", "$source:$destination"))
            }
        }
    }

    /** Android closes /proc/stat to apps. Node then counts no processors, which stops npm 9 mid-install, and ps fails. */
    private fun missingStatistics(): String? {
        val readable = try { File("/proc/stat").bufferedReader().use { it.readLine() }?.startsWith("cpu") == true }
        catch (_: IOException) { false }
        return if (readable) null else cpuStatistics(Runtime.getRuntime().availableProcessors(),
            (System.currentTimeMillis() - SystemClock.elapsedRealtime()) / 1000)
    }

    /** The processor count and boot time are real. The load is unknown, so every processor is reported idle. */
    internal fun cpuStatistics(processors: Int, bootSeconds: Long): String = buildString {
        append("cpu  0 0 0 ${processors * 100} 0 0 0 0 0 0\n")
        repeat(processors) { append("cpu$it 0 0 0 100 0 0 0 0 0 0\n") }
        append("intr 0\nctxt 0\nbtime $bootSeconds\nprocesses 0\nprocs_running 1\nprocs_blocked 0\n")
    }

    /** Running shells read the file by path, so it is replaced whole. A failure leaves the launch as it was without it. */
    private fun publish(file: File, text: String): Boolean = try {
        if (!file.isFile || file.readText() != text) {
            val pending = File.createTempFile("$CPU_STATISTICS-", null, file.parentFile)
            try { pending.writeText(text); Files.move(pending.toPath(), file.toPath(), ATOMIC_MOVE) }
            finally { pending.delete() }
        }
        true
    } catch (_: IOException) { false }
}
