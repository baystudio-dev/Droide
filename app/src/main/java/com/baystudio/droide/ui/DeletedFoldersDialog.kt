package com.baystudio.droide.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.baystudio.droide.R
import com.baystudio.droide.core.DeletedFolderCleanup
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope

/** Lists the folders that Explorer deleted and still keeps. [scope] outlives the dialog, so closing it does not stop a deletion. */
@Composable
internal fun DeletedFoldersDialog(cleanup: DeletedFolderCleanup, scope: CoroutineScope, onClose: () -> Unit) {
    var folders by remember(cleanup) { mutableStateOf<List<DeletedFolderCleanup.Item>?>(null) }
    val sizes = remember(cleanup) { mutableStateMapOf<String, Long>() }
    var confirming by remember(cleanup) { mutableStateOf<List<DeletedFolderCleanup.Item>?>(null) }
    var busy by remember(cleanup) { mutableStateOf(false) }
    var result by remember(cleanup) { mutableStateOf<DeletedFolderCleanup.Result?>(null) }
    var error by remember(cleanup) { mutableStateOf<String?>(null) }
    var revision by remember(cleanup) { mutableIntStateOf(0) }

    LaunchedEffect(cleanup, revision) {
        try {
            val listed = cleanup.list()
            sizes.keys.retainAll(listed.mapTo(HashSet()) { it.path })
            folders = listed
            for (folder in listed) if (folder.path !in sizes) sizes[folder.path] = cleanup.size(folder)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) {
            error = failure.message ?: "Could not list deleted folders"
            folders = folders.orEmpty()
        }
    }

    fun delete(selected: List<DeletedFolderCleanup.Item>) {
        confirming = null
        busy = true; error = null; result = null
        scope.launchUiCatching(onError = { error = it.message ?: "Could not delete the folders" }) {
            val unverified = selected.singleOrNull()?.takeIf { it.token == null }
            try { result = if (unverified != null) cleanup.deleteUnverified(unverified) else cleanup.delete(selected) }
            finally { selected.forEach { sizes.remove(it.path) }; busy = false; revision++ }
        }
    }

    val selected = confirming
    if (selected != null) {
        AlertDialog(onDismissRequest = { confirming = null },
            title = { Text(stringResource(R.string.deleted_folders_confirm)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(selected.singleOrNull()?.let { folderName(it) } ?: stringResource(
                        if (selected.size == folders?.size) R.string.deleted_folders_confirm_all else R.string.deleted_folders_confirm_verified, selected.size))
                    selected.singleOrNull()?.takeIf { it.token == null }?.let {
                        Text(stringResource(R.string.deleted_folders_unverified_warning, it.path + "/original"), color = DroideColors.Warning)
                    }
                    Text(stringResource(R.string.deleted_folders_effect))
                }
            },
            confirmButton = {
                TextButton(onClick = { delete(selected) }, colors = ButtonDefaults.textButtonColors(contentColor = DroideColors.Error)) {
                    Text(stringResource(R.string.deleted_folders_delete_permanently))
                }
            },
            dismissButton = { TextButton(onClick = { confirming = null }) { Text(stringResource(R.string.ui_cancel)) } })
        return
    }

    val listed = folders
    AlertDialog(onDismissRequest = onClose, title = { Text(stringResource(R.string.deleted_folders_title)) },
        text = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (listed == null || busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                error?.let { DismissibleNotice(it, color = DroideColors.Error) }
                result?.let {
                    if (it.folders > 0) Text(stringResource(R.string.deleted_folders_deleted, it.folders, agentMediaSize(it.bytes)))
                    if (it.kept > 0) Text(stringResource(R.string.deleted_folders_kept, it.kept), color = DroideColors.Warning)
                }
                if (listed != null) {
                    if (listed.isEmpty()) { if (result == null) Text(stringResource(R.string.deleted_folders_none)) }
                    else Text(if (listed.all { it.path in sizes })
                        stringResource(R.string.deleted_folders_total, listed.size, agentMediaSize(listed.sumOf { sizes[it.path] ?: 0L }))
                        else stringResource(R.string.deleted_folders_counting))
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp).testTag("deleted-folders")) {
                        items(listed, key = { it.path }) { folder ->
                            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(folderName(folder), maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    sizes[folder.path]?.let { Text(agentMediaSize(it), style = MaterialTheme.typography.bodySmall, color = DroideColors.Muted) }
                                }
                                TextButton(onClick = { confirming = listOf(folder) }, enabled = !busy,
                                    colors = ButtonDefaults.textButtonColors(contentColor = DroideColors.Error)) { Text(stringResource(R.string.ui_delete)) }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            val verified = listed.orEmpty().filter { it.token != null }
            if (verified.size > 1) TextButton(onClick = { confirming = verified }, enabled = !busy,
                colors = ButtonDefaults.textButtonColors(contentColor = DroideColors.Error)) { Text(stringResource(R.string.deleted_folders_delete_all)) }
        },
        dismissButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.ui_close)) } })
}

@Composable
private fun folderName(folder: DeletedFolderCleanup.Item): String = folder.source ?: stringResource(R.string.deleted_folders_unknown)
