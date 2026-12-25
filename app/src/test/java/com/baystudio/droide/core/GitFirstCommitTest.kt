package com.baystudio.droide.core

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.eclipse.jgit.api.Git
import org.junit.Assert.*
import org.junit.Test

class GitFirstCommitTest {
    private fun inFolder(block: suspend (File, GitManager) -> Unit) = runBlocking {
        val root = Files.createTempDirectory("dgf").toFile()
        try { block(root, GitManager(root)) } finally { PathSecurity.deleteTreeNoFollow(root) }
    }

    @Test fun aNewRepositoryShowsItsStagedFilesAndAcceptsABranchBeforeTheFirstCommit() = inFolder { root, git ->
        git.init()
        assertEquals("(no commits)", git.log())
        root.resolve("a.txt").writeText("one\n")
        git.stage("a.txt")
        val diff = git.diffPath("a.txt", staged = true)
        assertTrue(diff, "--- /dev/null" in diff && "+one" in diff)

        assertEquals("Switched to feature", git.checkout("feature", create = true))
        git.configureIdentity("Workflow Test", "workflow@example.com")
        assertTrue(git.commitStaged("First").startsWith("Committed"))
        Git.open(root).use { opened ->
            assertEquals("refs/heads/feature", opened.repository.fullBranch)
            assertEquals(listOf("refs/heads/feature"), opened.branchList().call().map { it.name })
        }
        root.resolve("a.txt").writeText("one\ntwo\n")
        git.stage("a.txt")
        assertFalse("+one" in git.diffPath("a.txt", staged = true))
    }

    @Test fun signingSettingsAreHonoredOrExplained() = inFolder { root, git ->
        git.init()
        git.configureIdentity("Workflow Test", "workflow@example.com")
        root.resolve("a.txt").writeText("one\n")
        val config = root.resolve(".git/config")
        val unsigned = config.readText()

        config.writeText(unsigned + "[gpg]\n\tformat = ssh\n[commit]\n\tgpgsign = true\n")
        val refused = runCatching { git.commitAll("First") }.exceptionOrNull()?.message.orEmpty()
        assertTrue(refused, "commit.gpgSign" in refused && "terminal" in refused)
        assertEquals(GitChangeKind.UNTRACKED, git.changes().single().kind)

        config.writeText(unsigned + "[gpg]\n\tformat = ssh\n")
        assertTrue(git.commitAll("First").startsWith("Committed"))
        assertTrue("format = ssh" in config.readText())
    }

    @Test fun aLinkedWorktreeOrSubmoduleIsNamedAndLeftAlone() = inFolder { root, git ->
        val link = root.resolve(".git").apply { writeText("gitdir: ../main/.git/worktrees/feature\n") }
        for (message in listOf(git.init(), git.status(), git.stageAll(), git.commitAll("First")))
            assertTrue(message, "linked Git worktree or submodule" in message)
        assertFalse(git.isRepository())
        assertEquals("gitdir: ../main/.git/worktrees/feature\n", link.readText())
    }
}
