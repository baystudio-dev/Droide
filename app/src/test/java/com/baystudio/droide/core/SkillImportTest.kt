package com.baystudio.droide.core

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Skills are folders: importing keeps every file, takes several skills at once and never replaces one unasked. */
class SkillImportTest {
    @get:Rule val applicationWork: org.junit.rules.TestRule = ApplicationWorkAdmissionFixture()

    private class Fixture(val root: File) {
        val work = root.resolve("workspace").apply { mkdir() }
        val personal = root.resolve("personal")
        val management = SkillManagement(FileRepository(work), personalRoot = personal)
        fun file(path: String, text: String) = work.resolve(path).apply { parentFile!!.mkdirs(); writeText(text) }
        fun files(base: File) = base.walkTopDown().filter { it.isFile }.map { it.relativeTo(base).path }.toSet()
        suspend fun tool(arguments: JsonObjectBuilder.() -> Unit) = Json.parseToJsonElement(
            SkillToolOperations.execute(buildJsonObject(arguments), management, AgentMode.BUILD) { _, _ -> null }).jsonObject
    }
    private fun fixture(body: suspend Fixture.() -> Unit) = runBlocking {
        val root = Files.createTempDirectory("skill-import-").toRealPath().toFile()
        try { Fixture(root).body() } finally { PathSecurity.deleteTreeNoFollow(root) }
    }
    private fun text(name: String, body: String = "Follow the steps.") = skillMarkdown(name, body).toByteArray()

    @Test fun oneArchiveInstallsEverySkillWithAllOfItsFiles() = fixture {
        val archive = skillZip("README.md" to byteArrayOf(1), "__MACOSX/video/._SKILL.md" to byteArrayOf(1),
            "video/SKILL.md" to text("video"), "video/references/setup.md" to "Setup".toByteArray(), "video/templates/src/Root.tsx" to "tsx".toByteArray(),
            "video/.DS_Store" to byteArrayOf(1), "motion/SKILL.md" to text("motion"), "motion/templates/SKILL.md" to text("example"))
        val result = management.importFile(archive.inputStream(), "user")
        assertEquals(listOf("video" to 3, "motion" to 2), result.installed.map { it.document.skill.name to it.files })
        assertEquals(setOf("SKILL.md", "references/setup.md", "templates/src/Root.tsx"), files(personal.resolve("video")))
        assertEquals("A nested example belongs to its skill", listOf("templates/SKILL.md"), management.resources("motion"))
        assertEquals(setOf("video", "motion"), management.catalog("user").filter { it.sourceLabel == "personal" }.map { it.name }.toSet())
        assertEquals("Nothing is left in staging", emptySet<String>(), files(personal.resolve(".imports")))
    }

    @Test fun aLargeSkillIsNotLimitedToAFewSmallFiles() = fixture {
        val contents = (1..300).map { "big/assets/generated-file-$it.txt" to "$it".toByteArray() } + ("big/font.ttf" to ByteArray(3_000_000)) + ("big/SKILL.md" to text("big"))
        assertEquals(302, management.importFile(skillZip(*contents.toTypedArray()).inputStream(), "workspace").installed.single().files)
        assertEquals(301, management.resources("big").size)
        val first = tool { put("operation", "list_resources"); put("name", "big") }
        assertEquals(JsonPrimitive(301), first["total"])
        val next = first.getValue("next_offset").jsonPrimitive.int
        assertEquals(301, next + tool { put("operation", "list_resources"); put("name", "big"); put("offset", next) }.getValue("paths").jsonArray.size)
    }

