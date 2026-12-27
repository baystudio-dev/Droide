package com.baystudio.droide.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LuauLanguageSupportTest {
    private fun marks(language: String, text: String): Set<Triple<Int, String, DroideHighlightKind>> {
        val lines = text.split('\n')
        return DroideSyntaxSemanticEngine.highlight(text, language).spans
            .map { Triple(it.line, lines[it.line].substring(it.start, it.end), it.kind) }.toSet()
    }

    private fun kind(language: String, line: String, word: String): DroideHighlightKind? =
        marks(language, line).firstOrNull { it.second == word }?.third

    @Test fun editorRunServerAndCatalogShareOneLanguage() {
        val path = "folder with spaces/main.luau"
        val language = requireNotNull(LanguageRegistry.forFile(path))
        assertEquals("luau", language.id)
        assertEquals("lua", LanguageRegistry.forFile("main.lua")!!.id)
        assertEquals("luau", LanguageServerRegistry.protocolLanguageId(path))
        assertEquals(listOf(listOf("lute", "run", path)), language.runner!!.invoke(path).steps)
        assertEquals(listOf(listOf("luau-lsp", "lsp")), LanguageServerRegistry.forPath(path).single().commands)
        assertEquals("lua-language-server", LanguageServerRegistry.forPath("main.lua").single().id)
        assertEquals("runtime.lute", UbuntuAptCatalog.languageRuntime[language.id])
        assertNotNull(DevelopmentExtensionCatalog.byId("runtime.lute"))
        assertNotNull(DevelopmentExtensionCatalog.byId("lsp.luau-lsp"))
        assertNull("Opening a file must not install the server", ManagedLanguageServerPlan.forServer("luau-lsp"))
    }

    @Test fun pluginsDownloadArm64PublisherBuildsAndNothingStartsTheServerForPlainCommands() {
        val server = requireNotNull(LocalUbuntuVendorCatalog.find("lsp.luau-lsp"))
        assertEquals("luau-lsp-linux-arm64.zip", server.asset("1.71.0"))
        assertEquals("", server.tagPrefix)
        assertTrue(server.lsp)
        val runtime = requireNotNull(LocalUbuntuVendorCatalog.find("runtime.lute"))
        assertEquals("lute-linux-aarch64.zip", runtime.asset("1.0.0"))
        assertFalse("The runtime must not pull Node.js in", "nodejs" in runtime.packages)
        val recipe = LocalUbuntuVendorRecipe(server, "1.71.0", "1.71.0", server.asset("1.71.0"),
            "https://github.com/JohnnyMorganz/luau-lsp/releases/download/1.71.0/luau-lsp-linux-arm64.zip", "8".repeat(64), 4_335_149,
            "https://github.com/JohnnyMorganz/luau-lsp/releases/tag/1.71.0")
        recipe.validate()
        assertEquals(listOf("/opt/luau-lsp"), LocalUbuntuVendorPolicy.argv(recipe, "/opt/luau-lsp"))
        assertEquals(listOf("/opt/luau-lsp", "lsp"), LocalUbuntuVendorPolicy.lspProbe(recipe, "/opt", "/opt/luau-lsp").takeLast(2))
        for ((family, repository) in listOf("lsp.luau-lsp" to "JohnnyMorganz/luau-lsp", "runtime.lute" to "luau-lang/lute")) {
            val update = ToolUpdatePlanner.recipe(requireNotNull(DevelopmentExtensionCatalog.byId(family)), "latest", null)
            assertTrue(update.command, "github:$repository" in update.command)
        }
    }

    @Test fun longCommentsAndStringsEndAtTheirOwnLevel() {
        for (language in listOf("lua", "luau")) {
            val source = "--[[ one\nlocal hidden = 1\n]] local shown = 2\nlocal s = [==[ a ]] b\nend ]==] return s\n-- [[ short\nlocal t = a[b[1]]"
            val marks = marks(language, source)
            assertTrue(Triple(1, "local hidden = 1", DroideHighlightKind.COMMENT) in marks)
            assertTrue(Triple(2, "]]", DroideHighlightKind.COMMENT) in marks)
            assertTrue(Triple(2, "local", DroideHighlightKind.KEYWORD) in marks)
            assertTrue(Triple(3, "[==[ a ]] b", DroideHighlightKind.STRING) in marks)
            assertTrue(Triple(4, "end ]==]", DroideHighlightKind.STRING) in marks)
            assertTrue(Triple(4, "return", DroideHighlightKind.CONTROL) in marks)
            assertTrue(Triple(5, "-- [[ short", DroideHighlightKind.COMMENT) in marks)
            assertTrue(Triple(6, "local", DroideHighlightKind.KEYWORD) in marks)
            assertTrue(marks.none { it.first == 6 && it.third == DroideHighlightKind.STRING })
        }
    }

    @Test fun backtickStringsStayOnTheirLineAndEmojiDoesNotStopColoring() {
        val source = "print(`Skor {aku.score} \uD83D\uDD25`)\nlocal open = `belum\nreturn open"
        val marks = marks("luau", source)
        assertTrue(Triple(0, "`Skor {aku.score} \uD83D\uDD25`", DroideHighlightKind.STRING) in marks)
        assertTrue(Triple(1, "local", DroideHighlightKind.KEYWORD) in marks)
        assertTrue(Triple(2, "return", DroideHighlightKind.CONTROL) in marks)
    }

    @Test fun ordinaryNamesAreNotKeywords() {
        for (language in listOf("lua", "luau")) {
            assertEquals(DroideHighlightKind.FUNCTION, kind(language, "local part = Instance.new(\"Part\")", "new"))
            for (name in listOf("data", "class", "module", "object", "from")) assertNull(name, kind(language, "local $name = 1", name))
            for (word in listOf("and", "or", "not", "nil")) assertEquals(word, DroideHighlightKind.LANGUAGE, kind(language, "x $word y", word))
            for (word in listOf("repeat", "until", "elseif")) assertEquals(word, DroideHighlightKind.CONTROL, kind(language, "x $word y", word))
            assertEquals(DroideHighlightKind.CONSTANT, kind(language, "x self y", "self"))
        }
        assertEquals(DroideHighlightKind.CONTROL, kind("lua", "goto done", "goto"))
        assertNull(kind("luau", "local goto = 1", "goto"))
    }

    @Test fun contextualWordsAreKeywordsOnlyAsStatements() {
        val keyword = DroideHighlightKind.KEYWORD
        assertEquals(keyword, kind("luau", "type Player = { name: string }", "type"))
        assertEquals(DroideHighlightKind.CONTROL, kind("luau", "export type Player = {}", "export"))
        assertEquals(keyword, kind("luau", "export type Player = {}", "type"))
        assertEquals(DroideHighlightKind.CONTROL, kind("luau", "    if v == 2 then continue end", "continue"))
        assertEquals(keyword, kind("luau", "const limit = 3", "const"))
        assertEquals(DroideHighlightKind.FUNCTION, kind("luau", "if type(x) == \"table\" then", "type"))
        for (line in listOf("if event.type then", "local type = 1", "if type and x then", "return type"))
            assertNull(line, kind("luau", line, "type"))
        assertNull(kind("luau", "local continue = true", "continue"))
        assertNull(kind("lua", "type Player", "type"))
    }

    @Test fun typesAreColoredWithoutTouchingMethodsAndLibraries() {
        val type = DroideHighlightKind.TYPE
        val signature = "local function add(p: Player, map: Map<string, number>?): boolean"
        for (name in listOf("Player", "Map", "string", "number", "boolean")) assertEquals(name, type, kind("luau", signature, name))
        assertNull(kind("luau", signature, "p"))
        assertEquals(type, kind("luau", "local n = value :: Player", "Player"))
        assertEquals(type, kind("luau", "type Callback = (number) -> Result", "Result"))
        assertEquals(type, kind("luau", "type Callback = (number) -> Result", "Callback"))
        assertEquals(DroideHighlightKind.FUNCTION, kind("luau", "game:GetService(\"Players\")", "GetService"))
        assertNull(kind("luau", "logger:write \"text\"", "write"))
        assertNull(kind("luau", "local s = string.format(\"%d\", 1)", "string"))
        assertNull(kind("lua", "a:b", "b"))
    }

    @Test fun blocksIndentTheNextLine() {
        for (language in listOf("lua", "luau")) {
            for (line in listOf("if ok then", "else", "for _ = 1, 3 do", "repeat", "local function add(a, b)", "function obj:run()",
                "button.Click:Connect(function(input)", "local f = function", "function f(cb: (number) -> ()): boolean", "local t = {"))
                assertEquals(line, 4, ProfessionalSmartTyping.indentAdvance(language, line))
            for (line in listOf("return value", "end", "add(1, 2)", "local f = function(x) return x end", "map(t, function(x) return f(x) end)",
                "-- if ok then", "undo", "local redo = todo"))
                assertEquals(line, 0, ProfessionalSmartTyping.indentAdvance(language, line))
        }
        assertTrue(ProfessionalSmartTyping.profile("luau").backtick)
        assertFalse(ProfessionalSmartTyping.profile("lua").backtick)
    }

    @Test(timeout = 10_000) fun oneVeryLongGeneratedLineStaysResponsive() {
        val line = "local a=(function(b)c(d) f(g):h(i) ".repeat(12_000)
        assertEquals(4, ProfessionalSmartTyping.indentAdvance("luau", "$line if x then"))
        assertEquals(0, ProfessionalSmartTyping.indentAdvance("luau", "$line x = 1 end"))
        assertTrue(DroideSyntaxSemanticEngine.highlight(line, "luau").spans.isNotEmpty())
    }

    @Test fun completionWorksWithoutAServerAndRequirePathsLeaveOutTheExtension() {
        assertTrue(ProfessionalCompletion.localCandidates("luau", "cont", 4, "cont").any { it.label == "continue" })
        val context = requireNotNull(PathCompletion.detect("luau", "src/main.luau", "local util = require(\"./ut", "\")"))
        assertEquals("./ut", context.valueBeforeCursor)
        assertTrue(".luau" in context.dropExtensions)
        assertNull(PathCompletion.detect("luau", "src/main.luau", "local fs = require(\"@std/f", "\")"))
    }
}
