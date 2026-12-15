package com.baystudio.droide.core

import android.app.Application
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29, 35], application = Application::class, manifest = Config.NONE)
class WorkspaceThemeImportTest {
    @Test fun auroraStyleZipAddsColorAndIconsWithoutChangingTheSelection() = fixture { workspace, cache ->
        val manager = ThemeManager(workspace)
        manager.select("matrix")
        val initial = manager.snapshot()
        val revision = manager.importsChanged.value
        val bytes = zip(
            "Aurora/.droide/themes/Aurora.json" to colorTheme,
            "Aurora/.droide/themes/Aurora.icons.json" to iconTheme,
            "Aurora/.droide/themes/art/style.svg" to svg,
            "Aurora/.droide/themes/art/sky.webp" to "webp fixture",
            "Aurora/README.md" to "Theme documentation",
        )
        assertEquals(2, manager.importTheme(bytes.inputStream(), cache))
        assertEquals(revision + 1, manager.importsChanged.value)
        assertEquals(initial.name, manager.current().name)
        assertNull(manager.snapshot().selectedIconTheme)
        assertTrue(File(workspace, WORKSPACE_THEME_IMPORTS).listFiles()!!.all { it.name.startsWith("pack-") })
        assertTrue(cache.listFiles()!!.isEmpty())

        val reopened = ThemeManager(workspace)
        assertTrue(reopened.list().any { it.name == "Aurora" })
        assertEquals(listOf("Aurora"), reopened.fileIconNames())
        reopened.select("Aurora")
        val activeArtwork = reopened.snapshot().visuals?.assets
        reopened.selectFileIcons("Aurora")
        assertSame(activeArtwork, reopened.snapshot().visuals?.assets)
        val applied = ThemeManager(workspace).snapshot()
        val visuals = requireNotNull(applied.visuals)
        assertEquals("play", visuals.wallpaper?.animation)
        assertEquals("webp fixture", visuals.assets.read("art/sky.webp", icon = false).decodeToString())
        assertEquals("art/style.svg", visuals.buttons?.icons?.get("run"))
        val icons = requireNotNull(applied.fileIcons)
        assertEquals("art/style.svg", icons.fileIcon("main.css"))
        assertEquals(svg, icons.assets.read("art/style.svg", icon = true).decodeToString())
    }

    @Test fun standaloneColorJsonKeepsExistingLocalFilesAndRespectsWorkspaceScope() = fixture { workspace, cache ->
        val existing = File(workspace, "$WORKSPACE_THEMES/Legacy.json")
        existing.parentFile!!.mkdirs()
        existing.writeText("""{"name":"Legacy","colors":{"editor.background":"#111111"}}""")
        val manager = ThemeManager(workspace)
        assertEquals(1, manager.importTheme("""{"name":"Mint","colors":{"editor.background":"#122733"}}""".byteInputStream(), cache))
        assertTrue(manager.list().map { it.name }.containsAll(listOf("Legacy", "Mint")))
        assertTrue(existing.exists())
        val other = File(cache.parentFile, "other").apply { mkdir() }
        assertFalse(ThemeManager(other).list().any { it.name == "Mint" })
    }

    @Test fun importedIconPackCanBeSelectedBesideALegacyColorFileWithTheSameFilename() = fixture { workspace, cache ->
        val legacy = File(workspace, "$WORKSPACE_THEMES/Aurora.icons.json")
        legacy.parentFile!!.mkdirs()
        legacy.writeText("""{"name":"Legacy","colors":{"editor.background":"#111111"}}""")
        val manager = ThemeManager(workspace)
        manager.select("Legacy")
        val archive = zip("Aurora.icons.json" to iconTheme, "art/style.svg" to svg)
        assertEquals(1, manager.importTheme(archive.inputStream(), cache))
        manager.selectFileIcons("Aurora")
        val reopened = ThemeManager(workspace).snapshot()
        assertEquals("Legacy", reopened.name)
        assertEquals("art/style.svg", reopened.fileIcons?.fileIcon("style.css"))
    }

    @Test fun refusesIconFilenamesThatWouldBeInvisibleInTheWorkspaceList() = fixture { workspace, cache ->
        val manager = ThemeManager(workspace)
        val longName = "x".repeat(181 - ICON_SUFFIX.length) + ICON_SUFFIX
        val archive = zip(longName to iconTheme, "art/style.svg" to svg)
        assertTrue(runCatching { manager.importTheme(archive.inputStream(), cache) }.isFailure)
        assertFalse(File(workspace, WORKSPACE_THEME_IMPORTS).exists())
        assertEquals(0, manager.importsChanged.value)
    }

    @Test fun missingArtworkAndUnsafeArchivePathsNeverPublishPartOfAPack() = fixture { workspace, cache ->
        val manager = ThemeManager(workspace)
        val withoutImages = zip("Aurora.json" to colorTheme)
        val invalidName = zip("/invalid.json" to colorTheme, "Aurora.json" to colorTheme)
        val duplicate = zip("Aurora.json" to colorTheme, "aurora.json" to colorTheme)
        for (bytes in listOf(withoutImages, invalidName, duplicate, withoutImages.copyOf(20))) {
            assertTrue(runCatching { manager.importTheme(bytes.inputStream(), cache) }.isFailure)
            assertFalse(File(workspace, WORKSPACE_THEME_IMPORTS).exists())
            assertFalse(manager.list().any { it.name == "Aurora" })
            assertTrue(cache.listFiles()!!.isEmpty())
        }
    }

