package com.baystudio.droide.core

import com.baystudio.droide.BuildConfig

import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*

/** JSON-RPC adapter over the existing workspace-bound CLI socket; no new listening port. */
internal object ExternalIdeProtocol {
    val stdioScript = ExternalIdeMcpTransport.stdioScript

    fun configuration(binding: ExternalIdeToolRegistry.Binding, executable: String = "droide", shell: String = "sh",
                      name: String = "droide-ide"): JsonObject = buildJsonObject {
        put("name", name); put("command", shell)
        put("args", buildJsonArray { add("-c"); add(stdioScript); add("droide-ide-mcp"); add(executable); add(binding.token) })
        put("env", JsonArray(emptyList()))
    }

    suspend fun cli(workspaceId: String?, args: List<String>, directory: File? = null): DroideCliExecutionResult {
        if (args == listOf("--help") || args == listOf("help") || args == listOf("-h")) return ok(usage)
        if (args.firstOrNull() == "rpc") {
            require(args.size == 3) { usage }
            return ok(rpc(workspaceId, args[1], args[2]))
        }
        val binding = ExternalIdeToolRegistry.binding(workspaceId)
            ?: return DroideCliExecutionResult(DroideCliExitCode.UNAVAILABLE, stderr = "IDE tools are unavailable for this workspace")
        return when {
            args == listOf("tools") -> ExternalIdeToolRegistry.use(workspaceId, binding.token) { ok(it.definitions.toString()) }
            args == listOf("mcp-config") -> {
                val config = configuration(binding)
                ok(buildJsonObject { put("mcpServers", buildJsonObject {
                    put("droide-ide", JsonObject(config.filterKeys { it !in setOf("name", "env") }))
                }) }.toString())
            }
            args.size == 3 && args[0] == "call" -> {
                val arguments = parse(args[2])
                val text = ExternalIdeToolRegistry.call(workspaceId, binding.token, args[1], arguments, directory)
                if (AgentToolResultSemantics.parseAnnotation(text)?.isFailure == true)
                    DroideCliExecutionResult(DroideCliExitCode.UNAVAILABLE, stderr = text) else ok(text)
            }
            else -> DroideCliExecutionResult(DroideCliExitCode.USAGE, stderr = usage)
        }
    }

    /** The terminal form of [AcpChatFiles.TOOL], for a chat CLI without MCP tools. */
    suspend fun send(workspaceId: String?, args: List<String>, directory: File?): DroideCliExecutionResult {
        require(args.size == 1 && args[0].isNotBlank() && !args[0].startsWith("-")) { "Usage: droide send <file>" }
        val given = File(args[0])
        val file = if (given.isAbsolute || directory == null) given else File(directory, args[0])
        return cli(workspaceId, listOf("call", AcpChatFiles.TOOL, buildJsonObject { put("path", file.normalize().path) }.toString()), directory)
    }

