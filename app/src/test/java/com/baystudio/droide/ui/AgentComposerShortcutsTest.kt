package com.baystudio.droide.ui

import com.baystudio.droide.core.AgentMentionTarget
import org.junit.Assert.*
import org.junit.Test

class AgentComposerShortcutsTest {
    @Test fun slashOffersLocalFeaturesWithoutBackendConfiguration() {
        val query = requireNotNull(AgentComposerShortcuts.query("/", 1))
        assertEquals(listOf("/skills", "/mcp", "/plugins", "/compact", "/results", "/workflows", "/resume"),
            AgentComposerShortcuts.choices(query, AgentComposerCommand.entries, emptyList()).map { it.token })
        assertEquals(AgentComposerCommand.MCP, AgentComposerShortcuts.command(" /mcp ", false))
    }

    @Test fun navigationRequiresAnExactCommandAndDoesNotConsumeAttachments() {
        for (text in listOf("Please /mcp", "/mcp inspect", "`/mcp`", "/mcp\nkeep this draft")) {
            assertNull(AgentComposerShortcuts.command(text, false))
        }
        assertNull(AgentComposerShortcuts.command("/mcp", true))
        assertNull(AgentComposerShortcuts.command("/unknown", false))
    }

    @Test fun onlyCommandsOfferedByThePanelCanConsumeTheDraft() {
        val available = listOf(AgentComposerCommand.WORKFLOWS)
        val query = requireNotNull(AgentComposerShortcuts.query("/", 1))
        assertEquals(listOf("/workflows"), AgentComposerShortcuts.choices(query, available, emptyList()).map { it.token })
        assertEquals(AgentComposerCommand.WORKFLOWS, AgentComposerShortcuts.command("/workflows", false, available))
        for (token in listOf("/resume", "/results", "/compact", "/mcp")) {
            assertNull(token, AgentComposerShortcuts.command(token, false, available))
        }
        assertNull(AgentComposerShortcuts.command("/workflows", true, available))
        assertNull(AgentComposerShortcuts.command("/resume", false, emptyList()))
    }

    @Test fun ignoresEmailsPathsAndCode() {
        for (text in listOf("a@example", "src/@name", "`@name", "```kotlin\n@name", "see /mc")) {
            assertNull(text, AgentComposerShortcuts.query(text, text.length))
        }
        val outsideCode = "```\ncode\n```\n@"
        assertNotNull(AgentComposerShortcuts.query(outsideCode, outsideCode.length))
    }

    @Test fun mentionLengthAndMarkdownAreCheckedAtTheCaretInALongDraft() {
        val prefix = "ordinary word ".repeat(2_000) + "```\ncode\n```\n"
        val token = "@" + "x".repeat(AgentComposerShortcuts.MAX_TOKEN_CHARS - 1)
        val end = prefix.length + token.length
        assertEquals(AgentComposerQuery(prefix.length, end, token),
            AgentComposerShortcuts.query(prefix + token + "\u2003suffix `", end))
        assertNull(AgentComposerShortcuts.query(prefix + token + "x", end + 1))
        val inline = prefix + "`code @x"
        assertNull(AgentComposerShortcuts.query(inline, inline.length))
    }

    @Test fun mentionInsertionPreservesSurroundingDraftAndCaret() {
        val text = "Use @gi for this change"
        val query = requireNotNull(AgentComposerShortcuts.query(text, 7))
        val choice = AgentComposerChoice("@plugin/github", "GitHub", "Installed plugin")
        val (next, caret) = AgentComposerShortcuts.insert(text, query, choice)
        assertEquals("Use @plugin/github for this change", next)
        assertEquals("Use @plugin/github".length, caret)
    }

    @Test fun staleSuggestionCannotOverwriteChangedDraft() {
        val query = requireNotNull(AgentComposerShortcuts.query("@gi", 3))
        assertTrue(runCatching {
            AgentComposerShortcuts.insert("edited draft", query, AgentComposerChoice("@plugin/github", "GitHub", "Plugin"))
        }.isFailure)
    }

    @Test fun selectionAndMiddleOfIdentifierDoNotShowDestructiveCompletion() {
        assertNull(AgentComposerShortcuts.query("@github", 3))
        assertNull(AgentComposerShortcuts.query("@github", 7, selectionCollapsed = false))
        assertNull(AgentComposerShortcuts.query("@github", -1))
    }

    @Test fun mentionsFilterByDisplayNameAndKeepMcpAndPluginIdentitiesDistinct() {
        val mentions = listOf(AgentMentionTarget("@mcp/github", "GitHub server", "MCP"),
            AgentMentionTarget("@plugin/review", "GitHub review", "Plugin"))
        val query = requireNotNull(AgentComposerShortcuts.query("@git", 4))
        assertEquals(2, AgentComposerShortcuts.choices(query, AgentComposerCommand.entries, mentions).size)
        val inserted = AgentComposerShortcuts.insert("@git", query, AgentComposerChoice("@mcp/github", "GitHub", "MCP"))
        assertEquals("@mcp/github ", inserted.first)
        assertNull(AgentComposerShortcuts.query(inserted.first, inserted.second))
    }

