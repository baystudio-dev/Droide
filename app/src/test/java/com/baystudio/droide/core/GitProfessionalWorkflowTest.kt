package com.baystudio.droide.core

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.api.MergeResult
import org.eclipse.jgit.lib.Constants
import org.junit.Assert.*
import org.junit.Test

class GitProfessionalWorkflowTest {
    private fun conflicted(root: File, current: String = "main\n", incoming: String = "feature\n") {
        Git.init().setDirectory(root).call().use { git ->
            git.repository.config.apply {
                setString("user", null, "name", "Workflow Test")
                setString("user", null, "email", "workflow@example.com"); save()
            }
            root.resolve("Main.txt").writeText("base\n")
            git.add().addFilepattern(".").call(); git.commit().setMessage("base").call()
            val originalBranch = git.repository.branch
            git.checkout().setCreateBranch(true).setName("feature").call()
            root.resolve("Main.txt").writeText(incoming)
            git.add().addFilepattern(".").call()
            val feature = git.commit().setMessage("feature").call()
            git.checkout().setName(originalBranch).call()
            root.resolve("Main.txt").writeText(current)
            git.add().addFilepattern(".").call(); git.commit().setMessage("main").call()
            assertEquals(MergeResult.MergeStatus.CONFLICTING, git.merge().include(feature).call().mergeStatus)
        }
    }

    @Test fun stageAllDoesNotResolveMergeConflictsImplicitly() = runBlocking {
        val root = Files.createTempDirectory("git-stage-conflict-").toFile()
        try {
            conflicted(root); root.resolve("Other.txt").writeText("unrelated\n")
            val before = root.resolve("Main.txt").readText()
            runCatching { GitManager(root).stageAll() }
            Git.open(root).use { assertTrue("Stage all must retain the conflict index", "Main.txt" in it.status().call().conflicting) }
            assertEquals(before, root.resolve("Main.txt").readText())
        } finally { PathSecurity.deleteTreeNoFollow(root) }
    }

    @Test fun commitAllCannotCommitUnresolvedConflictMarkers() = runBlocking {
        val root = Files.createTempDirectory("git-commit-conflict-").toFile()
        try {
            conflicted(root)
            val head = Git.open(root).use { it.repository.resolve(Constants.HEAD) }
            runCatching { GitManager(root).commitAll("must not commit conflict") }
            Git.open(root).use {
                assertEquals("Unresolved merge must not move HEAD", head, it.repository.resolve(Constants.HEAD))
                assertTrue("Main.txt" in it.status().call().conflicting)
            }
        } finally { PathSecurity.deleteTreeNoFollow(root) }
    }

    @Test fun conflictResolutionRespectsDirtyEditorAndReconcilesWhenClean() = runBlocking {
        val root = Files.createTempDirectory("git-editor-conflict-").toFile()
        try {
            conflicted(root)
            val authority = object : WorkspaceDocumentAuthority {
                var dirty = true
                var reconciled = false
                override suspend fun snapshot(path: String): WorkspaceDocumentSnapshot? = null
                override suspend fun snapshots() = if (!dirty) emptyList() else listOf(
                    WorkspaceDocumentSnapshot("Main.txt", "unsaved", true, WorkspaceDocumentKind.TEXT, true, true, 1, 1, 0, 0, 7)
                )
                override suspend fun reconcilePersistedWorkspace(): WorkspacePersistedReconciliation {
                    reconciled = true
                    return WorkspacePersistedReconciliation(refreshed = listOf("Main.txt"))
                }
            }
            val git = GitManager(root, authority)
            val preview = git.conflictPreview("Main.txt")
            val before = root.resolve("Main.txt").readText()
            assertTrue(git.resolveConflictBlock(preview, 0, ConflictChoice.CURRENT).startsWith("git error:"))
            assertEquals(before, root.resolve("Main.txt").readText()); assertFalse(authority.reconciled)
            authority.dirty = false
            assertFalse(git.resolveConflictBlock(preview, 0, ConflictChoice.CURRENT).startsWith("git error:"))
            assertTrue(authority.reconciled); assertFalse(MergeConflictResolver.hasMarkers(root.resolve("Main.txt").readText()))
            assertTrue(git.stage("Main.txt", allowConflictResolution = true).contains("Marked resolved"))
        } finally { PathSecurity.deleteTreeNoFollow(root) }
    }

