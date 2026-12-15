package com.baystudio.droide.ui

import android.content.ActivityNotFoundException
import android.webkit.MimeTypeMap
import android.webkit.WebView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.baystudio.droide.R
import com.baystudio.droide.core.AgentBrowserController
import com.baystudio.droide.core.BrowserFileChooser

/** Opens Android's file picker when the person uses a page's Upload control in this pane. */
@Composable
internal fun BrowserFileChooserPrompt(controller: AgentBrowserController, view: WebView?, presented: Boolean,
                                      onStatus: (String) -> Unit) {
    val chooser = controller.fileChooser
    val request by chooser.pending.collectAsState()
    val context = LocalContext.current
    var launched by remember(chooser) { mutableStateOf<BrowserFileChooser.Request?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val active = launched ?: return@rememberLauncherForActivityResult
        launched = null
        chooser.complete(active, BrowserFileChooser.selectedUris(result.resultCode, result.data))
    }
    // A closed or replaced pane must not leave the page waiting for a picker that will never answer.
    DisposableEffect(chooser, view) { onDispose { view?.let(chooser::cancel) } }
    LaunchedEffect(request, view, presented) {
        val pending = request ?: return@LaunchedEffect
        if (launched === pending || pending.isAnswered) return@LaunchedEffect
        if (!presented || view == null || pending.view !== view) {
            chooser.complete(pending, null)
            return@LaunchedEffect
        }
        launched = pending
        try {
            launcher.launch(BrowserFileChooser.pickerIntent(pending) { extension ->
                MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
            })
        } catch (_: ActivityNotFoundException) {
            launched = null
            chooser.complete(pending, null)
            onStatus(context.getString(R.string.browser_file_picker_unavailable))
        }
    }
}
