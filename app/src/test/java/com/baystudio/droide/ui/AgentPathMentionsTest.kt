package com.baystudio.droide.ui

import com.baystudio.droide.core.AgentMentionTarget
import com.baystudio.droide.core.PathEntry
import org.junit.Assert.*
import org.junit.Test

class AgentPathMentionsTest {
    private fun parse(token: String) = AgentPathMentions.parse(token)

    @Test fun mentionNamesAProjectFolderAndTheFragmentTypedInIt() {
        assertEquals(AgentPathMentionQuery("", ""), parse("@"))
        assertEquals(AgentPathMentionQuery("", "ma"), parse("@ma"))
        assertEquals(AgentPathMentionQuery("src", ""), parse("@src/"))
        assertEquals(AgentPathMentionQuery("src/ui", "Ma"), parse("@src/ui/Ma"))
        assertEquals(AgentPathMentionQuery("My Folder", "no"), parse("@\"My Folder/no"))
        assertEquals(AgentPathMentionQuery("", ""), parse("@\""))
        // The agent reads `./` and a leading `/` from the project root, so the list does too.
        assertEquals(AgentPathMentionQuery("src", "a"), parse("@./src/a"))
        assertEquals(AgentPathMentionQuery("src", "a"), parse("@/src//./a"))
        assertTrue(AgentPathMentionQuery("", "ma").searchesProject)
        assertFalse(AgentPathMentionQuery("", "").searchesProject)
        assertFalse(AgentPathMentionQuery("src", "ma").searchesProject)
    }

    @Test fun nothingOutsideTheProjectOrUnreadableCanBeListed() {
        for (token in listOf("@../secret", "@src/../../x", "@\"a\\b/", "@\"tab\there/", "plain")) {
            assertNull(token, parse(token))
        }
        // A bare `..` is only a name filter inside the project root, never a parent folder.
        assertEquals(AgentPathMentionQuery("", ".."), parse("@.."))
    }

    @Test fun pathsThatAreNotOneWordAreQuotedAndFoldersStayOpen() {
        assertEquals("@src/main.kt", AgentPathMentions.token("src/main.kt", false))
        assertEquals("@src/ui/", AgentPathMentions.token("src/ui", true))
        assertEquals("@app/[id]/page.tsx", AgentPathMentions.token("app/[id]/page.tsx", false))
        assertEquals("@\"My Folder/\"", AgentPathMentions.token("My Folder", true))
        assertEquals("@\"docs/My notes.md\"", AgentPathMentions.token("docs/My notes.md", false))
        assertEquals("@\"notes, draft.txt\"", AgentPathMentions.token("notes, draft.txt", false))
        // The quoted folder is itself a mention query, so its contents list next, and a name typed
        // straight after its quote filters them.
        assertEquals(AgentPathMentionQuery("My Folder", ""), parse(AgentPathMentions.token("My Folder", true)))
        assertEquals(AgentPathMentionQuery("My Folder", "no"), parse("@\"My Folder/\"no"))
        assertEquals(AgentPathMentionQuery("My Folder/sub", "x"), parse("@\"My Folder/\"sub/x"))
        for (closed in listOf("@\"notes.txt\"x", "@\"My Folder/\"a\"", "@\"\"")) assertNull(closed, parse(closed))
    }

