package com.baystudio.droide.core

import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

/** The CLI's own session title in the real plugin history database. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class PluginHistoryNativeTitleTest {
    private val root = Files.createTempDirectory("plugin-history-title-").toFile()
    private val stores = mutableListOf<SqlitePluginConversationHistory>()
    private val database = File(root, ".droide/sessions/plugins.sqlite")
    private fun store(clock: () -> Long = { 10_000L }) = SqlitePluginConversationHistory(root, clock).also { stores += it }

    @After fun cleanup() = runBlocking {
        stores.forEach { it.close() }
        assertTrue(PathSecurity.deleteTreeNoFollow(root))
    }

    private suspend fun complete(history: PluginConversationHistory, agent: String, prompt: String, native: String): PluginHistoryWindow {
        val admitted = history.beginTurn(null, agent, prompt, WorkspaceAgentMode.EDIT, native)
        history.bind(admitted.summary.id, native, "provider/model")
        return history.finish(admitted.summary.id, "Answer", emptyList(), PluginHistoryStatus.COMPLETED)
    }

    @Test fun cliTitleIsShownSearchedAndClearedWithoutChangingTheConversation() = runBlocking {
        var now = 10_000L
        val history = store { now }
        val id = complete(history, "codex", "please fix the login redirect bug\nwith details", "native-1").summary.id
        val before = requireNotNull(history.load(id)).summary
        assertEquals("please fix the login redirect bug", before.title)
        now = 50_000L
        assertNull(history.applyNativeTitle("codex", "native-1", null, "Fix login redirect"))
        val titled = requireNotNull(history.load(id)).summary
        assertEquals(before.copy(title = "Fix login redirect"), titled)
        assertEquals(listOf(id), history.listPage("codex", "redirect").entries.map { it.id })
        assertEquals(listOf(id), history.listPage("codex", "please fix").entries.map { it.id })
        assertTrue(history.listPage("codex", "nothing like it").entries.isEmpty())
        history.close()
        val reopened = store()
        assertEquals("Fix login redirect", reopened.listPage("codex").entries.single().title)
        assertEquals("please fix the login redirect bug", reopened.applyNativeTitle("codex", "native-1", id, null))
        assertEquals(before, requireNotNull(reopened.load(id)).summary)
    }

    @Test fun anUnboundConversationTakesTheTitleButOtherSessionsAndPluginsKeepTheirs() = runBlocking {
        val history = store()
        val unbound = history.beginTurn(null, "codex", "First prompt", WorkspaceAgentMode.EDIT, null).summary.id
        val other = complete(history, "codex", "Other prompt", "native-2").summary.id
        val claude = complete(history, "claude", "Claude prompt", "native-1").summary.id
        assertEquals("Titled by CLI", history.applyNativeTitle("codex", "native-1", unbound, "Titled\nby CLI"))
        assertEquals("Other prompt", history.applyNativeTitle("codex", "native-1", other, "Wrong"))
        assertEquals("Claude prompt", requireNotNull(history.load(claude)).summary.title)
        // A running turn is listed, not opened.
        assertEquals("Titled by CLI", history.listPage("codex").entries.single { it.id == unbound }.title)
    }

    @Test fun aHistoryWithoutTheTitleColumnGainsItAndOlderDroideCanStillOpenIt() = runBlocking {
        val first = store()
        val id = complete(first, "codex", "Older prompt", "native-1").summary.id
        first.close()
        SQLiteDatabase.openDatabase(database.path, null, SQLiteDatabase.OPEN_READWRITE).use {
            it.execSQL("ALTER TABLE conversations DROP COLUMN native_title")
            assertEquals(6, it.version)
        }
        val upgraded = store()
        assertEquals("Older prompt", requireNotNull(upgraded.load(id)).summary.title)
        assertEquals("Native", upgraded.applyNativeTitle("codex", "native-1", id, "Native"))
        upgraded.close()
        SQLiteDatabase.openDatabase(database.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            // An older build accepts versions up to 6 and reads the original title column.
            assertEquals(6, db.version)
            db.rawQuery("SELECT title,native_title FROM conversations WHERE id=?", arrayOf(id)).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Older prompt", cursor.getString(0))
                assertEquals("Native", cursor.getString(1))
            }
        }
    }
}
