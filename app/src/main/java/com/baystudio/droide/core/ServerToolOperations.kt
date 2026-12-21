package com.baystudio.droide.core

import android.content.Context
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*

/** A live, workspace-scoped view of the Ubuntu tabs. No global map of servers, PIDs or shell credentials. */
internal class ServerAccess(val tabs: () -> List<Tab>) {
    class Tab(val id: String, val selected: Boolean, val manager: TerminalServers, val current: () -> Boolean)

    companion object {
        fun forWorkspace(context: Context, root: File, snapshot: () -> TerminalManager.Snapshot) = ServerAccess {
            val view = snapshot()
            val project = AgentWorkspaceCommandPolicy.requireRoot(root)
            view.tabs.mapNotNull { tab ->
                if (tab.profile != TerminalManager.Profile.LOCAL_LINUX_ARM64) return@mapNotNull null
                val manager = when (val session = tab.session) {
                    is NativePtyTerminalSession -> if (session.diagnosticsWorkspace.canonicalFile == project) session.servers() else null
                    is TerminalSession -> if (session.diagnosticsWorkspace.canonicalFile == project) session.servers(context) else null
                    else -> null
                } ?: return@mapNotNull null
                Tab(tab.id, view.activeId == tab.id, manager) {
                    snapshot().tabs.any { it.id == tab.id && it.session === tab.session && it.profile == tab.profile }
                }
            }
        }
    }
}

/** Same controller, command approval and lifetime for native, MCP and terminal CLI callers. */
internal object ServerToolOperations {
    const val NAME = "server"
    const val EXTERNAL = "droide_server"
    private val fields = mapOf(
        "list" to emptySet(),
        "start" to setOf("tab_id", "command", "port", "https"),
        "check" to setOf("server_id", "port"),
        "status" to setOf("server_id"), "logs" to setOf("server_id"),
        "restart" to setOf("server_id"), "stop" to setOf("server_id"),
        "share" to setOf("server_id"), "unshare" to setOf("server_id"),
        "tunnel" to setOf("server_id", "ssh_destination", "remote_port"),
    )
    private val observations = setOf("list", "status", "logs", "tunnel")
    private const val STALE = "Server or tab changed. List servers again before acting."

    fun definition() = buildJsonObject {
        put("type", "function")
        put("function", buildJsonObject {
            put("name", NAME)
            put("description", "Manage Ubuntu servers in Droide Terminal > Ports & servers. Load skill droide-server. " +
                "list shows tabs. start runs a foreground command in the saved project with \$HOST and \$PORT on a free tab. " +
                "Use returned server_id for status, logs, check, restart, stop, share (one-time Wi-Fi confirmation), unshare or tunnel (instructions only). " +
                "check with port alone tests this phone. A TCP connection does not verify HTTP or remote access. Build/Edit required for actions.")
            put("parameters", buildJsonObject {
                put("type", "object")
                put("additionalProperties", false)
                put("required", buildJsonArray { add("operation") })
                put("properties", buildJsonObject {
                    put("operation", buildJsonObject { put("type", "string"); put("enum", JsonArray(fields.keys.map(::JsonPrimitive))) })
                    fun text(key: String, length: Int, help: String) = put(key, buildJsonObject {
                        put("type", "string"); put("maxLength", length); put("description", help)
                    })
                    text("tab_id", 80, "Optional start target from list. Defaults to selected Ubuntu tab.")
                    text("server_id", 64, "Exact run from list or start. Changes on restart.")
                    text("command", 2048, "start only. One trusted shell line. Use the supplied host and port. No secrets.")
                    text("ssh_destination", 256, "tunnel only. Optional user@host paired with remote_port.")
                    fun port(key: String, min: Int) = put(key, buildJsonObject {
                        put("type", "integer"); put("minimum", min); put("maximum", 65535)
                    })
                    port("port", 1); port("remote_port", 1024)
                    put("https", buildJsonObject { put("type", "boolean"); put("description", "Server already uses TLS.") })
                })
            })
        })
    }

