package com.baystudio.droide.ui

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import java.time.Duration
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import com.baystudio.droide.core.FileRepository
import com.baystudio.droide.core.ProjectManager
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w360dp-h640dp-port")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NewProjectChangesTest {
    private val motionScale = mutableStateOf(1f)
    @get:Rule val compose = createComposeRule(effectContext = object : MotionDurationScale {
        override val scaleFactor get() = motionScale.value
    })
    @get:Rule val temp = TemporaryFolder()
    private val editors = EditorWorkspaceState()
    private val bridge = ActiveEditorBridge()
    private val manager by lazy { ProjectManager(temp.newFolder("projects-owner")) }
    private val root by lazy { temp.newFolder("workspace") }
    private val files by lazy { FileRepository(root) }
    private val saves by lazy { EditorSaveCoordinator(editors, files, bridge) }
    private var recoveryFailure = false
    private val decisions by lazy {
        ProjectCreationEdits(editors, bridge, saves, { true }, { saves.saveAllBefore {
            check(!recoveryFailure) { "Recovery write failed" }
        }.continuationFailure() },
            {}, editors::forgetAtOrUnder)
    }
    private val created = mutableListOf<Pair<String,String>>()

    private fun dirty(path: String, content: String = "changed $path", new: Boolean = false): EditorDocument {
        val doc = editors.document(path)
        if (!new && !doc.loaded) root.resolve(path).writeText("saved $path")
        runBlocking { doc.ensureLoaded(files) }
        doc.capture(content)
        return doc
    }

    private var panelOpen by mutableStateOf(true)
    private var create: suspend (String, String) -> Pair<com.baystudio.droide.core.DroideProject, String?> = { name, template ->
        manager.createFromTemplate(name, template).also { created += name to template }
    }

    private fun mount(): StateRestorationTester {
        runBlocking { manager.init() }
        compose.mainClock.autoAdvance = false
        val restore = StateRestorationTester(compose)
        restore.setContent {
            DroideTheme {
                val panels = rememberSaveableStateHolder()
                if (panelOpen) panels.SaveableStateProvider("projects") {
                    ProjectDrawer(manager, onPickSaf = {}, onSwitch = {}, creationEdits = decisions,
                        onCreateProject = { name, template -> create(name, template) })
                }
            }
        }
        return restore
    }

    // Native dialogs have separate windows. Send the actual Compose semantics action in the owning window.
    private fun frame() {
        compose.mainClock.advanceTimeByFrame()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
    }

    private fun nodes(): List<SemanticsNode> {
        fun roots(v: View): List<ViewRootForTest> = when (v) {
            is ViewRootForTest -> listOf(v)
            is ViewGroup -> (0 until v.childCount).flatMap { roots(v.getChildAt(it)) }
            else -> emptyList()
        }
        fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
        return WindowInspector.getGlobalWindowViews().filter { it.isShown }.flatMap(::roots)
            .flatMap { flatten(it.semanticsOwner.rootSemanticsNode) }
    }

    private fun label(n: SemanticsNode): String = n.config.getOrNull(SemanticsProperties.Text).orEmpty()
        .joinToString(" ") { it.text }

    private fun awaitCondition(condition: () -> Boolean) {
        val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10)
        do {
            frame()
            if (compose.runOnUiThread(condition)) return
            Thread.sleep(5)
        } while (System.nanoTime() < deadline)
        error("Android UI did not reach expected state. Visible text: " + compose.runOnUiThread { nodes().map(::label).filter { it.isNotBlank() } })
    }

    private fun awaitText(text: String) = awaitCondition { nodes().any { label(it).contains(text) } }
    private fun awaitName(text: String) = awaitCondition {
        nodes().any { it.config.getOrNull(SemanticsProperties.EditableText)?.text == text }
    }
    private fun click(text: String) {
        awaitCondition { nodes().any { label(it) == text && it.config.contains(SemanticsActions.OnClick) && !it.config.contains(SemanticsProperties.Disabled) } }
        compose.runOnUiThread {
            val button = nodes().single { label(it) == text && it.config.contains(SemanticsActions.OnClick) }
            assertTrue(button.config[SemanticsActions.OnClick].action!!.invoke())
        }
        frame()
    }
    private fun name(text: String) {
        compose.runOnUiThread {
            val input = nodes().single { it.config.contains(SemanticsActions.SetText) }
            assertTrue(input.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(text)))
        }
        frame()
    }

    @Test fun savingTwoTabsContinuesToTheFormAndCreatesOneNamedProject() {
        dirty("a.kt"); dirty("b.kt")
        val restore = mount()
        click("New Project")
        awaitText("2 files")
        awaitText("a.kt")
        awaitText("b.kt")
        restore.emulateSavedInstanceStateRestore()
        awaitText("Save changes?")
        click("Save All")
        awaitText("Project name")
        assertEquals("changed a.kt", root.resolve("a.kt").readText())
        assertEquals("changed b.kt", root.resolve("b.kt").readText())
        assertTrue(decisions.review().isEmpty())
        name("New workspace")
        click("Create")
        awaitCondition { created.size == 1 }
        assertEquals(listOf("New workspace" to "empty"), created)
        assertTrue(manager.projects.value.any { it.name == "New workspace" })
    }

    @Test fun closingTheDecisionKeepsTheDraftAndDiscardContinuesWithDiskUntouched() {
        val a = dirty("a.kt")
        dirty("never-created.kt", new = true)
        mount()
        click("New Project")
        awaitText("Save changes?")
        compose.runOnUiThread {
            val cancel = nodes().single { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("Cancel") == true }
            assertTrue(cancel.config[SemanticsActions.OnClick].action!!.invoke())
        }
        awaitCondition { nodes().none { label(it) == "Save changes?" } }
        assertTrue(compose.runOnUiThread { nodes().none { label(it) == "Project name" } })
        assertTrue(a.dirty)
        click("New Project")
        click("Discard")
        awaitText("Project name")
        assertFalse(a.dirty)
        assertEquals("saved a.kt", root.resolve("a.kt").readText())
        assertNull(editors.peek("never-created.kt"))
        assertFalse(root.resolve("never-created.kt").exists())
        assertTrue(created.isEmpty())
    }

    @Test fun submittingAnAlreadyFilledFormRechecksLateEditsAndContinuesWithoutASecondCreate() {
        mount()
        click("New Project")
        awaitText("Project name")
        name("Keep this name")
        compose.runOnUiThread { dirty("late.txt") }
        click("Create")
        awaitText("1 file")
        assertTrue(created.isEmpty())
        click("Save All")
        awaitCondition { created.size == 1 }
        assertEquals(listOf("Keep this name" to "empty"), created)
        assertEquals("changed late.txt", root.resolve("late.txt").readText())
    }

    @Test fun saveConflictKeepsPromptAndUnwrittenEditsUntilAnExplicitDiscard() {
        val a = dirty("a.kt")
        dirty("b.kt")
        root.resolve("a.kt").writeText("terminal edit")
        mount()
        click("New Project")
        click("Save All")
        awaitText("Could not save a.kt")
        assertTrue(a.dirty)
        assertFalse(editors.document("b.kt").dirty)
        assertTrue(created.isEmpty())
        assertEquals("terminal edit", root.resolve("a.kt").readText())
        click("Discard")
        awaitText("Project name")
        assertEquals("terminal edit", root.resolve("a.kt").readText())
    }

    @Test fun staleDiscardRequiresASecondDecisionAndKeepsAllNewerEdits() {
        val a = dirty("a.kt")
        mount()
        click("New Project")
        awaitText("Save changes?")
        compose.runOnUiThread { a.capture("new keystroke"); dirty("b.kt") }
        click("Discard")
        awaitText("Review them again")
        assertEquals("new keystroke", a.content)
        assertTrue(editors.document("b.kt").dirty)
        assertTrue(created.isEmpty())
        click("Discard")
        awaitText("Project name")
        assertTrue(decisions.review().isEmpty())
    }

    @Test fun aCompactSummaryCanRevealEveryFileBeforeDiscarding() {
        for (name in listOf("a.kt", "b.kt", "c.kt", "d.kt")) dirty(name)
        mount()
        click("New Project")
        awaitText("Show all 4 files")
        click("Show all 4 files")
        awaitText("d.kt")
        click("Show less")
        awaitText("Show all 4 files")
        assertEquals(4, decisions.review().size)
    }

    @Test fun recoveryFailureAfterAllWritesCanRetryWithoutDiscardingOrRepeatingTheCreationRequest() {
        dirty("a.kt")
        recoveryFailure = true
        mount()
        click("New Project")
        click("Save All")
        awaitText("Retry")
        assertFalse(editors.document("a.kt").dirty)
        assertEquals("changed a.kt", root.resolve("a.kt").readText())
        recoveryFailure = false
        click("Retry")
        awaitText("Project name")
    }

    @Test fun aRunningCreationShowsProgressAndIsNotOfferedAgainAfterRestoration() {
        val finish = kotlinx.coroutines.CompletableDeferred<Unit>()
        var requests = 0
        create = { name, template -> requests++; finish.await(); manager.createFromTemplate(name, template) }
        dirty("late.txt")
        mount()
        click("New Project")
        click("Discard")
        awaitText("Project name")
        name("Only once")
        click("Create")
        awaitText("Creating")
        awaitName("Only once")
        // The endless progress animation never idles, so save and restore the panel state directly.
        compose.runOnUiThread { panelOpen = false }
        awaitCondition { nodes().none { label(it) == "New Project" } }
        compose.runOnUiThread { panelOpen = true }
        awaitText("New Project")
        repeat(5) { frame() }
        assertTrue(compose.runOnUiThread { nodes().none { label(it) == "Create" } })
        assertEquals(1, requests)
        finish.complete(Unit)
    }

    @Test fun aProjectThatExistsButDidNotOpenClosesTheFormAndExplainsWhy() {
        create = { name, template ->
            val project = manager.createFromTemplate(name, template).first
            throw com.baystudio.droide.core.ProjectNotOpenedException(project, IllegalStateException("Folder is busy"))
        }
        mount()
        click("New Project")
        awaitText("Project name")
        name("Kept")
        click("Create")
        awaitText("Kept was created but could not be opened")
        assertTrue(compose.runOnUiThread { nodes().none { label(it) == "Create" } })
        assertEquals(1, manager.projects.value.count { it.name == "Kept" })
    }

    @Test fun aRejectedCreationReturnsToTheFilledForm() {
        create = { _, _ -> error("Storage is full") }
        mount()
        click("New Project")
        awaitText("Project name")
        name("Try again")
        click("Create")
        awaitText("Storage is full")
        awaitName("Try again")
        create = { name, template -> manager.createFromTemplate(name, template).also { created += name to template } }
        click("Create")
        awaitCondition { created.size == 1 }
        assertEquals(listOf("Try again" to "empty"), created)
    }

    private fun checkTransition(animate: Boolean) {
        motionScale.value = if (animate) 1f else 0f
        val closing = mutableStateOf(false)
        var closed = 0
        compose.mainClock.autoAdvance = false
        compose.setContent {
            DroideTheme {
                NewProjectChangesPanel(listOf("main.kt"), false, closing.value, null, {}, {}, {}, { closed++ })
            }
        }
        frame()
        fun bounds() = compose.runOnUiThread { nodes().single { label(it) == "Save changes?" }.boundsInRoot }
        val early = bounds()
        repeat(55) { frame() }
        val resting = bounds()
        if (animate) assertTrue(early.top > resting.top) else assertEquals(early, resting)
        compose.runOnUiThread { closing.value = true }
        repeat(if (animate) 6 else 3) { frame() }
        if (animate) {
            assertEquals(0, closed)
            assertTrue("Exit position " + bounds() + " vs " + resting, bounds().top > resting.top)
        } else assertEquals(1, closed)
        repeat(20) { frame() }
        assertEquals(1, closed)
    }

    @Test fun panelMovesInAndOutBeforeRunningItsContinuation() = checkTransition(true)
    @Test fun disabledSystemAnimationsOpenAndCloseImmediately() = checkTransition(false)
}