    @Test fun staleConflictChoiceCannotResolveTheNewFirstBlock() = runBlocking {
        val root = Files.createTempDirectory("git-preview-").toFile()
        try {
            conflicted(root)
            val file = root.resolve("Main.txt")
            val original = file.readText()
            file.writeText(original + "between\n" + original.replace("feature\n", "second feature\n"))
            val git = GitManager(root)
            val preview = git.conflictPreview(file.name)
            assertEquals(2, preview.blocks.size)
            val external = MergeConflictResolver.resolve(file.readText(), 0, ConflictChoice.CURRENT)
            file.writeText(external)
            assertTrue(git.resolveConflictBlock(preview, 0, ConflictChoice.INCOMING).startsWith("git error:"))
            assertEquals(external, file.readText())
            val fresh = git.conflictPreview(file.name)
            assertEquals(1, fresh.blocks.size)
            assertFalse(git.resolveConflictBlock(fresh, 0, ConflictChoice.INCOMING).startsWith("git error:"))
            assertTrue("second feature" in file.readText())
        } finally { PathSecurity.deleteTreeNoFollow(root) }
    }

    @Test fun conflictPublicationPreservesAllOrdinaryModeBits() = runBlocking {
        for (mode in listOf("rwxr-x---", "rw-r-----")) {
            val root = Files.createTempDirectory("git-mode-").toFile()
            try {
                conflicted(root)
                val path = root.resolve("Main.txt").toPath()
                val permissions = java.nio.file.attribute.PosixFilePermissions.fromString(mode)
                Files.setPosixFilePermissions(path, permissions)
                val git = GitManager(root)
                val result = git.resolveConflictBlock(git.conflictPreview("Main.txt"), 0, ConflictChoice.CURRENT)
                assertFalse(result, result.startsWith("git error:"))
                assertEquals(permissions, Files.getPosixFilePermissions(path))
            } finally { PathSecurity.deleteTreeNoFollow(root) }
        }
    }

    @Test fun conflictResolutionPreservesExactLineEndingsAndBlankSides() {
        for (eol in listOf("\n", "\r\n")) {
            for (count in 0..2) {
                val blanks = eol.repeat(count)
                val prefix = "before\r\n"
                val suffix = "after\n"
                val source = prefix + "<<<<<<< A" + eol + blanks + "||||||| base" + eol + "base" + eol +
                    "=======" + eol + "other" + eol + ">>>>>>> B" + eol + suffix
                assertEquals(prefix + blanks + suffix, MergeConflictResolver.resolve(source, 0, ConflictChoice.CURRENT))
                assertEquals(prefix + "other" + eol + suffix, MergeConflictResolver.resolve(source, 0, ConflictChoice.INCOMING))
                assertEquals(prefix + blanks + "other" + eol + suffix, MergeConflictResolver.resolve(source, 0, ConflictChoice.BOTH))
                val reversed = "<<<<<<< A" + eol + "first" + eol + "=======" + eol + blanks + ">>>>>>> B" + eol
                assertEquals(blanks, MergeConflictResolver.resolve(reversed, 0, ConflictChoice.INCOMING))
            }
            val final = "<<<<<<< A" + eol + "one" + eol + "=======" + eol + "two" + eol + ">>>>>>> B"
            assertEquals("one" + eol + "two", MergeConflictResolver.resolve(final, 0, ConflictChoice.BOTH))
        }
    }

