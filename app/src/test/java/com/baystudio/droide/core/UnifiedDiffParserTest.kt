package com.baystudio.droide.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UnifiedDiffParserTest {
    @Test fun invalidNumericHunksRemainVisibleAndLaterValidHunksStillParse() {
        val invalid = "@@ -99999999999999999999 +1 @@"
        val parsed = UnifiedDiffParser.parse("--- a/Main.kt\n+++ b/Main.kt\n$invalid\n-old\n+new\n@@ -2 +2 @@\n-after\n+fixed").single()
        assertTrue(parsed.headers.contains(invalid))
        assertEquals(1, parsed.hunks.size)
        assertEquals(2, parsed.hunks.single().newStart)
        assertEquals("fixed", parsed.hunks.single().lines.last().text)
    }

    @Test fun lineNumbersNeverWrapToNegativeWhenToolOutputOverflowsRange() {
        val lines = UnifiedDiffParser.parse("--- a/Main.kt\n+++ b/Main.kt\n@@ -2147483647,2 +2147483647,2 @@\n first\n second").single().hunks.single().lines
        assertEquals(Int.MAX_VALUE, lines.first().oldLine)
        assertEquals(Int.MAX_VALUE, lines.first().newLine)
        assertNull(lines.last().oldLine)
        assertNull(lines.last().newLine)
        assertEquals("second", lines.last().text)
    }

    @Test fun agentDiffKeepsRealDirectoriesCalledAOrB() {
        for (path in listOf("b/config.ini", "a/b/config.ini", "b/b/file with spaces.txt")) {
            val edit = UnifiedDiffParser.parse(AgentFileChanges.preview(path, "old\n", "new\n").diff).single()
            assertEquals(path to path, edit.oldPath to edit.newPath)
            val deletion = UnifiedDiffParser.parse(AgentFileChanges.preview(path, "old\n", null).diff).single()
            assertEquals(path to null, deletion.oldPath to deletion.newPath)
            val creation = UnifiedDiffParser.parse(AgentFileChanges.preview(path, null, "new\n").diff).single()
            assertEquals(null to path, creation.oldPath to creation.newPath)
        }
    }

    @Test fun pathsInGitModeOnlyAndRenameHeadersRetainSpacesAndQuotedBytes() {
        val path = "sub dir b/item.sh"
        val mode = UnifiedDiffParser.parse("diff --git a/$path b/$path\nold mode 100644\nnew mode 100755").single()
        assertEquals(path to path, mode.oldPath to mode.newPath)
        val rename = UnifiedDiffParser.parse("diff --git a/old name b/new title\nsimilarity index 100%\nrename from old name\nrename to new title").single()
        assertEquals("old name" to "new title", rename.oldPath to rename.newPath)
        val quoted = "\"a/b/caf\\303\\251.txt\""
        val target = "\"b/b/caf\\303\\251.txt\""
        val edit = UnifiedDiffParser.parse("diff --git $quoted $target\n--- $quoted\n+++ $target\n@@ -1 +1 @@\n-a\n+b\n").single()
        assertEquals("b/café.txt" to "b/café.txt", edit.oldPath to edit.newPath)
    }

    @Test fun gitNoPrefixKeepsModeOnlyFilenamesAndLiteralLeadingDirectories() {
        for (path in listOf("task.sh", "a/job b/parser.sh", "b/real name.sh")) {
            val heading = "diff --git $path $path"
            val mode = UnifiedDiffParser.parse("$heading\nold mode 100644\nnew mode 100755").single()
            assertEquals(path to path, mode.oldPath to mode.newPath)
            val changed = UnifiedDiffParser.parse("$heading\n--- $path\n+++ $path\n@@ -1 +1 @@\n-a\n+b").single()
            assertEquals(path to path, changed.oldPath to changed.newPath)
        }
    }
}
