package com.baystudio.droide.core

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.attribute.BasicFileAttributes
import java.util.Locale
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.CheckedInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal const val WORKSPACE_THEME_IMPORTS = "$WORKSPACE_THEMES/imported"
private const val MAX_THEME_BUNDLE_BYTES = 8L * 1024 * 1024
private const val MAX_THEME_ARCHIVE_BYTES = MAX_THEME_BUNDLE_BYTES + 1024 * 1024
// One writer for imports and agent theme edits in every workspace.
internal val workspaceThemePublication = Mutex()
private val imageExtensions = setOf("png", "jpeg", "jpg", "webp", "gif", "svg")

/** Inspect in app cache first. The workspace catalog only sees complete published packs. */
internal suspend fun importWorkspaceTheme(
    input: InputStream,
    cache: File,
    workspace: File,
    checkNames: (List<String>, List<String>) -> Unit,
): Int = withContext(Dispatchers.IO) {
    val job = currentCoroutineContext()
    val checkActive = { job.ensureActive() }
    // Android's cacheDir (/data/user/0/...) links to /data/data/...; theme readers require canonical paths.
    val temporary = Files.createTempDirectory(cache.canonicalFile.toPath(), "theme-import-").toFile()
    try {
        val payload = File(temporary, "payload").apply { check(mkdir()) }
        val source = input.buffered()
        source.mark(2)
        val zipSource = source.read() == 'P'.code && source.read() == 'K'.code
        source.reset()
        if (zipSource) {
            val archive = File(temporary, "theme.zip")
            archive.outputStream().use { copyThemeBytes(source, it, MAX_THEME_ARCHIVE_BYTES, checkActive) }
            extractThemePack(archive, payload, checkActive)
        } else {
            File(payload, "theme.json").outputStream().use {
                copyThemeBytes(source, it, MAX_WORKSPACE_THEME_JSON.toLong(), checkActive)
            }
        }
        val (colors, icons) = inspectThemePack(payload, checkActive)
        workspaceThemePublication.withLock {
            checkActive()
            checkNames(colors, icons)
            ExportWriterAdmission.withWriter(workspace, "Theme import") {
                publishThemePack(workspace.canonicalFile, payload, checkActive)
            }
        }
        colors.size + icons.size
    } finally {
        PathSecurity.deleteTreeNoFollow(temporary)
    }
}

private fun extractThemePack(archive: File, payload: File, checkActive: () -> Unit) {
    ZipFile(archive).use { zip ->
        val members = linkedMapOf<String, ZipEntry>()
        val names = hashSetOf<String>()
        val entries = zip.entries()
        while (entries.hasMoreElements()) {
            checkActive()
            require(names.size < DeclarativeVsixParser.MAX_ARCHIVE_ENTRIES) { "Theme ZIP has too many entries." }
            val entry = entries.nextElement()
            val path = if (entry.isDirectory) entry.name.removeSuffix("/") else entry.name
            require(path == DeclarativeVsixParser.normalizeBundlePath(path) && ':' !in path) { "Invalid theme ZIP path." }
            path.split('/').forEach(PathSecurity::safeLeafName)
            require(names.add(path.lowercase(Locale.ROOT))) { "Theme ZIP contains duplicate paths." }
            if (!entry.isDirectory) members[path] = entry
        }
        val prefix = themePackPrefix(members.keys)
        var remaining = MAX_THEME_BUNDLE_BYTES
        var files = 0
        for ((name, entry) in members) {
            if (!name.startsWith(prefix)) continue
            val path = name.removePrefix(prefix)
            val extension = path.substringAfterLast('.', "").lowercase(Locale.ROOT)
            val limit = when {
                extension == "json" && '/' !in path -> if (path.endsWith(ICON_SUFFIX, true)) MAX_WORKSPACE_ICON_JSON else MAX_WORKSPACE_THEME_JSON
                extension in imageExtensions -> ThemeAssetSource.MAX_IMAGE_BYTES
                else -> continue
            }.toLong().coerceAtMost(remaining)
            require(++files <= DeclarativeVsixParser.MAX_RESOURCES && entry.size in 1..limit) {
                "Theme ZIP exceeds the file or artwork limit."
            }
            val target = PathSecurity.resolveWithin(payload, path)
            Files.createDirectories(target.parentFile!!.toPath())
            require(!target.exists()) { "Theme ZIP has conflicting file and folder names." }
            val crc = CRC32()
            val copied = CheckedInputStream(zip.getInputStream(entry), crc).use { source ->
                target.outputStream().use { copyThemeBytes(source, it, limit, checkActive) }
            }
            require(copied == entry.size && crc.value == entry.crc) { "Theme ZIP entry is damaged." }
            remaining -= copied
        }
    }
}

