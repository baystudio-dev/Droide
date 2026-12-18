package com.baystudio.droide.core

import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ExternalIdeThemeTest {
    @get:Rule val applicationWork: org.junit.rules.TestRule = ApplicationWorkAdmissionFixture()

    @Test fun externalClisCheckCopyEditAndApplyThemesWithoutTouchingBuiltIns() = runBlocking {
        ExternalIdeFixture(includeThemes = true).use { f ->
            val tool = f.rpc("tools/list")["result"]!!.jsonObject["tools"]!!.jsonArray
                .single { it.jsonObject["name"] == JsonPrimitive("droide_theme") }.jsonObject
            assertEquals(JsonPrimitive(false), tool["annotations"]!!.jsonObject["readOnlyHint"])
            assertEquals(JsonPrimitive(true), tool["annotations"]!!.jsonObject["destructiveHint"])
            val properties = tool["inputSchema"]!!.jsonObject["properties"]!!.jsonObject
            assertEquals(JsonPrimitive(3500), properties["content"]!!.jsonObject["maxLength"])
            assertEquals(JsonPrimitive("object"), properties["colors"]!!.jsonObject["type"])
            assertTrue(tool["description"]!!.jsonPrimitive.content.contains("read-only"))
            assertTrue(f.rpc("initialize")["result"]!!.jsonObject["instructions"]!!.jsonPrimitive.content.contains("droide_theme"))

            fun result(response: JsonObject) = response["result"]!!.jsonObject
            suspend fun theme(args: JsonObject) = result(f.rpc("tools/call", buildJsonObject { put("name", "droide_theme"); put("arguments", args) }))
            assertTrue(theme(buildJsonObject { put("operation", "status") }).toString().contains("droide-dark"))
            val refused = theme(buildJsonObject { put("operation", "delete"); put("name", "tokyonight") })
            assertEquals(JsonPrimitive(true), refused["isError"])
            val copied = theme(buildJsonObject {
                put("operation", "create"); put("name", "Night Shift"); put("base", "tokyonight"); put("apply", true)
                put("colors", buildJsonObject { put("focusBorder", "#FF9E64") })
            })
            assertEquals(copied.toString(), JsonPrimitive(false), copied["isError"])
            assertEquals("Night Shift", ThemeManager(f.root).current().name)
            assertTrue(File(f.root, ".droide/themes/night-shift.json").isFile)
            assertEquals("#FF9E64", ThemeManager(f.root).list().single { it.name == "Night Shift" }.colors["focusBorder"])
            assertTrue(ThemeManager(f.root).list().single { it.name == "tokyonight" }.colors["focusBorder"] != "#FF9E64")
        }
    }

    @Test fun droidePermissionDenialStopsExternalThemeChanges() = runBlocking {
        val policy = PermissionEngine(listOf(PermRule("*", "*", PermEffect.ALLOW), PermRule("edit", "*", PermEffect.DENY)))
        ExternalIdeFixture(policy, includeThemes = true).use { f ->
            val denied = f.call("droide_theme", buildJsonObject { put("operation", "apply"); put("name", "matrix") })
            assertTrue(denied, denied.contains("DENIED"))
            assertFalse(File(f.root, ".droide/theme.json").exists())
            assertTrue(f.call("droide_theme", buildJsonObject { put("operation", "read"); put("name", "matrix") }).contains("#00FF00"))
        }
    }
}
