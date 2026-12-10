package com.baystudio.droide.ui

import android.app.Activity
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import com.baystudio.droide.ExternalDocumentActivity
import com.baystudio.droide.ExternalDocumentModel
import com.baystudio.droide.core.*
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

class ExternalDocumentTestApp : Application() {
    override fun checkUriPermission(uri: Uri, pid: Int, uid: Int, modeFlags: Int): Int =
        if (uri.authority == "droide.openwith.test") PackageManager.PERMISSION_GRANTED
        else super.checkUriPermission(uri, pid, uid, modeFlags)
}
private class Gate {
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)
}
private class TimedDocumentProvider(val base: OpenWithFileProvider) : ContentProvider() {
    val next = AtomicReference<Gate?>()
    override fun onCreate() = true
    override fun getType(uri: Uri) = base.getType(uri)
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, order: String?): Cursor {
        next.getAndSet(null)?.let { it.entered.countDown(); check(it.release.await(15, TimeUnit.SECONDS)) }
        return base.query(uri, projection, selection, args, order)
    }
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor = base.openFile(uri, mode)
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?): Int = error("Unused")
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?): Int = error("Unused")
    override fun insert(uri: Uri, values: ContentValues?): Uri? = error("Unused")
}

@RunWith(EditorFilePublicationTestRunner::class)
@Config(sdk = [35], application = ExternalDocumentTestApp::class)
class ExternalDocumentContinuityTest {
    @get:Rule val compose = createEmptyComposeRule()
    @get:Rule val temp = TemporaryFolder()
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private lateinit var base: OpenWithFileProvider
    private lateinit var provider: TimedDocumentProvider
    private val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

