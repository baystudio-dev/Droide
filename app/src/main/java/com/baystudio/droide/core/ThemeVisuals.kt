package com.baystudio.droide.core

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest
import kotlinx.serialization.json.*

/** Optional data only. A theme can paint existing controls, never supply actions or layout. */
data class ThemeWallpaper(
    val path: String,
    val opacity: Float,
    val panels: Set<String>,
    val fit: String,
    val animation: String,
    val durationMs: Int,
)

data class ThemeButtons(
    val background: Int?,
    val foreground: Int?,
    val border: Int?,
    val pressed: Int?,
    val radius: Int?,
    val pressScale: Float,
    val icons: Map<String, String>,
)

data class ThemeVisuals(val assets: ThemeAssetSource, val wallpaper: ThemeWallpaper?, val buttons: ThemeButtons?)

/** VSIX assets must be part of the verified manifest. Workspace assets stay inside .droide/themes. */
class ThemeAssetSource internal constructor(private val root: File, private val hashes: Map<String, String>? = null) {
    internal fun read(path: String, icon: Boolean): ByteArray =
        readBounded(path, if (icon) MAX_ICON_BYTES else MAX_IMAGE_BYTES)

    internal fun document(path: String, limit: Int) =
        ThemeVisualParser.document(readBounded(path, limit).decodeToString(throwOnInvalidSequence = true))

    internal fun hasIcon(path: String): Boolean = runCatching {
        checkedFile(path).length() in 1..MAX_ICON_BYTES.toLong()
    }.getOrDefault(false)

    private fun checkedFile(path: String): File {
        val safe = DeclarativeVsixParser.normalizeBundlePath(path)
        require(safe == path && (hashes == null || safe in hashes))
        val base = root.canonicalFile
        require(base == root.absoluteFile)
        val file = File(base, safe)
        require(file.canonicalFile == file && Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS))
        return file
    }

    private fun readBounded(path: String, limit: Int): ByteArray {
        val file = checkedFile(path)
        val expected = hashes?.let { requireNotNull(it[path]) }
        val size = file.length()
        require(size in 1..limit.toLong())
        val bytes = Files.newInputStream(file.toPath(), LinkOption.NOFOLLOW_LINKS).use {
            ExtensionResourceReader.read(it, limit, size)
        }
        if (expected != null) {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            require(expected.length == 64 && digest.indices.all { i ->
                expected.substring(i * 2, i * 2 + 2).toInt(16) == (digest[i].toInt() and 255)
            })
        }
        return bytes
    }

    internal companion object {
        const val MAX_IMAGE_BYTES = 2 * 1024 * 1024
        const val MAX_ICON_BYTES = 128 * 1024
    }
}

/** Icon associations follow VS Code's name, longest extension, language, default order. */
class ThemeFileIcons internal constructor(
    val name: String,
    val assets: ThemeAssetSource,
    private val names: Map<String, String>,
    private val extensions: Map<String, String>,
    private val languages: Map<String, String>,
    private val file: String?,
    private val folder: String?,
    private val expandedFolder: String?,
    private val folderNames: Map<String, String>,
    private val expandedNames: Map<String, String>,
    private val light: ThemeFileIcons? = null,
) {
    internal fun forSurface(dark: Boolean) = if (dark) this else light ?: this

    internal fun folderIcon(expanded: Boolean, path: String = ""): String? {
        if (folderNames.isNotEmpty() || expandedNames.isNotEmpty()) {
            val name = path.substringAfterLast('/').substringAfterLast('\\').lowercase()
            if (expanded) expandedNames[name]?.let { return it }
            folderNames[name]?.let { return it }
        }
        return if (expanded) expandedFolder ?: folder else folder
    }

    internal fun fileIcon(path: String): String? {
        val leaf = path.substringAfterLast('/').substringAfterLast('\\').lowercase()
        names[leaf]?.let { return it }
        var dot = leaf.indexOf('.')
        while (dot >= 0) {
            if (leaf.length - dot <= 129) extensions[leaf.substring(dot + 1)]?.let { return it }
            dot = leaf.indexOf('.', dot + 1)
        }
        if (languages.isNotEmpty()) LanguageRegistry.forFile(path)?.let { languages[it.id.lowercase()]?.let { icon -> return icon } }
        return file
    }
}

