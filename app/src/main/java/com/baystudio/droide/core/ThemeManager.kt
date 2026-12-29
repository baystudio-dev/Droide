package com.baystudio.droide.core

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import java.io.File
import java.io.InputStream
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement

// Keep serialized names stable for backward compatibility.


@Serializable
data class DroideTheme(
    val name: String,
    @SerialName("dark") val background: String = "#0D1117",
    @SerialName("light") val foreground: String = "#E6EDF3",
     
    val colors: Map<String, String> = emptyMap(),
    @Transient val visuals: ThemeVisuals? = null,
    @Transient internal val code: Map<DroideHighlightKind, Int> = emptyMap(),
)

 
data class DroideUiPalette(
    val background: Color,
    val surface: Color,
    val surface2: Color,
    val surface3: Color,
    val border: Color,
    val borderStrong: Color,
    val text: Color,
    val muted: Color,
    val primary: Color,
    val error: Color,
    val success: Color,
    val warning: Color,
    val purple: Color,
    val status: Color,
    val statusText: Color,
)

data class DroideTerminalPalette(
    val background: Int,
    val foreground: Int,
    val cursor: Int,
    val ansi: List<Int>,
)

data class DroideThemeSnapshot(
    val name: String,
    val fingerprint: String,
    val isDark: Boolean,
    val colorScheme: ColorScheme,
    val ui: DroideUiPalette,
    val terminal: DroideTerminalPalette,
    val editor: DroideEditorPalette,
    val visuals: ThemeVisuals? = null,
    val fileIcons: ThemeFileIcons? = null,
    val selectedIconTheme: String? = fileIcons?.name,
)