/** Theme JSON can be at the ZIP root, in a wrapping folder, or under .droide/themes. */
private fun themePackPrefix(paths: Set<String>): String {
    val jsonNames = paths.filter { it.endsWith(".json", true) }
    var prefix = ""
    while (jsonNames.isNotEmpty()) {
        val projectThemes = "$prefix$WORKSPACE_THEMES/"
        if (jsonNames.any { it.startsWith(projectThemes) && '/' !in it.removePrefix(projectThemes) }) return projectThemes
        val relative = jsonNames.map { it.removePrefix(prefix) }
        if (relative.any { '/' !in it }) return prefix
        val folder = relative.first().substringBefore('/') + "/"
        if (relative.any { !it.startsWith(folder) }) break
        prefix += folder
    }
    throw IllegalArgumentException("Choose a Droide theme JSON or a ZIP containing the theme and artwork.")
}

private fun inspectThemePack(payload: File, checkActive: () -> Unit): Pair<List<String>, List<String>> {
    val colors = mutableListOf<String>()
    val icons = mutableListOf<String>()
    val assets = ThemeAssetSource(payload)
    for (document in workspaceThemeDocuments(payload)) {
        checkActive()
        val iconPack = document.name.endsWith(ICON_SUFFIX, ignoreCase = true)
        val limit = if (iconPack) MAX_WORKSPACE_ICON_JSON else MAX_WORKSPACE_THEME_JSON
        val json = assets.document(document.name, limit)
        if (iconPack && "iconDefinitions" in json) {
            require(isWorkspaceIconFileName(document.name)) { "The icon pack filename is invalid." }
            val pack = requireNotNull(readWorkspaceIconPack(document, assets)) { "The icon pack needs its artwork in the ZIP." }
            ThemeVisualParser.iconPaths(document.name, json).values.forEach { path ->
                requireArtwork(payload, path, ThemeAssetSource.MAX_ICON_BYTES)
            }
            icons += pack.name
        } else {
            require("colors" in json || "dark" in json || "light" in json || "droide" in json) {
                "Choose a Droide color theme JSON. Icon packs need their artwork in a ZIP."
            }
            val theme = requireNotNull(readWorkspaceColorTheme(document, assets)) { "The color theme is invalid." }
            require(theme.name.none(Char::isISOControl)) { "The theme name contains a control character." }
            theme.visuals?.wallpaper?.let { requireArtwork(payload, it.path, ThemeAssetSource.MAX_IMAGE_BYTES) }
            theme.visuals?.buttons?.icons?.values?.forEach { requireArtwork(payload, it, ThemeAssetSource.MAX_ICON_BYTES) }
            colors += theme.name
        }
    }
    require(colors.isNotEmpty() || icons.isNotEmpty()) { "No Droide themes were found in the selected file." }
    for (names in listOf(colors, icons)) {
        require(names.map { it.lowercase(Locale.ROOT) }.distinct().size == names.size) { "The ZIP contains themes with the same name." }
    }
    return colors to icons
}

private fun requireArtwork(payload: File, path: String, limit: Int) {
    val file = PathSecurity.resolveWithin(payload, path)
    require(file.isFile && file.length() in 1..limit.toLong()) {
        "Theme artwork is missing or too large. Include the images and theme JSON together in the ZIP."
    }
}

private fun publishThemePack(workspace: File, payload: File, checkActive: () -> Unit) {
    fun requireDestination() {
        check(ExplorerFilePolicy.requireUnaliasedProjectPath(workspace, WORKSPACE_THEME_IMPORTS) == WORKSPACE_THEME_IMPORTS)
    }
    requireDestination()
    val directory = File(workspace, WORKSPACE_THEME_IMPORTS)
    Files.createDirectories(directory.toPath())
    requireDestination()
    fun identity(file: File): Any? = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, NOFOLLOW_LINKS).fileKey()
    val directoryKey = identity(directory)
    val staging = Files.createTempDirectory(directory.toPath(), ".droide-tmp-theme-").toFile()
    val stageKey = identity(staging)
    try {
        // The app-cache inspection has already bounded and validated each file.
        for (input in payload.walkTopDown().filter(File::isFile)) {
            checkActive()
            val output = File(staging, input.relativeTo(payload).path)
            Files.createDirectories(output.parentFile!!.toPath())
            Files.copy(input.toPath(), output.toPath())
        }
        checkActive()
        requireDestination()
        check(staging.canonicalFile == staging && identity(directory) == directoryKey && identity(staging) == stageKey) {
            "Theme destination changed during import."
        }
        val destination = File(directory, "pack-${UUID.randomUUID()}").toPath()
        try {
            Files.move(staging.toPath(), destination, ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(staging.toPath(), destination)
        }
    } finally {
        if (runCatching {
                staging.canonicalFile == staging && identity(directory) == directoryKey && identity(staging) == stageKey
            }.getOrDefault(false)) {
            PathSecurity.deleteTreeNoFollow(staging)
        }
    }
}

private fun copyThemeBytes(input: InputStream, output: OutputStream, limit: Long, checkActive: () -> Unit): Long {
    val buffer = ByteArray(16 * 1024)
    var copied = 0L
    while (true) {
        checkActive()
        val count = input.read(buffer)
        if (count < 0) break
        require(count > 0 && copied + count <= limit) { "Theme file exceeds the size limit." }
        output.write(buffer, 0, count)
        copied += count
    }
    return copied
}
