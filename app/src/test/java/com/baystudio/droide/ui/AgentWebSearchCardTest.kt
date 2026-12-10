package com.baystudio.droide.ui

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import coil.request.ImageRequest
import coil.request.SuccessResult
import coil.memory.MemoryCache
import com.baystudio.droide.core.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CompletableFuture

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w360dp-h800dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AgentWebSearchCardTest {
    @get:Rule val compose = createComposeRule()
    private val app get() = RuntimeEnvironment.getApplication()

    @Test fun sourcesArriveLiveAndOpenTheirExactArticle() {
        val article = "https://docs.example.test/article?q=A%2BB#section"
        var part by mutableStateOf(AgentStreamPart("tool:web", 1, AgentStreamPartKind.TOOL,
            AgentStreamPartState.RUNNING, toolName = "websearch", input = """{"query":"Android documentation"}""",
            webSearchSources = emptyList()))
        compose.setContent { DroideTheme { Column(Modifier.width(320.dp)) { AgentStreamPartItem(part, false) } } }
        compose.onNodeWithText("Searching the web").assertIsDisplayed()
        compose.onNodeWithText("Android documentation").assertIsDisplayed()
        compose.onNodeWithText("docs.example.test").assertDoesNotExist()
        compose.runOnIdle { part = part.copy(webSearchSources = listOf(article)) }
        compose.onNodeWithText("Searching the web · 1 site").assertIsDisplayed()
        compose.onNodeWithText("docs.example.test").performClick()
        val intent = shadowOf(app).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertTrue(intent.hasCategory(Intent.CATEGORY_BROWSABLE))
        assertEquals(article, intent.dataString)
        compose.runOnIdle { part = part.copy(state = AgentStreamPartState.COMPLETED) }
        compose.onNodeWithText("docs.example.test").assertIsDisplayed()
        compose.onNodeWithText("Web search · 1 site").performClick()
        compose.onNodeWithText("docs.example.test").assertDoesNotExist()
    }

    @Test fun sparseAcpResultsWithSeveralPagesPerSiteRemainSelectableInHistory() {
        val transcript = ExternalAgentTranscript()
        fun accept(raw: String) {
            transcript.accept(WorkspaceAgentEvent.Tool.fromAcp(Json.parseToJsonElement(raw).jsonObject))
        }
        accept("""{"sessionUpdate":"tool_call","toolCallId":"w","title":"websearch","kind":"other","status":"in_progress","rawInput":{"query":"Gradle"}}""")
        accept("""{"sessionUpdate":"tool_call_update","toolCallId":"w","rawOutput":{"sources":[{"url":"https://docs.example.test/guide"},{"url":"https://docs.example.test/reference?api=10#tasks"}]}}""")
        accept("""{"sessionUpdate":"tool_call_update","toolCallId":"w","status":"completed"}""")
        val part = transcript.liveParts.single()
        compose.setContent { DroideTheme {
            AgentTranscriptItem(AgentMessage("assistant", "", streamPart = part), false, app.cacheDir)
        } }
        compose.onNodeWithText("docs.example.test").assertDoesNotExist()
        compose.onNodeWithText("Web search · 1 site").performClick()
        compose.onNodeWithText("docs.example.test").performClick()
        compose.onNodeWithText("/guide").assertIsDisplayed()
        compose.onNodeWithText("/reference?api=10#tasks").performClick()
        assertEquals("https://docs.example.test/reference?api=10#tasks", shadowOf(app).nextStartedActivity.dataString)
        compose.onNodeWithText("docs.example.test").assertIsDisplayed()
    }

    @Test fun queryOnlySearchAndLargeResultSetsHaveUsableDisclosure() {
        val sources = (1..13).map { "https://s$it.example.test/article" }
        var part by mutableStateOf(AgentStreamPart("external:tool:search", 0, AgentStreamPartKind.TOOL,
            AgentStreamPartState.COMPLETED, input = """{"query":"Android"}""", webSearchSources = emptyList()))
        compose.setContent { DroideTheme { AgentStreamPartItem(part, false) } }
        compose.onNodeWithText("Web search").performClick()
        compose.onNodeWithText("No source links reported").assertIsDisplayed()
        compose.runOnIdle { part = part.copy(webSearchSources = sources) }
        compose.onNodeWithText("Web search · 13 sites").assertIsDisplayed()
        compose.onNodeWithText("s13.example.test").assertDoesNotExist()
        compose.onNodeWithText("Show all 13 sites").performClick()
        compose.onNodeWithText("s13.example.test").assertExists()
        compose.onNodeWithText("Show fewer sites").performClick()
        compose.onNodeWithText("s13.example.test").assertDoesNotExist()
    }

    @Test fun usesOnlySiteOriginForTheIconAndCanDecodeAnActualIcoContainer() {
        val page = "https://docs.example.test:8443/private/path?token=hidden#fragment".toHttpUrl()
        assertEquals("https://docs.example.test:8443/favicon.ico", AgentSiteIcons.address(page).toString())
        assertEquals("https://docs.example.test/favicon.ico", AgentSiteIcons.address("http://docs.example.test:8000/page".toHttpUrl()).toString())
        val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.GREEN) }
        val png = ByteArrayOutputStream().apply { bitmap.compress(Bitmap.CompressFormat.PNG, 100, this) }.toByteArray()
        val ico = ByteBuffer.allocate(22 + png.size).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(0); putShort(1); putShort(1)
            put(16); put(16); put(0); put(0); putShort(1); putShort(32)
            putInt(png.size); putInt(22); put(png)
        }.array()
        val request = ImageRequest.Builder(app).data(ico).size(48).build()
        val result = CompletableFuture.supplyAsync { runBlocking { AgentSiteIcons.loader(app).execute(request) } }
        compose.waitUntil(8_000) { shadowOf(Looper.getMainLooper()).idle(); result.isDone }
        assertTrue("System image loader did not decode a favicon", result.get() is SuccessResult)
    }

    @Test fun cachedSiteLogoIsPaintedInTheChip() {
        val page = "https://cached.example.test/article".toHttpUrl()
        val key = MemoryCache.Key("chat-icon:${AgentSiteIcons.address(page)}")
        val bitmap = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.MAGENTA) }
        val cache = requireNotNull(AgentSiteIcons.loader(app).memoryCache)
        cache[key] = MemoryCache.Value(bitmap)
        lateinit var view: View
        compose.setContent {
            view = LocalView.current
            AgentSiteIcon(page, Modifier.size(16.dp).testTag("site-icon"))
        }
        val center = compose.onNodeWithTag("site-icon").fetchSemanticsNode().boundsInRoot.center
        compose.waitUntil(4_000) {
            compose.runOnIdle {
                val image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                try {
                    view.draw(Canvas(image))
                    image.getPixel(center.x.toInt(), center.y.toInt()) == android.graphics.Color.MAGENTA
                } finally { image.recycle() }
            }
        }
    }

    @Test fun siteIconFetchKeepsRedirectsOnOriginAndBoundsChunkedBodies() {
        val origin = "https://icon.example.test"
        val client = OkHttpClient.Builder().addInterceptor(AgentSiteIcons::boundedResponse).addInterceptor { chain ->
            val request = chain.request()
            val response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("Test").body("icon".toResponseBody())
            when (request.url.encodedPath) {
                "/favicon.ico" -> response.code(301).header("Location", "/static/icon")
                "/external" -> response.code(302).header("Location", "https://elsewhere.example.test/")
                "/loop" -> response.code(302).header("Location", "/loop")
                "/big" -> response.body(Buffer().write(ByteArray(96 * 1024 + 1)).asResponseBody())
                "/cached" -> response.code(304)
            }
            response.build()
        }.build()
        fun get(path: String) = client.newCall(Request.Builder().url(origin + path).build()).execute()
        get("/favicon.ico").use { assertEquals("/static/icon", it.request.url.encodedPath); assertEquals("icon", it.body!!.string()) }
        get("/cached").use { assertEquals(304, it.code) }
        for (path in listOf("/external", "/loop", "/big")) assertThrows(IOException::class.java) { get(path).close() }
    }
}
