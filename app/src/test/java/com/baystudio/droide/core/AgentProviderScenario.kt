package com.baystudio.droide.core

import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

/** A real agent talking to a local provider over real sockets. Waits before a reconnect are recorded, not slept. */
internal class AgentProviderScenario(val agent: AgentService, val provider: ProviderStreamFixture, val scope: CoroutineScope) {
    val waits = CopyOnWriteArrayList<Long>()
    val states = CopyOnWriteArrayList<AgentStreamState>()
    fun saved() = runBlocking { requireNotNull(agent.sessions.get(requireNotNull(agent.currentSessionId))) }
    private fun chunk(delta: JsonObject, finish: String?) = provider.event(buildJsonObject {
        put("choices", buildJsonArray { add(buildJsonObject { put("index", 0); put("delta", delta); put("finish_reason", finish) }) })
        if (finish != null) put("usage", buildJsonObject { put("prompt_tokens", 7); put("completion_tokens", 3); put("total_tokens", 10) })
    }.toString())
    fun text(value: String, finish: String? = null) = chunk(buildJsonObject { put("content", value) }, finish)
    fun thinking(value: String, finish: String? = null) = chunk(buildJsonObject { put("reasoning_content", value) }, finish)
    fun readCall(finish: String?) = chunk(buildJsonObject {
        put("tool_calls", buildJsonArray { add(buildJsonObject {
            put("index", 0); put("id", "read-evidence"); put("type", "function")
            put("function", buildJsonObject { put("name", "read_file"); put("arguments", """{"path":"evidence.txt"}""") })
        }) })
    }, finish)
}

internal fun withAgentProvider(protocol: ProviderWireProtocol = ProviderWireProtocol.OPENAI_CHAT_COMPLETIONS,
    body: suspend (AgentProviderScenario) -> Unit) {
    val root = Files.createTempDirectory("droide-agent-provider-").toFile()
    root.resolve("evidence.txt").writeText("evidence")
    try {
        withProviderStreamFixture(protocol, authRequired = false) { provider ->
            provider.secret = ""
            val agent = AgentService(FileRepository(root), AgentWorkflowTerminal(), GitManager(root),
                perms = PermissionEngine(listOf(PermRule("read", "*", PermEffect.ALLOW))), maxSubagentDepth = 0)
            try {
                runBlocking { withTimeout(20_000) {
                    val scope = CoroutineScope(coroutineContext + Job(coroutineContext[Job]))
                    val scenario = AgentProviderScenario(agent, provider, scope)
                    agent.reconnectWait = { scenario.waits += it; scenario.states += agent.streamState.value }
                    try { body(scenario) } finally { withContext(NonCancellable) { scope.coroutineContext.job.cancelAndJoin() } }
                } }
            } finally { agent.shutdown() }
        }
    } finally { PathSecurity.deleteTreeNoFollow(root) }
}
