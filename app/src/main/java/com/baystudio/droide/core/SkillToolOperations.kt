package com.baystudio.droide.core

import kotlinx.serialization.json.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** One contract for the built-in agent and the terminal/chat external-CLI MCP bridge. */
internal object SkillToolOperations {
    private val operations = setOf("list", "load", "list_resources", "read_resource", "copy_resource", "save", "import", "remove")
    private val fields = setOf("operation", "name", "query", "path", "destination", "scope", "content", "expected_sha256", "offset", "replace")
    private class Denied(val result: String) : IllegalStateException(result)

    fun definition(catalog: List<SkillSummary> = emptyList(), hasMore: Boolean = false): JsonObject = buildJsonObject {
        put("type", "function")
        put("function", buildJsonObject {
            put("name", "skill")
            put("description", buildString {
                append("Discover/load reusable SKILL.md instructions on demand. Explicit /skill/name or @skill/name selects a skill: load it before following it. ")
                append("Use list with query/offset to find skills; load/read_resource return bounded pages; continue using offset plus expected_sha256 from the first page. Save full SKILL.md frontmatter+body to scope=workspace (this project, default) or scope=user (the user's personal library, available in every project). Reads combine libraries unless scope is supplied. ")
                append("Updating requires expected_sha256 from the current load. When the user asks to add skills, import a project folder, ZIP/.skill file or this conversation's attachment path: every folder with SKILL.md becomes one skill with all its files. Installed names are kept and reported; use replace=true only if the user wants them replaced. Import never executes scripts or grants permissions. Use remove(name, scope) only when the user asks to delete a skill: it deletes the whole folder and cannot be undone. Built-in skills cannot be removed. ")
                append("Use copy_resource to copy a resource file or whole folder to a new project destination before using ordinary file/shell tools. ")
                var listed = 0
                var remainingBytes = 8_000
                for (item in catalog.take(40)) {
                    if (item.name.length > 500) continue
                    val segment = "${if (listed == 0) "Available: " else "; "}${item.name}: ${clip(item.description, 120)}"
                    val bytes = JsonPrimitive(segment).toString().toByteArray(Charsets.UTF_8).size
                    if (bytes > remainingBytes) continue
                    append(segment); listed++; remainingBytes -= bytes
                }
                if (hasMore || listed < catalog.size) append("; more available via operation=list.")
            })
            put("parameters", buildJsonObject {
                put("type", "object"); put("additionalProperties", false)
                put("properties", buildJsonObject {
                    put("operation", buildJsonObject { put("type", "string"); put("enum", JsonArray(operations.map(::JsonPrimitive))); put("description", "Default: load") })
                    for (key in listOf("name", "query", "path", "destination", "expected_sha256"))
                        put(key, buildJsonObject { put("type", "string"); put("maxLength", 500) })
                    put("scope", buildJsonObject { put("type", "string"); put("enum", JsonArray(listOf("workspace", "user").map(::JsonPrimitive))) })
                    put("content", buildJsonObject { put("type", "string"); put("maxLength", SkillDocumentFormat.MAX_BYTES) })
                    put("replace", buildJsonObject { put("type", "boolean"); put("description", "import only. Default: false") })
                    put("offset", buildJsonObject { put("type", "integer"); put("minimum", 0); put("maximum", SkillDocumentFormat.MAX_BYTES) })
                })
            })
        })
    }

    suspend fun execute(
        args: JsonObject,
        management: SkillManagement,
        mode: AgentMode,
        owner: String? = null,
        workingFiles: FileRepository? = null,
        review: (suspend (summary: String, targets: List<String>) -> String?)? = null,
        permission: suspend (String, String) -> String?,
    ): String = withContext(Dispatchers.IO) { executeOnIo(args, management, mode, owner, workingFiles, review, permission) }

