package com.baystudio.droide.core

import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*

/** Shows a finished file of a chat CLI in the conversation of its active prompt. */
internal class AcpChatFiles(
    private val projectRoot: File,
    private val store: ChatMediaStore,
    private val owner: String,
    private val editable: Boolean,
    private val media: AcpTurnMedia,
    private val readable: suspend (String) -> Boolean,
    private val retained: suspend (ChatMediaRef) -> Unit,
    private val publish: (ChatMediaRef) -> Unit,
) {
    /** [root] is the CLI's working copy, or the project when only the project has the file. */
    suspend fun send(root: File, path: String, linkOnly: Boolean): String = withContext(Dispatchers.IO) {
        check(media.reserve()) {
            "This reply already shows ${AcpTurnMedia.MAX_ITEMS} files. Put related files in one archive or send the rest in the next reply."
        }
        var shown = false
        try {
            check(readable(path)) { "Permission denied: read $path" }
            val file = File(root, path)
            val bytes = AgentWorkspaceArtifacts.requireRegular(root, file).size()
            require(bytes > 0L) { "The file is empty: $path" }
            val type = AgentMediaTools.mimeType(file)
            val ref = if (linkOnly || !store.accepts(bytes)) {
                require(editable || ChatProjectFile.file(projectRoot, path) != null) {
                    "A file of this size is linked to the project, and this turn does not save files there. Send it from an Edit turn."
                }
                ChatProjectFile.link(path, type, bytes)
            } else AgentWorkspaceMediaInput.open(root, file).use { store.import(owner, file.name, type, it) }
            val linked = ChatProjectFile.isLink(ref)
            try {
                if (!linked) retained(ref)
                currentCoroutineContext().ensureActive()
                publish(ref)
                shown = true
            } catch (failure: Throwable) {
                withContext(NonCancellable) { runCatching { store.release(owner, ref) } }
                throw failure
            }
            "FILE_SENT " + buildJsonObject {
                put("name", ref.name); put("path", path); put("media_type", type); put("bytes", bytes)
                put("shown_in_chat", true); put("linked", linked)
                put("note", if (linked) "The card opens the project file after this reply's changes are saved. Keep it at this path."
                    else "The chat keeps its own copy for seven days.")
            }
        } finally { if (!shown) media.giveBack() }
    }

    companion object {
        const val TOOL = "droide_send_file"

        val definition: JsonObject by lazy {
            buildJsonObject {
                put("name", TOOL)
                put("description", "Show a finished file to the user as a card in this Droide chat: image, video, audio, document, archive, APK or any other file. " +
                    "The user can open and share it from the card. Mentioning a path does not attach the file. " +
                    "Send what the user asked for and final results, not routine source edits, logs or intermediate files. " +
                    "Smaller files are copied for seven days; files over 64 MiB, such as long videos, are linked to the project file with no size limit. " +
                    "Save the file in a visible project folder first. Terminal equivalent: droide send <file>.")
                put("inputSchema", buildJsonObject {
                    put("type", "object")
                    put("properties", buildJsonObject {
                        put("path", buildJsonObject {
                            put("type", "string"); put("maxLength", 1_000)
                            put("description", "File in your working copy, relative or absolute")
                        })
                        put("reference_only", buildJsonObject {
                            put("type", "boolean")
                            put("description", "Default false. Link the project file without a copy, whatever its size.")
                        })
                    })
                    put("required", buildJsonArray { add("path") })
                    put("additionalProperties", false)
                })
                put("annotations", buildJsonObject { put("readOnlyHint", true); put("openWorldHint", false) })
            }
        }
    }
}

/** What one CLI reply may show in chat. Image data that waits for the importer is bounded in memory. */
internal class AcpTurnMedia {
    private val reading = hashSetOf<String>()
    private val images = hashSetOf<String>()
    private var items = 0
    private var toolImages = 0
    private var waitingChars = 0L
    private var noticed = false

    @Synchronized fun reserve(): Boolean = (items < MAX_ITEMS).also { if (it) items++ }
    @Synchronized fun giveBack() { items-- }

    /** Images a tool produced, such as a screenshot or a chart. A tool that only reads files adds nothing to the chat. */
    @Synchronized fun fromTool(update: JsonObject): List<JsonObject> {
        val id = update.text("toolCallId") ?: return emptyList()
        update.text("kind")?.let { kind ->
            if (kind !in READING_KINDS) reading -= id else if (reading.size < 256) reading += id
        }
        if (id in reading) return emptyList()
        return (update["content"] as? JsonArray).orEmpty().take(64).mapNotNull { item ->
            val content = (item as? JsonObject)?.takeIf { it.text("type") == "content" }?.get("content") as? JsonObject
            content?.takeIf { it.text("type") == "image" && toolImages < MAX_TOOL_IMAGES && unseen(it) }?.also { toolImages++ }
        }
    }

    /** Agents repeat a tool's content in every update, and may repeat its image in their message. */
    private fun unseen(image: JsonObject): Boolean {
        val data = image.text("data") ?: return true
        return images.size >= 256 || images.add("${data.length}:${data.hashCode()}")
    }

    @Synchronized fun fromMessage(block: JsonObject): JsonObject? = block.takeIf { it.text("type") != "image" || unseen(it) }

    @Synchronized fun admit(block: JsonObject): Boolean {
        val chars = imageChars(block)
        if (items >= MAX_ITEMS || chars > encoded(VisionSupport.MAX_IMAGE_BYTES) ||
            chars > encoded(VisionSupport.MAX_TOTAL_BYTES) - waitingChars) return false
        items++; waitingChars += chars
        return true
    }

    @Synchronized fun done(block: JsonObject, shown: Boolean) {
        waitingChars -= imageChars(block)
        if (!shown) items--
    }

    /** One notice per reply is enough. */
    @Synchronized fun firstNotice(): Boolean = !noticed.also { noticed = true }

    private fun imageChars(block: JsonObject): Long =
        if (block.text("type") == "image") block.text("data")?.length?.toLong() ?: 0L else 0L
    private fun encoded(bytes: Long): Long = (bytes + 2) / 3 * 4
    private fun JsonObject.text(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

    companion object {
        const val MAX_ITEMS = 16
        const val MAX_TOOL_IMAGES = 8
        private val READING_KINDS = setOf("read", "search")
    }
}
