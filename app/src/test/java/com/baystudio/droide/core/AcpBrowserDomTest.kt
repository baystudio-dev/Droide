package com.baystudio.droide.core

import android.app.Application
import android.os.Looper
import android.webkit.ValueCallback
import android.webkit.WebView
import java.nio.file.Files
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AcpBrowserDomTest {
    private val app = RuntimeEnvironment.getApplication()
    private val root = Files.createTempDirectory("acp-dom-").toFile()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val session = AcpBrowserSession(scope.coroutineContext.job)
    private val browser = AgentBrowserController(root)
    private val tabs = WorkspaceBrowserTabs(browser, AgentBrowserController(root))
    private val service = AgentService(FileRepository(root), AgentWorkflowTerminal(), GitManager(root),
        maxSubagentDepth = 0, browserController = browser, browserTabs = tabs)
    private lateinit var base: ExternalIdeToolRegistry.Binding
    private lateinit var connection: ExternalIdeToolRegistry.Binding
    private val site = "http://127.0.0.1:8193/acp-fixture"
    private var typed = 0
    private val page = object : WebView(app) {
        override fun getUrl() = site
        override fun evaluateJavascript(script: String, resultCallback: ValueCallback<String>?) {
            val snapshot = if (script.contains("const a=") && script.contains("\"type\"") && script.contains("Sample query")) {
                typed++
                buildJsonObject { put("ok", true); put("action", "type"); put("target", "fixture-search"); put("accepted", true) }
            } else buildJsonObject {
                put("ok", true); put("url", site); put("lines", buildJsonArray { add("Preview search results") })
                put("elements", buildJsonArray { add(buildJsonObject { put("id", "fixture-search"); put("tag", "input") }) })
            }
            resultCallback?.onReceiveValue(JsonPrimitive(snapshot.toString()).toString())
        }
    }

    @Before fun setup() {
        ApplicationWorkAdmission.initialize(app); ApplicationWorkAdmission.reopenFromUser()
        browser.bindOpenRequest {}; browser.configure(page); browser.attach(page)
        mountBrowserTestSurface(page)
        base = ExternalIdeToolRegistry.bind("acp-dom-test", root, service.externalIdeTools())
        connection = ExternalIdeToolRegistry.forAcp(base, session)
    }

    @After fun tearDown() {
        session.close(); ExternalIdeToolRegistry.unbind(base); scope.cancel(); service.shutdown()
        page.destroy(); PathSecurity.deleteTreeNoFollow(root)
    }

    private suspend fun rpc(binding: ExternalIdeToolRegistry.Binding, method: String, params: JsonObject = JsonObject(emptyMap())) =
        Json.parseToJsonElement(ExternalIdeProtocol.rpc(binding.workspaceId, binding.token, buildJsonObject {
            put("jsonrpc", "2.0"); put("id", 1); put("method", method); put("params", params)
        }.toString())).jsonObject

    private fun call(operation: String, binding: ExternalIdeToolRegistry.Binding = connection, vararg fields: Pair<String, String>) = scope.async {
        rpc(binding, "tools/call", buildJsonObject {
            put("name", "droide_browser")
            put("arguments", buildJsonObject { put("operation", operation); fields.forEach { (key, value) -> put(key, value) } })
        }).getValue("result").jsonObject
    }

    private fun pump(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 8_000_000_000
        while (!condition() && System.nanoTime() < deadline) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(2) }
        assertTrue("Expected browser state before deadline", condition())
    }

    private fun result(call: Deferred<JsonObject>): JsonObject {
        pump { call.isCompleted }
        return runBlocking { call.await() }
    }

    @Test fun chatOnlyCatalogAndRealBrowserReadUseTheAcpSiteApproval() {
        fun catalog(binding: ExternalIdeToolRegistry.Binding) = runBlocking { rpc(binding, "tools/list")
            .getValue("result").jsonObject.getValue("tools").jsonArray.map { it.jsonObject } }
        assertFalse(catalog(base).any { it["name"] == JsonPrimitive("droide_browser") })
        val definition = catalog(connection).single { it["name"] == JsonPrimitive("droide_browser") }
        val ops = definition.getValue("inputSchema").jsonObject.getValue("properties").jsonObject.getValue("operation").jsonObject.getValue("enum").jsonArray
        assertTrue(JsonPrimitive("click") in ops && JsonPrimitive("read") in ops)
        assertTrue(JsonPrimitive("screenshot") in ops && JsonPrimitive("upload") in ops)
        assertFalse(JsonPrimitive("console") in ops)
        assertEquals(JsonPrimitive(true), result(call("read")).getValue("isError"))
        session.begin("external-01", WorkspaceAgentMode.EDIT)
        assertEquals(JsonPrimitive(true), result(call("read", base)).getValue("isError"))
        val read = call("read")
        pump { service.approvals.pending.value != null }
        val review = checkNotNull(service.approvals.pending.value)
        assertEquals("external-01", review.provenance.sessionId)
        assertEquals(EXTERNAL_ACP_PERMISSION_SCOPE, review.permissionScope)
        assertEquals(site, review.resource)
        service.approvals.resolve(ApprovalResolution.ALLOW_SESSION)
        val response = result(read)
        assertEquals(response.toString(), JsonPrimitive(false), response["isError"])
        assertTrue(response.toString().contains("Preview search results"))
        assertTrue(response.toString().contains("fixture-search"))
        session.end()
        assertEquals(JsonPrimitive(true), result(call("read")).getValue("isError"))
        session.begin("external-01", WorkspaceAgentMode.EDIT)
        assertEquals(JsonPrimitive(false), result(call("read")).getValue("isError"))
        val type = result(call("type", connection, "target" to "fixture-search", "text" to "Sample query"))
        assertEquals(type.toString(), JsonPrimitive(false), type["isError"])
        assertEquals(1, typed)
        session.begin("external-01", WorkspaceAgentMode.PLAN)
        assertFalse(service.approvals.hasSessionApproval(review.approvalSessionId, review.permissionScope,
            BrowserSiteSession.ACTION, checkNotNull(BrowserSiteSession.resource(site))))
    }

    @Test fun planCannotClickAndOnlyTheSharedTurnCanUseTheUserTab() {
        session.begin("external-01", WorkspaceAgentMode.PLAN)
        assertTrue(result(call("click", connection, "target" to "#search")).toString().contains("BUILD"))
        assertTrue(result(call("read", connection, "tab" to "user")).toString().contains("private"))
        val share = call("request_user_tab")
        pump { service.approvals.pending.value?.kind == "browser_user_tab" }
        service.approvals.resolve(ApprovalResolution.ALLOW_ONCE)
        assertEquals(JsonPrimitive(false), result(share)["isError"])
        assertNotNull(tabs.handoff.value)
        session.end()
        assertNotNull(tabs.handoff.value)
        session.revoke()
        assertNull(tabs.handoff.value)
        session.begin("external-01", WorkspaceAgentMode.EDIT)
        assertTrue(result(call("status", connection, "tab" to "user")).toString().contains("private"))
    }

    @Test fun closingConnectionCancelsPendingReviewAndExpiresOnlyItsToken() {
        session.begin("external-01", WorkspaceAgentMode.EDIT)
        val pending = call("read")
        pump { service.approvals.pending.value?.action == "webfetch" }
        session.close()
        pump { pending.isCompleted && service.approvals.pending.value == null }
        assertTrue(pending.isCancelled)
        assertTrue(runBlocking { rpc(connection, "tools/list") }.containsKey("error"))
        assertTrue(runBlocking { rpc(base, "tools/list") }.containsKey("result"))
    }
}
