package com.baystudio.droide.core

import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

/** Records written before Android gave the same storage another device number. */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [35])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class StorageRenumberingTest {
    @get:Rule val admission: org.junit.rules.TestRule = ApplicationWorkAdmissionFixture()

    private fun fixture(action: suspend CoroutineScope.(File) -> Unit) = runBlocking {
        val root = Files.createTempDirectory("renumbered").toFile().canonicalFile
        try { action(root) } finally { PathSecurity.deleteTreeNoFollow(root) }
    }
    private fun key(file: File) = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, NOFOLLOW_LINKS).fileKey().toString()
    private fun earlier(text: String) = text.replace(Regex("""\(dev=[0-9a-f]+,"""), "(dev=dead,")
    private fun sha(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    @Test fun onlyTheDeviceNumberOfTheSameDirectoryIsConverted() {
        val moved = StorageRenumbering("(dev=fe25,ino=7)", "(dev=fe31,ino=7)")
        assertEquals("(dev=fe31,ino=99)", moved.convert("(dev=fe25,ino=99)"))
        assertEquals("(dev=fe2,ino=99)", moved.convert("(dev=fe2,ino=99)"))
        for ((from, to) in listOf("(dev=fe25,ino=7)" to "(dev=fe31,ino=8)", "(dev=fe25,ino=7)" to "", "unknown" to "(dev=fe31,ino=7)"))
            assertEquals("(dev=fe25,ino=99)", StorageRenumbering(from, to).convert("(dev=fe25,ino=99)"))
    }

    @Test fun theCliKeepsItsWorkingCopyAndUnpublishedFiles() = fixture { root ->
        val source = root.resolve("project").apply { mkdir(); resolve("notes").writeText("saved") }
        val cache = root.resolve("cache").apply { mkdir() }
        suspend fun open(): File = File(LocalAgentWorkspaceProcessHost.forWorkspace(source, cache, this, root.resolve("private")).pathMapper().remoteRoot)
        val work = open()
        work.resolve("draft").writeText("not published")

        val authority = File(work.parentFile, ".${work.name}-sync-authority")
        val keys = listOf(key(source), key(work))
        val binding = sha("${source.path}\n${keys.joinToString("\n")}\n")
        val oldBinding = sha("${source.path}\n${earlier(keys.joinToString("\n"))}\n")
        val identity = authority.resolve("identity")
        assertTrue(binding in identity.readText())
        fun rewrite(text: String) = earlier(text).replace(binding, oldBinding)
        identity.writeText(rewrite(identity.readText()))
        authority.resolve(MirrorMetadataProcessLock.IDENTITY).run {
            val body = rewrite(readText().lines().dropLast(2).joinToString("\n", postfix = "\n"))
            writeText("$body${sha(body)}\n")
        }
        File(work.parentFile, ".${work.name}-sync-baseline.tsv").run {
            val header = readText().substringBefore('\t')
            writeText("$header\t${sha("${source.path}\n${earlier(keys.joinToString("\n"))}")}\t${sha(identity.readText())}\n")
        }
        SQLiteDatabase.openDatabase(authority.resolve("state.sqlite").path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            db.execSQL("UPDATE meta SET binding=?, authority_key=?, bootstrap_digest=?",
                arrayOf(oldBinding, earlier(key(authority)), sha("$oldBinding\nbootstrap\nLINKED\n")))
        }

        repeat(2) {
            assertEquals(work, open())
            assertEquals("not published", work.resolve("draft").readText())
            // Evidence written from now on must agree with the older records.
            MirrorMetadataAuthority(authority, source, work).processCustody().acquire(work).use { it.withFactory({}, {}) }
        }

        val text = identity.readText()
        identity.writeText(text.replace(earlier(key(authority)), "(dev=dead,ino=1)"))
        assertTrue(runCatching { open() }.isFailure)
        assertEquals("not published", work.resolve("draft").readText())
    }

    @Test fun anEarlierCliCopyAndAMovedCliStorageStayRecognized() = fixture { root ->
        val copies = AgentWorkspaceCopies(root.resolve("identity"))
        assertEquals(1, copies.next(0) { it.mkdir() })
        val copy = copies.working(1)
        val route = root.resolve(".identity-session-1")
        route.writeText(earlier(route.readText()))
        assertEquals(copy, copies.working(1))
        route.writeText(route.readText().replaceFirst("(dev=dead,ino=", "(dev=dead,ino=1"))
        assertTrue(runCatching { copies.working(1) }.isFailure)

        val project = root.resolve("projects/main").apply { mkdirs(); resolve("main.kt").writeText("source") }
        val legacy = root.resolve("cache/agent-workspaces/id").apply { parentFile!!.mkdirs() }
        val current = root.resolve("files/agent-workspaces/id")
        LocalAgentWorkspaceMirror(project, legacy).refresh()
        AgentWorkspaceStorage(project, legacy, current).prepare()
        val journal = File(current.parentFile, ".id-storage-migration")
        val rows = journal.resolve("intent").readText().lines().dropLast(2).map { line ->
            line.split('\t').joinToString("\t") { field ->
                val value = runCatching { Base64.getUrlDecoder().decode(field).toString(Charsets.UTF_8) }.getOrNull()
                if (value?.startsWith("(dev=") != true) field
                else Base64.getUrlEncoder().withoutPadding().encodeToString(earlier(value).toByteArray())
            }
        }
        val body = rows.joinToString("\n", postfix = "\n")
        assertTrue(body != journal.resolve("intent").readText())
        journal.resolve("intent").writeText("${body}SHA256\t${sha(body)}\n")
        journal.resolve("complete").writeText("DROIDE-CLI-STORAGE-MOVE-DONE-1\t${sha(journal.resolve("intent").readText())}\n")
        AgentWorkspaceStorage(project, legacy, current).prepare()
        assertEquals("source", current.resolve("main.kt").readText())
    }
}