    @Test fun anInstalledSkillStaysUntilTheUserReplacesIt() = fixture {
        val old = management.importFile(skillZip("a/SKILL.md" to text("a", "Old"), "a/old.md" to byteArrayOf(1)).inputStream(), "user")
        val update = skillZip("a/SKILL.md" to text("a", "New"), "a/new.md" to byteArrayOf(1), "b/SKILL.md" to text("b"))
        val kept = management.importFile(update.inputStream(), "user")
        assertEquals(listOf("b"), kept.installed.map { it.document.skill.name }); assertEquals(listOf("a"), kept.existing)
        assertEquals("Old", management.document("a", "user").skill.body)

        assertEquals(2, management.importFile(update.inputStream(), "user", replace = true).installed.size)
        assertEquals("New", management.document("a", "user").skill.body)
        assertEquals("The old version leaves no files behind", setOf("SKILL.md", "new.md"), files(personal.resolve("a")))
        assertEquals(emptySet<String>(), files(personal.resolve(".imports")))

        assertTrue(personal.resolve("a/SKILL.md").delete())
        assertEquals("Leftover files of a skill are not overwritten unasked", listOf("a"), management.importFile(update.inputStream(), "user").existing.filter { it == "a" })
        assertNotEquals(old.installed.single().document.version, management.importFile(update.inputStream(), "user", replace = true).installed.first().document.version)
    }

    @Test fun aFailedReplacementPutsTheInstalledSkillBack() = fixture {
        management.importFile(skillZip("SKILL.md" to text("a", "Old"), "old.md" to byteArrayOf(1)).inputStream(), "workspace")
        val guarded = SkillManagement(FileRepository(work, beforeMutation = {
            if (it is FileRepository.Mutation.Move && it.from.contains("/new/")) error("Storage refused the move")
        }))
        val failure = runCatching { guarded.importFile(skillZip("SKILL.md" to text("a", "New")).inputStream(), "workspace", replace = true) }.exceptionOrNull()
        assertTrue(failure!!.message.orEmpty().contains("Storage refused"))
        assertEquals("Old", management.document("a").skill.body); assertEquals(listOf("old.md"), management.resources("a"))
        assertEquals(emptySet<String>(), files(work.resolve(".droide/skill-imports")))
    }

    @Test fun oneInvalidSkillIsNamedWithoutBlockingTheOthers() = fixture {
        val result = management.importFile(skillZip("good/SKILL.md" to text("good"), "bad/SKILL.md" to "No frontmatter".toByteArray(),
            "copy/SKILL.md" to text("good")).inputStream(), "workspace")
        assertEquals(listOf("good"), result.installed.map { it.document.skill.name })
        assertEquals(listOf("bad", "copy"), result.rejected.map { it.substringBefore(':') })
        for (archive in listOf(skillZip("notes.txt" to byteArrayOf(1)), skillZip("bad/SKILL.md" to "No frontmatter".toByteArray()), byteArrayOf(1, 2, -1)))
            assertTrue(runCatching { management.importFile(archive.inputStream(), "workspace") }.isFailure)
        assertEquals(setOf("good/SKILL.md"), files(work.resolve(".droide/skills")))
    }

    @Test fun anAgentImportsAFolderCollectionAnEntryPointOrAnArchiveByPath() = fixture {
        for (name in listOf("one", "two")) { file("pack/skills/$name/SKILL.md", String(text(name))); file("pack/skills/$name/scripts/run.sh", "echo $name") }
        file("pack/README.md", "About")
        Files.createSymbolicLink(work.resolve("pack/skills/one/link.md").toPath(), work.resolve("pack/README.md").toPath())
        val both = tool { put("operation", "import"); put("path", "./pack/"); put("scope", "user") }
        assertEquals(listOf("one", "two"), both.getValue("skills").jsonArray.map { it.jsonObject.getValue("name").jsonPrimitive.content }.sorted())
        assertTrue(both.getValue("not_imported").toString().contains("link.md"))
        assertEquals(setOf("SKILL.md", "scripts/run.sh"), files(personal.resolve("two")))

        val entry = tool { put("operation", "import"); put("path", "pack/skills/two/SKILL.md") }
        assertEquals(JsonPrimitive(2), entry.getValue("skills").jsonArray.single().jsonObject["files"])
        work.resolve("three.skill").writeBytes(skillZip("SKILL.md" to text("three")))
        assertEquals(JsonPrimitive(true), tool { put("operation", "import"); put("path", work.resolve("three.skill").path) }["saved"])

        val again = tool { put("operation", "import"); put("path", "three.skill") }
        assertEquals(JsonPrimitive(false), again["saved"]); assertTrue(again.getValue("note").jsonPrimitive.content.contains("replace=true"))
        assertEquals(JsonPrimitive(true), tool { put("operation", "import"); put("path", "three.skill"); put("replace", true) }["saved"])

        root.resolve("outside/SKILL.md").apply { parentFile.mkdirs() }.writeText(String(text("outside")))
        for (path in listOf(root.resolve("outside").path, "../outside", "missing"))
            assertTrue(path, runCatching { tool { put("operation", "import"); put("path", path) } }.isFailure)
    }

