package com.baystudio.droide.core

import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

/** The MCP connection can discover tools at startup. Browser and storage calls are bound to an active ACP prompt. */
internal class AcpBrowserSession(parent: Job) {
    val lifetime = Job(parent)
    @Volatile private var active: Turn? = null
    private var grants: Grants? = null
    @Volatile private var attached = false

    fun attach() { attached = true }

    class Grants(val sessionId: String, val mode: WorkspaceAgentMode, parent: Job) {
        val id = "acp-browser-${UUID.randomUUID()}"
        val job = Job(parent)
        private val cleanup = mutableSetOf<(String) -> Unit>()

        @Synchronized fun onRevoke(release: (String) -> Unit) {
            if (cleanup.add(release)) job.invokeOnCompletion { release(id) }
        }
    }

    class Turn(val sessionId: String, val mode: WorkspaceAgentMode, val grants: Grants) {
        val owner get() = grants.id
        val job = Job(grants.job)
    }

    @Synchronized fun begin(sessionId: String, mode: WorkspaceAgentMode) {
        end()
        if (!attached) return
        check(lifetime.isActive) { "ACP connection is closed" }
        if (grants != null && (grants?.mode != mode || grants?.sessionId != sessionId)) revoke()
        active = Turn(sessionId, mode, grants ?: Grants(sessionId, mode, lifetime).also { grants = it })
    }

    @Synchronized fun end() {
        val previous = active
        active = null
        previous?.job?.cancel()
    }

    @Synchronized fun revoke() {
        end()
        val previous = grants
        grants = null
        previous?.job?.cancel()
    }

    fun close() { lifetime.cancel(); revoke() }

    suspend fun <T> use(block: suspend (Turn, () -> Boolean) -> T): T = coroutineScope {
        val turn = checkNotNull(active) { "This tool requires an active ACP prompt" }
        val call = currentCoroutineContext().job
        val stop = turn.job.invokeOnCompletion { call.cancel(CancellationException("ACP prompt ended")) }
        fun current() = call.isActive && turn.job.isActive && active === turn
        try {
            check(current()) { "ACP prompt ended" }
            block(turn, ::current).also { call.ensureActive(); check(current()) { "ACP prompt ended" } }
        } finally { stop.dispose() }
    }
}

/** Adds one DOM tool to the existing IDE server for this connection. Ordinary terminal clients keep their catalog. */
internal class AcpBrowserTool(
    private val enabled: () -> Boolean,
    private val release: (String) -> Unit,
    private val execute: suspend (JsonObject, AcpBrowserSession.Turn, () -> Boolean) -> String,
) {
    fun provider(base: ExternalIdeToolRegistry.Provider, session: AcpBrowserSession) = object : ExternalIdeToolRegistry.Provider {
        override fun close() = session.close()
        override val definitions: JsonArray get() =
            if (enabled()) JsonArray(base.definitions + definition) else base.definitions

        override suspend fun call(name: String, arguments: JsonObject): String {
            if (name != NAME) return base.call(name, arguments)
            check(enabled()) { "Droide browser is disabled for this workspace" }
            AgentPluginJsonSchema.requireValid(definition.getValue("inputSchema").jsonObject, arguments)
            return session.use { turn, current ->
                turn.grants.onRevoke(release)
                val text = execute(arguments, turn, current)
                val operation = arguments.getValue("operation").jsonPrimitive.content
                AgentToolResultSemantics.classify("browser", text, operation).annotate("browser", text)
            }
        }
    }

    companion object {
        const val NAME = "droide_browser"
        private val definition by lazy {
            val native = AgentToolCatalog.definitions.asSequence().map { it.jsonObject.getValue("function").jsonObject }
                .first { it["name"] == JsonPrimitive("browser") }.getValue("parameters").jsonObject
            // The existing stdio server carries text. Offer DOM operations with their native parameter contracts.
            val properties = native.getValue("properties").jsonObject.toMutableMap()
            val operation = properties.getValue("operation").jsonObject
            properties["operation"] = JsonObject(operation + ("enum" to JsonArray(operation.getValue("enum").jsonArray
                .filterNot { it == JsonPrimitive("screenshot") || it == JsonPrimitive("console") })))
            properties.remove("full_page")
            buildJsonObject {
                put("name", NAME)
                put("description", "Use Droide's on-device browser during this ACP prompt. Open a page, read its visible DOM, then use returned element references to interact. Use start_line, element_start or start to page through results. The agent tab is the default. Request the user's Web tab only when asked. Droide reviews site access and actions in the app.")
                put("inputSchema", JsonObject(native + mapOf("properties" to JsonObject(properties), "additionalProperties" to JsonPrimitive(false))))
                put("annotations", buildJsonObject { put("readOnlyHint", false); put("openWorldHint", true) })
            }
        }
    }
}
