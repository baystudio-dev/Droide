package com.baystudio.droide.core

import java.io.File
import java.util.Collections
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

 
object DeclarativeThemeRegistry {
    private const val MAX_THEME_BYTES = 4 * 1024 * 1024

    private val THEME_COLOR_KEYS = listOf(
        "editor.background", "editor.foreground",
        "sideBar.background", "sideBar.border", "panel.background", "panel.border",
        "activityBar.background", "statusBar.background", "editorWidget.background",
        "descriptionForeground", "focusBorder", "textLink.foreground", "button.background",
        "errorForeground", "testing.iconPassed", "editorWarning.foreground", "symbolIcon.classForeground",
        "editorLineNumber.foreground", "editorLineNumber.activeForeground",
        "editor.selectionBackground", "editor.lineHighlightBackground",
        "editorIndentGuide.background", "editorIndentGuide.background1",
        "editorIndentGuide.activeBackground", "editorIndentGuide.activeBackground1",
        "editorBracketHighlight.foreground1", "editorBracketHighlight.foreground2", "editorBracketHighlight.foreground3",
        "terminal.background", "terminal.foreground", "terminalCursor.foreground",
        "terminal.ansiBlack", "terminal.ansiRed", "terminal.ansiGreen", "terminal.ansiYellow",
        "terminal.ansiBlue", "terminal.ansiMagenta", "terminal.ansiCyan", "terminal.ansiWhite",
        "terminal.ansiBrightBlack", "terminal.ansiBrightRed", "terminal.ansiBrightGreen", "terminal.ansiBrightYellow",
        "terminal.ansiBrightBlue", "terminal.ansiBrightMagenta", "terminal.ansiBrightCyan", "terminal.ansiBrightWhite",
    )
    private val byExtension = linkedMapOf<String, List<DroideTheme>>()
    private val iconsByExtension = linkedMapOf<String, List<ThemeFileIcons>>()
    private val revision = MutableStateFlow(0L)
    internal val changes = revision.asStateFlow()
    private data class Catalog(val themes: List<DroideTheme>, val icons: List<ThemeFileIcons>)
    @Volatile private var published = Catalog(emptyList(), emptyList())
    private var batchDepth = 0

    // The runtime removes old entries and re-registers verified extensions. Keep readers on the
    // last complete catalog until all projections have been updated. Readers never wait for disk I/O.
    internal fun updateTogether(update: () -> Unit) {
        synchronized(this) { batchDepth++ }
        try { update() } finally {
            synchronized(this) {
                batchDepth--
                publish()
            }
        }
    }

    private fun publish() {
        if (batchDepth != 0) return
        val next = Catalog(
            Collections.unmodifiableList(byExtension.values.flatten().distinctBy(DroideTheme::name)),
            Collections.unmodifiableList(iconsByExtension.values.flatten()),
        )
        if (next != published) {
            published = next
            revision.value++
        }
    }

    @Synchronized
    fun register(extensionId: String, root: File, contributions: List<DroideThemeContribution>,
                 resourceHashes: Map<String, String>? = null) {
        if (contributions.isEmpty()) return unregister(extensionId)
        val assets = ThemeAssetSource(root.canonicalFile, resourceHashes)
        val icons = mutableListOf<ThemeFileIcons>()
        val themes = contributions.mapNotNull { contribution ->
            if (contribution.fileIcons) {
                runCatching {
                    val document = assets.document(contribution.path, 1024 * 1024)
                    ThemeVisualParser.icons("$extensionId:${contribution.id}", assets, contribution.path, document)
                }.getOrNull()?.let(icons::add)
                null
            } else parse(extensionId, contribution, assets)
        }
        if (themes.isEmpty()) byExtension.remove(extensionId) else byExtension[extensionId] = themes
        if (icons.isEmpty()) iconsByExtension.remove(extensionId) else iconsByExtension[extensionId] = icons
        publish()
    }

    @Synchronized
    fun unregister(extensionId: String) {
        val colors = byExtension.remove(extensionId)
        if (iconsByExtension.remove(extensionId) != null || colors != null) publish()
    }

    fun fileIcons(): List<ThemeFileIcons> = published.icons

    fun list(): List<DroideTheme> = published.themes

    private fun parse(extensionId: String, contribution: DroideThemeContribution,
                      assets: ThemeAssetSource): DroideTheme? {
        val (colors, visuals, code) = runCatching { loadThemeObject(contribution.path, linkedSetOf(), assets) }.getOrNull() ?: return null
        val lightTheme = contribution.uiTheme in setOf("vs", "hc-light")
        val background = colors.color("editor.background")
            ?: if (lightTheme) "#FFFFFF" else "#0D1117"
        val foreground = colors.color("editor.foreground")
            ?: code.foreground?.let { "#%06X".format(it and 0xFFFFFF) }
            ?: if (lightTheme) "#24292F" else "#E6EDF3"
        if (!validColor(background) || !validColor(foreground)) return null
        val propagated = THEME_COLOR_KEYS.mapNotNull { key -> colors.color(key)?.let { key to it } }.toMap()
        return DroideTheme(
            name = "$extensionId:${contribution.id}".take(80),
            background = background,
            foreground = foreground,
            colors = propagated,
            visuals = visuals,
            code = code.kinds(),
        )
    }

    private data class Loaded(val colors: JsonObject, val visuals: ThemeVisuals?, val code: ThemeCodeColors)

    private fun loadThemeObject(path: String, seen: MutableSet<String>,
                                assets: ThemeAssetSource): Loaded {
        require(seen.size < 32 && seen.add(path)) { "Invalid theme include graph" }
        val current = assets.document(path, MAX_THEME_BYTES)
        val include = (current["include"] as? JsonPrimitive)?.contentOrNull
        val parent = if (include != null) {
            val resolved = DeclarativeVsixParser.resolveRelativeBundlePath(path, include)
            loadThemeObject(resolved, seen, assets)
        } else null
        val baseColors = parent?.colors.orEmpty()
        val ownColors = current["colors"] as? JsonObject ?: JsonObject(emptyMap())
        val merged = LinkedHashMap<String, kotlinx.serialization.json.JsonElement>(baseColors.size + ownColors.size)
        merged.putAll(baseColors)
        merged.putAll(ownColors)
        return Loaded(JsonObject(merged), ThemeVisualParser.parse(assets, path, current, parent?.visuals),
            (parent?.code ?: ThemeCodeColors.NONE) + ThemeCodeColors.parse(current))
    }

    private fun JsonObject.color(key: String): String? {
        val css = (this[key] as? JsonPrimitive)?.contentOrNull ?: return null
        if (css.length == 7) return css.takeIf(::validColor)
        // VS Code uses #RGBA / #RRGGBBAA. The native palette expects Android #AARRGGBB.
        val argb = ThemeVisualParser.color(css)?.toUInt()?.toString(16)?.padStart(8, '0') ?: return null
        return "#" + if (css.length == 4) argb.takeLast(6) else argb
    }

    private fun validColor(value: String): Boolean = Regex("^#[0-9A-Fa-f]{6}([0-9A-Fa-f]{2})?$").matches(value)

}