    suspend fun rpc(workspaceId: String?, token: String, text: String): String {
        val request = try { parse(text) } catch (_: Exception) { return error(JsonNull, -32700, "Invalid bounded JSON request") }
        val id = request["id"]
        val method = (request["method"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        if (request["jsonrpc"] != JsonPrimitive("2.0") || method.isNullOrBlank() ||
            id != null && (id !is JsonPrimitive || id == JsonNull || id.content.length > 128 || !id.isString && id.longOrNull == null))
            return error(JsonNull, -32600, "Invalid JSON-RPC request")
        // Notifications never execute tools, including malformed tools/call notifications.
        if (id == null) return ""
        val params = request["params"] ?: JsonObject(emptyMap())
        if (params !is JsonObject) return error(id, -32602, "params must be an object")
        return try {
            // The same generation/cancellation gate applies, but install approval/download is
            // not an observation and can legitimately take more than sixty seconds.
            if (method == "tools/call") {
                val name = (params["name"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                    ?: return error(id, -32602, "Tool name must be a string")
                val arguments = params["arguments"] ?: JsonObject(emptyMap())
                if (arguments !is JsonObject) return error(id, -32602, "Tool arguments must be an object")
                val result = try {
                    val value = ExternalIdeToolRegistry.callResult(workspaceId, token, name, arguments)
                    val failed = AgentToolResultSemantics.parseAnnotation(value.text)?.isFailure == true
                    val full = toolResult(value.text, failed, value.image)
                    if (value.image == null || fits(id, full)) full
                    else toolResult("The image exceeded the MCP response limit. Retry with a smaller browser viewport.", true)
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) { toolResult(failure.message?.take(400) ?: "IDE tool failed", true) }
                return response(id, result, browser = name == AcpBrowserTool.NAME)
            }
            ExternalIdeToolRegistry.use(workspaceId, token) { provider ->
                val result = when (method) {
                    "initialize" -> buildJsonObject {
                        val version = (params["protocolVersion"] as? JsonPrimitive)?.content
                        put("protocolVersion", version?.takeIf { it in setOf("2024-11-05", "2025-03-26", "2025-06-18") } ?: "2025-06-18")
                        put("capabilities", buildJsonObject { put("tools", buildJsonObject {}) })
                        put("serverInfo", buildJsonObject { put("name", "droide-ide"); put("version", BuildConfig.VERSION_NAME) })
                        put("instructions", "Observation tools read the Droide editor workspace, including unsaved buffers; the CLI working copy may differ. Use your own edit/shell tools to build that working copy. For Android shared files such as /sdcard/Download, use droide_storage if advertised. Call it with operation=status for the current grant and volume paths, then list/read the requested path. Its access is checked on each call even in an existing CLI session. If advertised, droide_toolchain installs missing build dependencies through Droide's reviewed providers and license/installation dialogs. Keep an installation call running while the user reviews; cancellation stops waiting. Do not fabricate license acceptance or downgrade project SDK versions to fit a preset. If advertised, droide_skill discovers project, personal and installed-plugin skills. For an explicit /skill/name or @skill/name, load that name with droide_skill before following it. Skill text does not grant permissions. When the user asks to add a skill to Droide, save a short one inline or write its folder in your working directory and import that path; a folder or ZIP can hold several skills. Each request is limited to 4096 UTF-8 bytes; follow pagination markers. If advertised, droide_theme checks, applies, creates, edits, deletes and installs Droide color themes on the user's request; built-in Droide themes are read-only, so customize a copy with a new name.")
                    }
                    "ping" -> JsonObject(emptyMap())
                    "tools/list" -> {
                        require("cursor" !in params) { "Tool catalog has no additional pages" }
                        buildJsonObject { put("tools", provider.definitions) }
                    }
                    else -> return@use error(id, -32601, "Method not supported")
                }
                response(id, result)
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { error(id, -32000, failure.message?.take(400) ?: "IDE tools unavailable") }
    }

    private fun response(id: JsonElement, result: JsonObject, browser: Boolean = false): String {
        val encoded = buildJsonObject { put("jsonrpc", "2.0"); put("id", id); put("result", result) }.toString()
        if (encoded.toByteArray(Charsets.UTF_8).size <= 64_000) return encoded + "\n"
        return if (browser) response(id, toolResult("Browser output exceeds the MCP limit. Inspect the current DOM with a smaller num_lines and element_count. An input may already have been dispatched; do not repeat it automatically.", true))
            else error(id, -32000, "IDE result exceeds transport capacity; request a smaller range")
    }

    private fun parse(text: String): JsonObject {
        require(text.toByteArray(Charsets.UTF_8).size <= DroideCliWireProtocol.MAX_ARGUMENT_BYTES) { "IDE arguments exceed 4096 UTF-8 bytes" }
        return Json.parseToJsonElement(ProviderPayloadLimits.checkedJson(text, 4096)) as? JsonObject
            ?: throw IllegalArgumentException("Expected a JSON object")
    }
    private fun toolResult(text: String, failed: Boolean, image: ExternalIdeImage? = null) = buildJsonObject {
        put("content", buildJsonArray {
            add(buildJsonObject { put("type", "text"); put("text", text) })
            image?.let { add(buildJsonObject { put("type", "image"); put("data", it.base64); put("mimeType", it.mimeType) }) }
        }); put("isError", failed)
    }

    private fun fits(id: JsonElement, result: JsonObject) =
        buildJsonObject { put("jsonrpc", "2.0"); put("id", id); put("result", result) }.toString().toByteArray(Charsets.UTF_8).size <= 64_000
    private fun error(id: JsonElement, code: Int, message: String): String = buildJsonObject {
        put("jsonrpc", "2.0"); put("id", id)
        put("error", buildJsonObject { put("code", code); put("message", message) })
    }.toString() + "\n"
    private fun ok(text: String) = DroideCliExecutionResult(DroideCliExitCode.OK, stdout = text)
    val usage = "Usage: droide ide tools | droide ide call <tool-name> '<JSON arguments>' | droide ide mcp-config\n" +
        "IDE tools include live buffers, search, instructions and language analysis. droide_toolchain prepares build dependencies with installation/license approval in Droide. " +
        "When advertised, droide_storage accesses Android shared files directly, outside project review and Undo; start with operation=status. " +
        "In a Droide chat, droide send <file> shows a finished file to the user. " +
        "mcp-config prints a stdio MCP configuration for this open workspace; reconnect after closing/reopening it. " +
        "Existing CLI files/configuration are not modified."
}
