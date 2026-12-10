package com.baystudio.droide

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.baystudio.droide.core.*
import com.baystudio.droide.ui.DroideCodeEditor
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class ExternalDocumentModel(application: Application) : AndroidViewModel(application) {
    private val app = getApplication<Application>()
    private val io = Mutex()
    private var request: ExternalDocument? = null
    private var mimeHint: String? = null
    private var session: ExternalDocumentSession? = null
    private var restoring = false
    private var discardOnClose = false
    var preparingCopy = false; private set
    private var readJob: Job? = null
    private var draftJob: Job? = null
    private var revision = 0L
    private var captured = 0L
    private var persisted = -1L
    private var originalText = ""
    var sessionId = ""; private set
    var caret = 0; private set
    var text = ""; private set
    var theme: DroideThemeSnapshot? = null; private set
    var opened by mutableStateOf<ExternalDocument.Opened?>(null); private set
    var editorVersion by mutableIntStateOf(0); private set
    var editing by mutableStateOf(false); private set
    var dirty by mutableStateOf(false); private set
    var saving by mutableStateOf(false); private set
    var loading by mutableStateOf(false); private set
    private val readyToPick = MutableStateFlow(false)
    val pickerRequests = readyToPick.asStateFlow()
    var pickerReady: Boolean
        get() = readyToPick.value
        private set(value) { readyToPick.value = value }
    var pickerOpen by mutableStateOf(false); private set
    var pendingCopy: Uri? = null; private set
    var message by mutableStateOf<String?>(null)

    fun open(document: ExternalDocument, mime: String?, restoredId: String?, destination: Uri? = null,
             resumePicker: Boolean = false, waitingForPicker: Boolean = false) {
        if (request != null) return
        val id = restoredId?.takeIf { runCatching { UUID.fromString(it).toString() == it }.getOrDefault(false) }
        sessionId = id ?: UUID.randomUUID().toString()
        restoring = id != null
        request = document
        mimeHint = mime
        pendingCopy = destination
        pickerOpen = waitingForPicker && destination == null
        read(document, resumePicker)
    }

    private data class ReadResult(val document: ExternalDocument.Opened, val body: String, val base: String, val recovered: Boolean)

    /** Read into a separate snapshot. Typing during a slow refresh always wins. */
    private fun read(document: ExternalDocument, resumePicker: Boolean = false) {
        readJob?.cancel()
        val version = revision
        loading = true
        if (opened == null) message = null
        readJob = viewModelScope.launch {
            var attempt: File? = null
            try {
                io.withLock {
                    val owner = session ?: withContext(NonCancellable) {
                        val acquired = withContext(Dispatchers.IO) {
                            ExternalDocumentSession.acquire(app, document.uri, sessionId, restoring)
                        }
                        session = acquired
                        sessionId = acquired.id
                        acquired
                    }
                    ensureActive()
                    val initial = opened == null
                    val result = withContext(Dispatchers.IO) {
                        val directory = owner.newReadDirectory().also { attempt = it }
                        val recover = initial && owner.draft.isFile
                        if (recover) {
                            check(owner.baseline.isFile) { "The recovery baseline is unavailable. Your draft was kept." }
                            ExternalDocumentSession.snapshot(owner.baseline, File(directory, "original"))
                        }
                        val loaded = document.open(app, directory, mimeHint, recover)
                        val content = loaded.preview ?: loaded.encoding?.read(if (recover) owner.draft else loaded.original).orEmpty()
                        if ((loaded.kind == ExternalDocument.Kind.TEXT || loaded.preview != null) && theme == null) {
                            theme = ThemeManager(app.filesDir).snapshot()
                        }
                        ReadResult(loaded, content, if (recover) loaded.encoding!!.read(loaded.original) else content, recover)
                    }
                    ensureActive()
                    if (revision != version || dirty || saving) return@withLock
                    val (doc, body, base, recovered) = result
                    val previous = opened
                    val changed = initial || body != text || doc.kind != previous?.kind || doc.name != previous.name
                    originalText = base
                    text = body
                    captured = revision
                    dirty = recovered
                    persisted = if (recovered) revision else -1
                    editing = doc.kind == ExternalDocument.Kind.TEXT && (doc.writable || document.editRequested || recovered)
                    opened = doc
                    attempt = null
                    if (changed) editorVersion++
                    message = when {
                        recovered -> "Unsaved changes restored"
                        doc.preview != null -> "Large file · read-only preview · up to ${EditorLargeFilePolicy.PREVIEW_LINES} lines"
                        doc.kind == ExternalDocument.Kind.TEXT && !doc.writable ->
                            if (editing) "Original is read-only. Save your changes as a copy." else "Read-only"
                        else -> null
                    }
                    if (previous != null) withContext(Dispatchers.IO) { previous.original.parentFile?.deleteRecursively() }
                    if (resumePicker && pendingCopy == null) {
                        pickerReady = withContext(Dispatchers.IO) { owner.copyInput.isFile }
                        if (!pickerReady) message = "Choose Save a copy again to select a destination."
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: java.nio.charset.CharacterCodingException) { message = "Unsupported text encoding or binary file" }
            catch (_: SecurityException) { message = "Access was denied. Reopen the document from your file manager." }
            catch (failure: Exception) { message = failure.message ?: "Cannot open this file" }
            finally {
                attempt?.let { dir -> withContext(NonCancellable + Dispatchers.IO) { dir.deleteRecursively() } }
            }
            ensureActive()
            loading = false
            finishPendingCopy()
        }
    }

    fun refreshRequest(document: ExternalDocument, mime: String? = mimeHint) {
        if (document.uri != request?.uri) return
        request = document
        mimeHint = mime
        if (!dirty && !saving && !pickerReady && !pickerOpen && pendingCopy == null) {
            read(document)
            return
        }
        val doc = opened ?: return
        if (doc.kind != ExternalDocument.Kind.TEXT) return
        viewModelScope.launch {
            val writable = withContext(Dispatchers.IO) { document.canWrite(app) }
            if (request !== document || opened !== doc) return@launch
            opened = doc.copy(writable = writable)
            if (writable || document.editRequested) editing = true
            if (dirty && !saving) message = "Unsaved changes kept" + if (writable) "" else ". The original is read-only."
        }
    }

    fun editCopy() {
        if (opened?.kind != ExternalDocument.Kind.TEXT) return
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
        val owner = session ?: return
        val version = revision
        if (!dirty || persisted == version) return
        viewModelScope.launch {
            try {
                io.withLock {
                    val doc = opened ?: return@withLock
                    if (!dirty || version != revision || persisted == version || !owner.ownsRecovery) return@withLock
                    val base = originalText
                    withContext(Dispatchers.IO) { owner.checkpoint(doc, base, value) }
                    if (revision == version) persisted = version
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { message = failure.message ?: "Could not keep the unsaved draft" }
        }
    }

    fun prepareCopy(value: String) {
        val doc = opened ?: return
        val owner = session ?: return
        if (doc.encoding == null || saving || pickerOpen || pickerReady) return
        saving = true
        preparingCopy = true
        val version = revision
        val wasDirty = dirty
        val base = originalText
        viewModelScope.launch {
            try {
                io.withLock {
                    withContext(Dispatchers.IO) { owner.freezeCopy(doc, base, value, wasDirty) }
                    if (wasDirty && revision == version) persisted = version
                    pickerReady = true
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { message = "Cannot prepare the copy. ${failure.message.orEmpty()}" }
            finally { preparingCopy = false; saving = false }
            finishPendingCopy()
        }
    }

    fun pickerLaunched() { pickerReady = false; pickerOpen = true }

    fun copyResult(destination: Uri?, value: String? = null) {
        pickerOpen = false
        pickerReady = false
        pendingCopy = destination
        if (destination == null) {
            val owner = session ?: return
            viewModelScope.launch {
                try { io.withLock { withContext(Dispatchers.IO) { if (owner.ownsRecovery) owner.forgetCopy() } } }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) { message = failure.message ?: "Could not clear the cancelled copy" }
            }
        } else finishPendingCopy(value)
    }

    private fun finishPendingCopy(value: String? = null) {
        val destination = pendingCopy ?: return
        val document = request ?: return
        val owner = session ?: return
        if (loading || saving) return
        val doc = opened
        val version = revision
        val body = value ?: text
        saving = true
        viewModelScope.launch {
            try {
                io.withLock {
                    val matches = withContext(Dispatchers.IO) {
                        if (!owner.copyInput.isFile) {
                            // The old app version could already have a picker open when updated.
                            check(doc?.encoding != null) { "Reopen the document, then choose Save a copy again." }
                            owner.freezeCopy(doc, originalText, body, dirty)
                        }
                        if (dirty && doc != null && !doc.writable) owner.checkpoint(doc, originalText, body)
                        document.saveCopy(app, destination, owner.copyInput)
                        // Only clear a read-only draft when the bytes actually exported match its latest checkpoint.
                        val includesEdits = !dirty || doc?.writable == false && owner.draft.isFile &&
                            owner.copyInput.inputStream().use { ExternalDocument.sameContents(owner.draft, it) }
                        owner.forgetCopy()
                        includesEdits
                    }
                    if (doc != null && !doc.writable && revision == version && matches) {
                        dirty = false
                        persisted = -1
                        withContext(Dispatchers.IO) { owner.forgetDraft() }
                    }
                    message = "Copy saved"
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { message = "Copy could not be saved. ${failure.message.orEmpty()} Your edits are still here." }
            finally { pendingCopy = null; saving = false }
        }
    }

    fun saveOriginal(value: String) {
        val document = request ?: return
        val doc = opened ?: return
        val owner = session ?: return
        if (!doc.writable || saving || pickerReady || pickerOpen) return
        val version = revision
        saving = true
        draftJob?.cancel()
        viewModelScope.launch {
            try {
                io.withLock {
                    val updated = withContext(Dispatchers.IO) {
                        owner.checkpoint(doc, originalText, value)
                        document.save(app, doc.copy(original = owner.baseline), owner.draft)
                        val fresh = File(owner.newReadDirectory(), "original")
                        ExternalDocumentSession.snapshot(owner.draft, fresh)
                        ExternalDocumentSession.snapshot(owner.draft, owner.baseline)
                        doc.copy(original = fresh)
                    }
                    opened = updated
                    originalText = value
                    if (version == revision) {
                        dirty = false
                        persisted = -1
                        withContext(Dispatchers.IO) { owner.forgetDraft() }
                    }
                    withContext(Dispatchers.IO) { doc.original.parentFile?.deleteRecursively() }
                    message = "Saved"
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { message = "${failure.message ?: "Save failed"}. Your edits are still here." }
            finally { saving = false }
        }
    }

    fun discardOnClose() { discardOnClose = true }

    override fun onCleared() {
        draftJob?.cancel()
        val doc = opened
        val value = text
        val needsCheckpoint = dirty && captured == revision && persisted != revision
        val copyOutstanding = pickerOpen || pickerReady || preparingCopy || pendingCopy != null
        CoroutineScope(Dispatchers.IO).launch {
            io.withLock {
                val owner = session ?: return@withLock
                try {
                    if (owner.ownsRecovery) {
                        if (discardOnClose) owner.forgetDraft()
                        else if (needsCheckpoint && doc != null) owner.checkpoint(doc, originalText, value)
                        if (discardOnClose || !copyOutstanding) owner.forgetCopy()
                    }
                } catch (failure: Exception) {
                    android.util.Log.w("Droide", "Could not finalize the external document session", failure)
                } finally { owner.release() }
            }
        }
        super.onCleared()
    }
}
