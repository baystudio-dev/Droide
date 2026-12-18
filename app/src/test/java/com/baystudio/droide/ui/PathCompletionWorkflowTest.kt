package com.baystudio.droide.ui

import android.app.Application
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import com.baystudio.droide.core.CodeStyleProfile
import com.baystudio.droide.core.IndentStyle
import com.baystudio.droide.core.LspCompletionItem
import com.baystudio.droide.core.LspDiagnostic
import com.baystudio.droide.core.LspManager
import com.baystudio.droide.core.PathEntry
import io.github.rosemoe.sora.lang.Language
import io.github.rosemoe.sora.lang.completion.CompletionItemKind
import io.github.rosemoe.sora.lang.completion.CompletionPublisher
import io.github.rosemoe.sora.text.CharPosition
import io.github.rosemoe.sora.text.ContentReference
import io.github.rosemoe.sora.widget.CodeEditor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class PathCompletionWorkflowTest {
    private class NoServer : LspManager {
        var queried = false
        override val diagnostics = MutableStateFlow<Map<String, List<LspDiagnostic>>>(emptyMap())
        override suspend fun diagnose(relPath: String) = ""
        override suspend fun lsp(op: String, path: String, line: Int, col: Int) = ""
        override suspend fun completionItems(path: String, line: Int, col: Int, triggerCharacter: String?, currentText: String?): List<LspCompletionItem> {
            queried = true
            return emptyList()
        }
    }

    private val style = CodeStyleProfile(IndentStyle.SPACES, 2, 2, 4, "test")

    /** Runs one completion request on a worker, as Sora does, and returns the published items. */
    private fun complete(language: DroideCompletionLanguage, editor: CodeEditor, line: Int, column: Int): CompletionPublisher {
        val publisher = CompletionPublisher(Handler(Looper.getMainLooper()), {}, Language.INTERRUPTION_LEVEL_STRONG)
        val failure = AtomicReference<Throwable?>()
        val reference = ContentReference(editor.text)
        val index = editor.text.getCharIndex(line, column)
        val worker = Thread({
            try { language.requireAutoComplete(reference, CharPosition(line, column, index), publisher, Bundle()) }
            catch (error: Throwable) { failure.set(error) }
        }, "path-completion-test")
        worker.start()
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4)
        while (worker.isAlive && System.nanoTime() < deadline) { ShadowLooper.idleMainLooper(); Thread.sleep(2) }
        assertFalse("Completion worker did not finish", worker.isAlive)
        failure.get()?.let { throw AssertionError("Completion worker failed", it) }
        ShadowLooper.idleMainLooper()
        return publisher
    }

    @Test fun stylesheetHrefListsTheFolderWithIconsAndReplacesTheValueTail() {
        val editor = CodeEditor(RuntimeEnvironment.getApplication())
        try {
            val head = "<link rel=\"stylesheet\" href=\"src/"
            editor.setText(head + "old.css\" />")
            val requested = ArrayList<String>()
            val icon = ColorDrawable()
            val server = NoServer()
            val language = DroideCompletionLanguage("web/index.html", "html", server, style,
                pathEntries = { directory ->
                    requested += directory
                    listOf(PathEntry("main.js", false), PathEntry("frontend", true), PathEntry("app.css", false), PathEntry(".env", false))
                },
                pathIcon = { _, _, _ -> icon })

            val publisher = complete(language, editor, 0, head.length)
            assertEquals(listOf("web/src"), requested)
            assertFalse("Path values are answered without the language server", server.queried)
            assertEquals(listOf("app.css", "frontend/", "main.js"), publisher.items.map { it.label.toString() })
            assertTrue(publisher.items.all { it.icon === icon })
            assertEquals(CompletionItemKind.Folder, publisher.items[1].kind)

            publisher.items[1].performCompletion(editor, editor.text, 0, head.length)
            assertEquals("<link rel=\"stylesheet\" href=\"src/frontend/\" />", editor.text.toString())
        } finally {
            editor.release(); ShadowLooper.idleMainLooper()
        }
    }

    @Test fun typedFragmentFiltersAndAFileReplacesOnlyItsOwnValue() {
        val editor = CodeEditor(RuntimeEnvironment.getApplication())
        try {
            val head = "import { snake } from './sn"
            editor.setText("$head';\nconsole.log(snake);\n")
            val language = DroideCompletionLanguage("game/main.js", "javascript", NoServer(), style,
                pathEntries = { listOf(PathEntry("snake.js", false), PathEntry("score.js", false), PathEntry("main.js", false)) })
            val publisher = complete(language, editor, 0, head.length)
            assertEquals(listOf("snake.js"), publisher.items.map { it.label.toString() })
            publisher.items.single().performCompletion(editor, editor.text, 0, head.length)
            assertEquals("import { snake } from './snake.js';\nconsole.log(snake);\n", editor.text.toString())
        } finally {
            editor.release(); ShadowLooper.idleMainLooper()
        }
    }

    @Test fun nonPathValuesKeepTheOrdinaryProvidersAndChangedTextIsNotOverwritten() {
        val editor = CodeEditor(RuntimeEnvironment.getApplication())
        try {
            val head = "<div class=\""
            editor.setText("$head\"></div>")
            var listed = false
            val language = DroideCompletionLanguage("index.html", "html", NoServer(), style,
                pathEntries = { listed = true; emptyList() })
            complete(language, editor, 0, head.length)
            assertFalse(listed)

            val image = "<img src=\"img/lo"
            editor.setText("$image\">")
            val pictures = DroideCompletionLanguage("index.html", "html", NoServer(), style,
                pathEntries = { listOf(PathEntry("logo.png", false)) })
            val item = complete(pictures, editor, 0, image.length).items.single()
            editor.text.replace(0, image.length - 2, 0, image.length, "xy")
            val changed = editor.text.toString()
            item.performCompletion(editor, editor.text, 0, image.length)
            assertEquals(changed, editor.text.toString())
        } finally {
            editor.release(); ShadowLooper.idleMainLooper()
        }
    }

    @Test fun aDotSlashStringInAnyLanguageListsItsFolderAndAShellWordIsEscaped() {
        val editor = CodeEditor(RuntimeEnvironment.getApplication())
        try {
            val head = "rows = open(\"./da"
            editor.setText(head + "ta.csv\").read()\n")
            val requested = ArrayList<String>()
            val python = DroideCompletionLanguage("tools/main.py", "python", NoServer(), style,
                pathEntries = { directory ->
                    requested += directory
                    listOf(PathEntry("data", true), PathEntry("data.csv", false), PathEntry("main.py", false))
                })
            val publisher = complete(python, editor, 0, head.length)
            assertEquals(listOf("tools"), requested)
            assertEquals(listOf("data/", "data.csv"), publisher.items.map { it.label.toString() })
            publisher.items[1].performCompletion(editor, editor.text, 0, head.length)
            assertEquals("rows = open(\"./data.csv\").read()\n", editor.text.toString())

            val word = "cp ./my"
            editor.setText(word)
            val shell = DroideCompletionLanguage("build.sh", "shell", NoServer(), style,
                pathEntries = { listOf(PathEntry("my notes.txt", false)) })
            complete(shell, editor, 0, word.length).items.single().performCompletion(editor, editor.text, 0, word.length)
            assertEquals("cp ./my\\ notes.txt", editor.text.toString())
        } finally {
            editor.release(); ShadowLooper.idleMainLooper()
        }
    }
}