    @Test fun firstCommitCanBeUnstagedWithoutDeletingWorkspaceFiles() = runBlocking {
        val root = Files.createTempDirectory("git-first-commit-").toFile()
        try {
            val git = GitManager(root)
            git.init(); git.configureIdentity("Workflow Test", "workflow@example.com")
            root.resolve("Main.txt").writeText("source\n")
            root.resolve("Keep.txt").writeText("keep staged\n")
            git.stageAll()
            assertTrue(git.unstage("Main.txt").contains("Unstaged"))
            val changes = git.changes()
            assertTrue(changes.any { it.path == "Main.txt" && !it.staged && it.kind == GitChangeKind.UNTRACKED })
            assertTrue(changes.any { it.path == "Keep.txt" && it.staged })
            assertEquals("source\n", root.resolve("Main.txt").readText())
            git.stage("Main.txt"); assertTrue(git.commitStaged("first").contains("Committed"))
        } finally { PathSecurity.deleteTreeNoFollow(root) }
    }

    @Test fun commitAllIncludesTrackedDeletion() = runBlocking {
        val root = Files.createTempDirectory("git-commit-delete-").toFile()
        try {
            val git = GitManager(root)
            git.init(); git.configureIdentity("Workflow Test", "workflow@example.com")
            root.resolve("Main.txt").writeText("source\n")
            git.stageAll(); git.commitStaged("first")
            root.resolve("Main.txt").delete()
            assertTrue(git.commitAll("delete source").contains("Committed"))
            assertTrue("Commit all must include removal", git.changes().isEmpty())
        } finally { PathSecurity.deleteTreeNoFollow(root) }
    }

    @Test fun stagingWholeRepositoryCannotBypassConflictReview() = runBlocking {
        val root = Files.createTempDirectory("git-root-conflict-").toFile()
        try {
            conflicted(root)
            val git = GitManager(root)
            assertTrue(runCatching { git.stage(".") }.isFailure)
            assertTrue(runCatching { git.stage(".", allowConflictResolution = true) }.isFailure)
            Git.open(root).use { assertTrue("Main.txt" in it.status().call().conflicting) }
        } finally { PathSecurity.deleteTreeNoFollow(root) }
    }

    @Test fun stagingDirectoryCannotIncludePrivateFilesSilently() = runBlocking {
        val root = Files.createTempDirectory("git-folder-private-").toFile()
        try {
            val git = GitManager(root); git.init()
            // This fixture exercises an unignored private descendant, independently of user Git ignores.
            Git.open(root).use { repository ->
                val excludes = root.resolve(".git/info/workflow-test-excludes").apply { writeText("") }
                repository.repository.config.apply {
                    setString("core", null, "excludesfile", excludes.absolutePath)
                    save()
                }
            }
            root.resolve("src").mkdir()
            root.resolve("src/Main.kt").writeText("source\n")
            root.resolve("src/.env").writeText("FIXTURE=value\n")
            Git.open(root).use { repository ->
                val status = repository.status().call()
                assertTrue("Fixture private file must be untracked", "src/.env" in status.untracked)
                assertFalse("Fixture private file must not inherit an ignore", "src/.env" in status.ignoredNotInIndex)
            }
            assertTrue(runCatching { git.stage("src") }.isFailure)
            Git.open(root).use { assertTrue(it.status().call().added.isEmpty()) }
            assertTrue(git.stage("src/Main.kt").contains("Staged"))
        } finally { PathSecurity.deleteTreeNoFollow(root) }
    }

    @Test fun initialCommitDirectoryUnstagePreservesOtherStagedFiles() = runBlocking {
        val root = Files.createTempDirectory("git-folder-unstage-").toFile()
        try {
            val git = GitManager(root); git.init()
            root.resolve("src").mkdir()
            root.resolve("src/Main.kt").writeText("source\n")
            root.resolve("Keep.txt").writeText("keep\n")
            git.stageAll(); git.unstage("src")
            assertTrue(git.changes().any { it.path == "src/Main.kt" && !it.staged })
            assertTrue(git.changes().any { it.path == "Keep.txt" && it.staged })
            assertEquals("source\n", root.resolve("src/Main.kt").readText())
        } finally { PathSecurity.deleteTreeNoFollow(root) }
    }

