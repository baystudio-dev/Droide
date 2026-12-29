package com.baystudio.droide.core

import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

/** The MCP connection can discover tools at startup. Browser and storage calls are bound to an active ACP prompt. */
internal class AcpBrowserSession(parent: Job) {
    val lifetime = Job(parent)
    @Volatile private var active: Turn? = null
    private var grants: Grants? = null
    @Volatile private var attached = false
    /** The CLI's own working copy, so its skill imports and copies use the files it sees. */
    @Volatile var workingFiles: FileRepository? = null

    fun attach() { attached = true }

    class Grants(val sessionId: String, val mode: WorkspaceAgentMode, parent: Job) {
        val id = "acp-browser-${UUID.randomUUID()}"
        val job = Job(parent)
        private val cleanup = mutableSetOf<(String) -> Unit>()

        @Synchronized fun onRevoke(release: (String) -> Unit) {
            if (cleanup.add(release)) job.invokeOnCompletion { release(id) }
        }
    }

    class Turn(val sessionId: String, val mode: WorkspaceAgentMode, val grants: Grants, val files: AcpChatFiles? = null) {
        val owner get() = grants.id
        val job = Job(grants.job)
    }

    val prompting: Boolean get() = active != null

    @Synchronized fun begin(sessionId: String, mode: WorkspaceAgentMode, files: AcpChatFiles? = null) {
        end()
        if (!attached) return
        check(lifetime.isActive) { "ACP connection is closed" }
        if (grants != null && (grants?.mode != mode || grants?.sessionId != sessionId)) revoke()
        active = Turn(sessionId, mode, grants ?: Grants(sessionId, mode, lifetime).also { grants = it }, files)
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
internal class AcpBrowserTool private constructor(
    private val enabled: () -> Boolean,
    private val release: (String) -> Unit,
    private val run: suspend (JsonObject, AcpBrowserSession.Turn, () -> Boolean) -> ExternalIdeToolResult,
    @Suppress("UNUSED_PARAMETER") results: Unit,
) {
    constructor(
        enabled: () -> Boolean,
        release: (String) -> Unit,
        execute: suspend (JsonObject, AcpBrowserSession.Turn, () -> Boolean) -> String,
    ) : this(enabled, release, { arguments, turn, current -> ExternalIdeToolResult(execute(arguments, turn, current)) }, Unit)

    fun provider(base: ExternalIdeToolRegistry.Provider, session: AcpBrowserSession) = object : ExternalIdeToolRegistry.Provider {
        override fun close() = session.close()
        override val definitions: JsonArray get() =
            if (enabled()) JsonArray(base.definitions + definition) else base.definitions

        override suspend fun call(name: String, arguments: JsonObject): String =
            if (name != NAME) base.call(name, arguments) else callResult(name, arguments).text

        override suspend fun callResult(name: String, arguments: JsonObject): ExternalIdeToolResult {
            if (name != NAME) return base.callResult(name, arguments)
            check(enabled()) { "Droide browser is disabled for this workspace" }
            AgentPluginJsonSchema.requireValid(definition.getValue("inputSchema").jsonObject, arguments)
            return session.use { turn, current ->
                turn.grants.onRevoke(release)
                val result = run(arguments, turn, current)
                val operation = arguments.getValue("operation").jsonPrimitive.content
                result.copy(text = AgentToolResultSemantics.classify("browser", result.text, operation).annotate("browser", result.text))
            }
        }
    }

    companion object {
        const val NAME = "droide_browser"

        /** A browser whose screenshots reach the MCP client as images. */
        fun withResults(enabled: () -> Boolean, release: (String) -> Unit,
                        execute: suspend (JsonObject, AcpBrowserSession.Turn, () -> Boolean) -> ExternalIdeToolResult) =
            AcpBrowserTool(enabled, release, execute, Unit)

        private val definition by lazy {
            val native = AgentToolCatalog.definitions.asSequence().map { it.jsonObject.getValue("function").jsonObject }
                .first { it["name"] == JsonPrimitive("browser") }.getValue("parameters").jsonObject
            // Offer DOM operations with their native parameter contracts. A screenshot returns one viewport image
            // sized for the stdio bridge; tiled full-page captures and console output stay with the native agent.
            val properties = native.getValue("properties").jsonObject.toMutableMap()
            val operation = properties.getValue("operation").jsonObject
            properties["operation"] = JsonObject(operation + ("enum" to JsonArray(operation.getValue("enum").jsonArray
                .filterNot { it == JsonPrimitive("console") })))
            properties.remove("full_page")
            buildJsonObject {
                put("name", NAME)
                put("description", "Use Droide's on-device browser during this ACP prompt. Open a page, read its visible DOM, then use returned element references to interact. type replaces a field; add select to change only that text, or at=caret/start/end to insert. key repeats with repeat. Results show the text around the caret. Use x/y for canvas or unlabelled spots. Use start_line, element_start or start to page through results. screenshot returns an image of the visible page. upload sends workspace files through the page's own Upload control (target) after the user approves them. The agent tab is the default. Request the user's Web tab only when asked; after approval, tab=user reads, controls and screenshots it. Droide reviews site access and actions in the app.")
                put("inputSchema", JsonObject(native + mapOf("properties" to JsonObject(properties), "additionalProperties" to JsonPrimitive(false))))
                put("annotations", buildJsonObject { put("readOnlyHint", false); put("openWorldHint", true) })
            }
        }
    }
}

/** Turns a captured browser screenshot into an MCP image and releases the ACP owner's copy. */
internal object AcpBrowserScreenshot {
    suspend fun result(workDir: File, owner: String, text: String, media: ChatMediaRef): ExternalIdeToolResult =
        withContext(Dispatchers.IO) {
            val store = ChatMediaStore(workDir)
            try {
                val file = requireNotNull(store.file(media)) { "Screenshot is unavailable" }
                val preview = withContext(Dispatchers.Default) { BrowserScreenshotPreview.encode(file) }
                val image = ExternalIdeImage("image/jpeg", java.util.Base64.getEncoder().encodeToString(preview.bytes))
                val payload = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()
                    ?.takeIf { it["kind"] == JsonPrimitive("browser_screenshot") }
                val described = payload?.let {
                    JsonObject(it - "path" - "note" + mapOf(
                        "image" to buildJsonObject {
                            put("attached", true); put("mime_type", "image/jpeg")
                            put("width", preview.width); put("height", preview.height); put("bytes", preview.bytes.size)
                        },
                        "note" to JsonPrimitive("The screenshot is attached to this result as an image, scaled to fit the MCP response. For x/y input, scale image positions to visible_css_width by visible_css_height. Live content can change after capture."),
                    )).toString()
                } ?: text
                ExternalIdeToolResult(described, image)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: OutOfMemoryError) {
                ExternalIdeToolResult("ERROR: Not enough memory to attach the browser screenshot. Use a smaller viewport or inspect the page with read.")
            } catch (_: Exception) {
                ExternalIdeToolResult("ERROR: The browser screenshot could not be attached. Inspect the page or retry with a smaller viewport.")
            } finally {
                withContext(NonCancellable) { runCatching { store.release(owner, media) } }
            }
        }
}
