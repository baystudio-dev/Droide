package com.baystudio.droide.core

import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

/**
 * Theme changes requested through an agent. Built-in Droide themes are defined in the app and stay
 * read-only: an agent can read, apply or copy them under a new name, never change or delete them.
 * Every write passes the same validation as an imported theme and is published atomically.
 */
internal class WorkspaceThemeAuthoring(private val themes: ThemeManager, private val cache: () -> File) {
    private val workspace = themes.root
    private val customDir = File(workspace, WORKSPACE_THEMES)

    class Patch(
        val background: String? = null,
        val foreground: String? = null,
        /** A null value removes the key. */
        val colors: Map<String, String?> = emptyMap(),
        /** A JSON object replaces the "droide" artwork block, JsonNull removes it. */
        val droide: JsonElement? = null,
    ) {
        val isEmpty get() = background == null && foreground == null && colors.isEmpty() && droide == null
    }

    class Requirement(val action: String, val resource: String)

    /** Nothing is written until [commit]; the caller asks for every requirement first. */
    class Plan internal constructor(val summary: String, val requirements: List<Requirement>, val commit: suspend () -> JsonObject)

    fun status(): JsonObject {
        val entries = themes.entries()
        val current = themes.current().name
        return buildJsonObject {
            put("current", current)
            put("current_source", entries.firstOrNull { it.theme.name == current }?.origin?.label ?: ThemeOrigin.BUILTIN.label)
            put("icon_theme", themes.selectedIconTheme()?.let(::JsonPrimitive) ?: JsonNull)
            put("themes", JsonArray(entries.take(MAX_LISTED).map { entry -> describe(entry, current) }))
            if (entries.size > MAX_LISTED) put("themes_truncated", true)
            put("icon_themes", JsonArray(themes.fileIconNames().take(MAX_LISTED).map(::JsonPrimitive)))
            put("rules", RULES)
        }
    }

    fun read(name: String): JsonObject {
        val entry = find(name)
        val stored = entry.file?.let(::readDocument)
        return JsonObject(describe(entry, themes.current().name) + buildJsonObject {
            stored?.let { put("sha256", it.sha256) }
            put("background", entry.theme.background)
            put("foreground", entry.theme.foreground)
            put("document", stored?.document ?: synthesized(entry.theme))
            put("note", "In the JSON document \"dark\" is the background color and \"light\" is the foreground color.")
        })
    }

    fun create(name: String, base: String?, content: String?, patch: Patch, apply: Boolean): Plan {
        val newName = checkedName(name)
        require(base == null || content == null) { "Use base or content, not both." }
        val source = base?.let(::find)
        val (directory, start) = when {
            content != null -> customDir to parse(content)
            source == null -> {
                require(patch.background != null && patch.foreground != null) {
                    "A new theme needs base, content, or both background and foreground colors."
                }
                customDir to JsonObject(emptyMap())
            }
            // A copy of an imported theme stays beside its artwork so relative image paths keep working.
            source.origin == ThemeOrigin.IMPORTED -> requireNotNull(source.file).parentFile to readDocument(source.file).document
            source.origin == ThemeOrigin.WORKSPACE -> customDir to readDocument(requireNotNull(source.file)).document
            else -> customDir to synthesized(source.theme)
        }
        val document = edit(start, newName, patch)
        val target = File(directory, freeFileName(directory, newName))
        val warnings = validate(document, directory, target.name).toMutableList()
        if (source?.origin == ThemeOrigin.EXTENSION && source.theme.visuals != null)
            warnings += "Extension artwork is not copied; the copy keeps the colors only."
        themes.checkNewThemes(listOf(newName))
        val requirements = listOf(Requirement("edit", relative(target))) + if (apply) listOf(selectionRequirement) else emptyList()
        return Plan("Create theme “$newName”", requirements) {
            write(target, document, expectedSha256 = null) { themes.checkNewThemes(listOf(newName)) }
            if (apply) themes.select(newName)
            themes.publishChange()
            written("create", newName, target, warnings)
        }
    }

