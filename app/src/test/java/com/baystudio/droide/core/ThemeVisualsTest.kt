package com.baystudio.droide.core

import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Test

class ThemeVisualsTest {
    @Test fun refreshKeepsPreviousCatalogVisibleAndChecksIncludedThemeHashes() = fixture { root ->
        val child = File(root, "theme.json").apply { writeText("""{"include":"base.json"}""") }
        val base = File(root, "base.json").apply { writeText("""{"colors":{"editor.background":"#121314"}}""") }
        val hashes = listOf(child, base).associate { f ->
            f.name to MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }
        }
        val registry = DeclarativeThemeRegistry
        val id = "test.refresh"
        fun load() = registry.register(id, root, listOf(DroideThemeContribution("night", "Night", child.name)), hashes)
        try {
            load()
            val before = registry.changes.value
            registry.updateTogether {
                registry.unregister(id)
                assertEquals("#121314", registry.list().single { it.name == "$id:night" }.background)
                load()
            }
            assertEquals(before, registry.changes.value)
            base.writeText("""{"colors":{"editor.background":"#000000"}}""")
            load()
            assertFalse(registry.list().any { it.name == "$id:night" })
        } finally { registry.unregister(id) }
    }

    @Test fun extensionStreamsHonorSizeLimitsWithAndWithoutDeclaredLength() {
        val data = "fragment".toByteArray()
        assertArrayEquals(data, ExtensionResourceReader.read(data.inputStream(), 16, data.size.toLong()))
        assertArrayEquals(data, ExtensionResourceReader.read(data.inputStream(), 16))
        assertArrayEquals(data.copyOf(3), ExtensionResourceReader.read(data.inputStream(), 3))
        assertTrue(runCatching { ExtensionResourceReader.read(data.inputStream(), 16, 7) }.isFailure)
        assertTrue(runCatching { ExtensionResourceReader.read(data.inputStream(), 16, 9) }.isFailure)
        assertTrue(runCatching { ExtensionResourceReader.read(data.inputStream(), 5, 8) }.isFailure)
    }

    private inline fun fixture(test: (File) -> Unit) {
        val root = Files.createTempDirectory("droide-theme").toFile().canonicalFile
        try { test(root) } finally { PathSecurity.deleteTreeNoFollow(root) }
    }

    @Test fun regularColorOnlyThemeHasNoArtworkAndSettingsAreBounded() = fixture { root ->
        val source = ThemeAssetSource(root)
        assertNull(ThemeVisualParser.parse(source, "night.json", ThemeVisualParser.document("""{"colors":{"focusBorder":"#000"}}""")))
        val theme = ThemeVisualParser.document("""{
            "colors":{"button.background":"#5588ffee","button.hoverBackground":"#abc"},
            "droide":{"background":{"image":"./art.webp","opacity":5,"animation":"zoom","durationMs":90000,
                "panels":["editor","chat","permission"]},
                "buttons":{"radius":800,"pressScale":-4,"icons":{"run":"./run.svg","save":"file:///bad.png","menu":"../bad.png"}}}
        }""")
        val result = requireNotNull(ThemeVisualParser.parse(source, "night.json", theme))
        val wallpaper = requireNotNull(result.wallpaper)
        assertEquals(setOf("editor", "chat"), wallpaper.panels)
        assertEquals(.24f, wallpaper.opacity, .001f)
        assertEquals(800, wallpaper.durationMs)
        val buttons = requireNotNull(result.buttons)
        assertEquals(0xee5588ff.toInt(), buttons.background)
        assertEquals(0xffaabbcc.toInt(), buttons.pressed)
        assertEquals(24, buttons.radius)
        assertEquals(.88f, buttons.pressScale, .001f)
        assertEquals(mapOf("run" to "run.svg"), buttons.icons)
    }

    @Test fun inheritedVisualsResolveRelativeToTheirDeclaringThemeAndUnload() = fixture { root ->
        File(root, "themes").mkdir()
        File(root, "themes/base.json").writeText("""{
            "colors":{"editor.background":"#112233"}, // JSONC
            "droide":{"background":{"image":"../bg.png"},"buttons":{"icons":{"run":"run.svg"}}},
        }""")
        File(root, "night.json").writeText("""{
            "include":"themes/base.json","colors":{"editor.selectionBackground":"#0069CC40","focusBorder":"#ade"},
            "droide":{"buttons":{"icons":{"save":"save.png"}}}
        }""")
        val id = "test.visual-inheritance"
        try {
            DeclarativeThemeRegistry.register(id, root, listOf(DroideThemeContribution("blue","Blue","night.json")))
            val theme = DeclarativeThemeRegistry.list().single { it.name == "$id:blue" }
            assertEquals("#112233", theme.background)
            assertEquals("#400069cc", theme.colors["editor.selectionBackground"])
            assertEquals("#aaddee", theme.colors["focusBorder"])
            assertEquals("bg.png", theme.visuals?.wallpaper?.path)
            assertEquals(mapOf("run" to "themes/run.svg", "save" to "save.png"), theme.visuals?.buttons?.icons)
        } finally { DeclarativeThemeRegistry.unregister(id) }
        assertFalse(DeclarativeThemeRegistry.list().any { it.name.startsWith("$id:") })
    }

    @Test fun fileIconPrecedenceAndFolderStates() = fixture { root ->
        val pack = ThemeVisualParser.document("""{
            "iconDefinitions":{"a":{"iconPath":"./a.svg"},"b":{"iconPath":"./b.png"},"c":{"iconPath":"c.webp"}},
            "fileNames":{"special.d.ts":"a"},"fileExtensions":{"d.ts":"b","ts":"c"},
            "languageIds":{"kotlin":"a"},"folder":"b","folderExpanded":"c",
            "folderNames":{"src":"a"},"folderNamesExpanded":{"src":"b"},
            "light":{"fileExtensions":{"ts":"b"},"folder":"a"}
        }""")
        val icons = requireNotNull(ThemeVisualParser.icons("demo", ThemeAssetSource(root), "i/theme.json", pack))
        assertEquals("i/a.svg", icons.fileIcon("src/Special.D.TS"))
        assertEquals("i/b.png", icons.fileIcon("types.d.ts"))
        assertEquals("i/c.webp", icons.fileIcon("module.ts"))
        assertEquals("i/a.svg", icons.fileIcon("Main.kt"))
        assertNull(icons.fileIcon("unknown.xyz789"))
        assertEquals("i/b.png", icons.folderIcon(false))
        assertEquals("i/c.webp", icons.folderIcon(true))
        assertEquals("i/a.svg", icons.folderIcon(false, "app/SRC"))
        assertEquals("i/b.png", icons.folderIcon(true, "app/src"))
        assertSame(icons, icons.forSurface(dark = true))
        val light = icons.forSurface(dark = false)
        assertEquals("i/b.png", light.fileIcon("module.ts"))
        assertEquals("i/a.svg", light.fileIcon("Main.kt"))
        assertEquals("i/a.svg", light.folderIcon(false))
    }

    @Test fun selectedIconsRoundTripIndependentlyOfColors() = fixture { root ->
        val store = ThemeSelectionPersistence(root)
        store.write("droide-dark", "visual:icons-cloud")
        assertEquals("droide-dark", store.read())
        assertEquals("visual:icons-cloud", ThemeSelectionPersistence(root).choice()?.icons)
        store.write("droide-dark", null)
        assertNull(store.choice()?.icons)
        assertEquals("droide-dark", store.read())
    }

    @Test fun rejectUndeclaredOverBudgetTamperedAndLinkedFiles() = fixture { root ->
        val image = File(root, "test.png").apply { writeText("bytes") }
        val hash = MessageDigest.getInstance("SHA-256").digest(image.readBytes()).joinToString("") { "%02x".format(it) }
        val source = ThemeAssetSource(root, mapOf(image.name to hash))
        assertArrayEquals(image.readBytes(), source.read(image.name, true))
        image.writeText("other")
        assertTrue(runCatching { source.read(image.name, true) }.isFailure)
        File(root, "unknown.png").writeText("bytes")
        assertTrue(runCatching { source.read("unknown.png", true) }.isFailure)
        val local = ThemeAssetSource(root)
        Files.createSymbolicLink(File(root, "alias.png").toPath(), image.toPath())
        assertTrue(runCatching { local.read("alias.png", true) }.isFailure)
        assertTrue(runCatching { local.read("../test.png", true) }.isFailure)
        image.writeBytes(ByteArray(ThemeAssetSource.MAX_ICON_BYTES + 1))
        assertTrue(runCatching { local.read(image.name, true) }.isFailure)
    }
}
