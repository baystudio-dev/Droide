package com.baystudio.droide.ui

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.provider.OpenableColumns
import android.view.MotionEvent
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import com.baystudio.droide.core.*
import java.nio.file.Files
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/** Real tool, approval, controller and provider paths; the page and its file picker are controlled. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class BrowserUploadWorkflowTest {
    private val app = RuntimeEnvironment.getApplication()
    private val root = Files.createTempDirectory("browser-upload-workflow-").toFile()
    private val controller = AgentBrowserController(root)
    private val caller = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val contexts = mutableListOf<AgentTools.Ctx>()
    private var activity: ActivityController<Activity>? = null
    private lateinit var view: UploadPage

    private class Params(private val mode: Int, private val accept: Array<String>) : WebChromeClient.FileChooserParams() {
        override fun getMode() = mode
        override fun getAcceptTypes() = accept
        override fun isCaptureEnabled() = false
        override fun getTitle(): CharSequence? = null
        override fun getFilenameHint(): String? = null
        override fun createIntent() = Intent(Intent.ACTION_GET_CONTENT)
    }

    private class UploadPage(context: Context) : WebView(context) {
        var page = "http://localhost:3000/upload"
        var opensPicker = true
        var pickerMode = WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE
        var clicks = 0
        val received = mutableListOf<List<Uri>?>()
        override fun getUrl() = page
        override fun getTitle() = "Upload fixture"
        override fun evaluateJavascript(script: String, resultCallback: ValueCallback<String>?) {
            resultCallback ?: return
            val answer = when {
                script.contains("\"operation\":\"click\"") -> """{"ok":true,"prepared":true,"target":"select-files","point":{"x":0.5,"y":0.5}}"""
                script.contains("const r=D.resolve(") -> """{"ok":true}"""
                else -> buildJsonObject { put("ok", true); put("url", page); put("text", "Upload videos") }.toString()
            }
            resultCallback.onReceiveValue(JsonPrimitive(answer).toString())
        }
        override fun requestFocus(direction: Int, previouslyFocusedRect: android.graphics.Rect?) = true
        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_UP) {
                clicks++
                if (opensPicker) webChromeClient!!.onShowFileChooser(this, { received += it?.toList() },
                    Params(pickerMode, arrayOf("video/*")))
            }
            return true
        }
    }

    @Before fun attach() {
        ApplicationWorkAdmission.initialize(app)
        ApplicationWorkAdmission.reopenFromUser()
        Robolectric.setupContentProvider(BrowserUploadContentProvider::class.java, BrowserUploadGrants.authority(app))
        root.resolve("videos").mkdirs()
        root.resolve("videos/clip.mp4").writeBytes(ByteArray(4_096) { it.toByte() })
        root.resolve("videos/second.mp4").writeBytes(ByteArray(100) { 1 })
        root.resolve(".env").writeText("TOKEN=private")
        controller.bindOpenRequest {}
        view = UploadPage(app)
        controller.configure(view); controller.attach(view)
        activity = mountBrowserTestSurface(view)
        view.webViewClient.onPageStarted(view, view.page, null)
        view.webViewClient.onPageFinished(view, view.page)
    }

    @After fun cleanup() {
        caller.cancel(); contexts.forEach { it.webResearch.close() }; view.destroy()
        activity?.pause()?.stop()?.destroy(); PathSecurity.deleteTreeNoFollow(root)
    }

    private fun context(mode: AgentMode = AgentMode.BUILD) = agentWorkflowContext(root, mode = mode,
        browserController = controller, provenance = AgentRequestProvenance.primary("upload-session")).also { contexts += it }

    private fun pumpUntil(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 6_000_000_000L
        while (!condition() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (!condition()) Thread.sleep(2)
        }
        assertTrue("Upload fixture did not reach the expected state", condition())
    }

    private fun upload(c: AgentTools.Ctx, vararg files: String, target: String = "select-files") = caller.async {
        AgentTools.execute("browser", buildJsonObject {
            put("operation", "upload"); put("target", target); put("wait_ms", 60); put("timeout_ms", 500)
            put("files", JsonArray(files.map(::JsonPrimitive)))
        }, c)
    }

    private fun finish(result: Deferred<String>): String {
        pumpUntil { result.isCompleted }
        return runBlocking { result.await() }
    }

    private fun review(c: AgentTools.Ctx): ApprovalRequest {
        pumpUntil { c.approvals.pending.value != null }
        return requireNotNull(c.approvals.pending.value)
    }

    @Test fun approvedFilesReachThePagePickerThroughPrivateGrants() {
        val c = context()
        val result = upload(c, "videos/clip.mp4", "videos/second.mp4")
        val request = review(c)
        assertEquals("browser_upload", request.kind)
        assertEquals("Upload 2 files to http://localhost:3000?", request.summary)
        assertTrue(request.detail.contains("clip.mp4 · 4.0 KB · videos/clip.mp4"))
        assertTrue(request.detail.contains("second.mp4 · 100 B · videos/second.mp4"))
        assertEquals("upload", request.browserContext!!.operation)
        assertEquals("select-files", request.browserContext!!.target)
        assertFalse("Every upload asks again", request.canAllowForSession)
        assertEquals("Nothing is clicked before approval", 0, view.clicks)
        assertTrue(c.approvals.resolve(request.id, ApprovalResolution.ALLOW_ONCE))
        val output = Json.parseToJsonElement(finish(result)).jsonObject
        assertEquals(output.toString(), JsonPrimitive(true), output["success"])
        val interaction = output.getValue("interaction").jsonObject
        assertEquals(JsonPrimitive(true), interaction["uploaded"])
        assertEquals(listOf("clip.mp4", "second.mp4"), interaction.getValue("files").jsonArray.map { it.jsonPrimitive.content })
        assertEquals(listOf("video/*"), interaction.getValue("accept").jsonArray.map { it.jsonPrimitive.content })
        assertFalse("Workspace paths never reach the page", output.toString().contains(root.absolutePath))
        assertEquals(1, view.clicks)
        val delivered = requireNotNull(view.received.single())
        assertEquals(2, delivered.size)
        assertTrue(delivered.all { it.authority == BrowserUploadGrants.authority(app) })
        assertFalse(delivered.toString().contains("videos/"))
        app.contentResolver.query(delivered.first(), null, null, null, null)!!.use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("clip.mp4", cursor.getString(cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)))
            assertEquals(4_096L, cursor.getLong(cursor.getColumnIndexOrThrow(OpenableColumns.SIZE)))
        }
        assertNull("An Agent upload never opens the person's picker", controller.fileChooser.pending.value)
    }

    @Test fun deniedPlanSecretAndSingleFileUploadsSendNothing() {
        val denied = context()
        val result = upload(denied, "videos/clip.mp4")
        assertTrue(denied.approvals.resolve(review(denied).id, ApprovalResolution.DENY))
        assertTrue(finish(result).startsWith("DENIED"))
        assertEquals(0, view.clicks)

        val plan = finish(upload(context(AgentMode.PLAN), "videos/clip.mp4"))
        assertTrue(plan, plan.contains("BUILD"))
        val secret = context()
        val refused = finish(upload(secret, ".env"))
        assertTrue(refused, refused.startsWith("ERROR"))
        assertNull("A refused path never reaches review", secret.approvals.pending.value)
        assertEquals(0, view.clicks)

        view.pickerMode = WebChromeClient.FileChooserParams.MODE_OPEN
        val single = context()
        val two = upload(single, "videos/clip.mp4", "videos/second.mp4")
        assertTrue(single.approvals.resolve(review(single).id, ApprovalResolution.ALLOW_ONCE))
        val outcome = Json.parseToJsonElement(finish(two)).jsonObject.getValue("interaction").jsonObject
        assertEquals(JsonPrimitive("input_accepts_one_file"), outcome["code"])
        assertEquals(JsonPrimitive(false), outcome["uploaded"])
        assertEquals(listOf<List<Uri>?>(null), view.received)
    }

    @Test fun clickThatOpensNoPickerReportsItAndOrdinaryClicksNeverOpenOne() {
        view.opensPicker = false
        val quiet = context()
        val result = upload(quiet, "videos/clip.mp4")
        assertTrue(quiet.approvals.resolve(review(quiet).id, ApprovalResolution.ALLOW_ONCE))
        val missing = Json.parseToJsonElement(finish(result)).jsonObject.getValue("interaction").jsonObject
        assertEquals(JsonPrimitive("file_picker_not_opened"), missing["code"])
        assertTrue(view.received.isEmpty())

        view.opensPicker = true
        val click = Json.parseToJsonElement(finish(caller.async {
            AgentTools.execute("browser", buildJsonObject { put("operation", "click"); put("target", "select-files"); put("wait_ms", 60) }, context())
        })).jsonObject
        val picker = click.getValue("interaction").jsonObject.getValue("file_picker").jsonObject
        assertEquals(JsonPrimitive(true), picker["cancelled"])
        assertEquals(listOf<List<Uri>?>(null), view.received)
        assertNull(controller.fileChooser.pending.value)

        // The person's own tap opens Android's picker for this pane.
        view.webChromeClient!!.onShowFileChooser(view, { view.received += it?.toList() },
            Params(WebChromeClient.FileChooserParams.MODE_OPEN, arrayOf("image/*")))
        val request = requireNotNull(controller.fileChooser.pending.value)
        val chosen = Uri.parse("content://com.android.providers.media.documents/document/image%3A3")
        assertTrue(controller.fileChooser.complete(request, listOf(chosen)))
        assertEquals(listOf(chosen), view.received.last())
    }
}
