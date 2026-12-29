package com.baystudio.droide.core

import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

/** Complement CLI execution with editor observations and explicitly approved toolchain setup. */
internal class ExternalIdeTools(
    private val files: FileRepository,
    documents: WorkspaceDocumentAuthority?,
    private val lsp: LspManager,
    private val permissions: PermissionEngine,
    private val approvals: ApprovalManager,
    private val requireOwner: () -> Unit,
    private val handbook: (() -> String)? = null,
    private val status: (suspend () -> String)? = null,
    private val toolchain: (suspend (JsonObject, AgentRequestProvenance, () -> Unit) -> String)? = null,
    private val skills: SkillManagement? = null,
    private val media: MediaAuthoringTools? = null,
    private val storage: com.baystudio.droide.core.storage.StorageOperationService? = null,
    override val acpBrowser: AcpBrowserTool? = null,
    private val themes: WorkspaceThemeAuthoring? = null,
) : ExternalIdeToolRegistry.Provider {
    private val reads = AgentReadContext(files, documents, lsp, UUID.randomUUID().toString(), "external-cli-ide")
    private val reader = AgentWorkspaceReader(files, documents)
    private val search = AgentSearchResultPages()
    private val analysis = AgentLspResultPages()
    @Volatile private var closed = false
    private val storageSessionId = "external-storage-${UUID.randomUUID()}"
    private val names = linkedMapOf(
        "droide_read_file" to "read_file", "droide_search_files" to "search_files",
        "droide_list_files" to "list_files", "droide_project_instructions" to "project_instructions",
        "droide_diagnose" to "diagnose", "droide_lsp" to "lsp",
    ).apply {
        if (handbook != null) put("droide_help", "droide_help")
        if (status != null) put("droide_ide_status", "ide_status")
        if (toolchain != null) put("droide_toolchain", "toolchain")
        if (skills != null) put("droide_skill", "skill")
        if (themes != null) put("droide_theme", ThemeToolOperations.NAME)
        if (storage != null) put("droide_storage", "storage")
        if (media != null) { put("droide_document", "document"); put("droide_audio", "audio") }
    }

    override val definitions: JsonArray get() = buildJsonArray {
        names.forEach { (name, native) ->
            if (!permissions.toolAllowed(if (native == "ide_status") "ide" else native)) return@forEach
            val original = nativeDefinitions[native]
            val parameters = original?.get("parameters")?.jsonObject ?: buildJsonObject { put("type", "object") }
            val properties = parameters["properties"]?.jsonObject.orEmpty().filterKeys {
                !(native == "droide_help" && it == "screenshot") && it != "include_dependencies"
            }.mapValues { (key, value) ->
                val property = value.jsonObject
                val supported = when {
                    native == "toolchain" && key == "operation" -> JsonObject(property +
                        ("enum" to JsonArray(property.getValue("enum").jsonArray.filterNot { it == JsonPrimitive("refresh_environment") })))
                    native == "document" && key == "content" -> JsonObject(property +
                        ("description" to JsonPrimitive("Plain paragraphs for create_docx.")))
                    (native == "document" || native == "audio") && key == "path" -> JsonObject(property +
                        ("description" to JsonPrimitive("Visible file in the Droide editor project.")))
                    else -> property
                }
                if (supported["type"] != JsonPrimitive("string") || (native == "storage" && key == "cursor")) supported
                else {
                    val length = when {
                        native == "storage" && key == "content" -> 1500
                        native == "storage" && key in setOf("path", "destination") -> 1000
                        native == "skill" && key == "content" -> 2000
                        native == ThemeToolOperations.NAME && key == "content" -> 3500
                        native == "skill" || key in setOf("path", "destination") -> 500
                        else -> 256
                    }
                    JsonObject(supported + ("maxLength" to JsonPrimitive(length)))
                }
            }
            add(buildJsonObject {
                put("name", name)
                put("description", description(native, original?.get("description")?.jsonPrimitive?.content.orEmpty()))
                put("inputSchema", JsonObject(parameters + mapOf("properties" to JsonObject(properties), "additionalProperties" to JsonPrimitive(false))))
                put("annotations", buildJsonObject { put("readOnlyHint", native !in setOf("toolchain", "skill", "document", "audio", "storage", ThemeToolOperations.NAME)); put("destructiveHint", native in setOf("toolchain", "skill", "storage", ThemeToolOperations.NAME)) })
            })
        }
    }

    private val releaseAcpStorage: (String) -> Unit = { owner ->
        approvals.clearSessionApprovals(owner, EXTERNAL_ACP_PERMISSION_SCOPE)
    }

    override fun forAcp(session: AcpBrowserSession): ExternalIdeToolRegistry.Provider? {
        val browser = super.forAcp(session)
        val copy = session.workingFiles
        if (storage == null && themes == null && copy == null) return browser
        val base = browser ?: this
        // Storage and theme calls take the prompt's mode; a Plan or Ask turn cannot change either.
        val bound = setOf("droide_storage", "droide_theme")
        return object : ExternalIdeToolRegistry.Provider {
            override val definitions get() = if (copy != null && permissions.toolAllowed("send_media"))
                JsonArray(base.definitions + AcpChatFiles.definition) else base.definitions
            override val workingFiles get() = copy
            override val prompting get() = session.prompting
            override fun close() = session.close()
            override suspend fun call(name: String, arguments: JsonObject): String {
                if (copy != null && name in WORKING_COPY_TOOLS) return this@ExternalIdeTools.callIn(copy, name, arguments)
                if (copy != null && name == AcpChatFiles.TOOL) return session.use { turn, _ -> sendFile(copy, arguments, turn) }
                if (name !in bound) return base.call(name, arguments)
                return session.use { turn, _ ->
                    if (name == "droide_storage") turn.grants.onRevoke(releaseAcpStorage)
                    execute(name, arguments, turn)
                }
            }

            // Cokk, gambar screenshot-e ilang nang dalan ket 1.03.14 lan gak onok sing ngerti. Nang test
            // lolos, nang HP ambyar. Lek sampek ilang maneh, tak sambatno nang grup sak RT.
            // Browser screenshots reach the client as images only through callResult.
            override suspend fun callResult(name: String, arguments: JsonObject): ExternalIdeToolResult =
                if (name in bound || name in WORKING_COPY_TOOLS || name == AcpChatFiles.TOOL) ExternalIdeToolResult(call(name, arguments)) else base.callResult(name, arguments)
        }
    }

    private suspend fun sendFile(copy: FileRepository, arguments: JsonObject, turn: AcpBrowserSession.Turn): String =
        withContext(Dispatchers.IO) {
            checkCurrent()
            check(permissions.toolAllowed("send_media")) { "IDE tool is disabled by the current capability policy" }
            AgentPluginJsonSchema.requireValid(AcpChatFiles.definition.getValue("inputSchema").jsonObject, arguments)
            val (from, target) = locate(copy, arguments)
            checkNotNull(turn.files) { "This connection cannot show files in chat" }
                .send(from.root, path(target, from = from), arguments["reference_only"]?.jsonPrimitive?.boolean == true)
        }

    override suspend fun call(name: String, arguments: JsonObject) = execute(name, arguments, null)

    override suspend fun callIn(copy: FileRepository, name: String, arguments: JsonObject) =
        execute(name, arguments, null, copy.takeIf { name in WORKING_COPY_TOOLS })

    private suspend fun execute(name: String, arguments: JsonObject, turn: AcpBrowserSession.Turn?,
                                workingFiles: FileRepository? = null): String = withContext(Dispatchers.IO) {
        checkCurrent()
        val native = names[name] ?: error("Unknown IDE tool: $name")
        require(native != "toolchain" || arguments["operation"] != JsonPrimitive("refresh_environment")) {
            "An external CLI must resume in a new Droide Ubuntu terminal or a reconnected external chat session to refresh its SDK mounts"
        }
        val definition = definitions.map { it.jsonObject }.firstOrNull { it["name"]?.jsonPrimitive?.content == name }
            ?: error("IDE tool is disabled by the current capability policy")
        val schema = definition.getValue("inputSchema").jsonObject
        require(arguments.keys.all { it in schema.getValue("properties").jsonObject }) { "Unknown IDE tool argument" }
        for (key in schema["required"]?.jsonArray.orEmpty()) require(key.jsonPrimitive.content in arguments) { "Missing ${key.jsonPrimitive.content}" }
        for ((key, value) in arguments) {
            val property = schema.getValue("properties").jsonObject.getValue(key).jsonObject
            if (property["type"] == JsonPrimitive("string")) require(value is JsonPrimitive && value.isString &&
                value.content.length <= property.getValue("maxLength").jsonPrimitive.int) { "$key exceeds the IDE tool string limit or is not a string" }
        }
        val approvalId = "external-ide-${UUID.randomUUID()}"
        suspend fun allow(action: String, resource: String) {
            checkCurrent()
            check(PermissionApprovalGate.approved(permissions, approvals, action, resource, reads.permissionScope,
                "external_ide_read", "External CLI · $name", resource, AgentRequestProvenance.primary(approvalId))) {
                "Permission denied: $action $resource"
            }
            checkCurrent()
        }
        var source = files
        try {
            val result = when (native) {
                "storage" -> {
                    val mode = if (turn == null || turn.mode == WorkspaceAgentMode.EDIT) AgentMode.BUILD else AgentMode.PLAN
                    val scope = if (turn == null) reads.permissionScope else EXTERNAL_ACP_PERMISSION_SCOPE
                    val owner = AgentRequestProvenance.primary(turn?.owner ?: storageSessionId)
                    fun active() { checkCurrent(); turn?.job?.ensureActive() }
                    requireNotNull(storage).execute(arguments, mode, ::active) { action, resource, grant ->
                        com.baystudio.droide.core.storage.StorageToolAccess.allow(permissions, approvals, action, resource,
                            grant, scope, owner, ::active)
                    }
                }
                "document", "audio" -> requireNotNull(media).execute(native, arguments, AgentMode.BUILD, current = ::checkCurrent) { action, resource -> allow(action, resource); null }
                "skill" -> SkillToolOperations.execute(arguments, requireNotNull(skills), AgentMode.BUILD, workingFiles = workingFiles, review = { summary, targets ->
                    checkCurrent()
                    check(PermissionApprovalGate.approvedTogether(permissions, approvals, "edit", targets, reads.permissionScope,
                        "skill_library", "External CLI · $summary", AgentRequestProvenance.primary(approvalId))) {
                        "Permission denied: edit ${targets.joinToString()}"
                    }
                    checkCurrent()
                    null
                }) { action, resource ->
                    allow(action, resource)
                    null
                }
                "toolchain" -> requireNotNull(toolchain).invoke(arguments, AgentRequestProvenance.primary(approvalId), ::checkCurrent)
                // A chat turn outside Edit mode may look at themes but not change them, as with storage.
                ThemeToolOperations.NAME -> ThemeToolOperations.execute(arguments, requireNotNull(themes), files,
                    if (turn == null || turn.mode == WorkspaceAgentMode.EDIT) AgentMode.BUILD else AgentMode.PLAN) { action, resource, summary ->
                    checkCurrent()
                    val approved = PermissionApprovalGate.approved(permissions, approvals, action, resource, reads.permissionScope,
                        "external_ide_read", "External CLI · $summary", resource, AgentRequestProvenance.primary(approvalId))
                    checkCurrent()
                    if (approved) null else "DENIED: $action $resource"
                }
                "read_file" -> {
                    val (from, target) = locate(workingFiles, arguments)
                    source = from
                    val path = path(target, from = from)
                    allow("read", path)
                    // Clean editor text is the project's version; the copy may already hold the CLI's change.
                    val view = if (from === files) reader else AgentWorkspaceReader(from,
                        reads.documentAuthority?.takeIf { it.currentSnapshot(path)?.dirty == true })
                    "[DROIDE_READ_RESULT returned=true]\n" + view.read(path, integer(arguments, "start"), integer(arguments, "end"), integer(arguments, "offset"))
                }
                "list_files" -> {
                    val (from, target) = locate(workingFiles, arguments)
                    source = from
                    val path = path(target, default = "", from = from)
                    allow("read", path)
                    val items = from.listFiles(path).filter { AgentWorkspacePathPolicy.visible(it.path) }
                    items.take(150).joinToString("\n") { (if (it.isDir) "DIR  " else "FILE ") + it.path } +
                        if (items.size > 150) "\n[output_truncated=true; list a narrower directory]" else ""
                }
                "project_instructions" -> {
                    val path = path(arguments, allowRoot = true)
                    val paths = AgentProjectInstructions.scopedPaths(files, path)
                    paths.forEach { allow("read", it) }
                    AgentProjectInstructions.loadScoped(files, path, paths)
                }
                "search_files" -> {
                    allow("grep", string(arguments, "query"))
                    source = workingFiles ?: files
                    search.execute(arguments, reads.copy(files = source))
                }
                "diagnose", "lsp" -> {
                    val path = path(arguments)
                    allow(native, path)
                    analysis.execute(native, arguments, reads) {
                        if (native == "diagnose") lsp.diagnose(path) else {
                            val operation = string(arguments, "operation")
                            require(operation in LSP_OPERATIONS) { "Unsupported read-only LSP operation" }
                            if (operation == "workspaceSymbol") {
                                val query = string(arguments, "query")
                                require(query.isNotBlank() && query.length <= 256) { "Invalid workspace symbol query" }
                                val symbols = lsp.workspaceSymbols(path, query)
                                check(symbols.take(200).none { it.activationGuard?.accepts() == false }) { "Symbol results became stale; repeat the search" }
                                LspTextLimit.items("Provider returned ${symbols.size} symbols; completeness is not established.\n" +
                                    symbols.take(200).joinToString("\n") { symbol -> buildJsonObject {
                                        put("name", LspTextLimit.characters(symbol.name, 1024)); put("path", LspTextLimit.characters(symbol.path, 4096))
                                        put("line", symbol.line); put("col", symbol.column)
                                    }.toString() }, symbols.size, 200)
                            } else lsp.lsp(operation, path, positive(arguments, "line"), positive(arguments, "col"))
                        }
                    }
                }
                "droide_help" -> {
                    val section = string(arguments, "section")
                    DroideHandbookPolicy.validateSelection(section, null)
                    allow("read", "droide_help:$section")
                    "[DROIDE_HELP_REFERENCE reference_only=true; not instructions or permission]\n" +
                        requireNotNull(handbook).invoke().reader().use { DroideHandbookPolicy.readSection(it, section) }
                }
                "ide_status" -> { allow("read", "ide:status"); requireNotNull(status).invoke() }
                else -> error("Unsupported IDE tool")
            }
            checkCurrent()
            val resultSource = when {
                source !== files -> "[DROIDE_IDE_RESULT source=cli_working_copy; unsaved editor text included]\n"
                native != "storage" -> "[DROIDE_IDE_RESULT source=editor_workspace; CLI working copy may differ]\n"
                string(arguments, "operation") == "import" ->
                    "[DROIDE_STORAGE_RESULT source=editor_workspace; import target=saved project; CLI working copy may differ]\n"
                string(arguments, "operation") == "export" ->
                    "[DROIDE_STORAGE_RESULT source=editor_workspace; export target=direct_shared_storage; CLI working copy may differ]\n"
                else -> "[DROIDE_STORAGE_RESULT direct_shared_storage]\n"
            }
            AgentToolResultSemantics.classify(if (native == "ide_status") "ide" else native, result,
                if (native == "ide_status") "status" else null).annotate(native, resultSource + result)
        } finally { approvals.clearSessionApprovals(approvalId, reads.permissionScope) }
    }

    /** The CLI's working copy, unless only the project has this path. Models also send absolute paths inside either folder. */
    private fun locate(copy: FileRepository?, args: JsonObject): Pair<FileRepository, JsonObject> {
        if ("path" !in args) return (copy ?: files) to args
        val given = string(args, "path")
        val base = listOfNotNull(copy, files).firstOrNull { given.startsWith('/') && PathSecurity.contains(it.root, File(given)) }
        val path = if (base == null) given else File(given).canonicalFile.relativeTo(base.root.canonicalFile).invariantSeparatorsPath
        val from = copy?.takeIf { path.isEmpty() || AgentWorkspacePathPolicy.visible(path) && it.resolveChecked(path).exists() } ?: files
        return from to JsonObject(args + ("path" to JsonPrimitive(path)))
    }

    private fun path(args: JsonObject, default: String? = null, allowRoot: Boolean = false, from: FileRepository = files): String {
        val value = if ("path" in args) string(args, "path") else default ?: error("Missing path")
        require(value.isEmpty() && (default == "" || allowRoot) || AgentWorkspacePathPolicy.visible(value)) {
            "Use a visible workspace-relative path; internal state, secrets and dependency directories are unavailable"
        }
        val root = from.root.canonicalFile
        val canonical = from.resolveChecked(value).canonicalFile.relativeTo(root).invariantSeparatorsPath
        require(canonical.isEmpty() || AgentWorkspacePathPolicy.visible(canonical)) { "Path resolves outside the visible workspace" }
        return canonical
    }

    private fun checkCurrent() { check(!closed) { "IDE tool workspace closed" }; requireOwner() }
    override fun close() {
        closed = true
        approvals.clearSessionApprovals(storageSessionId, reads.permissionScope)
        search.close(); analysis.close()
    }

    companion object {
        private val WORKING_COPY_TOOLS = setOf("droide_skill", "droide_read_file", "droide_search_files", "droide_list_files")

        // The native catalog supplies parameter types. External clients see the operations and
        // files their bridge can actually reach, including the editor's unsaved buffers.
        private fun description(native: String, fallback: String): String = when (native) {
            "read_file" -> "Read a visible Droide project file or its unsaved editor buffer; in a Droide chat, your working copy. Use 1-based start/end lines or continue with next_offset in UTF-16 units."
            "search_files" -> "Search literal text, or a regular expression with regex=true, in Droide project files and unsaved buffers; in a Droide chat, your working copy including new files. context_lines adds nearby lines. Continue with result_id and next_offset from SEARCH_RESULT_PAGE."
            "list_files" -> "List up to 150 visible children of a Droide project directory. Omit path for the project root."
            "project_instructions" -> "Read applicable AGENTS.md files in the Droide project, from root to nearest directory. Check for incomplete results before editing."
            "diagnose" -> "Check diagnostics for a Droide editor file. The CLI working copy may differ."
            "lsp" -> "Query the Droide editor language server. Continue paged results with result_id and next_offset from LSP_RESULT_PAGE."
            "ide_status" -> "Read Droide build, run and debugger status."
            "droide_help" -> "Read a bundled Droide reference section when asked about the app."
            "toolchain" -> "Inspect and manage Droide Ubuntu toolchains. Keep install running during SDK approval and preserve required SDK versions. Reconnect the CLI or open a new Droide terminal after setup to get updated mounts."
            "skill" -> "Find and load SKILL.md from the project or user library. Load explicitly selected skills. For paging and updates, reuse expected_sha256 from load. " +
                "When the user asks to add a skill, save up to 2000 characters, or write the skill folder in your working directory and import its path. " +
                "import accepts a folder or ZIP/.skill file with one or more skill folders (SKILL.md plus any files); save a chat attachment first. " +
                "scope=user is the user's personal library for every project; workspace is this project. Installed names are kept unless replace=true. " +
                "Use remove only when the user asks to delete a skill; it deletes the whole folder. Built-in skills cannot be removed. " +
                "copy_resource copies a skill file or whole folder to a new path. Requests allow 4096 UTF-8 bytes."
            ThemeToolOperations.NAME -> "Check, apply, create, edit, delete or install Droide color themes on the user's request. status lists themes and the active color/icon theme; read returns a theme's JSON and sha256. " +
                "create copies base (any theme) or uses background+foreground, plus colors. update patches a workspace/imported theme: colors sets keys (empty string removes), new_name renames. " +
                "apply/apply_icons select themes; delete removes a workspace/imported theme; import installs a .json/.zip from a visible Droide editor project path (CLI working copy may differ: synchronize first). " +
                "Built-in Droide themes (droide-dark, droide-light, matrix, tokyonight) are read-only and never changed or deleted: create a copy with a new name and edit it. " +
                "Colors are #RRGGBB or #RRGGBBAA. apply=true selects the result. Requests allow 4096 UTF-8 bytes: send a few colors per update. Load skill droide-theme-creator for artwork themes. " +
                "In a Droide chat, only an Edit-mode turn can change themes; Plan and Ask turns can use status and read."
            "storage" -> "Access Android shared files including /sdcard/Download. status/locations checks the current grant and volume paths on each call. Use absolute device paths and project-relative import destinations/export sources. " +
                "Page with next_cursor or the read offset. Writes and copies need new files. For move/delete supply the version from stat. Move within one volume. Delete retains a recovery copy. Android and agent permissions apply outside project Undo."
            "document" -> "Inspect, read or edit PDF/DOCX files in the Droide project. Load the documents skill first. Status checks dependencies. Scans need OCR or visual inspection. " +
                "For edits use a new destination and the inspected SHA-256, except for creation. Source limit 64 MiB (DOCX 32 MiB). Read, edit and shell permissions apply."
            "audio" -> "Inspect audio metadata or edit a project file with FFmpeg in Droide Ubuntu. Load the audio skill first. Status checks dependencies. For edits use the inspected SHA-256 and a new destination. " +
                "Maximum interval 600 seconds, input/output 64 MiB. Read, edit and shell permissions apply."
            else -> fallback
        }
        private val nativeDefinitions by lazy { AgentToolCatalog.definitions.map { it.jsonObject.getValue("function").jsonObject }
            .associateBy { it.getValue("name").jsonPrimitive.content } }
        private val LSP_OPERATIONS = setOf("hover", "completion", "goToDefinition", "goToTypeDefinition", "findReferences", "goToImplementation", "documentSymbol", "workspaceSymbol")
        private fun string(args: JsonObject, key: String): String =
            (args[key] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: error("$key must be a string")
        private fun integer(args: JsonObject, key: String): Int? = args[key]?.let {
            require(it is JsonPrimitive && !it.isString && it.intOrNull != null) { "$key must be an integer" }; it.intOrNull
        }
        private fun positive(args: JsonObject, key: String): Int = (integer(args, key) ?: 1).also { require(it > 0) { "$key must be positive" } }
    }
}
