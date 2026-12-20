package com.baystudio.droide.core

import android.app.Activity
import android.app.Application
import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.ValueCallback
import android.webkit.WebView
import java.nio.file.Files
import java.util.Base64
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

/** droide_browser screenshots reach an ACP client as images, from the agent tab and from a shared user tab. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29, 35], application = Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AcpBrowserScreenshotTest {
    private val app = RuntimeEnvironment.getApplication()
    private val root = Files.createTempDirectory("acp-screenshot-").toFile()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val session = AcpBrowserSession(scope.coroutineContext.job)
    private val agentTab = AgentBrowserController(root, initialViewport = AgentBrowserViewport.Desktop)
    private val userTab = AgentBrowserController(root)
    private val tabs = WorkspaceBrowserTabs(agentTab, userTab)
    private val service = AgentService(FileRepository(root), AgentWorkflowTerminal(), GitManager(root),
        maxSubagentDepth = 0, browserController = agentTab, browserTabs = tabs)
    private val agentPage = PageView(app, Color.MAGENTA)
    private val userPage = PageView(app, Color.CYAN)
    private val activities = mutableListOf<ActivityController<Activity>>()
    private lateinit var agentBinding: AgentBrowserController.Binding
    private lateinit var base: ExternalIdeToolRegistry.Binding
    private lateinit var connection: ExternalIdeToolRegistry.Binding

    private class PageView(context: Context, private val color: Int) : WebView(context) {
        var page = "about:blank"
        var viewportMetrics = "[1280,800,1280,800,1]"
        var draws = 0
        override fun getUrl() = page
        override fun getContentHeight() = 100
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            setMeasuredDimension(View.MeasureSpec.getSize(widthMeasureSpec), View.MeasureSpec.getSize(heightMeasureSpec))
        }
        override fun postVisualStateCallback(requestId: Long, callback: VisualStateCallback) {
            Handler(Looper.getMainLooper()).post { callback.onComplete(requestId) }
        }
        override fun draw(canvas: Canvas) { draws++; canvas.drawColor(color) }
        override fun evaluateJavascript(script: String, resultCallback: ValueCallback<String>?) {
            if (script == BrowserCssViewport.PROBE) resultCallback?.onReceiveValue(viewportMetrics)
        }
    }

    private fun show(controller: AgentBrowserController, view: PageView, name: String): AgentBrowserController.Binding {
        controller.bindOpenRequest {}
        controller.configure(view)
        val binding = controller.attach(view)
        controller.setKeepActive(true)
        activities += mountBrowserTestSurface(view)
        controller.viewport.value?.let { profile ->
            val density = view.resources.displayMetrics.density
            val width = profile.pixels(profile.width, density)
            val height = profile.pixels(profile.height, density)
            view.layoutParams = view.layoutParams.apply { this.width = width; this.height = height }
            view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, width, height)
            view.right = width
            view.bottom = height
        }
        root.resolve(name).writeText("<html><body>$name</body></html>")
        view.page = controller.htmlPreviewUrl(name)
        view.webViewClient.onPageStarted(view, view.page, null)
        view.webViewClient.onPageFinished(view, view.page)
        return binding
    }

    @Before fun setup() {
        ApplicationWorkAdmission.initialize(app); ApplicationWorkAdmission.reopenFromUser()
        agentBinding = show(agentTab, agentPage, "agent.html")
        show(userTab, userPage, "user.html")
        base = ExternalIdeToolRegistry.bind("acp-screenshot-test", root, service.externalIdeTools())
        connection = ExternalIdeToolRegistry.forAcp(base, session)
        session.begin("external-01", WorkspaceAgentMode.EDIT)
    }

    @After fun tearDown() {
        session.close(); ExternalIdeToolRegistry.unbind(base); scope.cancel(); service.shutdown()
        agentPage.destroy(); userPage.destroy(); activities.forEach { it.pause().stop().destroy() }
        PathSecurity.deleteTreeNoFollow(ChatMediaStoragePaths.directory(root)); PathSecurity.deleteTreeNoFollow(root)
    }

    /** Calls droide_browser and approves each review it raises, returning the MCP result and the review kinds. */
    private fun call(vararg fields: Pair<String, String>): Pair<JsonObject, List<String>> {
        val pending = scope.async {
            Json.parseToJsonElement(ExternalIdeProtocol.rpc(connection.workspaceId, connection.token, buildJsonObject {
                put("jsonrpc", "2.0"); put("id", 1); put("method", "tools/call")
                put("params", buildJsonObject {
                    put("name", AcpBrowserTool.NAME)
                    put("arguments", buildJsonObject { fields.forEach { (key, value) -> put(key, value) } })
                })
            }.toString())).jsonObject.getValue("result").jsonObject
        }
        val kinds = mutableListOf<String>()
        val deadline = System.nanoTime() + 20_000_000_000L
        while (!pending.isCompleted && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            service.approvals.pending.value?.let { request ->
                kinds += request.kind
                service.approvals.resolve(request.id, ApprovalResolution.ALLOW_ONCE)
            }
            Thread.sleep(2)
        }
        assertTrue("droide_browser did not finish; reviews=$kinds", pending.isCompleted)
        return runBlocking { pending.await() } to kinds
    }

    private fun assertImageOf(result: JsonObject, kinds: List<String>, color: Int) {
        assertEquals(result.toString().take(600), JsonPrimitive(false), result["isError"])
        assertTrue("Each screenshot keeps its output review: $kinds", "browser_unverified_output" in kinds)
        val content = result.getValue("content").jsonArray.map { it.jsonObject }
        val text = content.first().getValue("text").jsonPrimitive.content
        assertTrue(text, text.contains("browser_screenshot") && text.contains("\"attached\":true"))
        assertFalse(text.contains(".droide/chat-media"))
        val image = content.single { it["type"] == JsonPrimitive("image") }
        assertEquals("image/jpeg", image.getValue("mimeType").jsonPrimitive.content)
        val bytes = Base64.getDecoder().decode(image.getValue("data").jsonPrimitive.content)
        val bitmap = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
        val pixel = bitmap.getPixel(bitmap.width / 2, bitmap.height / 2)
        for ((actual, expected) in listOf(Color.red(pixel) to Color.red(color), Color.green(pixel) to Color.green(color),
                Color.blue(pixel) to Color.blue(color))) assertEquals(expected.toDouble(), actual.toDouble(), 24.0)
    }

    @Test fun agentAndSharedUserTabsReturnTheirOwnScreenshots() {
        assertTrue(runBlocking { ExternalIdeProtocol.rpc(connection.workspaceId, connection.token,
            """{"jsonrpc":"2.0","id":2,"method":"tools/list","params":{}}""") }.contains("\"screenshot\""))
        val (agent, agentReviews) = call("operation" to "screenshot")
        assertImageOf(agent, agentReviews, Color.MAGENTA)
        assertTrue(agentPage.draws > 0)
        assertEquals(0, userPage.draws)

        val (privateTab, _) = call("operation" to "screenshot", "tab" to "user")
        assertTrue("The user tab stays private until shared", privateTab.toString().contains("private"))
        assertEquals(0, userPage.draws)
        val (shared, shareReviews) = call("operation" to "request_user_tab")
        assertEquals(listOf("browser_user_tab"), shareReviews)
        assertEquals(JsonPrimitive(false), shared["isError"])
        val (user, userReviews) = call("operation" to "screenshot", "tab" to "user")
        assertImageOf(user, userReviews, Color.CYAN)
        assertTrue(userPage.draws > 0)
    }

    @Test fun screenshotFromChatUsesTheVisibleViewportEvenWhenPageMetricsDiffer() {
        agentPage.viewportMetrics = "[1280,800,1024,640,1]"
        agentPage.visibility = View.INVISIBLE
        agentTab.setSurfacePresented(agentBinding, agentPage, false)
        var reveals = 0
        agentTab.bindOpenRequest {
            reveals++
            Handler(Looper.getMainLooper()).post {
                agentPage.visibility = View.VISIBLE
                agentTab.setSurfacePresented(agentBinding, agentPage, true)
            }
        }

        val (result, reviews) = call("operation" to "screenshot")

        assertEquals(1, reveals)
        assertImageOf(result, reviews, Color.MAGENTA)
        assertEquals(0, userPage.draws)
    }

    @Test fun screenshotWaitsForTheWholeBrowserSurfaceBeforeDrawing() {
        agentTab.setSurfacePresented(agentBinding, agentPage, presented = true, captureReady = false)
        val drawsBefore = agentPage.draws
        var reveals = 0
        agentTab.bindOpenRequest { reveals++ }

        val (result, reviews) = call("operation" to "screenshot")

        assertEquals(1, reveals)
        assertTrue("browser_unverified_output" in reviews)
        assertEquals(JsonPrimitive(true), result["isError"])
        val content = result.getValue("content").jsonArray
        assertEquals(1, content.size)
        val error = content.single().jsonObject.getValue("text").jsonPrimitive.content
        assertTrue(error, error.contains("did not become fully visible"))
        assertEquals(drawsBefore, agentPage.draws)
    }
}
