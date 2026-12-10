package com.baystudio.droide.ui

import android.content.Intent
import android.content.pm.ProviderInfo
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.baystudio.droide.core.ExternalDocument
import com.baystudio.droide.core.OpenWithFileProvider
import com.baystudio.droide.ExternalDocumentActivity
import com.baystudio.droide.ExternalDocumentModel
import com.baystudio.droide.DroideApplication
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowContentResolver
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = DroideApplication::class)
class ExternalDocumentActivityTest {
    @get:Rule val compose = createEmptyComposeRule()
    @get:Rule val temp = TemporaryFolder()
    private val app: DroideApplication get() = RuntimeEnvironment.getApplication() as DroideApplication
    private lateinit var provider: OpenWithFileProvider

    @Before fun provider() {
        provider = OpenWithFileProvider(temp.newFolder()).also {
            it.attachInfo(app, ProviderInfo().apply { authority = it.source.authority; exported = true; grantUriPermissions = true })
            ShadowContentResolver.registerProviderInternal(it.source.authority, it)
        }
        provider.original.writeText("# First document\n")
    }

    private fun incoming(uri: Uri = provider.source) = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/octet-stream")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    private fun editor(view: View): DroideCodeEditor? {
        if (view is DroideCodeEditor) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) editor(view.getChildAt(i))?.let { return it }
        return null
    }
    private fun waitFor(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12)
        while (!condition() && System.nanoTime() < deadline) {
            compose.mainClock.advanceTimeByFrame()
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(8)
        }
        assertTrue("Document UI did not reach its expected state", condition())
    }

    @Test fun fileManagerOpensANativeEditorWithoutStartingTheIdeAndKeepsDirtyTextOnRotation() {
        val screen = Robolectric.buildActivity(ExternalDocumentActivity::class.java, incoming()).setup()
        fun view() = editor(screen.get().window.decorView)
        try {
            waitFor { view() != null }
            compose.onNodeWithText("AGENTS.md").assertExists()
            assertFalse(view()!!.isEditable)
            assertEquals("# First document\n", view()!!.text.toString())
            assertNull(app.interfaceEpoch.value)
            assertFalse(app.isBrowserApplicationVisible)
            assertNull(shadowOf(app).nextStartedService)
            compose.onNodeWithText("Edit a copy").performClick()
            compose.runOnIdle { view()!!.text.insert(0, 0, "unsaved ") }
            screen.recreate()
            waitFor { view()?.text?.toString()?.startsWith("unsaved ") == true }
            screen.newIntent(incoming())
            waitFor { view()?.isEditable == true }
            assertTrue(view()!!.text.toString().startsWith("unsaved "))
            screen.newIntent(incoming(provider.copy))
            val next = shadowOf(app).nextStartedActivity
            assertEquals(provider.copy, next.data)
            assertTrue(next.flags and Intent.FLAG_ACTIVITY_NEW_DOCUMENT != 0)
            assertTrue(view()!!.text.toString().startsWith("unsaved "))
            assertEquals("# First document\n", provider.original.readText())
        } finally { screen.pause().stop().destroy() }
    }

    @Test fun saveACopyOpensTheSystemPickerWithTheActualFilenameAndType() {
        val screen = Robolectric.buildActivity(ExternalDocumentActivity::class.java, incoming()).setup()
        try {
            waitFor { editor(screen.get().window.decorView) != null }
            compose.onNodeWithText("Edit a copy").performClick()
            compose.onNodeWithText("Save a copy…").performClick()
            waitFor { shadowOf(app).peekNextStartedActivity() != null }
            val picker = shadowOf(app).nextStartedActivity
            assertEquals(Intent.ACTION_CREATE_DOCUMENT, picker.action)
            assertEquals("text/markdown", picker.type)
            assertEquals("AGENTS.md", picker.getStringExtra(Intent.EXTRA_TITLE))
        } finally { screen.pause().stop().destroy() }
    }

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun backWithUnsavedEditsAsksBeforeClosing() {
        val screen = Robolectric.buildActivity(ExternalDocumentActivity::class.java, incoming()).setup()
        try {
            waitFor { editor(screen.get().window.decorView) != null }
            compose.onNodeWithText("Edit a copy").performClick()
            compose.runOnIdle { editor(screen.get().window.decorView)!!.text.insert(0, 0, "unsaved ") }
            compose.runOnIdle {
                assertTrue(screen.get().onBackPressedDispatcher.hasEnabledCallbacks())
                screen.get().onBackPressedDispatcher.onBackPressed()
            }
            // Robolectric needs a real layout pass for a Compose dialog in its separate Android window.
            val mainWindow = screen.get().window.decorView.rootView
            repeat(2) {
                compose.mainClock.advanceTimeByFrame()
                shadowOf(Looper.getMainLooper()).idle()
                compose.runOnUiThread {
                    val environment = ReflectionHelpers.getField<Any>(compose, "environment")
                    val registry = ReflectionHelpers.getField<Any>(environment, "composeRootRegistry")
                    val idler = ReflectionHelpers.getField<Any>(environment, "composeIdlingResource")
                    ReflectionHelpers.callInstanceMethod<Boolean>(idler, "isIdleNow")
                    val owners: Set<Any> = ReflectionHelpers.callInstanceMethod(registry, "getRegisteredComposeRoots")
                    for (owner in owners) {
                        val view = ReflectionHelpers.callInstanceMethod<View>(owner, "getView")
                        if (view.rootView !== mainWindow && view.isShown &&
                            ReflectionHelpers.callInstanceMethod<Boolean>(owner, "getHasPendingMeasureOrLayout")) {
                            ReflectionHelpers.callInstanceMethod<Void>(view, "measureAndLayoutForTest")
                        }
                    }
                }
            }
            compose.onNodeWithText("Discard unsaved changes?").assertExists()
            compose.onNodeWithText("Keep editing").performClick()
            assertFalse(screen.get().isFinishing)
            assertEquals("# First document\n", provider.original.readText())
        } finally { screen.pause().stop().destroy() }
    }

    @Test fun opensDocxTextEvenWhenNoDroideWorkspaceIsOpen() {
        provider.displayName = "Report.docx"
        java.util.zip.ZipOutputStream(provider.original.outputStream()).use { zip ->
            fun entry(path: String, xml: String) {
                zip.putNextEntry(java.util.zip.ZipEntry(path))
                zip.write(xml.toByteArray())
                zip.closeEntry()
            }
            entry("[Content_Types].xml", """<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/></Types>""")
            entry("_rels/.rels", """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/></Relationships>""")
            zip.putNextEntry(java.util.zip.ZipEntry("word/document.xml"))
            zip.write("""<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body><w:p><w:r><w:t>Reader test paragraph</w:t></w:r></w:p></w:body></w:document>""".toByteArray())
            zip.closeEntry()
        }
        val screen = Robolectric.buildActivity(ExternalDocumentActivity::class.java,
            incoming().setDataAndType(provider.source, ExternalDocument.DOCX)).setup()
        try {
            waitFor { runCatching { compose.onNodeWithText("Reader test paragraph", substring = true).assertExists() }.isSuccess }
            assertNull(editor(screen.get().window.decorView))
            assertNull(app.interfaceEpoch.value)
            compose.onNodeWithText("Edit a copy").assertDoesNotExist()
        } finally { screen.pause().stop().destroy() }
    }

    @Test fun newActivityModelRestoresThePrivateDraftAfterLosingItsInMemoryEditor() {
        val first = Robolectric.buildActivity(ExternalDocumentActivity::class.java, incoming()).setup()
        waitFor { editor(first.get().window.decorView) != null }
        compose.onNodeWithText("Edit a copy").performClick()
        compose.runOnIdle { editor(first.get().window.decorView)!!.text.insert(0, 0, "retained ") }
        val state = Bundle()
        first.pause().saveInstanceState(state).stop()
        val owner = androidx.lifecycle.ViewModelProvider(first.get())[ExternalDocumentModel::class.java]
        val root = File(owner.getApplication<android.app.Application>().noBackupFilesDir, "external-document-drafts")
        waitFor {
            root.walkTopDown().any { it.parentFile?.name == state.getString("session") && it.name == "draft" &&
                it.isFile && it.readText().startsWith("retained ") }
        }
        provider.original.writeText("changed in another app")
        // A newly created Activity and ViewModel, with only Android's saved instance state.
        val reopened = Robolectric.buildActivity(ExternalDocumentActivity::class.java, incoming()).setup(state)
        try {
            waitFor { editor(reopened.get().window.decorView)?.text?.toString()?.startsWith("retained ") == true }
            compose.onNodeWithText("Unsaved changes restored").assertExists()
            assertEquals("changed in another app", provider.original.readText())
        } finally {
            reopened.pause().stop().destroy()
            first.destroy()
        }
    }
}