    @Test fun aChatAttachmentImportsOnlyInItsOwnConversation() = fixture {
        val ref = ChatMediaStore(work).import("conversation", "skills.zip", "application/zip", skillZip("a/SKILL.md" to text("a"), "a/b.md" to byteArrayOf(1)).inputStream())
        val arguments = buildJsonObject { put("operation", "import"); put("path", ref.path); put("scope", "user") }
        assertTrue(runCatching { SkillToolOperations.execute(arguments, management, AgentMode.BUILD, owner = "other") { _, _ -> null } }.isFailure)
        assertTrue(runCatching { SkillToolOperations.execute(arguments, management, AgentMode.BUILD) { _, _ -> null } }.isFailure)
        SkillToolOperations.execute(arguments, management, AgentMode.BUILD, owner = "conversation") { _, _ -> null }
        assertEquals(listOf("b.md"), management.resources("a", "user"))
    }

    @Test fun aWholeResourceFolderIsCopiedWithoutOverwritingAnything() = fixture {
        management.importFile(skillZip("SKILL.md" to text("a"), "templates/package.json" to "{}".toByteArray(), "templates/src/Root.tsx" to "tsx".toByteArray()).inputStream(), "user")
        assertEquals(setOf("video/package.json", "video/src/Root.tsx"), management.copyResource("a", "templates/", "video").toSet())
        assertEquals("tsx", work.resolve("video/src/Root.tsx").readText())
        file("package.json", "mine")
        assertTrue(runCatching { management.copyResource("a", "templates", ".") }.isFailure)
        assertEquals("mine", work.resolve("package.json").readText()); assertFalse("Nothing is copied halfway", work.resolve("src").exists())
        for (destination in listOf("../out", ".droide/skills/a", "x/.git")) assertTrue(runCatching { management.copyResource("a", "templates", destination) }.isFailure)
    }

    @Test fun anAgentDeletesASkillAfterItsOwnQuestionButNeverABuiltInOne() = fixture {
        management.importFile(skillZip("SKILL.md" to text("remotion-motion-video", "Mine"), "a.md" to byteArrayOf(1)).inputStream(), "user")
        val questions = mutableListOf<Pair<String, List<String>>>()
        var answer: String? = "DENIED"
        suspend fun remove(mode: AgentMode = AgentMode.BUILD, build: JsonObjectBuilder.() -> Unit = {}) = SkillToolOperations.execute(
            buildJsonObject { put("operation", "remove"); put("name", "remotion-motion-video"); build() }, management, mode,
            review = { summary, targets -> questions += summary to targets; answer }) { _, _ -> null }
        assertTrue(runCatching { remove(AgentMode.PLAN) }.isFailure); assertTrue(questions.isEmpty())
        assertEquals("DENIED", remove()); assertTrue(personal.resolve("remotion-motion-video/a.md").isFile)
        assertEquals(listOf("Delete skill remotion-motion-video (files: 2)" to listOf("personal-skill:remotion-motion-video")), questions)

        answer = null
        assertTrue(runCatching { remove { put("expected_sha256", "stale") } }.isFailure); assertTrue(personal.resolve("remotion-motion-video/a.md").isFile)
        val removed = Json.parseToJsonElement(remove()).jsonObject
        assertEquals(JsonPrimitive("user"), removed["scope"]); assertTrue("The built-in skill is back", removed.getValue("note").jsonPrimitive.content.endsWith("builtin"))
        assertFalse(personal.resolve("remotion-motion-video").exists())
        questions.clear()
        assertTrue(runCatching { remove() }.exceptionOrNull()!!.message!!.contains("built into Droide")); assertTrue(questions.isEmpty())
        assertTrue(management.document("remotion-motion-video").bundled)
    }