    @Test fun folderEntriesMatchLikeTheEditorAndFoldersComeFirst() {
        val entries = listOf(PathEntry("main.kt", false), PathEntry("Models", true), PathEntry("readme.md", false),
            PathEntry(".env", false), PathEntry("quote\"d.txt", false), PathEntry("my_map.kt", false))
        val all = AgentPathMentions.candidates(AgentPathMentionQuery("src", ""), entries, null).map { it.choice }
        assertEquals(listOf("Models/", "main.kt", "my_map.kt", "readme.md"), all.map { it.title })
        assertEquals(listOf("src/Models", "src/main.kt", "src/my_map.kt", "src/readme.md"), all.map { it.path })
        assertEquals("@src/Models/", all.first().token)
        assertTrue(all.first().continues)
        assertEquals("src", all.last().detail)
        val matched = AgentPathMentions.candidates(AgentPathMentionQuery("src", "m"), entries, null)
        assertEquals(listOf("main.kt" to 0, "my_map.kt" to 0, "Models/" to 1, "readme.md" to 3), matched.map { it.choice.title to it.score })
        assertEquals(listOf(".env"), AgentPathMentions.candidates(AgentPathMentionQuery("", ".e"), entries, null).map { it.choice.title })
        assertEquals(listOf(""), AgentPathMentions.candidates(AgentPathMentionQuery("", "rea"), entries, null).map { it.choice.detail })
    }

    @Test fun projectSearchAddsDeeperFilesOnceBelowEqualFolderMatches() {
        val root = listOf(PathEntry("main.kt", false), PathEntry("src", true))
        val found = listOf("main.kt", "src/main/Main.kt", "src/ui/MainScreen.kt", "docs/domain.md", "app/x\\y.kt")
        val query = AgentPathMentionQuery("", "main")
        val ranked = AgentPathMentions.candidates(query, root, found)
        assertEquals(listOf("main.kt", "src/main/Main.kt", "src/ui/MainScreen.kt", "docs/domain.md"), ranked.map { it.choice.path })
        assertEquals(listOf(AgentPathMentions.GROUP_FOLDER, AgentPathMentions.GROUP_FOUND, AgentPathMentions.GROUP_FOUND,
            AgentPathMentions.GROUP_FOUND), ranked.map { it.group })
        assertEquals("src/ui", ranked[2].choice.detail)
        // A folder query lists only that folder; the project search belongs to a bare `@name`.
        assertTrue(AgentPathMentions.candidates(AgentPathMentionQuery("src", "main"), emptyList(), found).isEmpty())
        val many = (1..100).map { "pkg/Main$it.kt" }
        assertEquals(AgentPathMentions.MAX_FOUND_CHOICES, AgentPathMentions.candidates(query, null, many).size)
        val wide = (1..100).map { PathEntry("main$it.kt", false) }
        assertEquals(AgentPathMentions.MAX_FOLDER_CHOICES, AgentPathMentions.candidates(query, wide, null).size)
    }

    @Test fun filesFoldersAndCatalogMentionsShareOneListByMatchQuality() {
        val query = requireNotNull(AgentComposerShortcuts.query("@rev", 4))
        val paths = AgentPathMentions.candidates(requireNotNull(AgentPathMentions.parse(query.token)),
            listOf(PathEntry("review.md", false), PathEntry("src", true)), listOf("src/review/ReviewPane.kt", "src/prev.kt"))
        val catalog = listOf(AgentMentionTarget("@skill/review-code", "Review code", "Skill"),
            AgentMentionTarget("@mcp/github", "GitHub", "MCP server"))
        val choices = AgentComposerShortcuts.choices(query, AgentComposerCommand.entries, catalog, paths)
        assertEquals(listOf("review.md", "Review code", "ReviewPane.kt", "prev.kt"), choices.map { it.title })
        assertNull(choices[1].path)
        // Without project paths, catalog suggestions keep their earlier order and bound.
        assertEquals(listOf("Review code"), AgentComposerShortcuts.choices(query, AgentComposerCommand.entries, catalog).map { it.title })
    }

    @Test fun deepFolderLabelsKeepTheirNearestPart() {
        assertEquals("src/ui", mentionFolderLabel("src/ui"))
        val deep = "app/src/main/java/com/baystudio/droide/ui/components/buttons"
        val label = mentionFolderLabel(deep)
        assertEquals(44, label.length)
        assertTrue(label.startsWith("…") && label.endsWith("components/buttons"))
    }
}