    /** [owner] opens attachments of its conversation. [workingFiles] is the copy an external CLI works in, reviewed when its turn ends. */
    private suspend fun executeOnIo(args: JsonObject, management: SkillManagement, mode: AgentMode, owner: String?, workingFiles: FileRepository?,
        review: (suspend (String, List<String>) -> String?)?, permission: suspend (String, String) -> String?): String = try {
        require(args.keys.all { it in fields }) { "Unknown skill argument" }
        fun text(key: String, default: String = ""): String {
            val value = args[key] ?: return default
            require(value is JsonPrimitive && value.isString && value.content.length <= if (key == "content") SkillDocumentFormat.MAX_BYTES else 500) { "Invalid $key" }
            return value.content
        }
        args.keys.filter { it != "offset" && it != "replace" }.forEach { text(it) }
        fun required(key: String) = text(key).also { require(it.isNotBlank()) { "Missing $key" } }
        suspend fun allow(action: String, resource: String) { permission(action, resource)?.let { throw Denied(it) } }
        val operation = text("operation", "load")
        require(operation in operations) { "Unsupported skill operation" }
        val name = text("name")
        val expectedHash = text("expected_sha256").takeIf { it.isNotEmpty() }
        val offset = args["offset"]?.let { value ->
            require(value is JsonPrimitive && !value.isString && value.intOrNull != null) { "Invalid skill offset" }
            value.intOrNull!!
        } ?: 0
        require(offset in 0..SkillDocumentFormat.MAX_BYTES)
        val replace = args["replace"]?.let { value ->
            requireNotNull((value as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull) { "Invalid replace" }
        } ?: false
        allow("skill", name.ifBlank { "catalog" })
        val requestedScope = text("scope").takeIf { "scope" in args }
        require(requestedScope == null || requestedScope in setOf("workspace", "user")) { "Invalid skill scope" }
        val scope = requestedScope ?: "workspace"
        fun destination(skillName: String, library: String = scope) = if (library == "user") "personal-skill:$skillName" else ".droide/skills/$skillName/SKILL.md"
        suspend fun edit(summary: String, targets: List<String>) {
            if (review == null) targets.forEach { allow("edit", it) } else review(summary, targets)?.let { throw Denied(it) }
        }
        if (operation in setOf("save", "import", "copy_resource", "remove"))
            require(mode == AgentMode.BUILD) { "Changing skills requires Build mode" }
        when (operation) {
            "list" -> {
                val query = text("query")
                val catalog = management.manager(requestedScope).modelCatalog().filter { query.isBlank() || it.name.contains(query, true) || it.description.contains(query, true) }
                require(offset <= catalog.size) { "Catalog changed. Start listing at offset 0." }
                val page = catalog.drop(offset).take(20)
                buildJsonObject {
                    put("discovery_limit", 160)
                    put("skills", JsonArray(page.map { buildJsonObject {
                        put("name", it.name); put("description", clip(it.description, 240)); put("source", it.sourceLabel)
                    } }))
                    put("next_offset", if (offset + page.size < catalog.size) JsonPrimitive(offset + page.size) else JsonNull)
                }.toString()
            }
            "load" -> {
                val document = management.document(required("name"), requestedScope)
                val body = SkillDocumentFormat.body(document.markdown)
                "# ${document.skill.name}: ${document.skill.description}\nSource: ${document.skill.sourceLabel}\n\n" +
                    page(body, offset, expectedHash, document.version.sha256) + "\n[skill_sha256=${document.version.sha256}; resources: use list_resources/read_resource, or copy_resource for a file or folder]"
            }
            "list_resources" -> {
                val paths = management.resources(required("name"), requestedScope)
                require(offset <= paths.size) { "Resources changed. Start at offset 0." }
                var characters = 0
                val page = paths.drop(offset).takeWhile { path -> characters.also { characters += path.length + 3 } < 6_000 }
                buildJsonObject {
                    put("total", paths.size)
                    put("paths", JsonArray(page.map(::JsonPrimitive)))
                    put("next_offset", if (offset + page.size < paths.size) JsonPrimitive(offset + page.size) else JsonNull)
                }.toString()
            }
            "read_resource" -> {
                allow("read", "skill:${required("name")}/${required("path")}")
                val content = management.readResource(name, required("path"), requestedScope)
                val hash = DiskFileVersion.fromText(content).sha256
                page(content, offset, expectedHash, hash) + "\n[resource_sha256=$hash]"
            }
            "copy_resource" -> {
                allow("read", "skill:${required("name")}/${required("path")}")
                val destination = required("destination")
                if (workingFiles == null) allow("edit", destination)
                val copied = management.copyResource(name, required("path"), destination, requestedScope, workingFiles ?: management.files)
                "Copied ${copied.size} file(s) to $destination" + if (workingFiles == null) "" else " in the CLI working directory"
            }
            "remove" -> {
                val document = management.document(required("name"), requestedScope)
                val library = management.removableFrom(document)
                val files = management.fileCount(document)
                edit("Delete skill $name (files: $files)", listOf(destination(name, library)))
                management.remove(name, library, expectedHash ?: document.version.sha256)
                val remaining = management.catalog().firstOrNull { it.name == name }
                buildJsonObject {
                    put("removed", true); put("name", name); put("scope", library); put("files", files)
                    if (remaining != null) put("note", "Another skill with this name is now used: ${remaining.sourceLabel}")
                }.toString()
            }
            "save" -> {
                val markdown = required("content")
                val skillName = SkillDocumentFormat.validate(markdown)
                if (name.isNotEmpty()) require(name == skillName) { "Name differs from SKILL.md frontmatter" }
                allow("edit", destination(skillName))
                receipt(management.save(markdown, scope, expectedHash))
            }
            else -> {
                allow("read", required("path"))
                receipt(scope, management.importPath(required("path"), scope, replace, workingFiles?.root, owner) { names ->
                    edit("Add skills: ${names.size}", names.map { destination(it) })
                })
            }
        }
    } catch (denied: Denied) { denied.result }

    private fun clip(text: String, limit: Int): String {
        var end = minOf(text.length, limit)
        if (end > 0 && end < text.length && text[end - 1].isHighSurrogate() && text[end].isLowSurrogate()) end--
        return text.substring(0, end)
    }

    private fun receipt(document: SkillDocument): String = buildJsonObject {
        put("saved", true); put("name", document.skill.name); put("scope", document.managedScope)
        put("sha256", document.version.sha256); put("scriptsExecuted", false)
    }.toString()

    private fun receipt(scope: String, result: SkillImport): String = buildJsonObject {
        put("saved", result.installed.isNotEmpty()); put("scope", scope)
        put("skills", JsonArray(result.installed.map { buildJsonObject {
            put("name", it.document.skill.name); put("files", it.files); put("sha256", it.document.version.sha256)
        } }))
        if (result.existing.isNotEmpty()) {
            put("already_installed", JsonArray(result.existing.map(::JsonPrimitive)))
            put("note", "These skills were left unchanged. Ask the user before importing again with replace=true.")
        }
        if (result.rejected.isNotEmpty()) put("not_imported", JsonArray(result.rejected.take(20).map { JsonPrimitive(clip(it, 300)) }))
        put("scriptsExecuted", false)
    }.toString()

    private fun page(text: String, offset: Int, expectedHash: String?, actualHash: String): String {
        require(if (offset == 0) expectedHash == null || expectedHash == actualHash else expectedHash == actualHash) {
            "Skill/resource changed or continuation has no expected_sha256. Restart at offset 0."
        }
        require(offset <= text.length && !(offset > 0 && offset < text.length && text[offset].isLowSurrogate() && text[offset - 1].isHighSurrogate())) { "Invalid text offset" }
        var end = minOf(text.length, offset + 8_000)
        if (end < text.length && end > 0 && text[end - 1].isHighSurrogate() && text[end].isLowSurrogate()) end--
        return text.substring(offset, end) + if (end < text.length) "\n[next_offset=$end; continue with the same skill/resource, expected_sha256 and offset]" else ""
    }
}
