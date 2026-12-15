package com.baystudio.droide.core

import android.app.Activity
import android.app.Application
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.webkit.ValueCallback
import android.webkit.WebChromeClient.FileChooserParams
import android.webkit.WebView
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class BrowserFileChooserTest {
    private val app = RuntimeEnvironment.getApplication()
    private val view = WebView(app)
    private val other = WebView(app)

    private class Callback : ValueCallback<Array<Uri>> {
        val answers = mutableListOf<List<Uri>?>()
        override fun onReceiveValue(value: Array<Uri>?) { answers += value?.toList() }
    }

    @After fun tearDown() { view.destroy(); other.destroy() }

    @Test fun acceptTypesBecomeSystemPickerFilters() {
        assertEquals(listOf("video/*", ".mp4", "image/png"),
            BrowserFileChooser.normalizeAcceptTypes(arrayOf(" Video/* ,.MP4", "image/png", "not a type", "", "image/png")))
        val known = mapOf("mp4" to "video/mp4", "png" to "image/png")
        assertEquals(listOf("video/*", "video/mp4"), BrowserFileChooser.pickerMimeTypes(listOf("video/*", ".mp4"), known::get))
        // An unknown extension or a wildcard keeps every file selectable rather than hiding a valid one.
        assertEquals(emptyList<String>(), BrowserFileChooser.pickerMimeTypes(listOf("image/png", ".heic2"), known::get))
        assertEquals(emptyList<String>(), BrowserFileChooser.pickerMimeTypes(listOf("*/*", "image/png"), known::get))
    }

    @Test fun personPicksWithTheSystemPickerAndTheCallbackIsAnsweredOnce() {
        val chooser = BrowserFileChooser()
        val callback = Callback()
        assertTrue(chooser.show(view, callback, FileChooserParams.MODE_OPEN, arrayOf("image/png,image/jpeg"), userAllowed = true))
        val request = requireNotNull(chooser.pending.value)
        assertTrue("The page waits for the person", callback.answers.isEmpty())
        val intent = BrowserFileChooser.pickerIntent(request) { null }
        assertEquals(Intent.ACTION_GET_CONTENT, intent.action)
        assertTrue(intent.hasCategory(Intent.CATEGORY_OPENABLE))
        assertEquals("*/*", intent.type)
        assertArrayEquals(arrayOf("image/png", "image/jpeg"), intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES))
        assertFalse(intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, true))
        val first = Uri.parse("content://media/external/images/1")
        val second = Uri.parse("content://media/external/images/2")
        assertTrue(chooser.complete(request, listOf(first, second)))
        assertEquals("A single-file input receives one file", listOf(listOf(first)), callback.answers)
        assertNull(chooser.pending.value)
        assertFalse(chooser.complete(request, listOf(second)))
        assertEquals(1, callback.answers.size)

        val multiple = Callback()
        chooser.show(view, multiple, FileChooserParams.MODE_OPEN_MULTIPLE, arrayOf("video/*"), userAllowed = true)
        val many = requireNotNull(chooser.pending.value)
        val manyIntent = BrowserFileChooser.pickerIntent(many) { null }
        assertEquals("video/*", manyIntent.type)
        assertTrue(manyIntent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false))
        chooser.complete(many, listOf(first, second, first))
        assertEquals(listOf(first, second), multiple.answers.single())
        val cancelled = Callback()
        chooser.show(view, cancelled, FileChooserParams.MODE_OPEN, null, userAllowed = true)
        chooser.complete(requireNotNull(chooser.pending.value), null)
        assertEquals(listOf<List<Uri>?>(null), cancelled.answers)
    }

    @Test fun pickerResultsAcceptOnlySharedContent() {
        val shared = Uri.parse("content://com.android.providers.media.documents/document/video%3A7")
        val data = Intent().apply {
            clipData = ClipData.newRawUri("", shared).apply {
                addItem(ClipData.Item(Uri.parse("file:///data/data/com.baystudio.droide/files/secret.txt")))
            }
        }
        assertEquals(listOf(shared), BrowserFileChooser.selectedUris(Activity.RESULT_OK, data))
        assertNull(BrowserFileChooser.selectedUris(Activity.RESULT_CANCELED, data))
        assertNull(BrowserFileChooser.selectedUris(Activity.RESULT_OK, null))
        assertNull(BrowserFileChooser.selectedUris(Activity.RESULT_OK, Intent().setData(Uri.parse("file:///sdcard/Download/a.png"))))
        assertEquals(listOf(shared), BrowserFileChooser.selectedUris(Activity.RESULT_OK, Intent().setData(shared)))
    }

    @Test fun hiddenPanesFoldersAndClosedPanesNeverLeaveThePageWaiting() {
        val chooser = BrowserFileChooser()
        val hidden = Callback()
        chooser.show(view, hidden, FileChooserParams.MODE_OPEN, null, userAllowed = false)
        assertEquals(listOf<List<Uri>?>(null), hidden.answers)
        assertNull(chooser.pending.value)
        val folder = Callback()
        chooser.show(view, folder, 2, null, userAllowed = true)
        assertEquals(listOf<List<Uri>?>(null), folder.answers)
        assertNull(chooser.pending.value)

        val open = Callback()
        chooser.show(view, open, FileChooserParams.MODE_OPEN, null, userAllowed = true)
        chooser.cancel(other)
        assertNotNull("Another pane cannot cancel this picker", chooser.pending.value)
        chooser.cancel(view)
        assertNull(chooser.pending.value)
        assertEquals(listOf<List<Uri>?>(null), open.answers)
    }

    @Test fun agentInputCancelsPickersAndOnlyAnArmedUploadAnswersWithItsFiles() = runBlocking {
        val chooser = BrowserFileChooser()
        val window = chooser.openWindow(view)
        val stray = Callback()
        chooser.show(view, stray, FileChooserParams.MODE_OPEN_MULTIPLE, null, userAllowed = true)
        assertTrue(window.cancelledChooser)
        assertEquals(listOf<List<Uri>?>(null), stray.answers)
        assertNull("Agent input never opens the person's picker", chooser.pending.value)

        val files = listOf(Uri.parse("content://fixture/v1/a"), Uri.parse("content://fixture/v1/b"))
        val single = chooser.arm(view, files)
        val one = Callback()
        chooser.show(view, one, FileChooserParams.MODE_OPEN, arrayOf("video/*"), userAllowed = true)
        assertEquals(listOf<List<Uri>?>(null), one.answers)
        assertEquals(BrowserFileChooser.Outcome("input_accepts_one_file", false, listOf("video/*"), 0), single.outcome.await())

        val foreign = chooser.arm(other, files)
        val unrelated = Callback()
        chooser.show(view, unrelated, FileChooserParams.MODE_OPEN_MULTIPLE, null, userAllowed = true)
        assertEquals("Files armed for another renderer are never delivered here", listOf<List<Uri>?>(null), unrelated.answers)
        chooser.disarm(foreign)

        val armed = chooser.arm(view, files)
        val many = Callback()
        chooser.show(view, many, FileChooserParams.MODE_OPEN_MULTIPLE, arrayOf("video/*"), userAllowed = true)
        assertEquals(listOf(files), many.answers)
        assertEquals(BrowserFileChooser.Outcome(null, true, listOf("video/*"), 2), armed.outcome.await())
        val again = Callback()
        chooser.show(view, again, FileChooserParams.MODE_OPEN_MULTIPLE, null, userAllowed = true)
        assertEquals("One approval answers one picker", listOf<List<Uri>?>(null), again.answers)

        chooser.closeWindow(window)
        val person = Callback()
        chooser.show(view, person, FileChooserParams.MODE_OPEN, null, userAllowed = true)
        assertNotNull(chooser.pending.value)
        assertTrue(person.answers.isEmpty())
    }
}
