package com.baystudio.droide.core

import java.io.File
import java.nio.file.Files
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class AgentProjectContextTest {
    private fun project(body: suspend (File) -> Unit) = runBlocking {
        val root = Files.createTempDirectory("droide-project-context-").toRealPath().toFile()
        try { body(root) } finally { PathSecurity.deleteTreeNoFollow(root) }
    }
    private fun File.write(path: String, text: String) = resolve(path).apply { parentFile.mkdirs(); writeText(text) }
    private suspend fun brief(root: File) = AgentProjectInstructions.load(FileRepository(root), root)

    @Test fun everyCommonInstructionFileIsReadWithoutRepeatingAnIdenticalOne() = project { root ->
        root.write("CLAUDE.md", "Use tabs.\n@docs/style.md\n")
        root.write(".claude/CLAUDE.md", "Run the linter.")
        brief(root).let {
            assertTrue(it, it.contains("Project instructions (CLAUDE.md); a line such as @path") && it.contains("Use tabs.") && it.contains("Run the linter."))
        }
        val rules = "Keep functions short and name them after what they return.\n".repeat(20)
        root.write("AGENTS.md", rules); root.write("CLAUDE.md", rules); root.resolve(".claude/CLAUDE.md").delete()
        brief(root).let {
            assertEquals(1, Regex(Regex.escape(rules)).findAll(it).count())
            assertTrue(it.contains("Exact full-text duplicate in this request: CLAUDE.md"))
        }
        root.write("CLAUDE.md", "Different"); root.write("GEMINI.md", rules)
        assertEquals("A different file in between keeps the later one complete", 2, Regex(Regex.escape(rules)).findAll(brief(root)).count())
        root.write("app/src/CLAUDE.md", "Only for app sources")
        val files = FileRepository(root)
        assertEquals(listOf("AGENTS.md", "CLAUDE.md", "app/src/CLAUDE.md"), AgentProjectInstructions.scopedPaths(files, "app/src/Main.kt"))
        assertTrue(AgentProjectInstructions.loadScoped(files, "app/src/Main.kt").contains("Only for app sources"))
    }

    @Test fun notesWrittenWithTheFileToolsReachTheNextConversation() = project { root ->
        assertFalse(brief(root).contains("Notes from earlier"))
        val context = agentWorkflowContext(root)
        val saved = AgentTools.execute("write_file", buildJsonObject {
            put("path", AgentProjectInstructions.MEMORY_PATH); put("content", "- Answer in Javanese.\n")
        }, context)
        assertTrue(saved, saved.startsWith("OK"))
        assertTrue(brief(root).contains("Notes from earlier conversations (.droide/memory.md)") && brief(root).contains("- Answer in Javanese."))
        root.write(AgentProjectInstructions.MEMORY_PATH, "note\n".repeat(3_000))
        brief(root).let { assertTrue(it.contains("incomplete=true") && it.contains(".droide/memory.md (file_limit)")); assertTrue(it.length <= 28_000) }
        assertTrue(AgentSystemPrompt.STABLE_PREFIX.contains(AgentProjectInstructions.MEMORY_PATH))
    }

    @Test fun theAgentKnowsTheDateThePhoneAndTheSelectedTerminal() {
        fun facts(profile: TerminalManager.Profile?) =
            AgentEnvironmentFacts.describe(profile, File("/data/projects/app"), LocalDate.of(2026, 12, 23), "15", "arm64-v8a")
        val ubuntu = facts(TerminalManager.Profile.LOCAL_LINUX_ARM64)
        for (fact in listOf("2026-12-23", "Android 15", "arm64-v8a", "/data/projects/app", "Ubuntu 24.04 ARM64", "PRoot", "aarch64")) assertTrue(ubuntu, ubuntu.contains(fact))
        assertFalse(facts(TerminalManager.Profile.LOCAL).contains("Ubuntu"))
        assertTrue(facts(null).contains("none"))
        val tools = AgentToolCatalog.definitions
        val prompt = AgentRuntimePrompt.compose(AgentMode.BUILD, "", "", "", false, tools, environment = ubuntu)
        assertTrue(prompt.startsWith(AgentSystemPrompt.STABLE_PREFIX) && prompt.contains(ubuntu))
        assertFalse(AgentRuntimePrompt.compose(AgentMode.BUILD, "", "", "", false, null, greetingOnly = true, environment = ubuntu).contains("ENVIRONMENT:"))
    }
}
