package com.baystudio.droide.core

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

/** "Add this skill to my library" works from the built-in agent and from an external CLI, through their real tool paths. */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [35])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class SkillLibraryRequestTest {
    @get:Rule val admission: TestRule = ApplicationWorkAdmissionFixture()

    private fun directory(body: suspend CoroutineScope.(File) -> Unit) = runBlocking {
        val root = Files.createTempDirectory("skill-library-").toRealPath().toFile()
        try { withTimeout(60_000) { body(root) } } finally { PathSecurity.deleteTreeNoFollow(root) }
    }

    @Test fun theBuiltInAgentAddsAnArchiveOfSkillsAndSeesThemOnItsNextStep() = directory { root ->
        root.resolve("skills.zip").writeBytes(skillZip("one/SKILL.md" to skillMarkdown("one").toByteArray(), "one/templates/a.ts" to "a".toByteArray(),
            "two/SKILL.md" to skillMarkdown("two").toByteArray()))
        withProviderStreamFixture(ProviderWireProtocol.OPENAI_CHAT_COMPLETIONS) { provider ->
            val agent = AgentService(FileRepository(root), AgentWorkflowTerminal(), GitManager(root),
                perms = PermissionEngine(listOf(PermRule("*", "*", PermEffect.ALLOW))), maxSubagentDepth = 0)
            provider.response = { call, _, _ ->
                if (call == 1) {
                    val calls = buildJsonArray { add(buildJsonObject {
                        put("index", 0); put("id", "add-skills"); put("type", "function")
                        put("function", buildJsonObject { put("name", "skill"); put("arguments", """{"operation":"import","path":"skills.zip"}""") })
                    }) }
                    provider.event("""{"choices":[{"index":0,"delta":{"tool_calls":$calls},"finish_reason":"tool_calls"}]}""") + "data: [DONE]\n\n"
                } else provider.event("""{"choices":[{"index":0,"delta":{"content":"Added"},"finish_reason":"stop"}]}""") + "data: [DONE]\n\n"
            }
            try {
                runBlocking { agent.chat("Add the skills in skills.zip to my library", provider.config, maxTurns = 3) }
                assertEquals("a", root.resolve(".droide/skills/one/templates/a.ts").readText())
                assertTrue(root.resolve(".droide/skills/two/SKILL.md").isFile)
                val tools = provider.requests[1].getValue("tools").toString()
                assertTrue(tools.contains("one: Review code changes") && tools.contains("two: Review code changes"))
            } finally { agent.shutdown() }
        }
    }

    @Test fun anAcpConnectionReceivesTheWorkingCopyItsCliUses() = directory { root ->
        val source = root.resolve("project").apply { mkdir() }.also { it.resolve("main.kt").writeText("main") }
        val lifetime = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val host = LocalAgentWorkspaceProcessHost.forWorkspace(source, root.resolve("cache").apply { mkdir() }, lifetime, root.resolve("private"))
        val agent = AgentService(FileRepository(source), AgentWorkflowTerminal(), GitManager(source),
            perms = PermissionEngine(listOf(PermRule("*", "*", PermEffect.ALLOW))), maxSubagentDepth = 0)
        val binding = ExternalIdeToolRegistry.bind("skill-library", source, agent.externalIdeTools())
        val session = AcpBrowserSession(lifetime.coroutineContext.job)
        try {
            val copy = File(host.pathMapper().remoteRoot)
            val server = WorkspaceMcpServers.project(source, host.pathMapper(), host, session,
                mapOf("droide" to "/usr/bin/droide", "sh" to "/bin/sh")).single().toString()
            val token = Regex("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}").findAll(server).map { it.value }.first { it != binding.token }
            suspend fun skill(arguments: JsonObjectBuilder.() -> Unit) =
                ExternalIdeToolRegistry.call(binding.workspaceId, token, "droide_skill", buildJsonObject(arguments))
            copy.resolve("draft/templates").mkdirs()
            copy.resolve("draft/SKILL.md").writeText(skillMarkdown("made-by-cli"))
            copy.resolve("draft/templates/a.ts").writeText("a")

            assertTrue(skill { put("operation", "import"); put("path", "draft") }.contains("made-by-cli"))
            assertEquals("a", source.resolve(".droide/skills/made-by-cli/templates/a.ts").readText())
            assertFalse("The draft itself waits for the usual review", source.resolve("draft").exists())
            skill { put("operation", "copy_resource"); put("name", "made-by-cli"); put("path", "templates"); put("destination", "app") }
            assertEquals("a", copy.resolve("app/a.ts").readText()); assertFalse(source.resolve("app").exists())
        } finally {
            session.close(); ExternalIdeToolRegistry.unbind(binding); agent.shutdown(); lifetime.coroutineContext.job.cancelAndJoin()
        }
    }
}
