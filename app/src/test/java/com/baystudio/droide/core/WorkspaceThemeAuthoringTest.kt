package com.baystudio.droide.core

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class WorkspaceThemeAuthoringTest {
    @get:Rule val applicationWork: org.junit.rules.TestRule = ApplicationWorkAdmissionFixture()

    @Test fun builtInThemesStayReadOnlyWhileACopyCarriesTheChanges() = fixture { workspace, authoring ->
        val tokyo = ThemeManager(workspace).list().single { it.name == "tokyonight" }
        val status = authoring.status()
        assertEquals("droide-dark", status["current"]!!.jsonPrimitive.content)
        val builtins = status["themes"]!!.jsonArray.map { it.jsonObject }.filter { it["source"] == JsonPrimitive("builtin") }
        assertEquals(setOf("droide-dark", "droide-light", "matrix", "tokyonight"), builtins.map { it["name"]!!.jsonPrimitive.content }.toSet())
        assertTrue(builtins.all { it["editable"] == JsonPrimitive(false) && it["deletable"] == JsonPrimitive(false) && "path" !in it })

        val refusedEdit = assertThrows(IllegalArgumentException::class.java) {
            authoring.update("tokyonight", null, null, WorkspaceThemeAuthoring.Patch(colors = mapOf("focusBorder" to "#FF79C6")), null, false)
        }
        assertTrue(refusedEdit.message!!.contains("built-in") && refusedEdit.message!!.contains("base=tokyonight"))
        assertThrows(IllegalArgumentException::class.java) { authoring.delete("droide-dark", null) }
        assertThrows(IllegalArgumentException::class.java) { authoring.update("Matrix", "matrix 2", null, WorkspaceThemeAuthoring.Patch(), null, false) }
        // A copy can never take a built-in name, so it cannot hide the original either.
        assertTrue(assertThrows(IllegalArgumentException::class.java) {
            authoring.create("TokyoNight", "tokyonight", null, WorkspaceThemeAuthoring.Patch(), false)
        }.message!!.contains("already exists"))

        val observer = ThemeManager(workspace)
        val revision = observer.importsChanged.value
        val plan = authoring.create("Tokyo Pink", "tokyonight", null,
            WorkspaceThemeAuthoring.Patch(colors = mapOf("focusBorder" to "#FF79C6")), apply = true)
        assertEquals(listOf(".droide/themes/tokyo-pink.json", ".droide/theme.json"), plan.requirements.map { it.resource })
        assertTrue(plan.requirements.all { it.action == "edit" })
        assertFalse(File(workspace, ".droide/themes/tokyo-pink.json").exists())
        val result = plan.commit()
        assertEquals("Tokyo Pink", result["current"]!!.jsonPrimitive.content)
        assertTrue(observer.importsChanged.value > revision)

        val reopened = ThemeManager(workspace)
        assertEquals("Tokyo Pink", reopened.current().name)
        val copy = reopened.list().single { it.name == "Tokyo Pink" }
        assertEquals("#FF79C6", copy.colors["focusBorder"])
        assertEquals(tokyo.colors["descriptionForeground"], copy.colors["descriptionForeground"])
        assertEquals(tokyo.background, copy.background)
        assertEquals(tokyo, reopened.list().single { it.name == "tokyonight" })
        val read = authoring.read("tokyonight")
        assertEquals(JsonPrimitive(false), read["editable"]); assertNull(read["sha256"])
    }

    @Test fun editsRenamesAndDeletesKeepTheSelectionConsistent() = fixture { workspace, authoring ->
        authoring.create("Ocean", null, null, WorkspaceThemeAuthoring.Patch("#0B1220", "#D8E1EE",
            mapOf("focusBorder" to "#4FC3F7", "panel.border" to "#22314A")), apply = true).commit()
        val file = File(workspace, ".droide/themes/ocean.json")
        val stored = authoring.read("Ocean")
        assertEquals(".droide/themes/ocean.json", stored["path"]!!.jsonPrimitive.content)
        val sha = stored["sha256"]!!.jsonPrimitive.content

        assertTrue(assertThrows(IllegalArgumentException::class.java) {
            authoring.update("Ocean", null, null, WorkspaceThemeAuthoring.Patch(colors = mapOf("editor.background" to "#123")), sha, false)
        }.message!!.contains("#RRGGBB"))
        assertThrows(IllegalArgumentException::class.java) {
            authoring.update("Ocean", null, null, WorkspaceThemeAuthoring.Patch(colors = mapOf("focusBorder" to "#000000")), "0".repeat(64), false)
        }
        assertThrows(IllegalArgumentException::class.java) { authoring.update("Ocean", null, null, WorkspaceThemeAuthoring.Patch(), sha, false) }
        assertThrows(IllegalArgumentException::class.java) {
            authoring.update("Ocean", "droide-light", null, WorkspaceThemeAuthoring.Patch(), sha, false)
        }

        val update = authoring.update("Ocean", "Ocean Deep", null, WorkspaceThemeAuthoring.Patch(
            colors = mapOf("editor.background" to "#112233", "panel.border" to null)), sha, apply = false)
        // Renaming the selected theme also moves the selection.
        assertEquals(listOf(".droide/themes/ocean.json", ".droide/theme.json"), update.requirements.map { it.resource })
        update.commit()
        val manager = ThemeManager(workspace)
        assertEquals("Ocean Deep", manager.current().name)
        val edited = manager.list().single { it.name == "Ocean Deep" }
        assertEquals("#112233", edited.colors["editor.background"])
        assertNull(edited.colors["panel.border"])
        assertEquals("#4FC3F7", edited.colors["focusBorder"])
        assertTrue(file.exists())
        assertTrue(manager.list().none { it.name == "Ocean" })

        val stale = assertThrows(IllegalArgumentException::class.java) { authoring.delete("Ocean Deep", sha) }
        assertTrue(stale.message!!.contains("changed"))
        val delete = authoring.delete("ocean deep", null)
        assertEquals(listOf(".droide/themes/ocean.json", ".droide/theme.json"), delete.requirements.map { it.resource })
        val deleted = delete.commit()
        assertEquals("droide-dark", deleted["current"]!!.jsonPrimitive.content)
        assertFalse(file.exists())
        assertEquals("droide-dark", ThemeSelectionPersistence(workspace).read())
    }

    @Test fun importedArtworkThemesCanBeCopiedBesideTheirArtworkAndDeletedWithTheirPack() = fixture { workspace, authoring ->
        val project = FileRepository(workspace)
        File(workspace, "theme-build").mkdirs()
        File(workspace, "theme-build/Aurora.zip").writeBytes(zip(
            "Aurora/Aurora.json" to AURORA, "Aurora/art/sky.webp" to "webp fixture", "Aurora/art/run.svg" to SVG))
        val requested = mutableListOf<Pair<String, String>>()
        val imported = Json.parseToJsonElement(ThemeToolOperations.execute(buildJsonObject {
            put("operation", "import"); put("path", "theme-build/Aurora.zip"); put("apply", true)
        }, authoring, project, AgentMode.BUILD) { action, resource, _ -> requested += action to resource; null }).jsonObject
        assertEquals(listOf("read" to "theme-build/Aurora.zip", "edit" to WORKSPACE_THEME_IMPORTS, "edit" to ".droide/theme.json"), requested)
        assertEquals(JsonArray(listOf(JsonPrimitive("Aurora"))), imported["themes"])
        assertEquals("Aurora", imported["current"]!!.jsonPrimitive.content)

        val copy = authoring.create("Aurora Night", "Aurora", null, WorkspaceThemeAuthoring.Patch(background = "#05070C"), false).commit()
        val copyPath = copy["path"]!!.jsonPrimitive.content
        assertTrue(copyPath.startsWith("$WORKSPACE_THEME_IMPORTS/pack-"))
        val manager = ThemeManager(workspace)
        val night = manager.entries().single { it.theme.name == "Aurora Night" }
        assertEquals(ThemeOrigin.IMPORTED, night.origin)
        assertEquals("art/sky.webp", night.theme.visuals?.wallpaper?.path)
        assertEquals("#05070C", night.theme.background)

        val pack = File(workspace, copyPath).parentFile
        authoring.delete("Aurora", null).commit()
        assertTrue(File(pack, "art/sky.webp").exists())
        assertEquals("droide-dark", ThemeManager(workspace).current().name)
        val last = authoring.delete("Aurora Night", null).commit()
        assertEquals(JsonPrimitive(WORKSPACE_THEME_IMPORTS + "/" + pack.name), last["removed_pack"])
        assertFalse(pack.exists())
    }

    @Test fun artworkMustExistAndIgnoredSettingsAreReported() = fixture { workspace, authoring ->
        val missing = assertThrows(IllegalArgumentException::class.java) {
            authoring.create("Mural", null, """{"name":"x","dark":"#101010","light":"#EEEEEE","droide":{"background":{"image":"art/m.webp"}}}""",
                WorkspaceThemeAuthoring.Patch(), false)
        }
        assertTrue(missing.message!!.contains("import"))
        File(workspace, ".droide/themes/art").mkdirs()
        File(workspace, ".droide/themes/art/m.webp").writeText("webp fixture")
        val result = authoring.create("Mural", null, """{"name":"ignored","dark":"#101010","light":"#EEEEEE",
            "droide":{"background":{"image":"art/m.webp","panels":["agent","sidebar"],"opacity":0.34},"buttons":{"icons":{"robot":"art/m.webp"}}}}""",
            WorkspaceThemeAuthoring.Patch(), false).commit()
        assertEquals("Mural", result["name"]!!.jsonPrimitive.content)
        val warnings = result["warnings"]!!.jsonArray.joinToString { it.jsonPrimitive.content }
        assertTrue(warnings, warnings.contains("sidebar") && warnings.contains("0.24") && warnings.contains("robot"))
        // "agent" names the agent chat panel, so it is applied rather than reported.
        assertFalse(warnings, warnings.contains("agent"))
        val wallpaper = ThemeManager(workspace).entries().single { it.theme.name == "Mural" }.theme.visuals?.wallpaper
        assertEquals(0.24f, wallpaper?.opacity)
        assertEquals(setOf("chat"), wallpaper?.panels)
    }

    @Test fun toolContractGuardsModesPathsAndDenials() = fixture { workspace, authoring ->
        val project = FileRepository(workspace)
        suspend fun call(args: JsonObject, mode: AgentMode = AgentMode.BUILD, deny: String? = null) =
            ThemeToolOperations.execute(args, authoring, project, mode) { _, _, _ -> deny }
        assertTrue(call(buildJsonObject { }, AgentMode.PLAN).contains("\"current\":\"droide-dark\""))
        assertTrue(assertThrows(IllegalArgumentException::class.java) {
            runBlocking { call(buildJsonObject { put("operation", "apply"); put("name", "matrix") }, AgentMode.PLAN) }
        }.message!!.contains("Build mode"))
        assertThrows(IllegalArgumentException::class.java) { runBlocking { call(buildJsonObject { put("theme", "matrix") }) } }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { call(buildJsonObject { put("operation", "import"); put("path", ".droide/themes/x.json") }) }
        }
        val denied = call(buildJsonObject { put("operation", "create"); put("name", "Blocked"); put("base", "matrix") }, deny = "DENIED oleh user")
        assertEquals("DENIED oleh user", denied)
        assertFalse(File(workspace, WORKSPACE_THEMES).exists())

        call(buildJsonObject {
            put("operation", "create"); put("name", "Matrix Soft"); put("base", "matrix"); put("apply", true)
            put("colors", buildJsonObject { put("focusBorder", "#7CFC9A") })
        })
        assertEquals("Matrix Soft", ThemeManager(workspace).current().name)
        call(buildJsonObject { put("operation", "update"); put("name", "Matrix Soft"); put("colors", buildJsonObject { put("focusBorder", "") }) })
        assertNull(ThemeManager(workspace).list().single { it.name == "Matrix Soft" }.colors["focusBorder"])
        call(buildJsonObject { put("operation", "apply"); put("name", "tokyonight") })
        assertEquals("tokyonight", ThemeManager(workspace).current().name)
        val definition = ThemeToolOperations.definition()["function"]!!.jsonObject
        assertEquals(ThemeToolOperations.NAME, definition["name"]!!.jsonPrimitive.content)
        assertTrue(definition["description"]!!.jsonPrimitive.content.contains("read-only"))
    }

    private fun fixture(test: suspend (File, WorkspaceThemeAuthoring) -> Unit) = runBlocking {
        val root = Files.createTempDirectory("droide-theme-authoring-").toFile().canonicalFile
        try {
            val workspace = File(root, "project").apply { mkdir() }
            val cache = File(root, "cache").apply { mkdir() }
            test(workspace, WorkspaceThemeAuthoring(ThemeManager(workspace)) { cache })
        } finally { PathSecurity.deleteTreeNoFollow(root) }
    }

    private fun zip(vararg entries: Pair<String, String>): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            for ((name, value) in entries) { zip.putNextEntry(ZipEntry(name)); zip.write(value.toByteArray()); zip.closeEntry() }
        }
        return output.toByteArray()
    }

    private companion object {
        const val AURORA = """{"name":"Aurora","dark":"#0E1420","light":"#E3EAF5","colors":{"editor.background":"#161D29"},
            "droide":{"background":{"image":"art/sky.webp","panels":["explorer","chat"]},"buttons":{"icons":{"run":"art/run.svg"}}}}"""
        const val SVG = """<svg viewBox="0 0 16 16"><path fill="currentColor" d="M0 0 L16 0 L16 16 Z"/></svg>"""
    }
}