    @Test fun severalSkillsNeedOneApprovalAndEachKeepsItsOwnRule() = runBlocking {
        val approvals = ApprovalManager()
        suspend fun ask(vararg rules: PermRule, names: List<String> = listOf("personal-skill:a", "personal-skill:b")) = PermissionApprovalGate.approvedTogether(
            PermissionEngine(rules.toList()), approvals, "edit", names, "build", "skill_library", "Add skills: 2", AgentRequestProvenance.primary("run"))
        val pending = async { ask(PermRule("*", "*", PermEffect.ASK)) }
        val request = approvals.pending.first { it != null }!!
        assertTrue(request.detail.contains("personal-skill:a") && request.detail.contains("personal-skill:b"))
        assertTrue(approvals.resolve(request.id, ApprovalResolution.ALLOW_ONCE))
        assertTrue(pending.await()); assertNull(approvals.pending.value)
        assertTrue(ask(PermRule("*", "*", PermEffect.ALLOW)))
        assertFalse(ask(PermRule("*", "*", PermEffect.ALLOW), PermRule("edit", "personal-skill:b", PermEffect.DENY)))
    }

    @Test fun anExternalCliAddsAndUsesSkillsFromItsOwnWorkingCopyInOneTurn() = runBlocking {
        ExternalIdeFixture(includeSkills = true).use { f ->
            val copy = Files.createTempDirectory("cli-copy-").toRealPath().toFile()
            val session = AcpBrowserSession(coroutineContext.job).also { it.workingFiles = FileRepository(copy) }
            try {
                val acp = ExternalIdeToolRegistry.forAcp(f.binding, session)
                suspend fun skill(token: String, arguments: JsonObjectBuilder.() -> Unit) =
                    ExternalIdeToolRegistry.callResult(f.binding.workspaceId, token, "droide_skill", buildJsonObject(arguments)).text
                copy.resolve("made/new-skill/templates").mkdirs()
                copy.resolve("made/new-skill/SKILL.md").writeText(skillMarkdown("new-skill", "Long instructions. ".repeat(400)))
                copy.resolve("made/new-skill/templates/a.ts").writeText("export {}")
                val import: JsonObjectBuilder.() -> Unit = { put("operation", "import"); put("path", copy.resolve("made").path); put("scope", "user") }
                assertTrue("A terminal client has no CLI copy", runCatching { skill(f.binding.token, import) }.isFailure)
                assertTrue(skill(acp.token, import).contains("\"name\":\"new-skill\",\"files\":2"))
                assertTrue(f.root.resolve("personal/new-skill/templates/a.ts").isFile)

                assertTrue(skill(acp.token) { put("operation", "copy_resource"); put("name", "new-skill"); put("path", "templates"); put("destination", "app") }.contains("CLI working directory"))
                assertEquals("export {}", copy.resolve("app/a.ts").readText()); assertFalse(f.root.resolve("app").exists())
                f.root.resolve("project-skill").mkdir(); f.root.resolve("project-skill/SKILL.md").writeText(skillMarkdown("project-skill"))
                assertTrue(skill(acp.token) { put("operation", "import"); put("path", "project-skill") }.contains("\"saved\":true"))
            } finally { session.close(); PathSecurity.deleteTreeNoFollow(copy) }
        }
    }
}
