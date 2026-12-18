package com.baystudio.droide.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*

/** One contract for the built-in agent ("theme") and the external-CLI MCP bridge ("droide_theme"). */
internal object ThemeToolOperations {
    const val NAME = "theme"
    private val operations = listOf("status", "read", "create", "update", "apply", "apply_icons", "delete", "import")
    private val writes = setOf("create", "update", "apply", "apply_icons", "delete", "import")
    private val strings = mapOf("operation" to 16, "name" to 256, "new_name" to 80, "base" to 256, "content" to MAX_WORKSPACE_THEME_JSON,
        "background" to 9, "foreground" to 9, "expected_sha256" to 64, "path" to 500)
    private val fields = strings.keys + setOf("colors", "droide", "apply")
    private class Denied(val result: String) : IllegalStateException(result)

    const val DESCRIPTION = "Check, apply, create, edit, delete or install Droide color themes on the user's request. " +
        "status lists themes and the active color/file-icon theme. read returns a theme's JSON document and sha256. " +
        "create makes a new theme from base (a copy of any theme), content (one theme JSON), or background+foreground; colors adds keys. " +
        "update changes a workspace or imported theme: colors patches keys (an empty string removes one), new_name renames, content replaces the document. " +
        "apply selects a color theme; apply_icons selects file icons (empty name = default icons). delete removes a workspace or imported theme. " +
        "import installs a theme .json or .zip (with artwork) from a visible project path, like Settings → Import. " +
        "Built-in Droide themes (droide-dark, droide-light, matrix, tokyonight) are read-only and can never be changed or deleted: " +
        "to customize one, create a copy with a new name and edit the copy. Colors are #RRGGBB or #RRGGBBAA. " +
        "Set apply=true to select the result. Load skill droide-theme-creator before designing a theme with artwork."

    fun definition(): JsonObject = buildJsonObject {
        put("type", "function")
        put("function", buildJsonObject {
            put("name", NAME)
            put("description", DESCRIPTION)
            put("parameters", buildJsonObject {
                put("type", "object"); put("additionalProperties", false)
                put("properties", buildJsonObject {
                    put("operation", buildJsonObject { put("type", "string"); put("enum", JsonArray(operations.map(::JsonPrimitive))); put("description", "Default: status") })
                    put("name", buildJsonObject { put("type", "string"); put("description", "Theme to read, update, apply or delete; the new theme's name for create; icon theme for apply_icons") })
                    put("new_name", buildJsonObject { put("type", "string"); put("description", "update: rename the theme") })
                    put("base", buildJsonObject { put("type", "string"); put("description", "create: existing theme to copy (built-in themes included)") })
                    put("content", buildJsonObject { put("type", "string"); put("description", "create/update: one complete theme JSON object {name, dark, light, colors, droide}") })
                    put("background", buildJsonObject { put("type", "string"); put("description", "Editor and workbench background (JSON field dark)") })
                    put("foreground", buildJsonObject { put("type", "string"); put("description", "Text color (JSON field light)") })
                    put("colors", buildJsonObject {
                        put("type", "object"); put("description", "VS Code color keys to set, e.g. editor.background, sideBar.background, focusBorder; an empty string removes a key")
                        put("additionalProperties", buildJsonObject { put("type", "string") })
                    })
                    put("droide", buildJsonObject { put("type", "object"); put("description", "Replaces the droide artwork block {background, buttons}; images must already be beside the theme") })
                    put("expected_sha256", buildJsonObject { put("type", "string"); put("description", "update/delete: sha256 from read, to avoid overwriting a newer version") })
                    put("path", buildJsonObject { put("type", "string"); put("description", "import: project-relative .json or .zip, e.g. theme-build/Ocean.zip") })
                    put("apply", buildJsonObject { put("type", "boolean"); put("description", "create/update/import: also select the theme") })
                })
            })
        })
    }

    suspend fun execute(
        args: JsonObject,
        authoring: WorkspaceThemeAuthoring,
        files: FileRepository,
        mode: AgentMode,
        permission: suspend (action: String, resource: String, summary: String) -> String?,
    ): String = withContext(Dispatchers.IO) {
        try {
            require(args.keys.all { it in fields }) { "Unknown theme argument: ${args.keys.first { it !in fields }}" }
            fun text(key: String): String? {
                val value = args[key] ?: return null
                if (value is JsonNull) return null
                require(value is JsonPrimitive && value.isString && value.content.length <= strings.getValue(key)) { "Invalid $key" }
                return value.content
            }
            strings.keys.forEach(::text)
            fun required(key: String) = text(key)?.takeIf { it.isNotEmpty() } ?: throw IllegalArgumentException("Missing $key")
            val apply = when (val value = args["apply"]) {
                null, JsonNull -> false
                is JsonPrimitive -> value.booleanOrNull ?: throw IllegalArgumentException("apply must be true or false")
                else -> throw IllegalArgumentException("apply must be true or false")
            }
            val colors = when (val value = args["colors"]) {
                null, JsonNull -> emptyMap()
                is JsonObject -> {
                    require(value.size <= 96) { "At most 96 colors" }
                    value.mapValues { (key, color) ->
                        when {
                            color is JsonNull -> null
                            color is JsonPrimitive && color.isString -> color.content.ifEmpty { null }
                            else -> throw IllegalArgumentException("Color $key must be a string or null")
                        }
                    }
                }
                else -> throw IllegalArgumentException("colors must be an object")
            }
            val patch = WorkspaceThemeAuthoring.Patch(text("background"), text("foreground"), colors, args["droide"])
            suspend fun allow(action: String, resource: String, summary: String) { permission(action, resource, summary)?.let { throw Denied(it) } }
            val operation = text("operation") ?: "status"
            require(operation in operations) { "Unsupported theme operation $operation" }
            if (operation in writes) require(mode == AgentMode.BUILD) { "Changing themes requires Build mode" }
            when (operation) {
                "status" -> { allow("read", "theme:catalog", "Read Droide themes"); authoring.status().toString() }
                "read" -> required("name").let { name -> allow("read", "theme:$name", "Read theme “$name”"); authoring.read(name).toString() }
                else -> {
                    val plan = when (operation) {
                        "create" -> authoring.create(required("name"), text("base"), text("content"), patch, apply)
                        "update" -> authoring.update(required("name"), text("new_name"), text("content"), patch, text("expected_sha256"), apply)
                        "apply" -> authoring.apply(required("name"))
                        "apply_icons" -> authoring.applyIcons(text("name"))
                        "delete" -> authoring.delete(required("name"), text("expected_sha256"))
                        else -> {
                            val path = required("path")
                            require(AgentWorkspacePathPolicy.visible(path)) { "Use a visible project path such as theme-build/Ocean.zip" }
                            val root = files.root.canonicalFile
                            val file = files.resolveChecked(path).canonicalFile
                            val relative = file.relativeTo(root).invariantSeparatorsPath
                            require(AgentWorkspacePathPolicy.visible(relative)) { "The path resolves outside the visible project" }
                            authoring.import(file, relative, apply)
                        }
                    }
                    // Saben owah-owahan kudu pamit disek nang sing nduwe HP, ojo nylonong koyok angkot
                    // nyerobot lampu abang. Josjisss.
                    for (requirement in plan.requirements) allow(requirement.action, requirement.resource, plan.summary)
                    plan.commit().toString()
                }
            }
        } catch (denied: Denied) { denied.result }
    }
}