    @Test fun discardRestoresOnlyTheSelectedFilenameIncludingItsTrailingSpace() = runBlocking {
        val root = Files.createTempDirectory("git-literal-name-").toFile()
        try {
            val git = GitManager(root)
            git.init()
            git.configureIdentity("Workflow Test", "workflow@example.com")
            val neighbor = root.resolve("note.md")
            val selected = root.resolve("note.md ")
            neighbor.writeText("original neighbor\n")
            selected.writeText("original selected\n")
            git.stageAll()
            git.commitStaged("base")
            neighbor.writeText("unsaved neighbor work\n")
            selected.writeText("selected changes\n")
            val change = git.changes().single { it.path == selected.name && !it.staged }
            val result = git.discardWorkingTree(git.prepareDiscard(change.path))
            assertFalse(result, result.startsWith("git error:"))
            assertEquals("unsaved neighbor work\n", neighbor.readText())
            assertEquals("original selected\n", selected.readText())
        } finally { PathSecurity.deleteTreeNoFollow(root) }
    }

    @Test fun stageAndUnstageUseTheExactStatusEntry() = runBlocking {
        val root = Files.createTempDirectory("git-stage-literal-").toFile()
        try {
            val git = GitManager(root)
            git.init()
            for (name in listOf(" plan.md", "plan.md", " ")) root.resolve(name).writeText("draft\n")
            for (name in listOf(" plan.md", " ")) {
                val entry = git.changes().single { it.path == name && !it.staged }
                git.stage(entry.path)
                assertEquals(listOf(name), git.changes().filter { it.staged }.map { it.path })
                git.unstage(name)
                assertTrue(git.changes().none { it.staged })
            }
        } finally { PathSecurity.deleteTreeNoFollow(root) }
    }

    @Test fun resolvingGeneratedMergeKeepsMarkdownUnderlineAndFollowingText() = runBlocking {
        val root = Files.createTempDirectory("git-conflict-markdown-").toFile()
        try {
            val current = "Title\n=============\nCurrent paragraph\n"
            conflicted(root, current, "Other title\nOther paragraph\n")
            val git = GitManager(root)
            val preview = git.conflictPreview("Main.txt")
            assertEquals(current.trimEnd('\n'), preview.blocks.single().current)
            val result = git.resolveConflictBlock(preview, 0, ConflictChoice.CURRENT)
            assertFalse(result, result.startsWith("git error:"))
            assertEquals(current, root.resolve("Main.txt").readText())
            assertTrue(git.stage("Main.txt", allowConflictResolution = true).contains("Marked resolved"))
            Git.open(root).use { assertTrue(it.status().call().conflicting.isEmpty()) }
        } finally { PathSecurity.deleteTreeNoFollow(root) }
    }

    @Test fun conflictDelimitersMatchTheOpeningWidthAndKeepOrdinaryText() {
        val content = "<<<<<<<<< A\r\nleft\r\n=======\r\n>>>>>>>example\r\n||||||||| base\r\nancestor\r\n" +
            "=========\r\nright\r\n>>>>>>>>> B\r\n"
        val block = MergeConflictResolver.blocks(content).single()
        assertEquals("A", block.currentLabel)
        assertEquals("left\n=======\n>>>>>>>example", block.current)
        assertEquals("ancestor", block.base)
        assertEquals("left\r\n=======\r\n>>>>>>>example\r\nright\r\n", MergeConflictResolver.resolve(content, 0, ConflictChoice.BOTH))
        assertTrue(MergeConflictResolver.hasMarkers("<<<<<<< A\nincomplete\n"))
        assertFalse(MergeConflictResolver.hasMarkers("Title\n=============\n"))
    }

