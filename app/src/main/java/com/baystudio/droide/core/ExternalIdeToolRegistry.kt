package com.baystudio.droide.core

import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/** An MCP image content block. Only tools that capture pixels return one. */
internal class ExternalIdeImage(val mimeType: String, val base64: String)

internal data class ExternalIdeToolResult(val text: String, val image: ExternalIdeImage? = null)

/** The endpoint's workspace selects the provider. A client cannot select another project. */
internal object ExternalIdeToolRegistry {
    interface Provider {
        val definitions: JsonArray
        val acpBrowser: AcpBrowserTool? get() = null
        fun forAcp(session: AcpBrowserSession): Provider? = acpBrowser?.provider(this, session)
        suspend fun call(name: String, arguments: JsonObject): String
        /** The copy of the project that a chat CLI edits; its changes reach the project after review. */
        val workingFiles: FileRepository? get() = null
        /** Whether the chat CLI of this connection is answering a prompt now. */
        val prompting: Boolean get() = false
        suspend fun callIn(copy: FileRepository, name: String, arguments: JsonObject): String = call(name, arguments)
        /** MCP clients receive images as content blocks; text-only callers keep using call. */
        suspend fun callResult(name: String, arguments: JsonObject): ExternalIdeToolResult = ExternalIdeToolResult(call(name, arguments))
        fun close() = Unit
    }

    data class Binding(val workspaceId: String, val token: String, val root: File)
    private class Entry(val binding: Binding, val provider: Provider) {
        val jobs = mutableSetOf<Job>()
        val connections = mutableMapOf<String, Entry>()
        fun select(token: String?) = if (token == null || token == binding.token) this else connections[token]
    }
    private val entries = mutableMapOf<String, Entry>()

    fun bind(workspaceId: String, root: File, provider: Provider): Binding {
        require(workspaceId.matches(Regex("[A-Za-z0-9._-]{1,160}")))
        val binding = Binding(workspaceId, UUID.randomUUID().toString(), root.canonicalFile)
        val previous = synchronized(entries) { entries.put(workspaceId, Entry(binding, provider)) }
        retire(previous)
        return binding
    }

    fun unbind(binding: Binding) = retire(binding).invoke()

    /** Remove admission under the owner's publication boundary; cancel work after leaving it. */
    fun retire(binding: Binding?): () -> Unit {
        val removed = synchronized(entries) {
            binding?.let { entries[it.workspaceId]?.takeIf { entry -> entry.binding == it }
                ?.also { _ -> entries.remove(it.workspaceId) } }
        }
        return { retire(removed) }
    }

    private fun retire(entry: Entry?) {
        if (entry == null) return
        val children = synchronized(entries) { entry.connections.values.toList().also { entry.connections.clear() } }
        children.forEach(::retire)
        val jobs = synchronized(entries) { entry.jobs.toList() }
        jobs.forEach { it.cancel(CancellationException("IDE tool workspace was closed or replaced")) }
        entry.provider.close()
    }

    fun binding(workspaceId: String?): Binding? = synchronized(entries) { entries[workspaceId]?.binding }
    fun forProject(root: File): Binding? {
        val canonical = root.canonicalFile
        return synchronized(entries) { entries.values.singleOrNull { it.binding.root == canonical }?.binding }
    }

    fun forAcp(binding: Binding, session: AcpBrowserSession): Binding {
        val parent = synchronized(entries) { entries[binding.workspaceId]?.takeIf { it.binding == binding } }
            ?: error("IDE workspace was replaced during ACP startup")
        val provider = parent.provider.forAcp(session) ?: return binding
        val child = Entry(binding.copy(token = UUID.randomUUID().toString()), provider)
        synchronized(entries) {
            check(entries[binding.workspaceId] === parent && session.lifetime.isActive) { "ACP connection expired" }
            parent.connections[child.binding.token] = child
            session.attach()
        }
        session.lifetime.invokeOnCompletion {
            retire(synchronized(entries) { parent.connections.remove(child.binding.token) })
        }
        return child.binding
    }

    suspend fun <T> use(workspaceId: String?, token: String? = null, action: suspend (Provider) -> T): T =
        useBound(workspaceId, token, true, action)

    /** Transfers and interactive consent may outlive an observation timeout. Disconnect and owner cancellation still apply. */
    suspend fun call(workspaceId: String?, token: String, name: String, args: JsonObject, directory: File? = null): String {
        if (name == AcpChatFiles.TOOL) return useBound(workspaceId, chatConnection(workspaceId, directory), false) { it.call(name, args) }
        val copy = directory?.let { workingCopy(workspaceId, it) }
        return useBound(workspaceId, token, bounded(name)) { if (copy == null) it.call(name, args) else it.callIn(copy, name, args) }
    }

    /** A chat CLI can also run the terminal command. Its folder tells it apart from the user's own terminal. */
    private fun workingCopy(workspaceId: String?, directory: File): FileRepository? =
        synchronized(entries) { entries[workspaceId]?.connections?.values?.mapNotNull { it.provider.workingFiles } }.orEmpty()
            .firstOrNull { runCatching { PathSecurity.contains(it.root, directory) }.getOrDefault(false) }

    /** A file from the terminal command goes only to the chat whose CLI started that command. */
    private fun chatConnection(workspaceId: String?, directory: File?): String {
        val chats = synchronized(entries) { entries[workspaceId]?.connections?.values?.toList() }.orEmpty().filter { entry ->
            val copy = entry.provider.workingFiles
            directory != null && copy != null && runCatching { PathSecurity.contains(copy.root, directory) }.getOrDefault(false)
        }
        return (chats.firstOrNull { it.provider.prompting } ?: chats.firstOrNull())?.binding?.token
            ?: throw IllegalArgumentException("Files are sent from the working folder of a CLI in a Droide chat")
    }

    suspend fun callResult(workspaceId: String?, token: String, name: String, args: JsonObject): ExternalIdeToolResult =
        useBound(workspaceId, token, bounded(name)) { it.callResult(name, args) }

    private fun bounded(name: String) = name !in setOf("droide_toolchain", AcpBrowserTool.NAME, "droide_storage", "droide_skill", AcpChatFiles.TOOL)

    private suspend fun <T> useBound(workspaceId: String?, token: String?, bounded: Boolean,
        action: suspend (Provider) -> T): T = coroutineScope {
        val epoch = ApplicationWorkAdmission.requireOpen()
        val operation = currentCoroutineContext().job
        val entry = synchronized(entries) {
            val current = checkNotNull(entries[workspaceId]) { "IDE tools are unavailable for this workspace" }
            val selected = checkNotNull(current.select(token)) { "IDE tool connection expired; reconnect to the current workspace" }
            selected.jobs.add(operation)
            selected
        }
        fun requireCurrent() {
            operation.ensureActive()
            check(ApplicationWorkAdmission.isCurrentOpen(epoch) && synchronized(entries) { entries[workspaceId]?.select(token) === entry }) {
                "IDE tool workspace was closed or replaced"
            }
        }
        try {
            requireCurrent()
            (if (bounded) withTimeout(60_000) { action(entry.provider) } else action(entry.provider))
                .also { requireCurrent() }
        } finally { synchronized(entries) { entry.jobs.remove(operation) } }
    }
}
