package com.baystudio.droide

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import coil.compose.AsyncImage
import com.baystudio.droide.core.*
import com.baystudio.droide.ui.*
import io.github.rosemoe.sora.event.ContentChangeEvent
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Each Android document task owns its URI grant and editor, independent of the open IDE project. */
class ExternalDocumentActivity : ComponentActivity() {
    private val model: ExternalDocumentModel by viewModels()
    private var editor: DroideCodeEditor? = null
    private val saveCopy = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) result.data?.data?.let { model.save(capture(), it) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val request = ExternalDocument.from(intent)
        if (request == null) { finish(); return }
        val restored = savedInstanceState?.takeIf { it.getString("document") == request.uri.toString() }?.getString("session")
        model.open(request, intent.type, restored)
        setContent {
            DroideTheme {
                var confirmDiscard by remember { mutableStateOf(false) }
                fun close() {
                    if (model.saving) return
                    if (model.dirty) confirmDiscard = true else finish()
                }
                BackHandler { close() }
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
                        val doc = model.opened
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = ::close) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Close file") }
                            Text(doc?.name ?: "Open file", Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (doc?.kind == ExternalDocument.Kind.TEXT) {
                                if (model.editing) {
                                    if (doc.writable) TextButton(enabled = model.dirty && !model.saving,
                                        onClick = { model.save(capture(), null) }) { Text("Save") }
                                    TextButton(enabled = !model.saving, onClick = {
                                        saveCopy.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                                            .setType(doc.mimeType).putExtra(Intent.EXTRA_TITLE, doc.name))
                                    }) { Text("Save a copy…") }
                                } else TextButton(onClick = { model.editCopy() }) { Text("Edit a copy") }
                            }
                        }
                        HorizontalDivider()
                        val message = model.message
                        if (message != null) Text(message, Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            style = MaterialTheme.typography.bodySmall)
                        if (doc == null) {
                            if (message == null) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                        } else when (doc.kind) {
                            ExternalDocument.Kind.TEXT -> ExternalTextEditor(doc)
                            ExternalDocument.Kind.PDF, ExternalDocument.Kind.DOCX -> if (rememberUiStarted()) {
                                val suffix = if (doc.kind == ExternalDocument.Kind.PDF) "pdf" else "docx"
                                DocumentPreviewPane(doc, "document.$suffix", standaloneSnapshot = true) { doc.original }
                            }
                            ExternalDocument.Kind.IMAGE -> AsyncImage(model = doc.original, contentDescription = doc.name,
                                contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize(),
                                onError = { model.message = "This image could not be displayed" })
                        }
                    }
                    if (confirmDiscard) AlertDialog(onDismissRequest = { confirmDiscard = false },
                        title = { Text("Discard unsaved changes?") }, text = { Text(model.opened?.name.orEmpty()) },
                        confirmButton = { TextButton(onClick = { confirmDiscard = false; finish() }) { Text("Discard") } },
                        dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text("Keep editing") } })
                }
            }
        }
    }

    @Composable
    private fun ExternalTextEditor(doc: ExternalDocument.Opened) {
        val preferences by remember { WorkbenchPreferences.flow(applicationContext) }.collectAsState(WorkbenchPreferences.Snapshot())
        val defaults = preferences.codeStyleDefaults
        val style = CodeStyleProfile(defaults.indentStyle, defaults.tabWidth, defaults.indentSize, defaults.continuationIndent, "User default")
        EditorAndroidSurface(
            createEditor = { DroideCodeEditor(it, LanguageRegistry.forFile(doc.name)?.id ?: "plaintext", codeStyle = style) },
            initializeEditor = { view ->
                view.applyDroideTheme(requireNotNull(model.theme))
                view.applyKeyboardMode(preferences.codingKeyboardMode)
                view.setLineNumberEnabled(true)
                view.setText(model.text)
                view.setSelectionOffsets(model.caret.coerceIn(0, view.text.length))
                editor = view
                view.nativeContentSubscription = view.subscribeEvent(ContentChangeEvent::class.java) { _, _ ->
                    model.changed { capture() }
                }
            },
            updateEditor = { view ->
                view.isEditable = model.editing && !model.saving
                if (view.isWordwrap != preferences.wordWrap) view.setWordwrap(preferences.wordWrap, true, false)
                view.applyKeyboardMode(preferences.codingKeyboardMode)
            },
            onReleaseEditor = { view ->
                if (editor === view) { capture(); editor = null }
            },
        )
    }

    private fun capture(): String {
        editor?.let { model.capture(it) }
        return model.text
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val request = ExternalDocument.from(intent) ?: return
        if (request.uri == this.intent.data) {
            setIntent(intent)
            model.refreshRequest(request)
        } else {
            // Some file managers request singleTop even for a different file.
            val grants = intent.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            startActivity(Intent(this, ExternalDocumentActivity::class.java).setAction(intent.action)
                .setDataAndType(request.uri, intent.type)
                .addFlags(grants or Intent.FLAG_ACTIVITY_NEW_DOCUMENT or Intent.FLAG_ACTIVITY_MULTIPLE_TASK))
        }
    }

    override fun onPause() {
        model.checkpoint(capture())
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("document", intent.dataString)
        outState.putString("session", model.sessionId)
    }
}