    fun update(name: String, newName: String?, content: String?, patch: Patch, expectedSha256: String?, apply: Boolean): Plan {
        val entry = editable(find(name), "changed")
        val file = requireNotNull(entry.file)
        val stored = readDocument(file)
        requireVersion(expectedSha256, stored.sha256)
        val renamed = newName?.let(::checkedName)?.takeIf { it != entry.theme.name }
        require(content != null || renamed != null || !patch.isEmpty) { "Nothing to change. Supply colors, background, foreground, droide, content or new_name." }
        val finalName = renamed ?: entry.theme.name
        fun checkRename() {
            if (renamed == null) return
            require(themes.entries().none { it.file != file && it.theme.name.equals(renamed, ignoreCase = true) }) {
                "A theme named $renamed already exists. The existing theme is unchanged."
            }
        }
        checkRename()
        val document = edit(content?.let(::parse) ?: stored.document, finalName, patch)
        val warnings = validate(document, file.parentFile, file.name)
        val selected = themes.current().name == entry.theme.name
        val requirements = listOf(Requirement("edit", relative(file))) +
            if (apply || (renamed != null && selected)) listOf(selectionRequirement) else emptyList()
        return Plan("Edit theme “${entry.theme.name}”", requirements) {
            val wasSelected = themes.current().name == entry.theme.name
            write(file, document, stored.sha256, ::checkRename)
            if (apply || (renamed != null && wasSelected)) themes.select(finalName)
            themes.publishChange()
            written("update", finalName, file, warnings)
        }
    }

    fun apply(name: String): Plan {
        val entry = find(name)
        return Plan("Apply theme “${entry.theme.name}”", listOf(selectionRequirement)) {
            themes.select(entry.theme.name)
            themes.publishChange()
            buildJsonObject { put("ok", true); put("operation", "apply"); put("current", themes.current().name) }
        }
    }

    fun applyIcons(name: String?): Plan {
        val id = name?.takeIf { it.isNotEmpty() }?.let { requested ->
            themes.fileIconNames().firstOrNull { it == requested }
                ?: themes.fileIconNames().singleOrNull { it.equals(requested, ignoreCase = true) }
                ?: throw IllegalArgumentException("No file icon theme named $requested. Use operation=status to list icon_themes.")
        }
        return Plan(if (id == null) "Use Droide's default file icons" else "Apply file icons “$id”", listOf(selectionRequirement)) {
            themes.selectFileIcons(id)
            themes.publishChange()
            buildJsonObject { put("ok", true); put("operation", "apply_icons"); put("icon_theme", id?.let(::JsonPrimitive) ?: JsonNull) }
        }
    }