    @Test fun branchListMarksOnlyTheCheckedOutLocalRef() = runBlocking {
        val root = Files.createTempDirectory("git-branch-list-").toFile()
        try {
            val git = GitManager(root)
            git.init()
            git.configureIdentity("Workflow Test", "workflow@example.com")
            root.resolve("notes").writeText("first\n")
            git.stageAll()
            git.commitStaged("base")
            Git.open(root).use { repo ->
                val current = repo.repository.branch
                repo.branchCreate().setName("review/" + current).call()
                val head = repo.repository.resolve(Constants.HEAD)
                val remote = repo.repository.updateRef("refs/remotes/origin/" + current)
                remote.setNewObjectId(head)
                remote.update()
                assertEquals(listOf("* " + current), git.branches().lines().filter { it.startsWith("* ") })
                repo.checkout().setName(head.name).call()
                assertTrue(git.branches().lines().none { it.startsWith("* ") })
            }
        } finally { PathSecurity.deleteTreeNoFollow(root) }
    }
    @Test fun backslashInALiteralGitNameNeverSelectsTheSlashNeighbor() = runBlocking {
        val root = Files.createTempDirectory("git-literal-separator-").toFile()
        try {
            val literal = root.resolve("folder\\memo")
            val nested = root.resolve("folder/memo")
            nested.parentFile.mkdirs()
            literal.writeText("literal base\n")
            nested.writeText("nested base\n")
            val git = GitManager(root)
            git.init()
            git.configureIdentity("Workflow Test", "workflow@example.com")
            git.stageAll()
            git.commitStaged("base")
            literal.writeText("literal edit\n")
            nested.writeText("nested work\n")
            val entry = git.changes().single { it.path == literal.name }
            runCatching { git.discardWorkingTree(git.prepareDiscard(entry.path)) }
            assertEquals("nested work\n", nested.readText())
            literal.delete()
            runCatching { git.stage(entry.path) }
            assertTrue(git.changes().none { it.path == "folder/memo" && it.staged })
            root.resolve("folder/other").writeText("compatible input\n")
            assertTrue(git.stage("folder\\other").contains("Staged"))
            assertTrue(git.changes().any { it.path == "folder/other" && it.staged })
        } finally { PathSecurity.deleteTreeNoFollow(root) }
    }

    private suspend fun repository(root: File) = GitManager(root).apply {
        init(); configureIdentity("Workflow Test", "workflow@example.com")
        Git.open(root).use { git ->
            val excludes = root.resolve(".git/info/workflow-test-excludes").apply { writeText("") }
            git.repository.config.apply { setString("core", null, "excludesfile", excludes.absolutePath); save() }
        }
    }

    @Test fun projectFilesAreCommittedAndSecretsAreLeftOutByName() = runBlocking {
        val root = Files.createTempDirectory("git-project-files-").toFile()
        try {
            val git = repository(root)
            root.resolve("Old.kt").writeText("old\n"); git.stageAll(); git.commitStaged("first")
            root.resolve("Old.kt").delete()
            root.resolve("app").mkdir()
            for (path in listOf("gradle.properties", ".env.example", "app/Main.kt", ".env", "app/release.jks"))
                root.resolve(path).writeText("$path\n")
            val outcome = git.stageAll()
            assertTrue(outcome, outcome.startsWith("Staged") && ".env" in outcome && "app/release.jks" in outcome)
            assertEquals(setOf("Old.kt", "gradle.properties", ".env.example", "app/Main.kt"),
                git.changes().filter { it.staged }.map { it.path }.toSet())
            assertTrue(git.diffPath("gradle.properties", staged = true).contains("+gradle.properties"))
            assertTrue(git.commitStaged("project files").startsWith("Committed"))
            assertEquals(setOf(".env", "app/release.jks"), git.changes().map { it.path }.toSet())
            assertTrue(git.stageAll().startsWith("Left out"))
            assertTrue(runCatching { git.stage(".env") }.isFailure)

            // The agent tool keeps the stricter rule.
            root.resolve("gradle.properties").writeText("changed\n")
            assertTrue(runCatching { git.commitAll("agent") }.exceptionOrNull()?.message.orEmpty().contains("gradle.properties"))
            assertFalse(git.diff().contains("+changed"))
            assertTrue(git.diff(SensitivePathPolicy::isSecret).contains("+changed"))
        } finally { PathSecurity.deleteTreeNoFollow(root) }
    }