class ThemeManager(workDir: File) {
    private val workspace = workDir.canonicalFile
    private val selectionPersistence = ThemeSelectionPersistence(workspace)
    private val customDir = File(workspace, WORKSPACE_THEMES)
    private val customAssets = ThemeAssetSource(customDir)
    private val importedAssets = object : LinkedHashMap<File, ThemeAssetSource>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<File, ThemeAssetSource>?) =
            size > MAX_LOCAL_COLORS + MAX_LOCAL_ICONS
    }
    // Shared by every manager of this workspace, so an agent's change reaches the open workbench.
    private val importRevision = WorkspaceThemeRevisions.of(workspace)
    internal val importsChanged = importRevision.asStateFlow()
    private val builtins = listOf(
        DroideTheme(
            name = "droide-dark",
            background = "#0D1117",
            foreground = "#E6EDF3",
            colors = mapOf(
                "sideBar.background" to "#161B22",
                "panel.background" to "#161B22",
                "activityBar.background" to "#0D1117",
                "statusBar.background" to "#0B6BBB",
                "panel.border" to "#30363D",
                "descriptionForeground" to "#8B949E",
                "focusBorder" to "#58A6FF",
                

                "editor.background" to "#17181D",
                "editor.foreground" to "#E6EDF3",
                "editorLineNumber.foreground" to "#8B949E",
                "editorLineNumber.activeForeground" to "#E6EDF3",
                "editor.selectionBackground" to "#264F78",
                "editor.lineHighlightBackground" to "#1E1F26",
                "editorIndentGuide.background1" to "#404040",
                "editorIndentGuide.activeBackground1" to "#707070",
            ),
        ),
        DroideTheme(
            name = "droide-light",
            background = "#F6F8FA",
            foreground = "#24292F",
            colors = mapOf(
                "sideBar.background" to "#FFFFFF",
                "panel.background" to "#FFFFFF",
                "activityBar.background" to "#F6F8FA",
                "statusBar.background" to "#0969DA",
                "panel.border" to "#D0D7DE",
                "descriptionForeground" to "#57606A",
                "focusBorder" to "#0969DA",
            ),
        ),
        DroideTheme("matrix", "#001100", "#00FF00", mapOf("focusBorder" to "#00FF00")),
        DroideTheme("tokyonight", "#1A1B26", "#C0CAF5", mapOf("focusBorder" to "#7AA2F7", "descriptionForeground" to "#9AA5CE")),
    )
    @Volatile private var current = builtins.first()

    fun list(): List<DroideTheme> = (builtins + DeclarativeThemeRegistry.list() + loadCustom()).distinctBy { it.name }

    /** The same order and shadowing as [list], with where each theme comes from. */
    internal fun entries(): List<ThemeEntry> = (builtins.map { ThemeEntry(it, ThemeOrigin.BUILTIN, null) } +
        DeclarativeThemeRegistry.list().map { ThemeEntry(it, ThemeOrigin.EXTENSION, null) } +
        loadCustomEntries().map { (file, theme) ->
            ThemeEntry(theme, if (file.parentFile == customDir) ThemeOrigin.WORKSPACE else ThemeOrigin.IMPORTED, file)
        }).distinctBy { it.theme.name }

    internal val root: File get() = workspace
    internal val defaultThemeName: String get() = builtins.first().name
    internal fun selectedIconTheme(): String? = runCatching { selectionPersistence.choice()?.icons }.getOrNull()
    internal fun publishChange() = importRevision.update { it + 1 }

    private fun findTheme(name: String, includeLocal: Boolean): DroideTheme? =
        builtins.firstOrNull { it.name == name }
            ?: DeclarativeThemeRegistry.list().firstOrNull { it.name == name }
            ?: if (includeLocal) loadCustom().firstOrNull { it.name == name } else null

    fun current(): DroideTheme = loadPersisted().first

    fun select(name: String) {
        val selected = findTheme(name, includeLocal = true)
            ?: throw IllegalArgumentException("The selected theme is no longer available")
        selectionPersistence.changeColor(selected.name)
        current = selected
    }

    fun selectFileIcons(name: String?) {
        val icons = name?.let { id ->
            requireNotNull(findFileIcons(id)) { "Icon theme unavailable" }
        }
        selectionPersistence.changeIcons(icons?.name, builtins.first().name)
    }

    fun snapshot(): DroideThemeSnapshot {
        val (theme, icons) = loadPersisted()
        return buildSnapshot(theme, icons?.let { findFileIcons(it) }, icons)
    }

    // Avoid enumerating or parsing the workspace theme directory during composition.
    internal fun initialSnapshot(): Pair<DroideThemeSnapshot, Boolean> {
        val choice = runCatching { selectionPersistence.choice() }.getOrNull()
        val theme = choice?.let { findTheme(it.current, includeLocal = false) }
        val id = choice?.icons
        val icons = id?.let { findFileIcons(it, includeLocal = false) }
        val needsLocal = (choice != null && theme == null) || (id != null && icons == null)
        return buildSnapshot(theme ?: current, icons, id) to needsLocal
    }

    @Suppress("UNUSED_PARAMETER")
    fun toColorScheme(isDark: Boolean): ColorScheme = snapshot().colorScheme

    private fun loadPersisted(): Pair<DroideTheme, String?> =
        runCatching {
            val choice = selectionPersistence.choice()
            val theme = choice?.let { findTheme(it.current, includeLocal = true) } ?: builtins.first()
            current = theme
            theme to choice?.icons
        }.getOrElse { current to null }

    internal fun buildSnapshot(theme: DroideTheme, fileIcons: ThemeFileIcons? = null,
                               selectedIconTheme: String? = fileIcons?.name): DroideThemeSnapshot {
        val math = ThemeContrastPolicy
        

        val background = math.opaque(parseColor(theme.background))
        val requestedForeground = math.opaque(parseColor(theme.foreground))
        val foreground = math.ensureTextContrast(background, requestedForeground, 4.5)
        val dark = math.luminance(background) < 0.42
        val editorBackground = math.opaque(parseColor(theme.color("editor.background") ?: theme.background))
        val requestedEditorForeground = math.opaque(parseColor(theme.color("editor.foreground") ?: theme.foreground))
        val editorForeground = math.ensureTextContrast(editorBackground, requestedEditorForeground, 4.5)

        fun optional(vararg keys: String): Int? = keys.firstNotNullOfOrNull { key -> theme.color(key)?.let(::parseColor) }
        fun colorOr(fallback: Int, vararg keys: String): Int = optional(*keys) ?: fallback

        val surface = math.opaque(colorOr(math.mix(background, foreground, if (dark) 0.055 else 0.025), "sideBar.background", "panel.background"))
        val surface2 = math.opaque(colorOr(math.mix(background, foreground, if (dark) 0.085 else 0.05), "editorWidget.background", "panel.background"))
        val surface3 = math.opaque(colorOr(math.mix(background, foreground, if (dark) 0.12 else 0.085), "activityBar.background"))
        val border = math.opaque(colorOr(math.mix(background, foreground, if (dark) 0.18 else 0.18), "panel.border", "sideBar.border"))
        val borderStrong = math.mix(background, foreground, if (dark) 0.25 else 0.28)
        val mutedRequested = math.opaque(colorOr(math.mix(foreground, background, 0.43), "descriptionForeground"))
        val muted = math.ensureTextContrast(background, mutedRequested, 3.0)
        val primaryRequested = math.opaque(colorOr(if (dark) 0xFF58A6FF.toInt() else 0xFF0969DA.toInt(), "focusBorder", "textLink.foreground", "button.background"))
        val primary = math.ensureAccentVisibility(background, primaryRequested)
        val error = math.opaque(colorOr(if (dark) 0xFFF85149.toInt() else 0xFFCF222E.toInt(), "errorForeground"))
        val success = math.opaque(colorOr(if (dark) 0xFF3FB950.toInt() else 0xFF1A7F37.toInt(), "testing.iconPassed"))
        val warning = math.opaque(colorOr(if (dark) 0xFFD29922.toInt() else 0xFF9A6700.toInt(), "editorWarning.foreground"))
        val purple = math.opaque(colorOr(if (dark) 0xFFBC8CFF.toInt() else 0xFF8250DF.toInt(), "symbolIcon.classForeground"))
        val status = math.opaque(colorOr(primary, "statusBar.background"))

        val ui = DroideUiPalette(
            background = Color(background),
            surface = Color(surface),
            surface2 = Color(surface2),
            surface3 = Color(surface3),
            border = Color(border),
            borderStrong = Color(borderStrong),
            text = Color(foreground),
            muted = Color(muted),
            primary = Color(primary),
            error = Color(error),
            success = Color(success),
            warning = Color(warning),
            purple = Color(purple),
            status = Color(status),
            statusText = Color(math.bestMonochromeForeground(status)),
        )

        val onPrimary = Color(math.bestMonochromeForeground(primary))
        val colorScheme = if (dark) {
            darkColorScheme(
                primary = ui.primary,
                onPrimary = onPrimary,
                primaryContainer = Color(math.mix(background, primary, 0.24)),
                onPrimaryContainer = ui.text,
                secondary = ui.purple,
                onSecondary = Color(math.bestMonochromeForeground(purple)),
                tertiary = ui.warning,
                onTertiary = Color(math.bestMonochromeForeground(warning)),
                background = ui.background,
                onBackground = ui.text,
                surface = ui.surface,
                onSurface = Color(math.ensureTextContrast(surface, foreground, 4.5)),
                surfaceVariant = ui.surface2,
                onSurfaceVariant = Color(math.ensureTextContrast(surface2, muted, 3.0)),
                outline = ui.border,
                outlineVariant = ui.borderStrong,
                error = ui.error,
                onError = Color(math.bestMonochromeForeground(error)),
            )
        } else {
            lightColorScheme(
                primary = ui.primary,
                onPrimary = onPrimary,
                primaryContainer = Color(math.mix(background, primary, 0.14)),
                onPrimaryContainer = Color(math.ensureTextContrast(math.mix(background, primary, 0.14), foreground, 4.5)),
                secondary = ui.purple,
                onSecondary = Color(math.bestMonochromeForeground(purple)),
                tertiary = ui.warning,
                onTertiary = Color(math.bestMonochromeForeground(warning)),
                background = ui.background,
                onBackground = ui.text,
                surface = ui.surface,
                onSurface = Color(math.ensureTextContrast(surface, foreground, 4.5)),
                surfaceVariant = ui.surface2,
                onSurfaceVariant = Color(math.ensureTextContrast(surface2, muted, 3.0)),
                outline = ui.border,
                outlineVariant = ui.borderStrong,
                error = ui.error,
                onError = Color(math.bestMonochromeForeground(error)),
            )
        }

        val terminalBackground = math.opaque(colorOr(background, "terminal.background"))
        val terminalForeground = math.ensureTextContrast(terminalBackground, colorOr(foreground, "terminal.foreground"), 4.5)
        val terminalCursor = math.ensureAccentVisibility(terminalBackground, colorOr(terminalForeground, "terminalCursor.foreground"))
        val ansiKeys = listOf(
            "terminal.ansiBlack", "terminal.ansiRed", "terminal.ansiGreen", "terminal.ansiYellow",
            "terminal.ansiBlue", "terminal.ansiMagenta", "terminal.ansiCyan", "terminal.ansiWhite",
            "terminal.ansiBrightBlack", "terminal.ansiBrightRed", "terminal.ansiBrightGreen", "terminal.ansiBrightYellow",
            "terminal.ansiBrightBlue", "terminal.ansiBrightMagenta", "terminal.ansiBrightCyan", "terminal.ansiBrightWhite",
        )
        val ansiDefaults = if (dark) DARK_ANSI else LIGHT_ANSI
        val ansi = ansiKeys.mapIndexed { index, key -> colorOr(ansiDefaults[index], key) }
        val terminal = DroideTerminalPalette(terminalBackground, terminalForeground, terminalCursor, ansi)

        val editor = EditorCodePalette.create(editorBackground, editorForeground, primary, { key -> optional(key) }, theme.code)

        val fingerprint = buildString {
            append(theme.name).append('|').append(dark).append('|')
            append(theme.background).append('|').append(theme.foreground)
            theme.colors.toSortedMap().forEach { (k, v) -> append('|').append(k).append('=').append(v) }
            theme.code.forEach { (k, v) -> append('|').append(k).append('=').append(v) }
        }.hashCode().toUInt().toString(16)

        return DroideThemeSnapshot(theme.name, fingerprint, dark, colorScheme, ui, terminal, editor,
            theme.visuals, fileIcons?.forSurface(dark), selectedIconTheme)
    }

    internal fun fileIconNames(): List<String> {
        val local = localIconFiles().mapNotNull { readWorkspaceIconPack(it, assetsFor(it)) }.map(ThemeFileIcons::name)
        return (DeclarativeThemeRegistry.fileIcons().map { it.name } + local).distinct()
    }

    internal suspend fun importTheme(input: InputStream, cache: File): Int =
        importWorkspaceTheme(input, cache, workspace, ::checkImport).also { importRevision.update { it + 1 } }

    internal fun checkNewThemes(colorNames: List<String>) = checkImport(colorNames, emptyList())

    private fun checkImport(colorNames: List<String>, iconNames: List<String>) {
        val colors = list()
        val icons = fileIconNames()
        val duplicate = colorNames.firstOrNull { name -> colors.any { it.name.equals(name, ignoreCase = true) } }
            ?: iconNames.firstOrNull { name -> icons.any { it.equals(name, ignoreCase = true) } }
        require(duplicate == null) { "A theme named $duplicate already exists. The existing theme is unchanged." }
        // Count candidates as well as valid themes, so a full discovery budget
        // cannot hide an imported color when older JSON files are malformed.
        val colorCandidates = themeFiles().count { it.length() in 1..MAX_WORKSPACE_THEME_JSON.toLong() }
        require(colorCandidates + colorNames.size + iconNames.size <= MAX_LOCAL_COLORS + MAX_LOCAL_ICONS &&
            loadCustom().count() + colorNames.size <= MAX_LOCAL_COLORS &&
            localIconFiles().count() + iconNames.size <= MAX_LOCAL_ICONS) { "There are too many workspace themes or icon packs." }
    }

    private fun themeFiles(): Sequence<File> = sequence {
        yieldAll(workspaceThemeDocuments(customDir))
        val imported = File(workspace, WORKSPACE_THEME_IMPORTS)
        val packs = runCatching {
            if (imported.canonicalFile != imported) emptyList()
            else imported.listFiles().orEmpty().filter { it.isDirectory && it.name.startsWith("pack-") }.sortedBy { it.name }
        }.getOrDefault(emptyList())
        for (pack in packs) yieldAll(workspaceThemeDocuments(pack))
    }

    // Keep artwork identities stable while changing only the chosen file icons.
    private fun assetsFor(file: File): ThemeAssetSource {
        val parent = requireNotNull(file.parentFile)
        if (parent == customDir) return customAssets
        return synchronized(importedAssets) { importedAssets.getOrPut(parent) { ThemeAssetSource(parent) } }
    }

    private fun localIconFiles(): Sequence<File> {
        return themeFiles()
            .filter { isWorkspaceIconFileName(it.name) }
            .filter { it.length() in 1..MAX_WORKSPACE_ICON_JSON.toLong() }
            .take(MAX_LOCAL_ICONS)
    }

    private fun findFileIcons(name: String, includeLocal: Boolean = true): ThemeFileIcons? {
        DeclarativeThemeRegistry.fileIcons().firstOrNull { it.name == name }?.let { return it }
        if (!includeLocal || ':' in name) return null
        // A legacy color JSON with this suffix can share the name of a valid imported pack.
        return localIconFiles().filter { it.name.dropLast(ICON_SUFFIX.length) == name }
            .firstNotNullOfOrNull { readWorkspaceIconPack(it, assetsFor(it)) }
    }

    private fun loadCustom(): Sequence<DroideTheme> = loadCustomEntries().map { it.second }

    private fun loadCustomEntries(): Sequence<Pair<File, DroideTheme>> =
        themeFiles().filter { it.length() in 1..MAX_WORKSPACE_THEME_JSON.toLong() }.take(MAX_LOCAL_COLORS + MAX_LOCAL_ICONS)
            .mapNotNull { file -> readWorkspaceColorTheme(file, assetsFor(file))?.let { file to it } }
            .take(MAX_LOCAL_COLORS)

    private fun DroideTheme.color(key: String): String? = colors[key]?.takeIf(::validColor)

    private fun parseColor(value: String): Int = android.graphics.Color.parseColor(value)

    private companion object {
        const val MAX_LOCAL_ICONS = 16
        const val MAX_LOCAL_COLORS = 100
        val DARK_ANSI = listOf(
            0xFF484F58.toInt(), 0xFFFF7B72.toInt(), 0xFF3FB950.toInt(), 0xFFD29922.toInt(),
            0xFF58A6FF.toInt(), 0xFFBC8CFF.toInt(), 0xFF39C5CF.toInt(), 0xFFB1BAC4.toInt(),
            0xFF6E7681.toInt(), 0xFFFFA198.toInt(), 0xFF56D364.toInt(), 0xFFE3B341.toInt(),
            0xFF79C0FF.toInt(), 0xFFD2A8FF.toInt(), 0xFF56D4DD.toInt(), 0xFFFFFFFF.toInt(),
        )
        val LIGHT_ANSI = listOf(
            0xFF24292F.toInt(), 0xFFCF222E.toInt(), 0xFF1A7F37.toInt(), 0xFF9A6700.toInt(),
            0xFF0969DA.toInt(), 0xFF8250DF.toInt(), 0xFF1B7C83.toInt(), 0xFF57606A.toInt(),
            0xFF6E7781.toInt(), 0xFFA40E26.toInt(), 0xFF116329.toInt(), 0xFF7D4E00.toInt(),
            0xFF0550AE.toInt(), 0xFF6639BA.toInt(), 0xFF0A737D.toInt(), 0xFF24292F.toInt(),
        )
    }
}

