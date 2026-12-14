package com.baystudio.droide.core

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DeclarativeVsixParserTest {
    @Test
    fun acceptsBoundedDataOnlyVsixAndCollectsReferencedResources() {
        val file = makeVsix(
            packageJson = """{
              "name":"demo-lang","publisher":"droide-test","version":"1.2.3",
              "contributes":{
                "languages":[{"id":"demo","extensions":[".demo"],"filenames":["DemoFile"],"configuration":"language.json"}],
                "grammars":[{"language":"demo","scopeName":"source.demo","path":"syntaxes/demo.tmLanguage.json"}],
                "snippets":[{"language":"demo","path":"snippets/demo.code-snippets"}],
                "themes":[{"id":"night","label":"Demo Night","uiTheme":"vs-dark","path":"themes/night.json"}]
              }
            }""".trimIndent(),
            entries = mapOf(
                "extension/language.json" to "{}",
                "extension/syntaxes/demo.tmLanguage.json" to "{\"scopeName\":\"source.demo\",\"patterns\":[]}",
                "extension/snippets/demo.code-snippets" to "{\"Print\":{\"prefix\":\"print\",\"body\":\"print(${'$'}1)\"}}",
                "extension/themes/night.json" to "{\"include\":\"./base.json\",\"colors\":{\"editor.background\":\"#101010\"}}",
                "extension/themes/base.json" to "{\"colors\":{\"editor.foreground\":\"#eeeeee\"}}",
            ),
        )
        try {
            val parsed = DeclarativeVsixParser.parse(file)
            assertEquals("droide-test.demo-lang", parsed.manifest.id)
            assertEquals(ExtensionRuntimeKind.DECLARATIVE, parsed.manifest.runtime)
            assertEquals(1, parsed.manifest.contributes.languages.size)
            assertTrue("themes/base.json" in parsed.resourcePaths)
            assertTrue("syntaxes/demo.tmLanguage.json" in parsed.resourcePaths)
        } finally { file.delete() }
    }

    @Test
    fun rejectsExecutableEntryPoint() {
        val file = makeVsix("""{"name":"bad","publisher":"test","version":"1.0.0","main":"./out/extension.js","contributes":{"languages":[{"id":"bad","extensions":[".bad"]}]}}""")
        try { assertThrows(IllegalArgumentException::class.java) { DeclarativeVsixParser.parse(file) } } finally { file.delete() }
    }

    @Test
    fun rejectsExecutableContributionSurface() {
        val file = makeVsix("""{"name":"badcmd","publisher":"test","version":"1.0.0","contributes":{"commands":[{"command":"bad.run","title":"Run"}]}}""")
        try { assertThrows(IllegalArgumentException::class.java) { DeclarativeVsixParser.parse(file) } } finally { file.delete() }
    }

    @Test
    fun rejectsFileIconThemeWithMissingManifest() {
        val file = makeVsix("""{"name":"icons","publisher":"test","version":"1.0.0","contributes":{"iconThemes":[{"id":"x","path":"icons.json"}]}}""")
        try { assertThrows(IllegalArgumentException::class.java) { DeclarativeVsixParser.parse(file) } } finally { file.delete() }
    }

    @Test fun collectsOnlyLocalArtworkAndKeepsIconContributionsSeparate() {
        val file = makeVsix(
            """{"publisher":"test","name":"visual","version":"1.0.0","contributes":{
                "themes":[{"id":"dawn","path":"./themes/dawn.json"}],
                "iconThemes":[{"id":"dawn","path":"./icons/pack.json"}]}}""",
            mapOf(
                "extension/themes/dawn.json" to """{"include":"./base.json","droide":{"buttons":{"icons":{
                    "run":"../icons/run.svg","save":"https://example.invalid/a.png","menu":"../../escaped.png",
                    "delete":"../unused.png"}}}}""",
                "extension/themes/base.json" to """{"droide":{"background":{"image":"../sky.webp",},},}""",
                "extension/icons/pack.json" to """{"iconDefinitions":{"css":{"iconPath":"./css.svg"},
                    "unused":{"iconPath":"../unused.png"}},"fileExtensions":{"css":"css"}}""",
                "extension/sky.webp" to "test",
                "extension/icons/run.svg" to "test",
                "extension/icons/css.svg" to "test",
                "extension/unused.png" to "test",
            )
        )
        try {
            val parsed = DeclarativeVsixParser.parse(file)
            assertEquals(setOf("themes/dawn.json", "themes/base.json", "icons/pack.json", "sky.webp",
                "icons/run.svg", "icons/css.svg"), parsed.resourcePaths)
            assertEquals(listOf(false, true), parsed.manifest.contributes.themes.map { it.fileIcons })
        } finally { file.delete() }
    }

    @Test
    fun rejectsArchiveTraversal() {
        val file = makeVsix(
            """{"name":"safe","publisher":"test","version":"1.0.0","contributes":{"languages":[{"id":"safe","extensions":[".safe"]}]}}""",
            mapOf("extension/../escape.txt" to "bad"),
        )
        try { assertThrows(IllegalArgumentException::class.java) { DeclarativeVsixParser.parse(file) } } finally { file.delete() }
    }

    @Test
    fun resolvesThemeParentIncludesWithoutEscapingPackage() {
        assertEquals("themes/base.json", DeclarativeVsixParser.resolveRelativeBundlePath("themes/nested/night.json", "../base.json"))
        assertThrows(IllegalArgumentException::class.java) {
            DeclarativeVsixParser.resolveRelativeBundlePath("theme.json", "../../escape.json")
        }
    }

    private fun makeVsix(packageJson: String, entries: Map<String, String> = emptyMap()): File {
        val file = File.createTempFile("droide-declarative-", ".vsix")
        ZipOutputStream(file.outputStream().buffered()).use { zip ->
            fun put(name: String, body: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(body.toByteArray())
                zip.closeEntry()
            }
            put("extension/package.json", packageJson)
            entries.forEach(::put)
        }
        return file
    }
}