internal class ExternalDocumentModel(application: Application) : AndroidViewModel(application) {
    private val app = getApplication<Application>()
    private val io = Mutex()
    private var request: ExternalDocument? = null
    var sessionId = ""; private set
    private lateinit var directory: File
    private val draft get() = File(directory, "draft")
    private var draftJob: Job? = null
    private var revision = 0L
    private var captured = 0L
    private var persisted = -1L
    var caret = 0; private set
    var text = ""; private set
    var theme: DroideThemeSnapshot? = null; private set
    var opened by mutableStateOf<ExternalDocument.Opened?>(null); private set
    var editing by mutableStateOf(false); private set
    var dirty by mutableStateOf(false); private set
    var saving by mutableStateOf(false); private set
    var message by mutableStateOf<String?>(null)

    fun open(document: ExternalDocument, mime: String?, restoredId: String?) {
        if (request != null) return
        request = document
        val restored = restoredId?.takeIf { runCatching { UUID.fromString(it).toString() == it }.getOrDefault(false) }
        sessionId = restored ?: UUID.randomUUID().toString()
        directory = File(File(app.cacheDir, "external-documents"), sessionId)
        viewModelScope.launch {
            try {
                val (loaded, content, recovered) = io.withLock { withContext(Dispatchers.IO) {
                    check(directory.isDirectory || directory.mkdirs()) { "Cannot prepare the document" }
                    val hasDraft = restored != null && draft.isFile && File(directory, "original").isFile
                    val opened = document.open(app, directory, mime, hasDraft)
                    val body = opened.encoding?.read(if (hasDraft) draft else opened.original).orEmpty()
                    if (opened.kind == ExternalDocument.Kind.TEXT) theme = ThemeManager(app.filesDir).snapshot()
                    Triple(opened, body, hasDraft)
                } }
                val current = requireNotNull(request)
                opened = loaded
                text = content
                dirty = recovered
                editing = opened?.writable == true || current.editRequested || recovered
                message = when {
                    recovered -> "Unsaved changes restored"
                    loaded.kind == ExternalDocument.Kind.TEXT && opened?.writable != true ->
                        if (editing) "Original is read-only. Save your changes as a copy." else "Read-only"
                    else -> null
                }
                if (current !== document) refreshRequest(current)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: java.nio.charset.CharacterCodingException) { message = "Unsupported text encoding or binary file" }
            catch (_: SecurityException) { message = "Access was denied. Reopen the document from your file manager." }
            catch (failure: Exception) { message = failure.message ?: "Cannot open this file" }
        }
    }

    fun refreshRequest(document: ExternalDocument) {
        if (document.uri != request?.uri) return
        request = document
        opened?.let { doc ->
            if (doc.kind == ExternalDocument.Kind.TEXT) viewModelScope.launch {
                val writable = withContext(Dispatchers.IO) { document.canWrite(app) }
                if (request !== document) return@launch
                opened = doc.copy(writable = writable)
                if (writable || document.editRequested) editing = true
                message = if (writable) null else "Original is read-only. Save changes as a copy."
            }
        }
    }

    fun editCopy() {
        editing = true
        message = "Original is read-only. Save your changes as a copy."
    }

    fun capture(view: DroideCodeEditor) {
        caret = view.cursor.right
        if (captured != revision) {
            text = view.text.toString()
            captured = revision
        }
    }

    fun changed(snapshot: () -> String) {
        revision++
        dirty = true
        draftJob?.cancel()
        draftJob = viewModelScope.launch {
            delay(1200)
            checkpoint(snapshot())
        }
    }

    fun checkpoint(value: String) {
        val doc = opened ?: return
        val encoding = doc.encoding ?: return
        val version = revision
        if (!dirty || saving || persisted == version) return
        viewModelScope.launch {
            try {
                io.withLock {
                    if (!dirty || saving || persisted == version || version != revision) return@withLock
                    withContext(Dispatchers.IO) { encoding.store(draft, value) }
                    if (revision == version) persisted = version
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { message = failure.message ?: "Could not keep the unsaved draft" }
        }
    }

    fun save(value: String, destination: Uri?) {
        val document = request ?: return
        val doc = opened ?: return
        val encoding = doc.encoding ?: return
        if (saving || destination == null && !doc.writable) return
        val version = revision
        saving = true
        draftJob?.cancel()
        viewModelScope.launch {
            try {
                io.withLock { withContext(Dispatchers.IO) {
                    encoding.store(draft, value)
                    if (destination == null) {
                        document.save(app, doc, draft)
                        Files.move(draft.toPath(), doc.original.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                    } else {
                        document.saveCopy(app, destination, draft)
                        if (!doc.writable) draft.delete()
                    }
                } }
                if (version == revision && (destination == null || !doc.writable)) dirty = false
                persisted = if (dirty) version else -1
                message = if (destination == null) "Saved" else "Copy saved"
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                message = "${failure.message ?: "Save failed"}. Your edits are still here."
            } finally { saving = false }
        }
    }

    override fun onCleared() {
        draftJob?.cancel()
        if (::directory.isInitialized) {
            // A provider can still be returning from a blocking read after its coroutine is cancelled.
            CoroutineScope(Dispatchers.IO).launch { io.withLock { directory.deleteRecursively() } }
        }
        super.onCleared()
    }
}