internal enum class ThemeOrigin { BUILTIN, EXTENSION, WORKSPACE, IMPORTED }

/** [file] is set only for themes stored in this workspace. */
internal class ThemeEntry(val theme: DroideTheme, val origin: ThemeOrigin, val file: File?)

// Agent ganti tema, layar langsung melu ganti. Gak usah restart, gak usah tutup-buka. Josjisss.
internal object WorkspaceThemeRevisions {
    private val revisions = HashMap<String, MutableStateFlow<Int>>()
    fun of(workspace: File): MutableStateFlow<Int> =
        synchronized(revisions) { revisions.getOrPut(workspace.canonicalPath) { MutableStateFlow(0) } }
}

internal const val WORKSPACE_THEMES = ".droide/themes"
internal const val ICON_SUFFIX = ".icons.json"
internal const val MAX_WORKSPACE_THEME_JSON = 32_000
internal const val MAX_WORKSPACE_ICON_JSON = 1024 * 1024

internal fun isWorkspaceIconFileName(name: String) =
    name.endsWith(ICON_SUFFIX, ignoreCase = true) && name.length <= 180 &&
        ':' !in name && name.dropLast(ICON_SUFFIX.length).isNotBlank()

private val workspaceThemeJson = Json { ignoreUnknownKeys = true }
private val workspaceThemeColor = Regex("^#[0-9A-Fa-f]{6}([0-9A-Fa-f]{2})?$")
private fun validColor(value: String) = workspaceThemeColor.matches(value)

