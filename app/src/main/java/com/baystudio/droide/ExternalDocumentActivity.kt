package com.baystudio.droide

import androidx.compose.ui.res.stringResource
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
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
import coil.compose.AsyncImage
import com.baystudio.droide.core.*
import com.baystudio.droide.ui.*
import io.github.rosemoe.sora.event.ContentChangeEvent

/** Each Android document task owns its URI grant and editor, independent of the open IDE project. */
class ExternalDocumentActivity : ComponentActivity() {
    private val model: ExternalDocumentModel by viewModels()
    private var editor: DroideCodeEditor? = null
    private val saveCopy = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        model.copyResult(result.data?.data?.takeIf { result.resultCode == RESULT_OK }, if (model.opened != null) capture() else null)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val request = ExternalDocument.from(intent)
        if (request == null) { finish(); return }
        val restored = savedInstanceState?.takeIf { it.getString("document") == request.uri.toString() }
        model.open(request, intent.type, restored?.getString("session"),
            restored?.getString("copyDestination")?.let(Uri::parse), restored?.getBoolean("pickerReady") == true,
            restored?.getBoolean("pickerOpen") == true)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                model.pickerRequests.collect { ready ->
                    val doc = model.opened
                    if (ready && doc != null) {
                        model.pickerLaunched()
                        try {
                            saveCopy.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                                .setType(doc.mimeType).putExtra(Intent.EXTRA_TITLE, doc.name))
                        } catch (error: RuntimeException) {
                            model.copyResult(null)
                            model.message = error.message ?: "Could not open the Android file picker"
                        }
                    }
                }
            }
        }
        setContent {
            DroideTheme {
                var confirmDiscard by remember { mutableStateOf(false) }
                fun close() {
                    if (model.saving || model.loading && model.opened == null && model.pendingCopy != null) return
                    if (model.dirty) confirmDiscard = true else finish()
                }
                BackHandler { close() }
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
                        val doc = model.opened
                        val pickerReady by model.pickerRequests.collectAsState()
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = ::close) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.ui_close_file)) }
                            Text(doc?.name ?: stringResource(R.string.ui_open_file), Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (doc?.kind == ExternalDocument.Kind.TEXT) {
                                if (model.editing) {
                                    if (doc.writable) TextButton(enabled = model.dirty && !model.saving,
                                        onClick = { model.saveOriginal(capture()) }) { Text(stringResource(R.string.ui_save)) }
                                    TextButton(enabled = !model.saving && !model.pickerOpen && !pickerReady,
                                        onClick = { model.prepareCopy(capture()) }) { Text(stringResource(R.string.ui_save_a_copy)) }
                                } else TextButton(onClick = { model.editCopy() }) { Text(stringResource(R.string.ui_edit_a_copy)) }
                            }
                        }
                        HorizontalDivider()
                        val message = model.message
                        if (message != null) Text(message, Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            style = MaterialTheme.typography.bodySmall)
                        if (doc == null) {
                            if (message == null) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                        } else when (doc.kind) {
                            ExternalDocument.Kind.TEXT, ExternalDocument.Kind.TEXT_PREVIEW -> key(model.editorVersion) { ExternalTextEditor(doc) }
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
                        title = { Text(stringResource(R.string.ui_discard_unsaved_changes)) }, text = { Text(model.opened?.name.orEmpty()) },
                        confirmButton = { TextButton(onClick = { confirmDiscard = false; model.discardOnClose(); finish() }) { Text(stringResource(R.string.ui_discard)) } },
                        dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text(stringResource(R.string.ui_keep_editing)) } })
                }
            }
        }
    }

    @Composable
    private fun ExternalTextEditor(doc: ExternalDocument.Opened) {
        val preferences by remember { WorkbenchPreferences.flow(applicationContext) }.collectAsState(WorkbenchPreferences.Snapshot())
        val version = model.editorVersion
        val defaults = preferences.codeStyleDefaults
        val style = CodeStyleProfile(defaults.indentStyle, defaults.tabWidth, defaults.indentSize, defaults.continuationIndent, "User default")
        EditorAndroidSurface(
            createEditor = { DroideCodeEditor(it, if (doc.preview != null) "plaintext" else LanguageRegistry.forFile(doc.name)?.id ?: "plaintext", codeStyle = style) },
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
                if (editor === view) { if (model.editorVersion == version) capture(); editor = null }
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
            model.refreshRequest(request, intent.type)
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
        outState.putString("copyDestination", model.pendingCopy?.toString())
        outState.putBoolean("pickerOpen", model.pickerOpen)
        outState.putBoolean("pickerReady", model.pickerReady || model.preparingCopy)
    }
}
