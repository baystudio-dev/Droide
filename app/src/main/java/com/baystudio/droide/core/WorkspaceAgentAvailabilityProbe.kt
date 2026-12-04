package com.baystudio.droide.core

internal interface BatchExecutableResolver {
    suspend fun resolveExecutables(commands: List<String>): Map<String, String?>
}

internal suspend fun StdioProcessHost.lookupWorkspaceExecutables(commands: List<String>): Map<String, String?> {
    val names = commands.distinct()
    if (names.isEmpty()) return emptyMap()
    if (this is BatchExecutableResolver) return runSuspendCatching { resolveExecutables(names) }.getOrDefault(emptyMap())
    return names.associateWith { name -> runSuspendCatching { resolveExecutable(name) }.getOrNull() }
}

/** Presence only; ACP protocol and authentication are checked when the user starts a session. */
internal object WorkspaceAgentAvailabilityProbe {
    suspend fun inspect(host: StdioProcessHost): List<WorkspaceAgentAvailability> {
        val entries = WorkspaceAgentPluginCatalog.entries
        val paths = host.lookupWorkspaceExecutables(entries.flatMap { listOf(it.command, it.cliCommand) })
        return entries.map { spec -> WorkspaceAgentAvailability(spec, paths[spec.command], paths[spec.cliCommand]) }
    }
}
