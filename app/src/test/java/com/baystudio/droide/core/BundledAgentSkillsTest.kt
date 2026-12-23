package com.baystudio.droide.core

import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class BundledAgentSkillsTest {
    @get:Rule val admission: org.junit.rules.TestRule = ApplicationWorkAdmissionFixture()
    @Test fun freshWorkspaceHasReadOnlySkillsWithoutCreatingFilesOrLoadingBodiesIntoMetadata() = runBlocking {
        val root = Files.createTempDirectory("builtin-skills-").toFile()
        try {
            val management = SkillManagement(FileRepository(root))
            assertEquals(setOf("documents", "audio", "image-generation", "droide-theme-creator", "cinematic-realistic-video", "remotion-motion-video") + AgentWorkflowTemplates.entries.map { it.skill },
                management.catalog().map { it.name }.toSet())
            assertTrue(root.listFiles().orEmpty().isEmpty())
            assertTrue(management.catalog().all { it.sourceLabel == "builtin" && it.description.length <= 1_024 })
            for (entry in management.catalog()) {
                val doc = management.document(entry.name)
                assertTrue(doc.bundled); assertNull(doc.managedScope); assertFalse(doc.file.exists())
                assertTrue(doc.userInvocable)
                assertEquals(entry.name, management.fileCount(doc), management.resources(entry.name).size + 1)
                assertEquals(entry.name, SkillDocumentFormat.validate(doc.markdown))
            }
            val tags = AgentMentionCatalog.load(root, AgentPluginSource.EMPTY).map { it.token }.toSet()
            assertTrue(tags.containsAll(setOf("@skill/documents", "@skill/audio", "@skill/image-generation")))
        } finally { PathSecurity.deleteTreeNoFollow(root) }
    }
    @Test fun shippedFoldersMatchTheirIndexAndAreUsedWithoutExtractingThem() = runBlocking {
        val root = Files.createTempDirectory("builtin-folders-").toFile()
        try {
            val shipped = java.io.File("src/main/resources/droide/skills")
            val files = shipped.walkTopDown().filter { it.isFile && it.name != "index.txt" }.associateBy { it.relativeTo(shipped).path.removeSuffix(".txt") }
            assertEquals(files.keys.sorted(), shipped.resolve("index.txt").readLines())
            assertTrue("F-Droid refuses a package.json without a lock file", files.values.none { it.name == "package.json" })
            val management = SkillManagement(FileRepository(root))
            for (name in listOf("cinematic-realistic-video" to 25, "remotion-motion-video" to 52)) {
                assertEquals(name.second, management.fileCount(management.document(name.first)))
                assertEquals(files.getValue("${name.first}/SKILL.md").readText(), management.document(name.first).markdown)
            }
            assertTrue(root.list()!!.isEmpty())
            assertTrue(management.readResource("remotion-motion-video", "references/craft.md").isNotBlank())
            val copied = management.copyResource("remotion-motion-video", "templates", "video")
            assertTrue("video/package.json" in copied)
            for (path in copied) assertArrayEquals(path, files.getValue("remotion-motion-video/templates/" + path.removePrefix("video/")).readBytes(), root.resolve(path).readBytes())
            for (path in listOf("../index.txt", "references", "missing.md"))
                assertTrue(path, runCatching { management.readResource("remotion-motion-video", path) }.isFailure)
        } finally { PathSecurity.deleteTreeNoFollow(root) }
    }
    @Test fun userOverrideAndInvocationFlagsTakePrecedenceOverBuiltinFallback() = runBlocking {
        val root = Files.createTempDirectory("builtin-override-").toFile()
        try {
            val management = SkillManagement(FileRepository(root))
            management.save(skillMarkdown("audio", "Use our local speech service", "disable-model-invocation: true\nuser-invocable: false\n"), "workspace")
            assertFalse(management.document("audio").bundled)
            assertEquals("Use our local speech service", management.document("audio").skill.body)
            assertTrue(management.manager().modelCatalog().none { it.name == "audio" })
            assertTrue(management.manager().invocationCatalog().none { it.name == "audio" })
        } finally { PathSecurity.deleteTreeNoFollow(root) }
    }
}