    suspend fun execute(
        args: JsonObject, access: ServerAccess, root: File, mode: AgentMode, permissions: PermissionEngine,
        approvals: ApprovalManager, scope: String, provenance: AgentRequestProvenance,
        documents: WorkspaceDocumentAuthority?, current: () -> Boolean,
    ): String = withContext(Dispatchers.IO) {
        try {
            fun text(key: String, limit: Int): String {
                val value = args[key] as? JsonPrimitive
                require(value != null && value.isString && value.content.isNotBlank() &&
                    value.content.length <= limit && value.content.none { it.isISOControl() }) { "Missing or invalid $key" }
                return value.content
            }
            fun port(key: String, min: Int = 1024): Int {
                val value = args[key] as? JsonPrimitive
                return requireNotNull(value?.takeUnless { it.isString }?.intOrNull?.takeIf { it in min..65535 }) {
                    "$key must be an integer between $min and 65535"
                }
            }
            val op = text("operation", 16)
            val valid = requireNotNull(fields[op]) { "Unsupported server operation" }
            require(args.keys.all { it == "operation" || it in valid }) { "Unexpected field for $op" }
            val acts = op !in observations
            if (acts && mode != AgentMode.BUILD) return@withContext "DENIED: Server actions require Build or Edit mode."
            val job = currentCoroutineContext().job
            fun active() = job.isActive && current() && !provenance.isSubagent &&
                permissions.toolAllowed(NAME) && (!acts || permissions.toolAllowed("run_command"))
            if (!active()) return@withContext "DENIED: Server tool is unavailable for this request."
            val tabs = access.tabs()
            val manual = op == "check" && "port" in args
            require(!manual || "server_id" !in args) { "Use either port or server_id" }
            val run = if (op !in setOf("list", "start") && !manual) text("server_id", 64) else null
            val tabId = if ("tab_id" in args) text("tab_id", 80) else null
            val tab = when {
                op == "list" -> null
                run != null -> tabs.singleOrNull { it.manager.state.value.runId == run }
                tabId != null -> tabs.singleOrNull { it.id == tabId }
                else -> tabs.singleOrNull { it.selected }
            }
            if (op != "list" && tab == null) return@withContext "ERROR: No matching Ubuntu tab or server. Open an Ubuntu tab and list again."
            val before = tab?.manager?.state?.value
            val request = when (op) {
                "start" -> {
                    require(before?.busy == false) { "This tab already has a server. Select another idle Ubuntu tab." }
                    val https = args["https"] ?: JsonPrimitive(false)
                    require(https == JsonPrimitive(true) || https == JsonPrimitive(false)) { "https must be boolean" }
                    TerminalServers.Request(text("command", 2048), port("port"), https == JsonPrimitive(true))
                }
                "restart" -> requireNotNull(tab?.manager?.reviewedRequest(requireNotNull(run))) { STALE }
                else -> null
            }
            val network = if (op == "share") requireNotNull(tab?.manager?.wifi?.current()) {
                "A private Wi-Fi address is required for LAN sharing"
            } else null
            val localPort = if (manual) port("port", 1) else null
            val action = if (acts) "shell" else "read"
            val resource = request?.command ?: "server:$op:" + (localPort?.toString() ?: run ?: "workspace")
            // The same checks as run_command, reviewed together in one approval.
            val checks = listOf(action to resource) + request?.let { containment(it, root) }.orEmpty()
            fun decide() = checks.maxOf { (kind, target) -> permissions.decide(kind, target, scope) }
            val policy = decide()
            fun validOwner(): Boolean {
                if (!active()) return false
                val livePolicy = decide()
                if (livePolicy == PermEffect.DENY || policy == PermEffect.ALLOW && livePolicy == PermEffect.ASK) return false
                if (tab == null) return true
                val live = tab.manager.state.value
                return tab.current() && (manual || live.runId == before?.runId) &&
                    (op != "unshare" || live.sharing == before?.sharing && !live.changing) &&
                    (op != "share" || live.ready && live.target == before?.target && live.sharing == null && !live.changing)
            }
            if (policy == PermEffect.DENY || !validOwner()) return@withContext "DENIED: Policy or server state prevents $op."
            // A session shell grant does not grant access to the LAN or to potentially sensitive logs.
            if (policy == PermEffect.ASK || op == "share" || op == "logs") {
                val detail = buildString {
                    append("Droide · Ubuntu · ").append(tab?.id ?: "workspace")
                    (request?.port ?: localPort ?: before?.port)?.let { append(" · port ").append(it) }
                    if (request != null) append("\nRun in the saved project until stopped or the tab closes.\n").append(request.command)
                    if (network != null) append("\nAllow devices on this Wi-Fi subnet to reach ").append(network.host)
                        .append(":").append(before?.port).append(" without a Droide password. Check the app's access rules and served files.")
                    if (op == "logs") append("\nSend recent output to the agent. Logs may contain private information.")
                    if (op == "restart" || op == "stop") append("\nExisting clients will be disconnected.")
                }
                val decision = approvals.requestApproval(kind = "server", summary = "Ubuntu server · $op",
                    detail = detail, action = action, resource = resource, permissionScope = scope,
                    provenance = provenance, approvalSessionId = "", isStillCurrent = ::validOwner)
                if (decision != ApprovalDecision.Approved) return@withContext "DENIED: Server $op was not approved."
            }
            job.ensureActive()
            if (!validOwner()) return@withContext "DENIED: Server or permission changed during approval."
            if (op == "list") return@withContext buildJsonObject {
                put("tabs", buildJsonArray { tabs.filter { it.current() }.forEach { add(snapshot(it, it.manager.state.value)) } })
            }.toString()
            requireNotNull(tab)
            val server = tab.manager
            if (localPort != null) {
                val wifi = server.wifi.current()
                val probe = buildJsonObject {
                    put("port", localPort)
                    put("loopback_tcp", TerminalPorts.check(TerminalPorts.localhost, localPort).name)
                    if (wifi != null && wifi == server.wifi.current()) {
                        put("wifi_ip", wifi.host)
                        put("wifi_tcp", TerminalPorts.check(wifi.ip, localPort).name)
                    }
                    put("peer_access", "unverified")
                }
                check(validOwner()) { STALE }
                return@withContext probe.toString()
            }
            if (request != null) AgentEditPersistence.commandBlocker(documents)?.let { return@withContext it }
            val disk = if (request != null) AgentDiskExecutionState.capture(documents) else null
            // Serialize each state transition with the UI. Never hold this monitor across suspension.
            fun <T> pinned(block: () -> T): T = synchronized(server) {
                check(validOwner()) { STALE }
                block()
            }
            val response = when (op) {
                "start", "restart" -> {
                    if (op == "restart") {
                        val previous = pinned {
                            // A user stopping the server while approval is pending cancels this restart.
                            check(server.state.value.phase != TerminalServers.Phase.STOPPING &&
                                (before?.busy != true || server.state.value.busy)) { STALE }
                            server.stop()
                        }
                        if (previous != null) require(withTimeoutOrNull(8000) { previous.join(); true } == true) {
                            "Server is still stopping. Inspect status before retrying."
                        }
                    }
                    val newId = pinned {
                        job.ensureActive()
                        check(server.start(requireNotNull(request))) { "Server could not start. Check status before retrying." }
                        requireNotNull(server.state.value.runId)
                    }
                    val after = settle(server, newId) { it.ready || it.phase == TerminalServers.Phase.EXITED }
                    val result = snapshot(tab, after, disk?.dirtyCount)
                    when {
                        after.phase == TerminalServers.Phase.EXITED -> "ERROR: Server exited. Inspect logs. $result"
                        !after.ready -> "SERVER_STARTING $result"
                        else -> result.toString()
                    }
                }
                "stop" -> {
                    val previous = pinned { server.stop() }
                    if (previous != null) require(withTimeoutOrNull(8000) { previous.join(); true } == true) {
                        "Stop pending. Check status again."
                    }
                    val after = pinned { server.state.value }
                    check(after.phase == TerminalServers.Phase.EXITED && after.issue != TerminalServers.Issue.CLEANUP) {
                        "Server shutdown could not be confirmed."
                    }
                    snapshot(tab, after).toString()
                }
                "share", "unshare" -> {
                    if (op == "share") {
                        require(server.wifi.current() == network) { "Wi-Fi changed. Request fresh approval." }
                        pinned {
                            require(server.share(requireNotNull(before?.target), requireNotNull(network))) { STALE }
                        }
                    } else pinned { server.unshare() }
                    val after = settle(server, requireNotNull(run)) { !it.changing }
                    val result = snapshot(tab, after)
                    if (after.changing || (op == "share") != (after.sharing != null)) "ERROR: Sharing change unconfirmed. $result"
                    else result.toString()
                }
                "check" -> {
                    server.recheck(requireNotNull(run))
                    snapshot(tab, pinned { server.state.value }).toString()
                }
                "logs" -> {
                    val output = pinned { server.logs() }
                    buildJsonObject {
                        put("server_id", run)
                        put("untrusted_log_tail", sanitized(output))
                    }.toString()
                }
                "tunnel" -> {
                    val state = pinned { server.state.value }
                    require(state.ready && state.phase == TerminalServers.Phase.ACTIVE) { "Check the local server first" }
                    val recipe = ServerTunnel(requireNotNull(state.target), state.https)
                    buildJsonObject {
                        put("executed", false)
                        if ("ssh_destination" in args || "remote_port" in args) {
                            put("ssh", requireNotNull(recipe.ssh(text("ssh_destination", 256), port("remote_port"))) {
                                "Expected user@host and a valid VPS port"
                            })
                        } else put("cloudflare", recipe.cloudflare)
                    }.toString()
                }
                else -> snapshot(tab, pinned { server.state.value }).toString()
            }
            job.ensureActive()
            check(active() && tab.current() && decide() != PermEffect.DENY) {
                "Server request ended. Inspect status before retrying."
            }
            response
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: java.io.IOException) {
            "ERROR: Could not verify the saved workspace. Check the current project before retrying."
        } catch (invalid: IllegalArgumentException) {
            "ERROR: " + (invalid.message ?: "Invalid server arguments")
        } catch (failure: IllegalStateException) {
            "ERROR: " + (failure.message ?: "Server request expired")
        }
    }