    @Test fun aCommittedSecretCanBeRemovedAgain() = runBlocking {
        val root = Files.createTempDirectory("git-remove-secret-").toFile()
        try {
            val git = repository(root)
            root.resolve(".env").writeText("TOKEN=1\n")
            Git.open(root).use { it.add().addFilepattern(".env").call(); it.commit().setMessage("leak").call() }
            root.resolve(".env").delete()
            assertTrue(git.stage(".env").contains("Staged"))
            assertTrue(git.commitStaged("remove the secret").startsWith("Committed"))
            assertTrue(git.changes().isEmpty())
        } finally { PathSecurity.deleteTreeNoFollow(root) }
    }

    @Test fun aMergeResolvedToTheCurrentSideIsCommittedAsAMerge() = runBlocking {
        val root = Files.createTempDirectory("git-merge-current-").toFile()
        try {
            conflicted(root)
            val git = GitManager(root)
            assertEquals(false, git.panelStatus()?.mergeReady)
            git.resolveConflictBlock(git.conflictPreview("Main.txt"), 0, ConflictChoice.CURRENT)
            git.stage("Main.txt", allowConflictResolution = true)
            val ready = checkNotNull(git.panelStatus())
            assertTrue(ready.changes.isEmpty() && ready.mergeReady)
            assertTrue(ready.mergeMessage.orEmpty().startsWith("Merge"))
            assertFalse(ready.mergeMessage.orEmpty().contains("#"))
            assertTrue(git.commitStaged(ready.mergeMessage.orEmpty()).startsWith("Committed"))
            Git.open(root).use {
                assertEquals(2, it.log().setMaxCount(1).call().first().parentCount)
                assertEquals(org.eclipse.jgit.lib.RepositoryState.SAFE, it.repository.repositoryState)
            }
            assertNull(git.panelStatus()?.mergeMessage)
            assertTrue(runCatching { git.commitStaged("nothing") }.isFailure)
        } finally { PathSecurity.deleteTreeNoFollow(root) }
    }

    @Test fun anUnfinishedMergeIsNeverRecordedOnAnotherBranch() = runBlocking {
        val root = Files.createTempDirectory("git-merge-switch-").toFile()
        try {
            conflicted(root)
            val git = GitManager(root)
            val original = Git.open(root).use { it.repository.branch }
            git.resolveConflictBlock(git.conflictPreview("Main.txt"), 0, ConflictChoice.CURRENT)
            git.stage("Main.txt", allowConflictResolution = true)
            val refused = git.checkout("feature")
            assertTrue(refused, refused.startsWith("git error:") && "while merging" in refused)
            assertEquals(original, Git.open(root).use { it.repository.branch })
            // A new branch starts at the same commit, so the merge simply continues there.
            assertTrue(git.checkout("kept", create = true).startsWith("Switched"))
            assertTrue(git.commitStaged("merge").startsWith("Committed"))
            assertTrue(git.checkout("feature").startsWith("Switched"))
            assertEquals("feature\n", root.resolve("Main.txt").readText())
        } finally { PathSecurity.deleteTreeNoFollow(root) }
    }

    @Test fun commitMessagesKeepTheirBodyAndIssueNumbers() = runBlocking {
        val root = Files.createTempDirectory("git-message-").toFile()
        try {
            val git = repository(root)
            root.resolve("Main.kt").writeText("one\n"); git.stageAll()
            val message = "#12 First line\n\n# Why\n" + "detail ".repeat(200).trim()
            assertTrue(git.commitStaged(message).endsWith(": #12 First line"))
            assertEquals(message, Git.open(root).use { it.log().setMaxCount(1).call().first().fullMessage.trim() })
        } finally { PathSecurity.deleteTreeNoFollow(root) }
    }
}