internal object ThemeVisualParser {
    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    private val themeJson = Json { allowTrailingComma = true }
    fun document(text: String) = themeJson.parseToJsonElement(BoundedJsonc.stripComments(text)).jsonObject

    internal val panels = setOf("editor", "explorer", "chat", "header", "terminalTabs")
    // Siji ngarani "agent", sijine ngarani "chat", padahal panel-e yo iku-iku ae cok. Wes, dianggep
    // dulur ae, ojo gelut.
    // "chat" is the agent chat panel's conversation area; theme authors often call it "agent".
    internal fun panelId(name: String) = if (name == "agent") "chat" else name
    internal val raster = setOf("jpg", "jpeg", "png", "webp", "gif")
    internal val actionSlots = setOf("menu", "settings", "more", "run", "save", "device", "agent", "build",
        "debug", "tools", "search", "files", "editor", "terminal", "git", "web", "extensions")
    private val associationKeys = listOf("fileNames", "fileExtensions", "languageIds", "folderNames", "folderNamesExpanded")

    private fun JsonElement?.text() = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonElement?.number(default: Float) =
        (this as? JsonPrimitive)?.floatOrNull?.takeIf { it.isFinite() } ?: default

    private fun asset(base: String, value: JsonElement?, icon: Boolean): String? {
        val path = value.text() ?: return null
        if (path.length !in 1..240 || ':' in path || path.any(Char::isISOControl)) return null
        val extension = path.substringAfterLast('.', "").lowercase()
        if (extension !in raster && !(icon && extension == "svg")) return null
        return runCatching { DeclarativeVsixParser.resolveRelativeBundlePath(base, path) }.getOrNull()
    }

    // VS Code uses CSS alpha-last notation. Keep the older Droide dark/light fields untouched.
    fun color(value: String?): Int? {
        if (value == null || value.length !in 4..9 || value[0] != '#') return null
        val hex = value.drop(1)
        if (hex.any { it.digitToIntOrNull(16) == null }) return null
        val full = if (hex.length <= 4) hex.map { "$it$it" }.joinToString("") else hex
        return when (full.length) {
            6 -> full.toInt(16) or 0xff000000.toInt()
            8 -> (full.takeLast(2).toInt(16) shl 24) or full.take(6).toInt(16)
            else -> null
        }
    }

    fun wallpaperPath(base: String, json: JsonObject): String? {
        val spec = json["droide"] as? JsonObject
        val background = spec?.get("background") as? JsonObject
        return asset(base, background?.get("image") ?: spec?.get("backgroundImage") ?: json["backgroundImage"], false)
    }

    fun buttonPaths(base: String, json: JsonObject): Map<String, String> {
        val button = (json["droide"] as? JsonObject)?.get("buttons") as? JsonObject
        val icons = button?.get("icons") as? JsonObject ?: return emptyMap()
        return actionSlots.mapNotNull { key -> asset(base, icons[key], true)?.let { key to it } }.toMap()
    }

