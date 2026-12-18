package com.baystudio.droide.core

import java.io.File
import kotlinx.coroutines.job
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

    @Test fun anAcpPlanTurnReadsThemesButOnlyAnEditTurnChangesThem() = runBlocking {
        ExternalIdeFixture(includeThemes = true).use { f ->
            val session = AcpBrowserSession(coroutineContext.job)
            val acp = ExternalIdeToolRegistry.forAcp(f.binding, session)
            suspend fun theme(args: JsonObject) = ExternalIdeToolRegistry.call(f.binding.workspaceId, acp.token, "droide_theme", args)
            val create = buildJsonObject {
                put("operation", "create"); put("name", "Plan Copy"); put("base", "matrix")
            }
            try {
                session.begin("plan-turn", WorkspaceAgentMode.PLAN)
                assertTrue(theme(buildJsonObject { put("operation", "status") }).contains("droide-dark"))
                val refused = runCatching { theme(create) }.exceptionOrNull()?.message.orEmpty()
                assertTrue(refused, refused.contains("Build mode"))
                assertFalse(File(f.root, ".droide/themes/plan-copy.json").exists())
                session.begin("edit-turn", WorkspaceAgentMode.EDIT)
                theme(create)
                assertTrue(File(f.root, ".droide/themes/plan-copy.json").isFile)
                // A terminal CLI outside any chat turn keeps full access, as before.
                session.end()
                assertTrue(runCatching { theme(buildJsonObject { put("operation", "status") }) }.isFailure)
                assertTrue(f.call("droide_theme", buildJsonObject { put("operation", "status") }).contains("Plan Copy"))
            } finally { session.close() }
        }
    }

    @Test fun theAcpConnectionStillDeliversBrowserScreenshotsAsImages() = runBlocking {
        val root = java.nio.file.Files.createTempDirectory("acp-image-forward").toFile()
        val browser = AcpBrowserTool.withResults(enabled = { true }, release = {}) { _, _, _ ->
            ExternalIdeToolResult("{\"attached\":true}", ExternalIdeImage("image/jpeg", "AAAA"))
        }
        val provider = ExternalIdeTools(FileRepository(root), null, object : LspManager {
            override val diagnostics = kotlinx.coroutines.flow.MutableStateFlow<Map<String, List<LspDiagnostic>>>(emptyMap())
            override suspend fun diagnose(relPath: String) = "unused"
            override suspend fun lsp(op: String, path: String, line: Int, col: Int) = "unused"
        }, PermissionEngine(listOf(PermRule("*", "*", PermEffect.ALLOW))), ApprovalManager(), {},
            themes = WorkspaceThemeAuthoring(ThemeManager(root)) { root.resolve("cache").apply { mkdirs() } }, acpBrowser = browser,
            // As in the app, where shared storage is always present and its ACP wrapper sits in front of the browser.
            storage = com.baystudio.droide.core.storage.StorageOperationService(object : com.baystudio.droide.core.storage.StorageAccessSource {
                private val none = com.baystudio.droide.core.storage.StorageAccessSnapshot(false, false, false, emptyList(), 0)
                override fun refresh() = none
                override fun requireCurrent(snapshot: com.baystudio.droide.core.storage.StorageAccessSnapshot) = Unit
            }, FileRepository(root)))
        val binding = ExternalIdeToolRegistry.bind("acp-image-forward-${root.name}", root, provider)
        val session = AcpBrowserSession(coroutineContext.job)
        try {
            val acp = ExternalIdeToolRegistry.forAcp(binding, session)
            session.begin("screenshot-turn", WorkspaceAgentMode.EDIT)
            val result = ExternalIdeToolRegistry.callResult(binding.workspaceId, acp.token, "droide_browser",
                buildJsonObject { put("operation", "screenshot") })
            assertEquals("AAAA", result.image?.base64)
        } finally {
            session.close(); ExternalIdeToolRegistry.unbind(binding); PathSecurity.deleteTreeNoFollow(root)
        }
    }
}
