package com.baystudio.droide.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ServerToolOperationsTest {
    @get:Rule val admission: org.junit.rules.TestRule = ApplicationWorkAdmissionFixture()

    private class Child(address: String, port: Int) : HostedStdioProcess {
        private val server = ServerSocket(port, 12, InetAddress.getByName(address))
        private val done = CompletableDeferred<Int>()
        override val stdin = ByteArrayOutputStream()
        override val stdout = ByteArrayInputStream(("X".repeat(6500) +
            "\u001B[32mOK\u001B[0m\npassword=not-for-agent\nBearer aaabbbcccddd\nuntrusted-text").toByteArray())
        override val stderr = ByteArrayInputStream(byteArrayOf())
        override val isAlive get() = !done.isCompleted
        override val exitCode get() = if (isAlive) null else 0
        override suspend fun awaitExit() = done.await()
        override fun close() { server.close(); done.complete(0) }
    }

    private class Lab(private val scope: CoroutineScope) {
        val lan = WifiLan(9L, "wlan0", InetAddress.getByName("192.168.54.23") as Inet4Address, 24)
        val network = MutableStateFlow<WifiLan?>(lan)
        val wifi = object : ServerWifi {
            override val changes = network
            override fun current() = changes.value
        }
        val starts = AtomicInteger()
        val leases = AtomicInteger()
        private fun manager() = TerminalServers(scope, wifi, { ready, _ ->
            leases.incrementAndGet(); ready(); AutoCloseable { leases.decrementAndGet() }
        }) { _, request, host ->
            starts.incrementAndGet()
            Child(host, request.port)
        }
        val a = manager()
        val b = manager()
        @Volatile var selected = "a"
        @Volatile var attached = true
        val access = ServerAccess { listOf(ServerAccess.Tab("a", selected == "a", a) { attached },
            ServerAccess.Tab("b", selected == "b", b) { attached }) }
        val port = ServerSocket(0, 1, TerminalPorts.localhost).use { it.localPort }
        val start = buildJsonObject {
            put("operation", "start"); put("port", port)
            put("command", "exec test-serve --host \"\$HOST\" --port \"\$PORT\"")
        }
        suspend fun close() {
            a.close()?.join(); b.close()?.join()
            assertEquals(0, leases.get())
        }
    }

    private fun operation(op: String, id: String? = null) = buildJsonObject {
        put("operation", op); id?.let { put("server_id", it) }
    }
    private fun native(f: ExternalIdeFixture, lab: Lab, mode: AgentMode = AgentMode.BUILD,
        policy: PermissionEngine = f.permissions) =
        agentWorkflowContext(f.root, documents = f.documents, mode = mode, permissions = policy).apply {
            serverAccess = lab.access
            serverRequestCurrent = { f.ownerOpen }
        }
    private suspend fun AgentTools.Ctx.call(args: JsonObject) = AgentTools.execute("server", args, this)
    private fun JsonObject.str(key: String) = getValue(key).jsonPrimitive.content
    private fun result(raw: String) = Json.parseToJsonElement(raw.substringAfterLast('\n')).jsonObject
    private suspend fun ApprovalManager.review() = withTimeout(4000) { pending.first { it != null }!! }

    @Test fun nativeCliAndAcpManageTheSameVisibleServerWithoutFollowingTabSwitches() = runBlocking<Unit> {
        val lab = Lab(this)
        try {
            ExternalIdeFixture(includeSkills = true, servers = lab.access).use { f ->
                val ctx = native(f, lab)
                val definition = f.provider.definitions.single { it.jsonObject["name"] == JsonPrimitive("droide_server") }.jsonObject
                assertEquals(JsonPrimitive(false), definition.getValue("annotations").jsonObject["readOnlyHint"])
                assertEquals(JsonPrimitive(true), definition.getValue("annotations").jsonObject["destructiveHint"])
                val initial = result(ctx.call(operation("list"))).getValue("tabs").jsonArray
                assertEquals(2, initial.size)
                val first = result(ctx.call(lab.start))
                val id = first.str("server_id")
                assertEquals("a", first.str("tab_id")); assertEquals("1", first.str("unsaved_buffers_excluded"))
                assertEquals("true", first.str("tcp_ready")); assertEquals("false", first.str("sharing"))
                assertEquals(id, lab.a.state.value.runId)
                assertFalse(first.toString().contains("test-serve"))
                lab.selected = "b"
                val cli = DroideCliTool(unusedIdePackages(), f.binding.workspaceId)
                suspend fun cli(args: JsonObject) = cli.executeResult(listOf("ide", "call", "droide_server", args.toString()))
                assertEquals(id, result(cli(operation("status", id)).stdout).str("server_id"))
                val restart = cli(operation("restart", id))
                assertEquals(restart.stderr, 0, restart.exitCode)
                val next = result(restart.stdout).str("server_id")
                assertNotEquals(id, next)
                assertNotEquals(0, cli(operation("stop", id)).exitCode)
                assertTrue(lab.a.state.value.ready); assertFalse(lab.b.state.value.busy)
                assertEquals("true", result(ctx.call(operation("check", next))).str("tcp_ready"))
                val session = AcpBrowserSession(currentCoroutineContext().job)
                try {
                    val binding = ExternalIdeToolRegistry.forAcp(f.binding, session)
                    suspend fun acp(op: String) = ExternalIdeToolRegistry.callResult(binding.workspaceId,
                        binding.token, "droide_server", operation(op, next)).text
                    assertTrue(runCatching { acp("stop") }.isFailure)
                    session.begin("chat", WorkspaceAgentMode.PLAN)
                    assertEquals(next, result(acp("status")).str("server_id"))
                    assertTrue(AgentToolResultSemantics.parseAnnotation(acp("stop"))!!.isFailure)
                    assertTrue(lab.a.state.value.ready)
                    session.begin("chat", WorkspaceAgentMode.EDIT)
                    assertEquals("EXITED", result(acp("stop")).str("phase"))
                    assertEquals(2, lab.starts.get()); assertEquals(0, lab.leases.get())
                } finally { session.close() }
            }
        } finally { lab.close() }
    }

    @Test fun logsNeedOneOffApprovalAndNeverEnterStatusOrRecipeOutput() = runBlocking<Unit> {
        val lab = Lab(this)
        try {
            ExternalIdeFixture().use { f ->
                val ctx = native(f, lab)
                val start = result(ctx.call(lab.start))
                val id = start.str("server_id")
                val pending = async { ctx.call(operation("logs", id)) }
                val review = ctx.approvals.review()
                assertFalse(review.canAllowForSession)
                assertFalse(review.detail.contains("not-for-agent"))
                ctx.approvals.resolve(true)
                val logs = result(pending.await()).str("untrusted_log_tail")
                assertTrue(logs.length <= 4096 && logs.contains("untrusted-text"))
                assertFalse(logs.contains("not-for-agent")); assertFalse(logs.contains("aaabbbcccddd"))
                assertFalse(logs.contains('\u001B'))
                assertFalse(ctx.call(operation("status", id)).contains("untrusted-text"))
                val cf = result(ctx.call(operation("tunnel", id)))
                assertEquals("false", cf.str("executed")); assertTrue(cf.str("cloudflare").endsWith(start.str("local_url")))
                val ssh = operation("tunnel", id) + mapOf("ssh_destination" to JsonPrimitive("me@vps.test"),
                    "remote_port" to JsonPrimitive(8080))
                assertTrue(result(ctx.call(JsonObject(ssh))).str("ssh").contains("-R 127.0.0.1:8080:"))
                assertTrue(ctx.call(JsonObject(ssh + ("ssh_destination" to JsonPrimitive("a@host;id")))).startsWith("ERROR"))
                assertNull(lab.a.state.value.sharing)
                val second = async { ctx.call(operation("logs", id)) }
                ctx.approvals.review(); ctx.approvals.resolve(false)
                assertTrue(second.await().startsWith("DENIED"))
            }
        } finally { lab.close() }
    }

    @Test fun sharingRequiresFreshApprovalEvenWithShellAllowAndRejectsChangedNetwork() = runBlocking<Unit> {
        val lab = Lab(this)
        try {
            ExternalIdeFixture().use { f ->
                val ctx = native(f, lab)
                val id = result(ctx.call(lab.start)).str("server_id")
                val first = async { ctx.call(operation("share", id)) }
                val review = ctx.approvals.review()
                assertFalse(review.canAllowForSession)
                assertTrue(review.detail.contains(lab.lan.host))
                ctx.approvals.resolve(false)
                assertTrue(first.await().startsWith("DENIED"))
                val second = async { ctx.call(operation("share", id)) }
                ctx.approvals.review()
                lab.network.value = lab.lan.copy(handle = 10)
                ctx.approvals.resolve(true)
                assertTrue(second.await().contains("Wi-Fi changed"))
                assertNull(lab.a.state.value.sharing)
                assertTrue(lab.a.state.value.ready)
            }
        } finally { lab.close() }
    }

    @Test fun staleApprovalCannotStopAReplacementOrReadItsLogs() = runBlocking<Unit> {
        val lab = Lab(this)
        try {
            ExternalIdeFixture().use { f ->
                val ctx = native(f, lab)
                val id = result(ctx.call(lab.start)).str("server_id")
                val pending = async { ctx.call(operation("logs", id)) }
                ctx.approvals.review()
                lab.a.restart()
                withTimeout(4000) { lab.a.state.first { it.ready } }
                ctx.approvals.resolve(true)
                assertTrue(pending.await().startsWith("DENIED"))
                assertTrue(ctx.call(operation("restart", id)).startsWith("ERROR"))
                assertTrue(ctx.call(operation("stop", id)).startsWith("ERROR"))
                assertEquals(2, lab.starts.get()); assertTrue(lab.a.state.value.ready)
            }
        } finally { lab.close() }
    }

    @Test fun acpTurnCancellationAndPolicyDenialsPrecedeLaunch() = runBlocking<Unit> {
        val lab = Lab(this)
        val ask = PermissionEngine(listOf(PermRule("read", "*", PermEffect.ALLOW)))
        try {
            ExternalIdeFixture(ask, servers = lab.access).use { f ->
                val session = AcpBrowserSession(currentCoroutineContext().job)
                try {
                    val binding = ExternalIdeToolRegistry.forAcp(f.binding, session)
                    session.begin("chat", WorkspaceAgentMode.EDIT)
                    val pending = async { ExternalIdeToolRegistry.call(binding.workspaceId, binding.token, "droide_server", lab.start) }
                    val review = f.approvals.review()
                    assertEquals("shell", review.action); assertTrue(review.detail.contains("test-serve"))
                    assertEquals(EXTERNAL_ACP_PERMISSION_SCOPE, review.permissionScope)
                    session.end()
                    assertTrue(runCatching { pending.await() }.exceptionOrNull() is CancellationException)
                    assertNull(f.approvals.pending.value)
                } finally { session.close() }
                val denied = PermissionEngine(listOf(PermRule("*", "*", PermEffect.ALLOW), PermRule("shell", "*", PermEffect.DENY)))
                assertTrue(native(f, lab, policy = denied).call(lab.start).startsWith("DENIED"))
                for (mode in listOf(AgentMode.REVIEW, AgentMode.PLAN, AgentMode.EXPLORE)) {
                    assertTrue(native(f, lab, mode).call(lab.start).startsWith("DENIED"))
                }
                val ctx = native(f, lab)
                val pending = async { ctx.call(lab.start) }
                ctx.approvals.review()
                lab.attached = false
                ctx.approvals.resolve(true)
                assertTrue(pending.await().startsWith("DENIED"))
                assertEquals(0, lab.starts.get())
            }
        } finally { lab.close() }
    }

    @Test fun manualStopWinsAgainstPendingRestartApproval() = runBlocking<Unit> {
        val lab = Lab(this)
        try {
            ExternalIdeFixture().use { f ->
                val id = result(native(f, lab).call(lab.start)).str("server_id")
                val ctx = native(f, lab, policy = PermissionEngine())
                val pending = async { ctx.call(operation("restart", id)) }
                assertTrue(ctx.approvals.review().detail.contains("test-serve"))
                lab.a.stop()!!.join()
                ctx.approvals.resolve(true)
                assertTrue(pending.await().startsWith("ERROR"))
                assertEquals(1, lab.starts.get())
                assertFalse(lab.a.state.value.busy)
            }
        } finally { lab.close() }
    }

    @Test fun requestShapeAndSinglePhoneProbeAreBounded() = runBlocking<Unit> {
        val lab = Lab(this)
        try {
            ExternalIdeFixture().use { f ->
                val ctx = native(f, lab)
                for (bad in listOf(
                    JsonObject(lab.start + ("port" to JsonPrimitive("4000"))),
                    JsonObject(lab.start + ("command" to JsonPrimitive("abc\nls"))),
                    JsonObject(lab.start + ("tab_id" to JsonPrimitive("foreign"))),
                    JsonObject(lab.start + ("https" to JsonPrimitive("true"))),
                    operation("stop"), operation("share", "foreign"),
                    JsonObject(operation("check") + mapOf("port" to JsonPrimitive(4000), "host" to JsonPrimitive("localhost"))),
                    JsonObject(operation("check", "foreign") + ("port" to JsonPrimitive(4000)))
                )) assertTrue(bad.toString(), ctx.call(bad).startsWith("ERROR"))
                lab.network.value = null
                ServerSocket(0, 1, TerminalPorts.localhost).use { socket ->
                    val check = JsonObject(operation("check") + ("port" to JsonPrimitive(socket.localPort)))
                    assertEquals("OPEN", result(ctx.call(check)).str("loopback_tcp"))
                }
                assertEquals(0, lab.starts.get())
            }
        } finally { lab.close() }
    }

    @Test fun bundledSkillLoadsAcrossBuiltInMcpAndTerminalWithoutStartingServices() = runBlocking<Unit> {
        val lab = Lab(this)
        try {
            ExternalIdeFixture(includeSkills = true, servers = lab.access).use { f ->
                val args = buildJsonObject { put("name", "droide-server"); put("operation", "load") }
                val native = AgentTools.execute("skill", args, native(f, lab))
                val mcp = f.call("droide_skill", args)
                val cli = DroideCliTool(unusedIdePackages(), f.binding.workspaceId).executeResult(
                    listOf("ide", "call", "droide_skill", args.toString()))
                assertEquals(0, cli.exitCode)
                for (body in listOf(native, mcp, cli.stdout)) {
                    assertTrue(body.take(160), body.contains("droide_server"))
                    assertTrue(body.contains("Cloudflare") && body.contains("SSH") && body.contains("\$HOST"))
                }
                assertEquals(0, lab.starts.get())
                val tools = AgentTools.definitionsWithCustom(SkillManager(f.root).withBundled(), CustomToolManager(f.root),
                    localArchiveAvailable = false, serverAvailable = true)
                val search = AgentToolSelection()
                search.project(tools)
                assertTrue(search.search(buildJsonObject { put("query", "server") }).contains("\"name\":\"server\""))
                assertTrue(search.project(tools).any { it.jsonObject.getValue("function").jsonObject["name"] == JsonPrimitive("server") })
            }
        } finally { lab.close() }
    }

    private fun rules(vararg extra: Pair<String, PermEffect>) = PermissionEngine(
        (listOf("read" to PermEffect.ALLOW, "shell" to PermEffect.ALLOW) + extra).map { PermRule(it.first, "*", it.second) })
    private fun Lab.command(text: String) = JsonObject(start + ("command" to JsonPrimitive(text)))

    @Test fun startAndRestartFollowTheRunCommandContainmentRulesInOneApproval() = runBlocking<Unit> {
        val lab = Lab(this)
        try {
            ExternalIdeFixture().use { f ->
                val ctx = native(f, lab, policy = rules())
                val reviewed = listOf("exec serve --directory /sdcard/site", "bash -c 'exec serve'",
                    "HOST=/etc; serve \"\$HOST\"", "HO''ST=/etc; serve \$HOST", "serve \$HOSTNAME", "serve \$(cat file)")
                for (text in reviewed) {
                    val pending = async { ctx.call(lab.command(text)) }
                    assertTrue(text, ctx.approvals.review().detail.endsWith(text))
                    ctx.approvals.resolve(false)
                    assertTrue(text, pending.await().startsWith("DENIED"))
                    assertNull(text, ctx.approvals.pending.value)
                }
                val denied = rules("external_directory" to PermEffect.DENY)
                assertTrue(native(f, lab, policy = denied).call(lab.command(reviewed.first())).startsWith("DENIED"))
                assertEquals(0, lab.starts.get())

                val pending = async { ctx.call(lab.command(reviewed.first())) }
                ctx.approvals.review(); ctx.approvals.resolve(true)
                val id = result(pending.await()).str("server_id")
                val restart = async { ctx.call(operation("restart", id)) }
                ctx.approvals.review(); ctx.approvals.resolve(false)
                assertTrue(restart.await().startsWith("DENIED"))
                assertEquals(1, lab.starts.get()); assertTrue(lab.a.state.value.ready)
            }
        } finally { lab.close() }
    }

    @Test fun allowedShellStartsUsualServersAndAllowedStorageWithoutAPrompt() = runBlocking<Unit> {
        val lab = Lab(this)
        try {
            ExternalIdeFixture().use { f ->
                suspend fun start(policy: PermissionEngine, text: String) {
                    val id = result(withTimeout(5000) { native(f, lab, policy = policy).call(lab.command(text)) }).str("server_id")
                    assertFalse(native(f, lab).call(operation("stop", id)).startsWith("ERROR"))
                }
                start(rules(), "test ! -L public && cd -- public && exec python3 -I -u -m http.server \"\$PORT\" --bind \"\$HOST\"")
                start(rules(), "npm run dev -- --host \"\$HOST\" --port \"\$PORT\" --strictPort")
                start(rules(), "exec php -S \"\${HOST}:\${PORT}\"")
                start(rules("external_directory" to PermEffect.ALLOW), "exec serve --directory /sdcard/site --port \$PORT")
                assertEquals(4, lab.starts.get())
            }
        } finally { lab.close() }
    }

    @Test fun unsavedAgentEditsPreventLaunchWithoutStoppingTheCurrentServer() = runBlocking<Unit> {
        val lab = Lab(this)
        try {
            ExternalIdeFixture().use { f ->
                val id = result(native(f, lab).call(lab.start)).str("server_id")
                val pending = object : WorkspaceDocumentAuthority by f.documents {
                    override suspend fun pendingAgentSavePaths() = listOf("sample.kt")
                }
                val ctx = agentWorkflowContext(f.root, documents = pending, permissions = f.permissions)
                    .apply { serverAccess = lab.access; serverRequestCurrent = { f.ownerOpen } }
                val target = JsonObject(lab.start + ("tab_id" to JsonPrimitive("b")))
                for (args in listOf(target, operation("restart", id)))
                    assertTrue(ctx.call(args).startsWith("ERROR: AGENT_EDITS_NOT_SAVED"))
                assertEquals(id, lab.a.state.value.runId)
                assertTrue(lab.a.state.value.ready); assertFalse(lab.b.state.value.busy)
                assertEquals("EXITED", result(ctx.call(operation("stop", id))).str("phase"))
            }
        } finally { lab.close() }
    }
}
