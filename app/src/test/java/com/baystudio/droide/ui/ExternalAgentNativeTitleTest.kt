package com.baystudio.droide.ui

import com.baystudio.droide.core.*
import java.nio.file.Files
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

/** A CLI's own session title replaces the first-line title in the header and the saved history. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class ExternalAgentNativeTitleTest {
    @get:org.junit.Rule
    val applicationAdmission: org.junit.rules.TestRule = com.baystudio.droide.core.ApplicationWorkAdmissionFixture()

    private val root = Files.createTempDirectory("external-agent-title-").toFile()
    private val repositories = mutableListOf<PluginConversationHistory>()
    private val spec = WorkspaceAgentPluginCatalog.entries.first()
    private fun repository() = SqlitePluginConversationHistory(root).also { repositories += it }

    @After fun cleanup() = runBlocking {
        repositories.forEach { it.close() }
        assertTrue(PathSecurity.deleteTreeNoFollow(root))
    }

    private class Backend(private val titleDuringTurn: String? = null) : WorkspaceAgentChatBackend {
        @Volatile var titles: ((String, String, String?) -> Unit)? = null
        override fun setSessionTitleListener(listener: ((agentId: String, sessionId: String, title: String?) -> Unit)?) { titles = listener }
        override suspend fun runTurn(agentId: String, prompt: String, mode: WorkspaceAgentMode, resumeSessionId: String?,
                                     onEvent: (WorkspaceAgentEvent) -> Unit): WorkspaceAgentTurnResult {
            // A first title may overtake SessionBound, as a fast CLI can send it.
            titleDuringTurn?.let { title -> titles?.invoke(agentId, "native-1", title) }
            onEvent(WorkspaceAgentEvent.SessionBound("native-1"))
            onEvent(WorkspaceAgentEvent.Text("Done"))
            return WorkspaceAgentTurnResult(agentId, "native-1", "Done", "end_turn", emptyList(), emptyList())
        }
        override suspend fun prepareSession(agentId: String, resumeSessionId: String?, onEvent: (WorkspaceAgentEvent) -> Unit) =
            WorkspaceAgentEvent.Configuration(resumeSessionId ?: "native-1", WorkspaceAgentSessionConfiguration())
        override suspend fun newSession(agentId: String, onEvent: (WorkspaceAgentEvent) -> Unit) = "native-1"
        override suspend fun selectModel(agentId: String, expectedSessionId: String, modelId: String) =
            WorkspaceAgentEvent.Configuration(expectedSessionId, WorkspaceAgentSessionConfiguration(currentModelId = modelId))
        override suspend fun cancel(agentId: String, expectedSessionId: String?) = Unit
    }

    private fun fixture(block: suspend (CoroutineScope) -> Unit) = runBlocking {
        withTimeout(12_000) {
            val scope = CoroutineScope(coroutineContext + SupervisorJob(coroutineContext[Job]))
            try { block(scope) } finally { scope.coroutineContext.job.cancelAndJoin() }
        }
    }
    private suspend fun ExternalAgentSessionController.idle() { withTimeout(5_000) { while (busy) delay(1) } }
    private suspend fun ExternalAgentSessionController.awaitTitle(expected: String) {
        withTimeout(5_000) { while (this@awaitTitle[spec.id].historyWindow?.summary?.title != expected) delay(5) }
    }

    @Test fun cliTitleRenamesTheOpenConversationAndClearingRestoresTheFirstLine() = fixture { scope ->
        val store = repository()
        val host = Backend()
        val controller = ExternalAgentSessionController(scope, history = store)
        assertTrue(controller.submit(host, spec, "please fix the login redirect bug\nmore context", WorkspaceAgentMode.EDIT))
        controller.idle()
        val id = requireNotNull(controller[spec.id].historyId)
        assertEquals("please fix the login redirect bug", controller[spec.id].historyWindow?.summary?.title)
        val savedBefore = requireNotNull(store.load(id)).summary
        requireNotNull(host.titles).invoke(spec.id, "native-1", "Fix login redirect")
        controller.awaitTitle("Fix login redirect")
        assertEquals(savedBefore.copy(title = "Fix login redirect"), requireNotNull(store.load(id)).summary)
        assertEquals(listOf("please fix the login redirect bug\nmore context", "Done"), controller[spec.id].messages.map { it.content })
        requireNotNull(host.titles).invoke(spec.id, "native-1", null)
        controller.awaitTitle("please fix the login redirect bug")
        assertEquals(savedBefore, requireNotNull(store.load(id)).summary)
        controller.close()
        assertNull(host.titles)
    }

    @Test fun aTitleFromAnotherSessionLeavesThisConversationAlone() = fixture { scope ->
        val store = repository()
        val host = Backend()
        val controller = ExternalAgentSessionController(scope, history = store)
        assertTrue(controller.submit(host, spec, "Keep my title", WorkspaceAgentMode.EDIT))
        controller.idle()
        requireNotNull(host.titles).invoke(spec.id, "another-native", "Not mine")
        requireNotNull(host.titles).invoke("another-agent", "native-1", "Not mine either")
        delay(200)
        assertEquals("Keep my title", controller[spec.id].historyWindow?.summary?.title)
        assertEquals("Keep my title", store.listPage(spec.id).entries.single().title)
    }

    @Test fun aTitleThatArrivesWithTheFirstTurnSurvivesItsFinishAndReopening() = fixture { scope ->
        val store = repository()
        val host = Backend(titleDuringTurn = "Early native title")
        val controller = ExternalAgentSessionController(scope, history = store)
        assertTrue(controller.submit(host, spec, "Provisional first line", WorkspaceAgentMode.EDIT))
        controller.idle()
        controller.awaitTitle("Early native title")
        val id = requireNotNull(controller[spec.id].historyId)
        assertEquals("Early native title", requireNotNull(store.load(id)).summary.title)
        controller.close()
        val reopened = ExternalAgentSessionController(scope, history = repository())
        reopened.prepare(Backend(), spec)
        reopened.idle()
        assertEquals("Early native title", reopened[spec.id].historyWindow?.summary?.title)
        reopened.close()
    }

    /** A slow first write must not land after a newer title and bring the older name back. */
    private class SlowFirstTitle(private val inner: PluginConversationHistory) : PluginConversationHistory by inner {
        override suspend fun applyNativeTitle(agentId: String, nativeSessionId: String, localId: String?, title: String?): String? {
            if (title == "New chat") delay(300)
            return inner.applyNativeTitle(agentId, nativeSessionId, localId, title)
        }
    }

    @Test fun theLatestOfTwoQuickTitlesIsTheOneSavedAndShown() = fixture { scope ->
        val store = repository()
        val host = Backend()
        val controller = ExternalAgentSessionController(scope, history = SlowFirstTitle(store))
        assertTrue(controller.submit(host, spec, "first line", WorkspaceAgentMode.EDIT))
        controller.idle()
        val id = requireNotNull(controller[spec.id].historyId)
        val titles = requireNotNull(host.titles)
        titles(spec.id, "native-1", "New chat")
        titles(spec.id, "native-1", "Fix login bug")
        controller.awaitTitle("Fix login bug")
        delay(500)
        assertEquals("Fix login bug", controller[spec.id].historyWindow?.summary?.title)
        assertEquals("Fix login bug", requireNotNull(store.load(id)).summary.title)
        controller.close()
    }
}