    private val supplied = Regex("""\$(?:(?:HOST|PORT)\b|\{(?:HOST|PORT)\})""")

    /** Droide sets HOST and PORT, so using them is not dynamic. A command naming them elsewhere is checked as written. */
    private fun containment(request: TerminalServers.Request, root: File): List<Pair<String, String>> {
        val known = supplied.replace(request.command) { if ("HOST" in it.value) "127.0.0.1" else request.port.toString() }
        val renamed = known.filterNot { it in "'\"\\" }.let { "HOST" in it || "PORT" in it }
        val result = ShellContainmentPreflight.analyze(if (renamed) request.command else known, root, root)
        return result.externalDirectories.map { "external_directory" to it } + if (result.requiresShellEscape)
            listOf("shell_escape" to ShellContainmentPreflight.shellEscapeResource(request.command)) else emptyList()
    }

    private suspend fun settle(server: TerminalServers, run: String,
        until: (TerminalServers.State) -> Boolean): TerminalServers.State {
        val state = withTimeoutOrNull(2500) { server.state.first { it.runId != run || until(it) } } ?: server.state.value
        check(state.runId == run) { STALE }
        return state
    }

    private fun snapshot(tab: ServerAccess.Tab, state: TerminalServers.State, dirty: Int? = null) = buildJsonObject {
        put("tab_id", tab.id); put("selected", tab.selected); put("phase", state.phase.name)
        state.runId?.let { put("server_id", it) }
        state.port?.let { put("port", it) }
        put("tcp_ready", state.ready); put("sharing", state.sharing != null)
        state.localUrl?.let { put("local_url", it) }
        state.lanUrl?.let { put("wifi_url", it) }
        state.exit?.let { put("exit_code", it) }
        state.issue?.let { put("issue", it.name) }
        if (dirty != null) { put("source", "saved_project"); put("unsaved_buffers_excluded", dirty) }
    }

    private val secret = Regex("""(?i)((?:password|passwd|token|authorization|cookie|secret)\s*[:=]\s*)[^\r\n]+""")
    private fun sanitized(raw: String): String {
        val plain = Ansi.strip(raw).filter { !it.isISOControl() || it == '\n' || it == '\t' }
        val safe = secret.replace(ProviderFailure.redact(plain), "$1[redacted]").takeLast(4096)
        return if (safe.firstOrNull()?.isLowSurrogate() == true) safe.drop(1) else safe
    }
}