    @Test fun repeatedImportCannotReplaceAnExistingTheme() = fixture { workspace, cache ->
        val manager = ThemeManager(workspace)
        val original = """{"name":"Mint","colors":{"editor.background":"#122733"}}"""
        manager.importTheme(original.byteInputStream(), cache)
        manager.select("Mint")
        val before = manager.snapshot()
        val revision = manager.importsChanged.value
        val changed = original.replace("#122733", "#987654")
        assertTrue(runCatching { manager.importTheme(changed.byteInputStream(), cache) }.isFailure)
        assertEquals(revision, manager.importsChanged.value)
        assertEquals(before.fingerprint, manager.snapshot().fingerprint)
        assertEquals(1, File(workspace, WORKSPACE_THEME_IMPORTS).listFiles()!!.size)
    }

    @Test fun redirectedThemeFolderIsRejectedBeforePublication() = fixture { workspace, cache ->
        val other = File(workspace, "unrelated").apply { mkdir() }
        val themePath = File(workspace, WORKSPACE_THEMES)
        themePath.parentFile!!.mkdirs()
        Files.createSymbolicLink(themePath.toPath(), other.toPath())
        val source = """{"name":"Mint","colors":{"editor.background":"#122733"}}"""
        assertTrue(runCatching { ThemeManager(workspace).importTheme(source.byteInputStream(), cache) }.isFailure)
        assertTrue(other.listFiles()!!.isEmpty())
        assertTrue(cache.listFiles()!!.isEmpty())
    }

    @Test fun cancellationDuringTheReadLeavesNeitherAThemeNorATemporaryFile() = fixture { workspace, cache ->
        lateinit var importer: Job
        val source = object : InputStream() {
            var read = false
            override fun read(): Int {
                if (read) return -1
                read = true
                importer.cancel()
                return '{'.code
            }
        }
        importer = launch(start = CoroutineStart.LAZY) { ThemeManager(workspace).importTheme(source, cache) }
        importer.start()
        importer.join()
        assertTrue(importer.isCancelled)
        assertFalse(File(workspace, WORKSPACE_THEME_IMPORTS).exists())
        assertTrue(cache.listFiles()!!.isEmpty())
    }

    // Android reports cacheDir as /data/user/0/<package>/cache, a link to /data/data/<package>/cache.
    @Test fun importsThroughALinkedAppCacheLikeAndroidsDataUserPath() = fixture { workspace, cache ->
        val linked = File(cache.parentFile, "linked-cache")
        Files.createSymbolicLink(linked.toPath(), cache.toPath())
        val manager = ThemeManager(workspace)
        val json = """{"name":"Mint","colors":{"editor.background":"#122733"}}"""
        assertEquals(1, manager.importTheme(json.byteInputStream(), linked))
        val archive = zip("Aurora.json" to colorTheme, "Aurora.icons.json" to iconTheme,
            "art/style.svg" to svg, "art/sky.webp" to "webp fixture")
        assertEquals(2, manager.importTheme(archive.inputStream(), linked))
        val reopened = ThemeManager(workspace)
        assertTrue(reopened.list().map { it.name }.containsAll(listOf("Mint", "Aurora")))
        assertEquals(listOf("Aurora"), reopened.fileIconNames())
        reopened.select("Aurora")
        assertEquals("webp fixture", requireNotNull(reopened.snapshot().visuals).assets.read("art/sky.webp", icon = false).decodeToString())
        assertTrue(cache.listFiles()!!.isEmpty())
    }

    private fun fixture(test: suspend kotlinx.coroutines.CoroutineScope.(File, File) -> Unit) = runBlocking {
        val root = Files.createTempDirectory("droide-theme-import-test-").toFile().canonicalFile
        try {
            val workspace = File(root, "project").apply { mkdir() }
            val cache = File(root, "cache").apply { mkdir() }
            test(workspace, cache)
        } finally {
            PathSecurity.deleteTreeNoFollow(root)
        }
    }

    private fun zip(vararg entries: Pair<String, String>): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            for ((name, value) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(value.toByteArray())
                zip.closeEntry()
            }
        }
        return output.toByteArray()
    }

    private companion object {
        const val colorTheme = """{"name":"Aurora","colors":{"editor.background":"#161D29"},"droide":{"background":{"image":"art/sky.webp","animation":"play"},"buttons":{"icons":{"run":"art/style.svg"}}}}"""
        const val iconTheme = """{"iconDefinitions":{"css":{"iconPath":"art/style.svg"}},"fileExtensions":{"css":"css"}}"""
        const val svg = """<svg viewBox="0 0 16 16"><path fill="currentColor" d="M0 0 L16 0 L16 16 Z"/></svg>"""
    }
}