    fun delete(name: String, expectedSha256: String?): Plan {
        val entry = editable(find(name), "deleted")
        val file = requireNotNull(entry.file)
        val stored = readDocument(file)
        requireVersion(expectedSha256, stored.sha256)
        val pack = file.parentFile.takeIf { entry.origin == ThemeOrigin.IMPORTED }
        val selected = themes.current().name == entry.theme.name
        val requirements = listOf(Requirement("edit", relative(file))) + if (selected) listOf(selectionRequirement) else emptyList()
        return Plan("Delete theme “${entry.theme.name}”", requirements) {
            val wasSelected = themes.current().name == entry.theme.name
            var removedPack = false
            workspaceThemePublication.withLock {
                ExportWriterAdmission.withWriter(workspace, "Theme authoring") {
                    requireUnaliased(file.parentFile)
                    check(Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS) && sha256(Files.readAllBytes(file.toPath())) == stored.sha256) {
                        "The theme changed while deleting it. Read it again."
                    }
                    Files.delete(file.toPath())
                    // An imported pack goes with its last theme document; artwork shared with another theme stays.
                    if (pack != null && pack.name.startsWith("pack-") && pack.parentFile == File(workspace, WORKSPACE_THEME_IMPORTS) &&
                        workspaceThemeDocuments(pack).none()) {
                        removedPack = PathSecurity.deleteTreeNoFollow(pack)
                    }
                }
            }
            if (wasSelected) themes.select(themes.defaultThemeName)
            themes.publishChange()
            buildJsonObject {
                put("ok", true); put("operation", "delete"); put("deleted", entry.theme.name)
                put("path", relative(file)); if (removedPack) put("removed_pack", relative(requireNotNull(pack)))
                put("current", themes.current().name)
            }
        }
    }

    /** Installs a theme .json or .zip that is already in the project, as Settings → Import does. */
    fun import(source: File, display: String, apply: Boolean): Plan {
        require(Files.isRegularFile(source.toPath(), NOFOLLOW_LINKS) && source.length() > 0) { "Choose an existing theme .json or .zip file in the project." }
        val requirements = listOf(Requirement("read", display), Requirement("edit", WORKSPACE_THEME_IMPORTS)) +
            if (apply) listOf(selectionRequirement) else emptyList()
        return Plan("Install theme from $display", requirements) {
            val colorsBefore = themes.entries().map { it.theme.name }.toSet()
            val iconsBefore = themes.fileIconNames().toSet()
            source.inputStream().use { themes.importTheme(it, cache()) }
            val colors = themes.entries().map { it.theme.name }.filter { it !in colorsBefore }
            val icons = themes.fileIconNames().filter { it !in iconsBefore }
            val applied = colors.singleOrNull()?.takeIf { apply }
            if (applied != null) themes.select(applied)
            themes.publishChange()
            buildJsonObject {
                put("ok", true); put("operation", "import")
                put("themes", JsonArray(colors.map(::JsonPrimitive)))
                put("icon_themes", JsonArray(icons.map(::JsonPrimitive)))
                put("current", themes.current().name)
                if (apply && applied == null && colors.size > 1) put("note", "Several themes were installed; apply one with operation=apply.")
                if (icons.isNotEmpty()) put("icons_note", "Apply file icons with operation=apply_icons.")
            }
        }
    }

    private val selectionRequirement = Requirement("edit", "$DROIDE_DIR/theme.json")

    private fun describe(entry: ThemeEntry, current: String): JsonObject = buildJsonObject {
        put("name", entry.theme.name)
        put("source", entry.origin.label)
        if (entry.theme.name == current) put("active", true)
        put("editable", entry.origin.writable)
        put("deletable", entry.origin.writable)
        entry.file?.let { put("path", relative(it)) }
        if (entry.theme.visuals != null) put("artwork", true)
    }

    private fun find(name: String): ThemeEntry {
        val entries = themes.entries()
        return entries.firstOrNull { it.theme.name == name }
            ?: entries.singleOrNull { it.theme.name.equals(name, ignoreCase = true) }
            ?: throw IllegalArgumentException("No theme named $name. Use operation=status to list themes.")
    }

    private fun editable(entry: ThemeEntry, verb: String): ThemeEntry = entry.also {
        when (it.origin) {
            // Tema bawaan iki ojo diutak-atik cok, iku pusaka. Pengen ganti? Salinen disek. Rusak siji ae,
            // sing diomeli aku.
            ThemeOrigin.BUILTIN -> throw IllegalArgumentException("“${it.theme.name}” is a built-in Droide theme and cannot be $verb. " +
                "Create a copy with a new name (operation=create, base=${it.theme.name}) and change the copy.")
            ThemeOrigin.EXTENSION -> throw IllegalArgumentException("“${it.theme.name}” comes from an installed extension and cannot be $verb here. " +
                "Create a copy with a new name (operation=create, base=${it.theme.name}), or manage the extension in Extensions.")
            else -> Unit
        }
    }

    private class Stored(val document: JsonObject, val sha256: String)

    private fun readDocument(file: File): Stored {
        requireUnaliased(file.parentFile)
        require(Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS) && file.length() in 1..MAX_WORKSPACE_THEME_JSON.toLong()) {
            "The theme file is missing or too large."
        }
        val bytes = Files.readAllBytes(file.toPath())
        return Stored(ThemeVisualParser.document(bytes.decodeToString(throwOnInvalidSequence = true)), sha256(bytes))
    }

    private fun synthesized(theme: DroideTheme): JsonObject = buildJsonObject {
        put("name", theme.name); put("dark", theme.background); put("light", theme.foreground)
        put("colors", JsonObject(theme.colors.mapValues { JsonPrimitive(it.value) }))
    }

    private fun parse(content: String): JsonObject = runCatching { ThemeVisualParser.document(content) }
        .getOrElse { throw IllegalArgumentException("content must be one theme JSON object.") }

    private fun edit(start: JsonObject, name: String, patch: Patch): JsonObject {
        val fields = LinkedHashMap<String, JsonElement>()
        fields["name"] = JsonPrimitive(name)
        start.forEach { (key, value) -> if (key != "name") fields[key] = value }
        patch.background?.let { fields["dark"] = JsonPrimitive(color(it, "background")) }
        patch.foreground?.let { fields["light"] = JsonPrimitive(color(it, "foreground")) }
        if (patch.colors.isNotEmpty()) {
            val colors = LinkedHashMap<String, JsonElement>(start["colors"] as? JsonObject ?: JsonObject(emptyMap()))
            for ((key, value) in patch.colors) {
                require(key.length in 1..96 && key.none(Char::isISOControl) && key.isNotBlank()) { "Invalid color key: $key" }
                if (value == null) colors.remove(key) else colors[key] = JsonPrimitive(color(value, key))
            }
            fields["colors"] = JsonObject(colors)
        }
        when (val droide = patch.droide) {
            null -> Unit
            JsonNull -> fields.remove("droide")
            is JsonObject -> fields["droide"] = droide
            else -> throw IllegalArgumentException("droide must be an object, or null to remove the artwork block.")
        }
        return JsonObject(fields)
    }

    /** Import rules, plus artwork that must already sit beside the theme. Returns ignored settings. */
    private fun validate(document: JsonObject, directory: File, fileName: String): List<String> {
        require(encode(document).size <= MAX_WORKSPACE_THEME_JSON) { "The theme JSON exceeds $MAX_WORKSPACE_THEME_JSON bytes." }
        val theme = runCatching { decodeWorkspaceColorTheme(document) }.getOrElse {
            throw IllegalArgumentException("Invalid theme: the name has 1-80 characters, dark, light and every color are #RRGGBB or #RRGGBBAA, " +
                "and there are at most 96 color keys of up to 96 characters.")
        }
        require(theme.name.none(Char::isISOControl)) { "The theme name contains a control character." }
        val visuals = ThemeVisualParser.parse(ThemeAssetSource(directory), fileName, document)
        visuals?.wallpaper?.let { requireArtwork(directory, it.path, ThemeAssetSource.MAX_IMAGE_BYTES) }
        visuals?.buttons?.icons?.values?.forEach { requireArtwork(directory, it, ThemeAssetSource.MAX_ICON_BYTES) }
        return visualWarnings(document, visuals)
    }

    private fun visualWarnings(document: JsonObject, visuals: ThemeVisuals?): List<String> {
        val spec = document["droide"] as? JsonObject ?: return emptyList()
        val warnings = mutableListOf<String>()
        val background = spec["background"] as? JsonObject
        fun JsonElement?.text() = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
        if ((background?.get("image") ?: spec["backgroundImage"]) != null && visuals?.wallpaper == null)
            warnings += "The background image is ignored: use a relative .png, .jpg, .jpeg, .webp or .gif path."
        (background?.get("panels") as? JsonArray)?.mapNotNull { it.text() }?.filter { ThemeVisualParser.panelId(it) !in ThemeVisualParser.panels }
            ?.takeIf { it.isNotEmpty() }?.let { warnings += "Unknown panels ignored: ${it.joinToString()}. Panels: ${ThemeVisualParser.panels.joinToString()}." }
        (background?.get("opacity") as? JsonPrimitive)?.floatOrNull?.takeIf { it !in 0f..0.24f }
            ?.let { warnings += "opacity is limited to 0..0.24; Droide uses ${it.coerceIn(0f, .24f)}." }
        background?.get("fit").text()?.takeIf { it !in setOf("cover", "contain") }?.let { warnings += "fit \"$it\" is shown as cover." }
        background?.get("animation").text()?.takeIf { it !in setOf("none", "fade", "zoom", "slide", "play") }
            ?.let { warnings += "animation \"$it\" is shown as none." }
        val icons = (spec["buttons"] as? JsonObject)?.get("icons") as? JsonObject
        icons?.keys?.filter { it !in ThemeVisualParser.actionSlots }?.takeIf { it.isNotEmpty() }
            ?.let { warnings += "Unknown button icon slots ignored: ${it.joinToString()}." }
        icons?.filterKeys { it in ThemeVisualParser.actionSlots }?.keys?.filter { it !in visuals?.buttons?.icons.orEmpty() }
            ?.takeIf { it.isNotEmpty() }?.let { warnings += "Button icons ignored (use relative .svg or image paths): ${it.joinToString()}." }
        return warnings
    }

    private fun requireArtwork(directory: File, path: String, limit: Int) {
        val file = PathSecurity.resolveWithin(directory, path)
        require(Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS) && file.length() in 1..limit.toLong()) {
            "Artwork $path is missing beside the theme or exceeds ${limit / 1024} KB. Install artwork themes as a ZIP with operation=import."
        }
    }

    private suspend fun write(target: File, document: JsonObject, expectedSha256: String?, recheck: () -> Unit) {
        val bytes = encode(document)
        val directory = target.parentFile
        workspaceThemePublication.withLock {
            recheck()
            ExportWriterAdmission.withWriter(workspace, "Theme authoring") {
                requireUnaliased(directory)
                Files.createDirectories(directory.toPath())
                requireUnaliased(directory)
                if (expectedSha256 == null) check(!Files.exists(target.toPath(), NOFOLLOW_LINKS)) { "A theme file appeared at ${relative(target)}. Try again." }
                else check(Files.isRegularFile(target.toPath(), NOFOLLOW_LINKS) && sha256(Files.readAllBytes(target.toPath())) == expectedSha256) {
                    "The theme changed while saving. Read it again."
                }
                // Ditulis nang file tmp disek, terus dipindah sekali jebret. HP mati tengah dalan yo gak
                // bakal setengah mateng. Josjisss.
                val temporary = Files.createTempFile(directory.toPath(), ".droide-theme-", ".tmp")
                try {
                    Files.write(temporary, bytes)
                    try { Files.move(temporary, target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING) }
                    catch (_: AtomicMoveNotSupportedException) { Files.move(temporary, target.toPath(), StandardCopyOption.REPLACE_EXISTING) }
                } finally { Files.deleteIfExists(temporary) }
            }
        }
    }

    private fun written(operation: String, name: String, file: File, warnings: List<String>) = buildJsonObject {
        put("ok", true); put("operation", operation); put("name", name); put("path", relative(file))
        put("sha256", sha256(Files.readAllBytes(file.toPath())))
        put("current", themes.current().name)
        if (warnings.isNotEmpty()) put("warnings", JsonArray(warnings.map(::JsonPrimitive)))
    }

    private fun requireUnaliased(directory: File) {
        val path = relative(directory)
        require(path == WORKSPACE_THEMES || path.startsWith("$WORKSPACE_THEMES/")) { "Theme files stay inside $WORKSPACE_THEMES." }
        check(ExplorerFilePolicy.requireUnaliasedProjectPath(workspace, path) == path) { "The theme folder changed. Try again." }
    }

    private fun relative(file: File) = file.relativeTo(workspace).invariantSeparatorsPath

    private fun requireVersion(expected: String?, actual: String) =
        require(expected == null || expected.equals(actual, ignoreCase = true)) { "The theme changed since it was read. Read it again for the current sha256." }

    private fun checkedName(name: String): String = name.also {
        require(it.isNotBlank() && it == it.trim() && it.length <= 80 && it.none(Char::isISOControl)) {
            "Theme names have 1-80 characters, without control characters or surrounding spaces."
        }
    }

    private fun color(value: String, label: String) = value.also {
        require(isWorkspaceThemeColor(it)) { "$label must be #RRGGBB or #RRGGBBAA." }
    }

    private fun freeFileName(directory: File, name: String): String {
        val slug = name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(60).trim('-').ifEmpty { "theme" }
        return (1..200).asSequence().map { if (it == 1) "$slug.json" else "$slug-$it.json" }
            .firstOrNull { !Files.exists(File(directory, it).toPath(), NOFOLLOW_LINKS) }
            ?: throw IllegalStateException("Too many theme files named $slug.")
    }

    companion object {
        private const val DROIDE_DIR = ".droide"
        private const val MAX_LISTED = 160
        private val json = Json { prettyPrint = true }
        private val RULES = "Built-in Droide themes are read-only: apply them, or create a copy with a new name (operation=create, base=<name>) " +
            "and change the copy. Workspace and imported themes can be updated and deleted. Extension themes are managed in Extensions."
        internal fun encode(document: JsonObject) = json.encodeToString(JsonObject.serializer(), document).toByteArray(Charsets.UTF_8)
        internal fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        private val ThemeOrigin.label get() = name.lowercase()
        private val ThemeOrigin.writable get() = this == ThemeOrigin.WORKSPACE || this == ThemeOrigin.IMPORTED
    }
}
