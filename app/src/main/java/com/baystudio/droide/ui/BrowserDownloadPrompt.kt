package com.baystudio.droide.ui

import android.content.Context
import android.text.format.Formatter
import android.webkit.WebView
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.baystudio.droide.R
import com.baystudio.droide.core.AgentBrowserController
import com.baystudio.droide.core.BrowserBlobDownload
import com.baystudio.droide.core.BrowserTransfers
import kotlinx.coroutines.TimeoutCancellationException

@Composable
internal fun BrowserDownloadPrompt(controller: AgentBrowserController, view: WebView?, presented: Boolean, onStatus: (String) -> Unit) {
    val context = LocalContext.current.applicationContext
    val request by controller.pendingDownload.collectAsState()
    val saving by controller.downloads.active.collectAsState()
    val outcome by controller.downloads.outcome.collectAsState()
    LaunchedEffect(outcome) {
        outcome?.let { finished ->
            onStatus(finished.message(context))
            controller.downloads.consume(finished)
        }
    }
    if (presented && saving) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.browser_download_saving), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { controller.downloads.cancel() }) { Text(stringResource(android.R.string.cancel)) }
        }
        return
    }
    val offer = request ?: return
    if (!presented || view == null) return
    val file = offer.file
    val details = listOfNotNull(file.fileName, file.host, file.length.takeIf { it >= 0 }?.let { Formatter.formatFileSize(context, it) })
        .joinToString("\n")
    AlertDialog(onDismissRequest = { controller.dismissDownload(offer) },
        title = { Text(stringResource(R.string.browser_download_title)) }, text = { Text(details) },
        dismissButton = { TextButton(onClick = { controller.dismissDownload(offer) }) { Text(stringResource(android.R.string.cancel)) } },
        confirmButton = { TextButton(onClick = {
            if (controller.acceptDownload(offer, view)) controller.downloads.start(file.fileName, saveDownload(context, controller, offer, view))
        }) { Text(stringResource(R.string.browser_download_save)) } })
}

/** Only a file generated inside the page needs its view; a network download must not keep a replaced one alive. */
private fun saveDownload(context: Context, controller: AgentBrowserController,
    offer: AgentBrowserController.PendingDownload, view: WebView): suspend () -> Unit {
    val file = offer.file
    if (!file.generated) return { file.save(context) { error("This download has no page data") } }
    return { file.save(context) { output ->
        BrowserBlobDownload.copy(view, file, output) { controller.isReviewIdentityCurrent(offer.document) }
    } }
}

private fun BrowserTransfers.Outcome.message(context: Context): String = when (val cause = failure) {
    null -> context.getString(R.string.browser_download_saved, fileName)
    is TimeoutCancellationException -> context.getString(R.string.browser_download_timeout)
    else -> listOfNotNull(context.getString(R.string.browser_download_failed),
        cause.message?.takeIf { it.matches(Regex("Download returned HTTP [0-9]{3}")) }).joinToString(" · ")
}
