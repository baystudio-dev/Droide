package com.baystudio.droide.core

import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

/** The synchronization history holds recoverable versions, not one line for every file ever copied. */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [35])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class MirrorHistoryGrowthTest {
    @get:Rule val admission: TestRule = ApplicationWorkAdmissionFixture()

    private class Fixture(val root: File) {
        val source = File(root, "source").apply { mkdir() }
        val working = File(root, "working")
        val metadata = File(root, ".working-sync-authority")
        val authority get() = MirrorMetadataAuthority(metadata, source, working)
        fun host(path: String, text: String) = File(source, path).apply { parentFile!!.mkdirs(); writeText(text) }
        fun records(): List<MirrorMetadataAuthority.Intent> = ArrayList<MirrorMetadataAuthority.Intent>().also { all -> authority.visitOperations { all += it } }
        fun files(base: File) = base.walkTopDown().filter { it.isFile }.associate { it.relativeTo(base).path to it.readText() }
        fun sql(vararg statements: String) = SQLiteDatabase.openDatabase(File(metadata, "state.sqlite").path, null,
            SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS).use { db -> statements.forEach(db::execSQL) }
        /** The rows that earlier versions left behind for every file they had ever copied. */
        fun earlierHistory(count: Int) = sql(
            """INSERT INTO operations (id,path,kind,retained_name,phase,old_type,old_sha,old_mode,new_type,new_sha,new_mode,record_digest)
               WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i+1 FROM n WHERE i<$count)
               SELECT printf('00000000-0000-4000-8000-%012d',i),'old/'||i,'create',printf('00000000-0000-4000-8000-%012d',i),'APPLIED','ABSENT','',0,'FILE','${"a".repeat(64)}',420,'' FROM n""",
            "UPDATE meta SET operations_count=(SELECT COUNT(*) FROM operations) WHERE id=1")
    }

    private fun fixture(body: suspend Fixture.() -> Unit) = runBlocking {
        val root = Files.createTempDirectory("mirror-history-").toRealPath().toFile()
        try { Fixture(root).body() } finally { PathSecurity.deleteTreeNoFollow(root) }
    }

    private fun file(text: String) = MirrorMetadataAuthority.Node.file(WorkspaceSyncManifest.Entry(
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it.toInt() and 255) }, 420))

    @Test fun onlyReplacedAndRemovedVersionsStayInTheHistory() = fixture {
        repeat(40) { host("src/f$it", "$it") }
        val mirror = LocalAgentWorkspaceMirror.prepareRetained(source, working)
        assertTrue("Copied files have no earlier version", records().isEmpty())
        host("src/f1", "changed"); File(source, "src/f2").delete(); mirror.refresh()

        assertEquals(setOf("src/f1", "src/f2"), records().map { it.path }.toSet())
        val kept = MirrorRetainedRecovery(source, working).list().items.map { it.operation }.distinct()
        assertEquals(setOf("1", "2"), kept.map { File(metadata, "retained/${it.retainedName}").readText() }.toSet())
        assertEquals(files(source), files(working))
        repeat(3) { round -> repeat(50) { host("cache$round/$it", "$it") }; mirror.refresh() }
        assertEquals("Copying more files adds nothing to it", 2, records().size)
        assertEquals(files(source), files(working)); assertEquals(mirror.baseline(), mirror.inventoryEntries())
    }

    @Test fun aHistoryFilledByAnEarlierVersionNoLongerRefusesTheProject() = fixture {
        host("main", "main"); val mirror = LocalAgentWorkspaceMirror.prepareRetained(source, working)
        host("main", "second"); mirror.refresh(); val kept = records()
        assertEquals(1, kept.size)
        earlierHistory(100_000)

        assertEquals(setOf("main"), mirror.inventory().keys)
        host("later", "later")
        WorkspaceFileMutationLocks.withRoot(working) { guard ->
            MirrorWorkingCopyMutations(source, working, authority).apply(guard, authority.load().revision, listOf(
                MirrorMetadataAuthority.Proposal("later", "create", MirrorMetadataAuthority.Node.absent,
                    file("later"))))
        }
        assertEquals(kept, records())
        mirror.refresh()
        assertEquals(files(source), files(working)); assertTrue(mirror.retainedConflictPaths().isEmpty())
    }

    @Test fun ordinaryReadsLeaveOldRecordsAloneWhileEveryRefreshStillVerifiesThem() = fixture {
        host("main", "main"); val mirror = LocalAgentWorkspaceMirror.prepareRetained(source, working)
        host("main", "second"); mirror.refresh()
        sql("UPDATE operations SET record_digest='${"0".repeat(64)}'")
        assertEquals(setOf("main"), mirror.inventory().keys)
        val failure = runCatching { mirror.refresh() }.exceptionOrNull()
        assertTrue(failure?.message.orEmpty(), failure?.message.orEmpty().contains("checksum"))
        assertEquals("second", File(working, "main").readText())
    }

    @Test fun unchangedOldVersionsAreNotReadAgainButALateWriteIsStillNoticed() = fixture {
        host("main", "main"); host("folder/a", "a"); val mirror = LocalAgentWorkspaceMirror.prepareRetained(source, working)
        host("main", "second"); PathSecurity.deleteTreeNoFollow(File(source, "folder")); mirror.refresh()
        var reads = 0
        val cache = WorkspaceFileFingerprintCache(nowMillis = { System.currentTimeMillis() + 60_000 }, onHashRead = { _, _ -> reads++ })
        suspend fun inspect() = WorkspaceFileMutationLocks.withRoot(working) { guard ->
            MirrorWorkingCopyMutations(source, working, authority).inspectRetainedVersions(guard, cache)
        }
        assertTrue(inspect().isEmpty()); assertTrue("The first inspection reads both copies: $reads", reads >= 4)
        reads = 0; repeat(3) { assertTrue(inspect().isEmpty()) }
        assertEquals(0, reads)
        val record = records().single { it.path == "main" }
        File(metadata, "retained/${record.retainedName}").writeText("late")
        assertEquals(setOf("main"), inspect())
        assertEquals(setOf("main"), authority.load().conflicts)
    }
}