    @Test fun suggestionsStayBoundedAndUnknownExternalCommandsPassThrough() {
        val query = requireNotNull(AgentComposerShortcuts.query("@", 1))
        val mentions = (1..100).map { AgentMentionTarget("@plugin/p$it", "Plugin $it", "Plugin") }
        assertEquals(8, AgentComposerShortcuts.choices(query, emptyList(), mentions).size)
        assertNull(AgentComposerShortcuts.command("/review", false))
    }
    @Test fun slashAndAtCanSelectNamespacedSkillsWithoutExecutingLocalCommands() {
        val target = AgentMentionTarget("@skill/review-plugin:review-code", "review-plugin:review-code", "Skill")
        for (token in listOf("/review", "@review", "/skill/review-plugin:", "@skill/review-plugin:")) {
            val query = requireNotNull(AgentComposerShortcuts.query(token, token.length))
            val choice = AgentComposerShortcuts.choices(query, AgentComposerCommand.entries, listOf(target)).single()
            assertFalse(choice.command)
            val inserted = AgentComposerShortcuts.insert(token, query, choice).first
            assertTrue(inserted.contains("skill/review-plugin:review-code"))
            assertNull(AgentComposerShortcuts.command(inserted, false))
        }
        assertEquals(AgentComposerCommand.SKILLS, AgentComposerShortcuts.command("/skills", false))
    }

    @Test fun mentionsAcceptProjectFileNamesButProseStillClosesThem() {
        for (token in listOf("@icon@2x.png", "@app/[id]/page.tsx", "@routes/\$id.tsx", "@(marketing)/page.tsx",
            "@src/c++/main.cc", "@a~b#c%d&e=f{g}")) {
            assertEquals(token, AgentComposerShortcuts.query("See $token", "See $token".length)?.token)
        }
        for (text in listOf("@john,", "@it's", "@what?", "@done!", "/a+b")) {
            assertNull(text, AgentComposerShortcuts.query(text, text.length))
        }
    }

    @Test fun quotedMentionKeepsSpacesUntilItsClosingQuote() {
        val text = "Read @\"My Folder/no"
        assertEquals(AgentComposerQuery(5, text.length, "@\"My Folder/no"), AgentComposerShortcuts.query(text, text.length))
        assertEquals("@\"", AgentComposerShortcuts.query("@\"", 2)?.token)
        for (closed in listOf("Read @\"My Folder/notes.txt\"", "Read @\"\"", "x@\"My Folder", "@\"line\nnext")) {
            assertNull(closed, AgentComposerShortcuts.query(closed, closed.length))
        }
        // Inside a closed quote the rest of the path follows the caret: completing there would duplicate it.
        assertNull(AgentComposerShortcuts.query("@\"My Folder\" ", 11))
        val code = "`@\"My Folder"
        assertNull(AgentComposerShortcuts.query(code, code.length))
    }

    @Test fun folderChoiceStaysOpenWhileAFileOrCatalogChoiceEndsTheMention() {
        val folder = AgentComposerChoice("@src/", "src/", "", path = "src", isDirectory = true)
        val file = AgentComposerChoice("@src/main.kt", "main.kt", "src", path = "src/main.kt")
        val query = requireNotNull(AgentComposerShortcuts.query("Fix @sr", 7))
        val (opened, caret) = AgentComposerShortcuts.insert("Fix @sr", query, folder)
        assertEquals("Fix @src/" to 9, opened to caret)
        val next = requireNotNull(AgentComposerShortcuts.query(opened, caret))
        assertEquals("@src/", next.token)
        assertEquals("Fix @src/main.kt " to 17, AgentComposerShortcuts.insert(opened, next, file))
        val middle = "Fix @ma now"
        val inside = requireNotNull(AgentComposerShortcuts.query(middle, 7))
        assertEquals("Fix @src/main.kt now" to 16, AgentComposerShortcuts.insert(middle, inside, file))
    }

    @Test fun pickedQuotedFolderIsClosedSoProseAfterItLeavesAWholeMention() {
        val folder = AgentComposerChoice(AgentPathMentions.token("My Folder", true), "My Folder/", "", path = "My Folder", isDirectory = true)
        val file = AgentComposerChoice(AgentPathMentions.token("My Folder/notes.txt", false), "notes.txt", "My Folder",
            path = "My Folder/notes.txt")
        val typed = "Read @My"
        val (opened, caret) = AgentComposerShortcuts.insert(typed, requireNotNull(AgentComposerShortcuts.query(typed, typed.length)), folder)
        assertEquals("Read @\"My Folder/\"" to opened.length, opened to caret)
        // Its contents list next, filtered by a name typed straight after the quote.
        val listing = requireNotNull(AgentComposerShortcuts.query(opened, caret))
        assertEquals(AgentComposerQuery(5, opened.length, "@\"My Folder/\""), listing)
        val filtered = opened + "no"
        val narrowed = requireNotNull(AgentComposerShortcuts.query(filtered, filtered.length))
        assertEquals("@\"My Folder/\"no", narrowed.token)
        assertEquals("Read @\"My Folder/notes.txt\" " to 28, AgentComposerShortcuts.insert(filtered, narrowed, file))
        // Moving on with prose ends the suggestions and keeps the mention whole.
        for (prose in listOf("$opened please review it", "$opened no more", "$opened,", "${opened}no?")) {
            assertNull(prose, AgentComposerShortcuts.query(prose, prose.length))
        }
        // Only a closed folder, opened by `@"` at a word start on the same line, reopens.
        for (other in listOf("say \"a/\"", "x@\"My Folder/\"", "@\"a\nb/\"", "@\"notes.txt\"")) {
            assertNull(other, AgentComposerShortcuts.query(other, other.length))
        }
    }
}