    @Before fun attach() {
        base = OpenWithFileProvider(temp.newFolder())
        val info = ProviderInfo().apply { authority = base.source.authority; exported = true; grantUriPermissions = true }
        base.attachInfo(app, info)
        provider = TimedDocumentProvider(base)
        provider.attachInfo(app, info)
        ShadowContentResolver.registerProviderInternal(info.authority, provider)
        base.original.writeText("disk v1\n")
    }
    private fun incoming() = Intent(Intent.ACTION_VIEW).setDataAndType(base.source, "text/markdown").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    private fun screen() = Robolectric.buildActivity(ExternalDocumentActivity::class.java, incoming())
    private var lastActivity: ExternalDocumentActivity? = null
    private fun model(a: ExternalDocumentActivity): ExternalDocumentModel {
        lastActivity = a
        return ViewModelProvider(a)[ExternalDocumentModel::class.java]
    }
    private fun editor(v: View): DroideCodeEditor? {
        if (v is DroideCodeEditor) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) editor(v.getChildAt(i))?.let { return it }
        return null
    }
    private fun until(condition: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(12)
        while(!condition() && System.nanoTime() < end) {
            compose.mainClock.advanceTimeByFrame()
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16))
            Thread.sleep(5)
        }
        if (!condition()) {
            val a = lastActivity ?: error("Document UI did not reach its expected state")
            val m = model(a)
            error("Document UI stalled. name=" + m.opened?.name + " message=" + m.message + " loading=" + m.loading +
                " dirty=" + m.dirty + " editor=" + editor(a.window.decorView)?.text?.toString()?.take(40) +
                " body=" + m.text.take(40) + " picker=" + m.pickerReady + "/" + m.pickerOpen +
                " id=" + m.sessionId + " cache=" + a.cacheDir + "/" + app.cacheDir + " state=" + a.lifecycle.currentState)
        }
    }
    private fun openPicker(a: ExternalDocumentActivity): Int {
        val m = model(a)
        if (!m.editing) m.editCopy()
        editor(a.window.decorView)?.let(m::capture)
        m.prepareCopy(m.text)
        until { model(a).pickerOpen }
        val request = shadowOf(a).nextStartedActivityForResult
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, request.intent.action)
        return request.requestCode
    }

    @Test fun reopeningTheSameUriRefreshesTheCleanNativeEditorAndRetriesAnInterruptedRead() {
        base.size = 100
        val controller = screen().setup()
        val a = controller.get()
        try {
            until { model(a).message?.contains("interrupted") == true }
            assertNull(model(a).opened)
            base.size = null
            controller.newIntent(incoming())
            until { editor(a.window.decorView)?.text?.toString() == "disk v1\n" }
            val firstEditor = editor(a.window.decorView)
            controller.newIntent(incoming())
            until { !model(a).loading }
            assertSame(firstEditor, editor(a.window.decorView))
            base.original.writeText("disk v2\n")
            controller.newIntent(incoming())
            until { !model(a).loading && model(a).text == "disk v2\n" }
            androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
            compose.waitForIdle()
            val current = org.robolectric.util.ReflectionHelpers.getField<DroideCodeEditor>(a, "editor")
            assertEquals("Published editor revision " + model(a).editorVersion, "disk v2\n", current.text.toString())
            assertEquals("disk v2\n", editor(a.window.decorView)!!.text.toString())
            assertFalse(model(a).dirty)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun pickerResultArrivingBeforeTheRestoredSourceLoadsExportsExactlyTheChosenRevision() {
        val first = screen().setup()
        until { editor(first.get().window.decorView) != null }
        val request = openPicker(first.get())
        val state = Bundle()
        first.pause().saveInstanceState(state).stop()
        base.original.writeText("changed while the picker was open")
        base.destination.writeText("")
        val gate = Gate()
        provider.next.set(gate)
        val next = screen().setup(state)
        val b = next.get()
        try {
            until { gate.entered.count == 0L }
            assertNull(model(b).opened)
            val reply = Intent().setData(base.copy).addFlags(flags)
            assertTrue(b.activityResultRegistry.dispatchResult(request, Activity.RESULT_OK, reply))
            assertEquals(base.copy, model(b).pendingCopy)
            gate.release.countDown()
            until { model(b).message == "Copy saved" }
            assertEquals("disk v1\n", base.destination.readText())
            assertEquals("changed while the picker was open", editor(b.window.decorView)!!.text.toString())
            assertEquals(1, base.modes.count { it == "wt" })
        } finally {
            gate.release.countDown()
            next.pause().stop().destroy()
            first.destroy()
        }
    }

    @Test fun cancellingOrSelectingTheOriginalKeepsEditsAndASubsequentVerifiedCopyCompletes() {
        val screen = screen().setup()
        val a = screen.get()
        try {
            until { editor(a.window.decorView) != null }
            compose.onNodeWithText("Edit a copy").performClick()
            compose.runOnIdle { editor(a.window.decorView)!!.text.insert(0, 0, "my ") }
            val cancelled = openPicker(a)
            assertTrue(a.activityResultRegistry.dispatchResult(cancelled, Activity.RESULT_CANCELED, null))
            assertTrue(model(a).dirty)
            val retry = openPicker(a)
            assertTrue(a.activityResultRegistry.dispatchResult(retry, Activity.RESULT_OK, Intent().setData(base.source)))
            until { model(a).message?.contains("Copy could not be saved") == true }
            assertTrue(model(a).dirty)
            assertEquals("disk v1\n", base.original.readText())
            val good = openPicker(a)
            assertTrue(a.activityResultRegistry.dispatchResult(good, Activity.RESULT_OK, Intent().setData(base.copy)))
            until { model(a).message == "Copy saved" }
            assertEquals("my disk v1\n", base.destination.readText())
            assertFalse(model(a).dirty)
        } finally { screen.pause().stop().destroy() }
    }

    @Test fun editsMadeWhileACleanRefreshIsReadingWinAndExternalWritesAreNotOverwritten() {
        val intent = incoming().addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        val screen = Robolectric.buildActivity(ExternalDocumentActivity::class.java, intent).setup()
        val a = screen.get()
        val gate = Gate()
        try {
            until { editor(a.window.decorView)?.isEditable == true }
            base.original.writeText("external\n")
            provider.next.set(gate)
            screen.newIntent(intent)
            until { gate.entered.count == 0L }
            compose.runOnIdle { editor(a.window.decorView)!!.text.insert(0, 0, "mine ") }
            gate.release.countDown()
            until { !model(a).loading }
            assertEquals("mine disk v1\n", editor(a.window.decorView)!!.text.toString())
            screen.newIntent(intent)
            until { model(a).message?.startsWith("Unsaved changes kept") == true }
            val m = model(a)
            m.capture(editor(a.window.decorView)!!)
            m.saveOriginal(m.text)
            until { model(a).message?.contains("changed outside Droide") == true }
            assertTrue(model(a).dirty)
            assertEquals("external\n", base.original.readText())
        } finally {
            gate.release.countDown()
            screen.pause().stop().destroy()
        }
    }

    @Test fun laterEditsStayDirtyWhenThePickerCompletesAnOlderReadOnlyCopy() {
        val controller = screen().setup()
        val a = controller.get()
        try {
            until { editor(a.window.decorView) != null }
            compose.onNodeWithText("Edit a copy").performClick()
            val view = editor(a.window.decorView)!!
            compose.runOnUiThread { view.text.insert(0, 0, "first ") }
            val request = openPicker(a)
            compose.runOnUiThread { view.text.insert(0, 0, "second ") }
            assertTrue(a.activityResultRegistry.dispatchResult(request, Activity.RESULT_OK, Intent().setData(base.copy)))
            until { model(a).message == "Copy saved" }
            assertEquals("first disk v1\n", base.destination.readText())
            assertEquals("second first disk v1\n", view.text.toString())
            assertTrue(model(a).dirty)
            assertEquals("disk v1\n", base.original.readText())
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun anInactiveDraftSurvivesCacheEvictionAndCanBeFoundWithoutSavedTaskState() {
        val first = screen().setup()
        val a = first.get()
        until { editor(a.window.decorView) != null }
        compose.onNodeWithText("Edit a copy").performClick()
        compose.runOnIdle { editor(a.window.decorView)!!.text.insert(0, 0, "retained ") }
        val owner = model(a)
        val scratch = owner.opened!!.original.parentFile!!.parentFile!!
        val expected = "retained disk v1\n"
        first.pause().stop().destroy()
        until { !scratch.exists() }
        val draft = File(owner.getApplication<Application>().noBackupFilesDir, "external-document-drafts").walkTopDown()
            .first { it.name == owner.sessionId }.resolve("draft")
        assertEquals(expected, draft.readText())
        base.original.writeText("new provider contents")
        val next = screen().setup()
        try {
            until { editor(next.get().window.decorView)?.text?.toString() == expected }
            assertEquals(owner.sessionId, model(next.get()).sessionId)
            assertTrue(model(next.get()).dirty)
            assertEquals("new provider contents", base.original.readText())
        } finally { next.pause().stop().destroy() }
    }

    @Test fun oldVersionDraftIsMigratedFromCacheWithItsOriginalBaseline() {
        val oldTask = screen().setup()
        val a = oldTask.get()
        until { model(a).opened != null }
        val id = model(a).sessionId
        val storage = model(a).getApplication<Application>()
        val state = Bundle()
        oldTask.pause().saveInstanceState(state).stop().destroy()
        assertEquals(id, state.getString("session"))
        val old = File(storage.cacheDir, "external-documents/$id").apply { mkdirs() }
        old.resolve("original").writeText("old baseline")
        old.resolve("draft").writeText("old draft")
        val screen = screen().setup(state)
        try {
            until { model(screen.get()).opened != null }
            assertEquals("OS saved URI", base.source.toString(), state.getString("document"))
            assertEquals("Restored session", id, model(screen.get()).sessionId)
            assertTrue("A task restored from the older app must load its dirty draft", model(screen.get()).dirty)
            assertEquals("old draft", model(screen.get()).text)
            val session = File(storage.noBackupFilesDir, "external-document-drafts").walkTopDown().first { it.name == id }
            assertEquals("old baseline", session.resolve("original").readText())
            assertFalse(old.resolve("draft").exists())
        } finally { screen.pause().stop().destroy() }
    }

    @Test fun bigLogOpensInTheNativeReadOnlyViewerWithoutAnySaveOrEditAction() {
        base.displayName = "build.log"
        val bytes = "line from build\r\n".repeat(1024).toByteArray()
        base.original.outputStream().use { out -> repeat(1400) { out.write(bytes) } }
        val screen = screen().setup()
        try {
            until { editor(screen.get().window.decorView) != null }
            val view = editor(screen.get().window.decorView)!!
            assertFalse(view.isEditable)
            assertEquals(500, view.text.lineCount)
            assertEquals("line from build", view.text.getLineString(0))
            compose.onNodeWithText("read-only preview", substring = true).assertExists()
            compose.onNodeWithText("Save").assertDoesNotExist()
            compose.onNodeWithText("Save a copy…").assertDoesNotExist()
            compose.onNodeWithText("Edit a copy").assertDoesNotExist()
        } finally { screen.pause().stop().destroy() }
    }
}