    fun parse(assets: ThemeAssetSource, base: String, json: JsonObject, parent: ThemeVisuals? = null): ThemeVisuals? {
        val spec = json["droide"] as? JsonObject
        val background = spec?.get("background") as? JsonObject
        val image = wallpaperPath(base, json)
        val wallpaper = if (image == null) parent?.wallpaper else {
            val targets = background?.get("panels") as? JsonArray
            ThemeWallpaper(image, background?.get("opacity").number(.12f).coerceIn(0f, .24f),
                targets?.take(12)?.mapNotNull { it.text()?.let(::panelId) }?.intersect(panels) ?: setOf("editor", "explorer", "chat"),
                background?.get("fit").text()?.takeIf { it == "contain" } ?: "cover",
                background?.get("animation").text()?.takeIf { it in setOf("fade", "zoom", "slide", "play") } ?: "none",
                background?.get("durationMs").number(320f).toInt().coerceIn(100, 800))
        }
        val button = spec?.get("buttons") as? JsonObject
        val palette = json["colors"] as? JsonObject
        val previous = parent?.buttons
        fun tint(key: String, token: String) = color(button?.get(key).text()) ?: color(palette?.get(token).text())
        val icons = buttonPaths(base, json)
        val buttons = ThemeButtons(
            tint("background", "button.background") ?: previous?.background,
            tint("foreground", "button.foreground") ?: previous?.foreground,
            tint("border", "button.border") ?: previous?.border,
            tint("pressed", "button.hoverBackground") ?: previous?.pressed,
            button?.get("radius")?.number(8f)?.toInt()?.coerceIn(0, 24) ?: previous?.radius,
            button?.get("pressScale").number(previous?.pressScale ?: 1f).coerceIn(.88f, 1f),
            previous?.icons.orEmpty() + icons,
        ).takeIf { it.background != null || it.foreground != null || it.border != null || it.pressed != null ||
            it.radius != null || it.pressScale != 1f || it.icons.isNotEmpty() }
        return if (wallpaper == null && buttons == null) null else ThemeVisuals(assets, wallpaper, buttons)
    }

    fun iconPaths(base: String, json: JsonObject): Map<String, String> {
        val definitions = json["iconDefinitions"] as? JsonObject ?: return emptyMap()
        require(definitions.size <= 2048) { "Too many file icon definitions" }
        val paths = linkedMapOf<String, String>()
        fun add(value: JsonElement?) {
            val id = value.text() ?: return
            if (id.length !in 1..128 || id in paths) return
            val definition = definitions[id] as? JsonObject ?: return
            asset(base, definition["iconPath"], true)?.let { paths[id] = it }
        }
        // Import only glyphs reachable by the renderer. Unused definitions can exceed the archive budget.
        for (data in listOfNotNull(json, json["light"] as? JsonObject)) {
            add(data["file"])
            add(data["folder"])
            add(data["folderExpanded"])
            for (key in associationKeys) {
                val entries = data[key] as? JsonObject ?: continue
                entries.asSequence().take(4096).forEach { (k, v) -> if (k.length in 1..128) add(v) }
            }
        }
        return paths
    }

    fun icons(name: String, assets: ThemeAssetSource, base: String, json: JsonObject,
              paths: Map<String, String> = iconPaths(base, json)): ThemeFileIcons? {
        if (paths.isEmpty()) return null
        fun resolve(value: JsonElement?) = value.text()?.let(paths::get)
        fun associations(data: JsonObject, key: String) = (data[key] as? JsonObject)?.entries?.take(4096)?.mapNotNull { (k, v) ->
            if (k.length !in 1..128) null else resolve(v)?.let { k.lowercase() to it }
        }?.toMap().orEmpty()
        val baseMaps = associationKeys.associateWith { associations(json, it) }
        fun variant(data: JsonObject, light: ThemeFileIcons? = null): ThemeFileIcons {
            fun mapping(key: String): Map<String, String> {
                val defaults = baseMaps.getValue(key)
                return if (data === json || key !in data) defaults else defaults + associations(data, key)
            }
            fun single(key: String) = resolve(data[key]) ?: resolve(json[key])
            return ThemeFileIcons(name, assets, mapping("fileNames"), mapping("fileExtensions"),
                mapping("languageIds"), single("file"), single("folder"), single("folderExpanded"),
                mapping("folderNames"), mapping("folderNamesExpanded"), light)
        }
        val light = (json["light"] as? JsonObject)?.takeIf { it.isNotEmpty() }?.let { variant(it) }
        return variant(json, light)
    }
}