internal fun workspaceThemeDocuments(dir: File): Sequence<File> = runCatching {
    if (!dir.isDirectory || dir.canonicalFile != dir) emptySequence()
    else dir.listFiles().orEmpty().asSequence().filter { file ->
        file.extension.equals("json", true) && !PathSecurity.isSymbolicLink(file) && file.isFile
    }
}.getOrElse { emptySequence() }

internal fun readWorkspaceColorTheme(file: File, assets: ThemeAssetSource): DroideTheme? = runCatching {
    val document = assets.document(file.name, MAX_WORKSPACE_THEME_JSON)
    // Older color themes may use *.icons.json without an icon definition map.
    if ("name" !in document || ("iconDefinitions" in document && file.name.endsWith(ICON_SUFFIX, true))) {
        return@runCatching null
    }
    decodeWorkspaceColorTheme(document).copy(visuals = ThemeVisualParser.parse(assets, file.name, document),
        code = ThemeCodeColors.parse(document).kinds())
}.getOrNull()

internal fun decodeWorkspaceColorTheme(document: kotlinx.serialization.json.JsonObject): DroideTheme {
    val theme = workspaceThemeJson.decodeFromJsonElement<DroideTheme>(document)
    require(theme.name.isNotBlank() && theme.name.length <= 80 &&
        validColor(theme.background) && validColor(theme.foreground) &&
        theme.colors.size <= 96 && theme.colors.all { (key, value) -> key.length <= 96 && validColor(value) })
    return theme
}

internal fun isWorkspaceThemeColor(value: String) = validColor(value)

internal fun readWorkspaceIconPack(file: File, assets: ThemeAssetSource): ThemeFileIcons? = runCatching {
    val document = assets.document(file.name, MAX_WORKSPACE_ICON_JSON)
    val paths = ThemeVisualParser.iconPaths(file.name, document)
    require(paths.values.any(assets::hasIcon))
    ThemeVisualParser.icons(file.name.dropLast(ICON_SUFFIX.length), assets, file.name, document, paths)
}.getOrNull()
