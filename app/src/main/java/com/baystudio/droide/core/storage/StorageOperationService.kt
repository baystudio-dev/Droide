package com.baystudio.droide.core.storage

import com.baystudio.droide.core.*
import java.io.File
import java.io.InputStream
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.TreeSet
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

internal class StorageOperationService(
    private val controller: StorageAccessSource,
    private val files: FileRepository,
) {
    suspend fun execute(args: JsonObject, mode: AgentMode, current: () -> Unit,
                        allow: suspend (String, String, String) -> Unit): String = withContext(Dispatchers.IO) {
        val operation = args.string("operation").ifBlank { "status" }
        require(operation in OPERATIONS) { "Unknown storage operation" }
        require(operation !in MUTATIONS || mode == AgentMode.BUILD) { "Storage changes require BUILD mode" }
        val job = currentCoroutineContext()
        fun checkOwner() { job.ensureActive(); current() }
        if (operation in setOf("status", "locations")) {
            checkOwner()
            allow("read", "device-storage:status", "device-storage:status")
            checkOwner()
            val latest = controller.refresh()
            checkOwner()
            return@withContext status(latest).toString()
        }
        val snapshot = controller.refresh()
        checkOwner()
        accessIssue(snapshot)?.let { error(it) }
        fun checkCurrent() { checkOwner(); controller.requireCurrent(snapshot) }
        checkCurrent()
        val path = args.string("path")
        val source = if (operation == "export") null else target(snapshot, path)
        val destination = if (operation in setOf("write", "mkdir")) source else
            if (operation in setOf("copy", "move", "export")) target(snapshot, args.string("destination")) else null
        suspend fun authorize(target: Target, action: String) {
            checkCurrent()
            val grant = "device-storage:${snapshot.generation}:${target.volume.path}"
            allow("external_directory", target.file.path, grant)
            allow(action, target.file.path, grant)
            checkCurrent()
            if (action == "edit") check(target.volume.writable) { "Storage volume is read only" }
        }
        source?.let { authorize(it, if (operation in setOf("write", "mkdir", "move", "delete")) "edit" else "read") }
        if (destination != null && destination !== source) authorize(destination, "edit")
        if (operation == "import") allow("edit", projectPath(args.string("destination")), args.string("destination"))
        if (operation == "export") allow("read", projectPath(path), path)
        val writes = buildSet {
            destination?.let { add(it.file.path) }
            if (operation in setOf("move", "delete")) add(requireNotNull(source).file.path)
            if (operation == "import") add(files.resolveChecked(args.string("destination")).canonicalPath)
        }
        val reads = buildSet {
            source?.let { if (it.file.path !in writes) add(it.file.path) }
            if (operation == "export") add(files.resolveChecked(path).canonicalPath)
        }
        StorageOperationLocks.withPaths(reads, writes) {
            checkCurrent()
            val result = when (operation) {
                "list" -> list(requireNotNull(source), args, ::checkCurrent)
                "stat" -> requireNotNull(source).open().use { anchor ->
                    val kind = if (source.relative.isEmpty()) AnchoredWorkspaceFiles.Kind.DIRECTORY else anchor.kind(source.relative)
                    buildJsonObject {
                        put("kind", kind.name.lowercase())
                        if (kind == AnchoredWorkspaceFiles.Kind.FILE) anchor.openRead(source.relative).use { input ->
                            put("bytes", input.observe().attributes.size())
                            put("version", version(input, ::checkCurrent))
                        }
                        if (kind == AnchoredWorkspaceFiles.Kind.DIRECTORY) put("version", "directory:" + anchor.directoryKey(source.relative))
                    }
                }
                "read" -> requireNotNull(source).open().use { anchor -> anchor.openRead(source.relative).use { input ->
                    val before = input.observe()
                    require(before.attributes.size() <= MAX_TEXT_BYTES) { "Use terminal tools to read this large file in bounded chunks" }
                    val bytes = input.readBytesBounded(MAX_TEXT_BYTES, ::checkCurrent)
                    check(sameObservation(input.observe(), before)) { "File changed while reading; retry" }
                    val text = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(bytes)).toString()
                    val offset = args["offset"]?.jsonPrimitive?.intOrNull ?: 0
                    require(offset in 0..text.length) { "Invalid text offset" }
                    var end = minOf(text.length, offset + 4000)
                    if (end < text.length && end > offset && text[end - 1].isHighSurrogate()) end--
                    buildJsonObject { put("text", text.substring(offset, end)); put("version", hash(bytes))
                        if (end < text.length) put("next_offset", end) }
                } }
                "mkdir" -> requireNotNull(source).open().use { anchor ->
                    require(source.relative.isNotEmpty()) { "Cannot replace a volume root" }
                    val receipt = anchor.createDirectory(source.relative)
                    check(receipt.published) { "Directory was not created (errno=${receipt.error}); existing contents were preserved" }
                    buildJsonObject { put("created", receipt.published); put("durable", receipt.durable); put("errno", receipt.error) }
                }
                "write" -> {
                    require((args["content"] as? JsonPrimitive)?.isString == true) { "write requires string content" }
                    val bytes = args.string("content").toByteArray(Charsets.UTF_8)
                    require(bytes.size <= MAX_TEXT_BYTES) { "Use a file transfer or terminal for larger content" }
                    bytes.inputStream().use { publish(requireNotNull(destination), it, bytes.size.toLong(), ::checkCurrent) }
                }
                "copy", "export" -> {
                    val root = if (source != null) File(source.volume.path) else files.root
                    val relative = source?.relative ?: projectPath(path)
                    AnchoredWorkspaceFiles(root).use { anchor -> anchor.openRead(relative).use { input ->
                        val before = input.observe()
                        publish(requireNotNull(destination), input, before.attributes.size(), ::checkCurrent) {
                            check(sameObservation(input.observe(), before)) { "Source changed during transfer" }
                        }
                    } }
                }
                "import" -> requireNotNull(source).open().use { anchor -> anchor.openRead(source.relative).use { input ->
                    val before = input.observe()
                    require(before.attributes.size() <= MAX_TRANSFER_BYTES) { "File exceeds the structured transfer limit" }
                    val saved = files.writeStream(projectPath(args.string("destination")), input,
                        expectedBytes = before.attributes.size(), requireAbsent = true,
                        beforePublication = { checkCurrent(); check(sameObservation(input.observe(), before)) { "Source changed during import" } })
                    buildJsonObject { put("bytes", saved); put("scope", "project"); put("saved", true) }
                } }
                "move", "delete" -> moveOrDelete(requireNotNull(source), destination, args.string("version"), ::checkCurrent)
                else -> error("Unsupported operation")
            }
            buildJsonObject {
                put("operation", operation); put("path", source?.file?.path ?: path)
                destination?.let { put("destination", it.file.path) }
                put("scope", if (operation == "import") "project" else "shared-storage-direct")
                put("result", result)
            }.toString()
        }
    }

    private fun list(source: Target, args: JsonObject, current: () -> Unit): JsonObject {
        val limit = args["limit"]?.let {
            require(it is JsonPrimitive && !it.isString) { "List limit must be an integer between 1 and 150" }
            requireNotNull(it.intOrNull).also { count -> require(count in 1..150) { "List limit must be between 1 and 150" } }
        } ?: 150
        val after = args["cursor"]?.let {
            require(it is JsonPrimitive && it.isString) { "Use next_cursor from the previous list page" }
            it.content.also { name -> require(name.isNotEmpty() && '/' !in name && name.length <= 255) { "Invalid list cursor" } }
        }
        val names = TreeSet<String>()
        return source.open().use { anchor ->
            var truncated = false
            anchor.forEachChild(source.relative) { name ->
                current()
                if (after == null || name > after) {
                    if (names.size < limit) names.add(name)
                    else {
                        truncated = true
                        if (name < names.last()) { names.pollLast(); names.add(name) }
                    }
                }
            }
            // Leave room for both layers of JSON escaping and the external MCP response envelope.
            var bytes = 0
            var last: String? = null
            val entries = buildJsonArray {
                for (name in names) {
                    current()
                    val relative = if (source.relative.isEmpty()) name else "${source.relative}/$name"
                    val entry = buildJsonObject { put("name", name); put("kind", anchor.kind(relative).name.lowercase()) }
                    val size = entry.toString().toByteArray(Charsets.UTF_8).size + 1
                    if (bytes + size > 16_000) { truncated = true; break }
                    bytes += size
                    add(entry)
                    last = name
                }
            }
            buildJsonObject {
                put("truncated", truncated)
                if (truncated) put("next_cursor", requireNotNull(last))
                put("entries", entries)
            }
        }
    }

    private fun moveOrDelete(source: Target, destination: Target?, expected: String, current: () -> Unit): JsonObject {
        require(source.relative.isNotEmpty() && expected.isNotBlank()) { "Read stat/version first; volume roots cannot be moved or deleted" }
        if (destination != null) {
            require(source.volume.path == destination.volume.path) { "Cross-volume move requires copy, verification, then explicit delete" }
            require(destination.relative.isNotEmpty() && source.file != destination.file &&
                !destination.file.toPath().startsWith(source.file.toPath())) { "Choose a separate destination outside the source" }
        }
        source.openParent().use { parent ->
            val name = source.file.name
            val kind = parent.kind(name)
            val directory = kind == AnchoredWorkspaceFiles.Kind.DIRECTORY
            require(kind == AnchoredWorkspaceFiles.Kind.FILE || (directory && destination != null)) {
                "Choose a regular file, or a directory for move"
            }
            val key = if (directory) parent.directoryKey(name) else null
            (if (directory) null else parent.openRead(name)).use { original ->
                val before = original?.observe()
                check((if (original == null) "directory:$key" else version(original, current)) == expected) {
                    "File version changed; inspect it again"
                }
                fun verifySource() {
                    if (original == null) check(parent.directoryKey(name) == key) { "Source directory changed" }
                    else {
                        check(sameObservation(requireNotNull(before), original.observe())) { "Source file changed" }
                        SharedStorageFiles.verifyNamed(parent, name, original.observe())
                    }
                }
                if (destination == null) {
                    current(); verifySource()
                    val retained = SharedStorageFiles.retain(parent, name)
                    val path = File(source.file.parentFile, retained).path
                    try {
                        parent.openRead(retained).use { check(version(it, current) == expected) { "Removed file changed" } }
                    } catch (failure: Exception) {
                        if (failure is CancellationException) throw failure
                        throw java.io.IOException("Removal needs review; data retained at $path", failure)
                    }
                    return buildJsonObject { put("removed", true); put("purged", false); put("retained_path", path) }
                }
                destination.openParent().use { target ->
                    val to = destination.file.name
                    current(); verifySource()
                    if (!SharedStorageFiles.tryMove(parent, name, target, to)) {
                        if (original != null) return copyThenMove(source, destination, parent, target, original,
                            expected, current, ::verifySource)
                        SharedStorageFiles.moveDirectory(parent, name, target, to, destination.file) { current(); verifySource() }
                    }
                    try {
                        if (original == null) check(target.directoryKey(to) == key) { "Moved directory changed" }
                        else {
                            check(sameFileMetadata(requireNotNull(before), original.observe())) { "Moved file changed" }
                            SharedStorageFiles.verifyNamed(target, to, original.observe())
                        }
                    } catch (failure: Exception) {
                        throw java.io.IOException("Move needs review; inspect ${source.file} and ${destination.file}", failure)
                    }
                    return buildJsonObject { put("moved", true) }
                }
            }
        }
    }

    private fun copyThenMove(source: Target, destination: Target, parent: AnchoredWorkspaceFiles,
                             target: AnchoredWorkspaceFiles, original: AnchoredWorkspaceFiles.OpenedFile,
                             expected: String, current: () -> Unit, verifySource: () -> Unit): JsonObject {
        val from = source.file.name
        val to = destination.file.name
        // version() consumed the original descriptor. Open the verified name again for the transfer.
        lateinit var verified: AnchoredWorkspaceFiles.Observation
        parent.openRead(from).use { input ->
            verifySource()
            check(sameObservation(input.observe(), original.observe())) { "Source file changed before transfer" }
            SharedStorageFiles.publish(target, destination.file, input, original.observe().attributes.size(), current, verifySource) {
                verified = it
            }
        }
        var sourceLocation = source.file.path
        try {
            target.openRead(to).use { copied ->
                target.forceDirectory()
                current(); verifySource()
                check(sameObservation(copied.observe(), verified)) { "Destination changed before retirement" }
                SharedStorageFiles.verifyNamed(target, to, verified)
                val retained = SharedStorageFiles.retain(parent, from)
                sourceLocation = File(source.file.parentFile, retained).path
                // Retire only after the destination has been flushed, reopened and verified.
                current()
                val savedIdentity = parent.openRead(retained).use { saved ->
                    val identity = saved.observe()
                    check(version(saved, current) == expected && sameObservation(identity, original.observe())) {
                        "Source changed during retirement"
                    }
                    identity
                }
                current()
                SharedStorageFiles.verifyNamed(target, to, verified)
                // Android's FUSE layer can report ENOENT on close after the final name is unlinked.
                original.close()
                val cleaned = SharedStorageFiles.discardOwned(parent, retained, savedIdentity)
                return buildJsonObject {
                    put("moved", true)
                    if (!cleaned) put("retained_path", sourceLocation)
                }
            }
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: Exception) {
            throw java.io.IOException("Move needs review. Inspect ${destination.file} and $sourceLocation. ${failure.message}", failure)
        }
    }

    private fun publish(target: Target, input: InputStream, bytes: Long, current: () -> Unit,
                        verifySource: () -> Unit = {}): JsonObject {
        require(bytes in 0..MAX_TRANSFER_BYTES && target.relative.isNotEmpty()) { "Unsupported transfer size or destination" }
        return target.openParent().use { SharedStorageFiles.publish(it, target.file, input, bytes, current, verifySource) }
    }

    private data class Target(val file: File, val volume: SharedStorageVolume) {
        val relative: String get() = file.relativeTo(File(volume.path)).invariantSeparatorsPath.let { if (it == ".") "" else it }
        fun open() = AnchoredWorkspaceFiles(File(volume.path))
        fun openParent() = open().use { it.openDirectory(relative.substringBeforeLast('/', "")) }
    }

    private fun target(snapshot: StorageAccessSnapshot, path: String): Target {
        val file = ExternalMountPlan.resolve(snapshot, path)
        return Target(file, requireNotNull(snapshot.volumeFor(file.path)))
    }

    private fun projectPath(path: String): String {
        require(path.isNotBlank() && !path.startsWith('/') && AgentWorkspacePathPolicy.visible(path)) { "Use a visible project-relative path" }
        files.resolveChecked(path)
        return path
    }

    private fun version(input: AnchoredWorkspaceFiles.OpenedFile, current: () -> Unit): String {
        val before = input.observe()
        require(before.attributes.size() <= MAX_TRANSFER_BYTES) { "Use terminal tools for this file size" }
        val digest = SharedStorageFiles.checksum(input, before.attributes.size(), current)
        check(sameObservation(input.observe(), before)) { "File changed during observation" }
        return digest.joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    private fun InputStream.readBytesBounded(limit: Int, current: () -> Unit): ByteArray {
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            current()
            val count = read(buffer)
            if (count < 0) break
            check(output.size() + count <= limit) { "File grew past text limit" }
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }

    companion object {
        private const val MAX_TEXT_BYTES = 65536
        private const val MAX_TRANSFER_BYTES = 4L * 1024 * 1024 * 1024
        val OPERATIONS = setOf("status", "locations", "list", "stat", "read", "write", "mkdir", "copy", "move", "delete", "import", "export")
        private val MUTATIONS = setOf("write", "mkdir", "copy", "move", "delete", "import", "export")
        private fun JsonObject.string(key: String): String = this[key]?.jsonPrimitive?.contentOrNull.orEmpty()
        private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
        private fun sameObservation(a: AnchoredWorkspaceFiles.Observation, b: AnchoredWorkspaceFiles.Observation) =
            sameFileMetadata(a, b) && a.changed == b.changed
        private fun sameFileMetadata(a: AnchoredWorkspaceFiles.Observation, b: AnchoredWorkspaceFiles.Observation) =
            a.attributes.fileKey() == b.attributes.fileKey() && a.attributes.size() == b.attributes.size() &&
                a.attributes.lastModifiedTime() == b.attributes.lastModifiedTime()
        private fun accessIssue(snapshot: StorageAccessSnapshot): String? = when {
            !snapshot.supported -> "Direct shared storage requires Android 11 or later and a build with device storage support. Use the Android file picker to import or export."
            !snapshot.enabled -> "Turn on Access shared files in Droide Settings > Files & Workspace."
            !snapshot.granted -> "Grant Android file access to Droide in system settings, then check storage status again."
            snapshot.volumes.isEmpty() -> "Android has not reported a mounted shared volume. Check that the volume is mounted, then request locations again."
            else -> null
        }

        private fun status(snapshot: StorageAccessSnapshot) = buildJsonObject {
            val issue = accessIssue(snapshot)
            put("supported", snapshot.supported); put("enabled", snapshot.enabled); put("granted", snapshot.granted)
            put("ready", issue == null)
            if (issue != null) put("reason", issue)
            put("generation", snapshot.generation)
            put("locations", buildJsonArray { snapshot.volumes.forEach { volume -> add(buildJsonObject {
                put("path", volume.path); put("label", volume.label); put("writable", volume.writable)
                if (volume.primary) put("terminal_alias", "/sdcard")
            }) } })
            put("note", "Shared-file changes are direct, outside project diff/Undo. This tool uses the current Android grant independently of shell mounts. Private app data remains Android-protected. Project import/export uses saved bytes; shared storage is not a POSIX build workspace.")
        }
    }
}
