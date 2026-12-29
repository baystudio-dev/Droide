package com.baystudio.droide.ui

import android.content.ContentValues
import android.content.Context
import android.graphics.BitmapFactory
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.baystudio.droide.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.IOException

private enum class QrSaveState { READY, SAVING, SAVED, FAILED }

// One warm accent that keeps enough contrast on the light and dark surfaces of every theme.
private val DonationHeart = Color(0xFFE25563)

/** First entry of the Settings list. A tap opens the fund page; QRIS stays in the app because it needs no browser. */
@Composable
internal fun DonationCard(narrow: Boolean, onDonate: () -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    var showQris by rememberSaveable { mutableStateOf(false) }
    val qris: @Composable (Modifier) -> Unit = { place ->
        TextButton(onClick = { showQris = true }, modifier = place) { Text(stringResource(R.string.settings_qris_title)) }
    }
    Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = DonationHeart.copy(alpha = .08f),
        border = BorderStroke(1.dp, DonationHeart.copy(alpha = .30f))) {
        Row(Modifier.clickable(role = Role.Button, onClickLabel = stringResource(R.string.settings_donate_open), onClick = onDonate)
            .padding(start = 14.dp, end = if (narrow) 10.dp else 4.dp, top = 12.dp, bottom = if (narrow) 2.dp else 12.dp),
            verticalAlignment = if (narrow) Alignment.Top else Alignment.CenterVertically) {
            Box(Modifier.size(38.dp).background(DonationHeart.copy(alpha = .16f), CircleShape), contentAlignment = Alignment.Center) {
                Icon(Icons.Default.Favorite, null, Modifier.size(20.dp), tint = DonationHeart)
            }
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.settings_donate_title), Modifier.weight(1f, fill = false),
                        style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Icon(Icons.AutoMirrored.Filled.OpenInNew, null, Modifier.padding(start = 6.dp).size(14.dp), tint = colors.onSurfaceVariant)
                }
                Text(stringResource(R.string.settings_donate_description), Modifier.padding(top = 2.dp),
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                if (narrow) qris(Modifier.offset(x = (-12).dp))
            }
            if (!narrow) qris(Modifier)
        }
    }
    if (showQris) AlertDialog(onDismissRequest = { showQris = false },
        title = { Text(stringResource(R.string.settings_qris_title)) },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) { DonationQrCard() } },
        confirmButton = { TextButton(onClick = { showQris = false }) { Text(stringResource(R.string.settings_qris_close)) } })
}

@Composable
internal fun DonationQrCard() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var saveState by remember { mutableStateOf(QrSaveState.READY) }
    val recipient = stringResource(R.string.settings_qris_merchant)
    val qr = remember(context) {
        context.resources.openRawResource(R.raw.donation_qris).use { BitmapFactory.decodeStream(it).asImageBitmap() }
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedCard(Modifier.align(Alignment.CenterHorizontally).widthIn(max = 272.dp).fillMaxWidth()) {
            Column(Modifier.padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Image(
                    bitmap = qr,
                    contentDescription = stringResource(R.string.settings_qris_image, recipient),
                    modifier = Modifier.fillMaxWidth().aspectRatio(1f),
                    filterQuality = FilterQuality.None,
                )
                SelectionContainer {
                    Text(stringResource(R.string.settings_qris_nmid), Modifier.padding(top = 8.dp),
                        style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                }
            }
        }
        OutlinedButton(
            enabled = saveState == QrSaveState.READY || saveState == QrSaveState.FAILED,
            onClick = {
                if (saveState == QrSaveState.READY || saveState == QrSaveState.FAILED) {
                    saveState = QrSaveState.SAVING
                    scope.launchUiCatching(onError = { saveState = QrSaveState.FAILED }) {
                        saveDonationQrToGallery(context)
                        saveState = QrSaveState.SAVED
                    }
                }
            },
        ) { Text(stringResource(R.string.settings_qris_save)) }
        val feedback = when (saveState) {
            QrSaveState.SAVED -> R.string.settings_qris_saved
            QrSaveState.FAILED -> R.string.settings_qris_save_failed
            else -> null
        }
        if (feedback != null) {
            Text(stringResource(feedback), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodySmall)
        }
        Text(stringResource(R.string.settings_qris_instructions, recipient), style = MaterialTheme.typography.bodyMedium)
    }
}

/** Export the same PNG that is displayed. Only a complete image is published to the gallery. */
internal suspend fun saveDonationQrToGallery(context: Context) = withContext(Dispatchers.IO) {
    val resolver = context.contentResolver
    val metadata = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, "Droide-QRIS.png")
        put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
        put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Droide")
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val images = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    val uri = resolver.insert(images, metadata) ?: throw IOException("Cannot create gallery image")
    var published = false
    try {
        resolver.openOutputStream(uri, "w").use { output ->
            if (output == null) throw IOException("Cannot open gallery image")
            context.resources.openRawResource(R.raw.donation_qris).use { input -> input.copyTo(output) }
        }
        currentCoroutineContext().ensureActive()
        val ready = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
        check(resolver.update(uri, ready, null, null) == 1) { "Cannot publish gallery image" }
        published = true
    } finally {
        if (!published) resolver.delete(uri, null, null)
    }
}
