package com.baystudio.droide.core

import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

/** Actual ThemeManager integration: requires project Compose/serialization dependencies; not a host-store substitute. */
class ThemeManagerSelectionR59Test {
    @Test fun choosingIconsDoesNotOverwriteAnUnavailableColorTheme() = fixture { root ->
        val store = ThemeSelectionPersistence(root)
        store.write("publisher.night:blue", "vendor:unavailable")
        ThemeManager(root).selectFileIcons(null)
        assertEquals("publisher.night:blue", store.read())
        assertNull(store.choice()?.icons)
    }

    @Test fun legacyColorNamesAndInvalidIconMapsStayOutOfIconChoices() = fixture { root ->
        val dir = java.io.File(root, ".droide/themes").apply { mkdirs() }
        java.io.File(dir, "Old.icons.json").writeText("""{"name":"Old colors","dark":"#000000"}""")
        java.io.File(dir, "Broken.icons.json").writeText("{bad")
        java.io.File(dir, "Unused.icons.json").writeText("""{"iconDefinitions":{"orphan":{"iconPath":"one.svg"}}}""")
        java.io.File(dir, "Missing.icons.json").writeText("""{"iconDefinitions":{"a":{"iconPath":"gone.svg"}},"file":"a"}""")
        val manager = ThemeManager(root)
        manager.select("Old colors")
        assertEquals("Old colors", ThemeManager(root).current().name)
        assertTrue(manager.fileIconNames().none { it in setOf("Old", "Broken", "Unused", "Missing") })
        assertTrue(runCatching { manager.selectFileIcons("Missing") }.isFailure)
    }

    @Test fun linkedThemeDirectoryCannotRedirectDiscoveryOrBreakStartup() = fixture { root ->
        java.io.File(root, ".droide").mkdirs()
        val themes = java.io.File(root, ".droide/themes").toPath()
        java.io.File(root, "other.json").writeText("""{"name":"Outside themes"}""")
        Files.createSymbolicLink(themes, root.toPath())
        assertFalse(ThemeManager(root).list().any { it.name == "Outside themes" })
        Files.delete(themes)
        Files.createSymbolicLink(themes, root.parentFile.toPath())
        assertEquals("droide-dark", ThemeManager(root).current().name)
    }

    @Test fun workspaceArtworkAndIconsCanBeSelectedIndependently() = fixture { root ->
        val dir = java.io.File(root, ".droide/themes").apply { mkdirs() }
        java.io.File(dir, "sky.json").writeText("""{"name":"Sky","droide":{"background":{"image":"art/sky.webp"}}}""")
        java.io.File(dir, "art").mkdir()
        java.io.File(dir, "art/css.svg").writeText("""<svg viewBox="0 0 8 8"><path d="M0 0L8 0L8 8Z"/></svg>""")
        java.io.File(dir, "Starlight.icons.json").writeText("""{
            "iconDefinitions":{"css":{"iconPath":"art/css.svg"}},"fileExtensions":{"css":"css"}
        }""")
        val manager = ThemeManager(root)
        assertTrue("Starlight" in manager.fileIconNames())
        manager.select("Sky")
        manager.selectFileIcons("Starlight")
        assertEquals("art/sky.webp", ThemeManager(root).current().visuals?.wallpaper?.path)
        manager.select("matrix")
        val store = ThemeSelectionPersistence(root)
        assertEquals("Starlight", store.choice()?.icons)
        assertTrue(runCatching { manager.selectFileIcons("missing") }.isFailure)
        assertEquals("Starlight", store.choice()?.icons)
        manager.selectFileIcons(null)
        assertEquals("matrix", ThemeManager(root).current().name)
        assertNull(store.choice()?.icons)
    }

    private inline fun fixture(block: (java.io.File) -> Unit) { val root = Files.createTempDirectory("theme-manager-r59-").toFile(); try { block(root) } finally { PathSecurity.deleteTreeNoFollow(root) } }
    @Test fun failureDoesNotPublishUnsavedCurrentTheme() = fixture { root ->
        val manager = ThemeManager(root); val before = manager.current(); val next = manager.list().first { it.name != before.name }
        java.io.File(root, ".droide/theme.json").mkdirs() // A directory cannot be replaced with the theme file.
        assertTrue(runCatching { manager.select(next.name) }.isFailure)
        assertEquals(before.name, manager.current().name)
    }
    @Test fun successfulSelectionRestoresThroughRealManager() = fixture { root ->
        val manager = ThemeManager(root); val next = manager.list().first { it.name != manager.current().name }
        manager.select(next.name); assertEquals(next.name, manager.current().name); assertEquals(next.name, ThemeManager(root).current().name)
    }
    @Test fun unavailableThemeIsExplicitAndDoesNotPersist() = fixture { root ->
        val manager = ThemeManager(root); val before = manager.current().name
        assertTrue(runCatching { manager.select("missing-r59-theme") }.isFailure)
        assertEquals(before, manager.current().name); assertFalse(java.io.File(root, ".droide/theme.json").exists())
    }
}
