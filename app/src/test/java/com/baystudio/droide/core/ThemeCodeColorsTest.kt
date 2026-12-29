package com.baystudio.droide.core

import com.baystudio.droide.core.DroideHighlightKind.*
import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class ThemeCodeColorsTest {
    private fun kinds(tokenColors: String) = ThemeCodeColors.parse(ThemeVisualParser.document("""{"tokenColors":[$tokenColors]}""")).kinds().mapValues { "%06X".format(it.value and 0xFFFFFF) }
    private fun rule(scope: String, color: String) = """{"scope":$scope,"settings":{"foreground":"$color"}}"""

    @Test fun theMostSpecificThenTheLatestRuleWins() {
        val kinds = kinds(listOf(rule("\"keyword, storage\"", "#111111"), rule("[\"keyword.control\"]", "#222222"), rule("\"string\"", "#333333"),
            rule("\"string\"", "#444"), rule("\"keyword.operator\"", "#555555"), rule("\"key\"", "#666666")).joinToString(","))
        assertEquals("222222", kinds[CONTROL]); assertEquals("111111", kinds[KEYWORD]); assertEquals("444444", kinds[STRING]); assertEquals("444444", kinds[REGEXP])
        assertNull(kinds[COMMENT]); assertNull(kinds[NUMBER]); assertNull(kinds[OPERATOR])
    }

    @Test fun parentScopesLimitARuleToItsLanguage() {
        val kinds = kinds(listOf(rule("\"source.js entity.name.function\"", "#111111"), rule("\"source.json support.type.property-name\"", "#222222"),
            rule("\"source.css support.type.property-name.css\"", "#333333"), rule("\"text.html > entity.name.tag\"", "#444444"), rule("\"source - comment\"", "#555555")).joinToString(","))
        assertNull(kinds[FUNCTION]); assertEquals("222222", kinds[PROPERTY]); assertEquals("333333", kinds[CSS_PROPERTY]); assertEquals("444444", kinds[TAG])
        assertNull(kinds[COMMENT])
    }

    @Test fun damagedRulesAreSkipped() {
        assertTrue(kinds("""1, {}, {"scope":3}, {"scope":"comment"}, {"scope":"comment","settings":{"foreground":"red"}}, {"settings":{"foreground":"#123456"}}""").isEmpty())
        assertTrue(ThemeCodeColors.parse(ThemeVisualParser.document("""{"tokenColors":"./x.tmTheme"}""")).kinds().isEmpty())
    }

    @Test fun extensionThemeColorsTheEditorAndMergesWhatItIncludes() {
        val root = Files.createTempDirectory("theme-code-").toFile().canonicalFile
        val id = "fixture.code"
        try {
            File(root, "base.json").writeText("""{"colors":{"editor.background":"#101010"},"tokenColors":[${rule("\"comment\"", "#777777")},${rule("\"string\"", "#00AA00")}]}""")
            File(root, "night.json").writeText("""{"include":"./base.json","colors":{"editor.foreground":"#EEEEEE","editorBracketHighlight.foreground1":"#ABCDEF"},"tokenColors":[${rule("\"string\"", "#00FF00")}]}""")
            DeclarativeThemeRegistry.register(id, root, listOf(DroideThemeContribution("night", "Night", "night.json")))
            val theme = DeclarativeThemeRegistry.list().single { it.name.startsWith(id) }
            val editor = ThemeManager(root).buildSnapshot(theme).editor
            fun hex(kind: DroideHighlightKind) = "%06X".format(editor.color(kind) and 0xFFFFFF)
            assertEquals("00FF00", hex(STRING)); assertEquals("777777", hex(COMMENT)); assertEquals("ABCDEF", hex(BRACKET_1))
            assertEquals("What the theme leaves out is plain text", editor.foreground, editor.color(KEYWORD))
            val plain = ThemeManager(root).buildSnapshot(theme.copy(code = emptyMap()))
            assertNotEquals(plain.fingerprint, ThemeManager(root).buildSnapshot(theme).fingerprint)
            assertNotEquals(plain.editor.foreground, plain.editor.color(KEYWORD))
        } finally { DeclarativeThemeRegistry.unregister(id); root.deleteRecursively() }
    }

    @Test fun projectThemeFileCanSetCodeColors() {
        val document = ThemeVisualParser.document("""{"name":"Mine","dark":"#101010","light":"#EEEEEE","tokenColors":[${rule("\"comment\"", "#777777")}]}""")
        assertEquals("Mine", decodeWorkspaceColorTheme(document).name)
        val root = Files.createTempDirectory("theme-file-").toFile().canonicalFile
        try {
            File(root, "mine.json").writeText(document.toString())
            val theme = requireNotNull(readWorkspaceColorTheme(File(root, "mine.json"), ThemeAssetSource(root)))
            assertEquals(setOf(COMMENT), theme.code.keys)
        } finally { root.deleteRecursively() }
    }
}
