package com.baystudio.droide.ui

import androidx.compose.ui.res.stringResource
import com.baystudio.droide.R
import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.baystudio.droide.BuildConfig
import com.baystudio.droide.core.storage.StorageAccessController
import com.baystudio.droide.core.storage.SharedWorkspaceStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun StorageAccessSection(workspace: java.io.File?, projectName: String) {
    val context = LocalContext.current
    val controller = remember(context) { StorageAccessController.get(context) }
    val state by controller.state.collectAsState()
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    suspend fun refresh() {
        try { withContext(Dispatchers.IO) { controller.refresh() } }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { error = failure.message ?: "Storage is unavailable" }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        scope.launch { refresh() }
    }
    val dialog = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        scope.launch { refresh() }
    }
    fun openPermissionSettings() = controller.openPermissionSettings { permission.launch(it) }
    LaunchedEffect(controller) { refresh() }
    HorizontalDivider(Modifier.padding(vertical = 12.dp))
    Text(stringResource(R.string.ui_device_storage), style = MaterialTheme.typography.titleSmall)
    if (!state.supported) {
        Text(stringResource(R.string.ui_direct_shared_storage_paths_require_android),
            style = MaterialTheme.typography.bodyMedium)
    } else {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.ui_access_shared_files), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            Switch(state.enabled, enabled = !busy, onCheckedChange = { enabled ->
                busy = true
                scope.launch {
                    try {
                        error = null
                        val updated = withContext(Dispatchers.IO) { controller.setEnabled(enabled) }
                        if (enabled && !updated.granted) {
                            if (controller.permissionDialog.isEmpty()) openPermissionSettings() else dialog.launch(controller.permissionDialog)
                        }
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (failure: Exception) { error = failure.message ?: "Could not change storage access" }
                    finally { busy = false }
                }
            })
        }
        Text(when {
            !state.enabled && !BuildConfig.FDROID_NATIVE_SOURCE ->
                "Off for new Ubuntu terminals and local CLI sessions. Close existing sessions to release their mounts."
            !state.enabled -> "Enable access to use shared files from Ubuntu terminals and local agents."
            !state.granted && controller.permissionDialog.isNotEmpty() -> stringResource(R.string.ui_allow_the_storage_permission)
            !state.granted -> "Open Android file access and allow Droide to manage all files."
            state.volumes.isEmpty() -> "Permission granted. No shared storage volume is currently mounted."
            BuildConfig.FDROID_NATIVE_SOURCE -> "Shared files are available in running Ubuntu terminals and local agents. Agent permissions still apply."
            else -> "Storage tools have access now. Open a new Ubuntu terminal or reconnect the local CLI to use the new mounts."
        }, style = MaterialTheme.typography.bodyMedium)
        state.volumes.forEach { volume ->
            Text("${volume.label}: ${volume.path}${if (volume.writable) "" else " (read only)"}",
                style = MaterialTheme.typography.bodySmall)
        }
        TextButton(enabled = !busy, onClick = {
            try { error = null; openPermissionSettings() }
            catch (failure: Exception) { error = failure.message ?: "Android storage settings are unavailable" }
        }) { Text(stringResource(R.string.ui_android_file_access)) }
        if (state.volumes.isNotEmpty()) {
            Text(stringResource(R.string.ui_shared_file_edits_change_files_on_the_device),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
    workspace?.let { SharedProjectSection(it, projectName) }
}

@Composable
private fun SharedProjectSection(workspace: java.io.File, name: String) {
    val context = LocalContext.current
    val store = remember(context) { SharedWorkspaceStore(context) }
    val scope = rememberCoroutineScope()
    var published by remember(workspace) { mutableStateOf<SharedWorkspaceStore.Entry?>(null) }
    var ready by remember(workspace) { mutableStateOf(false) }
    var error by remember(workspace) { mutableStateOf<String?>(null) }
    LaunchedEffect(workspace) {
        try { published = withContext(Dispatchers.IO) { store.entries().firstOrNull { it.root == workspace.canonicalFile } } }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { error = failure.message ?: "Project sharing is unavailable" }
        finally { ready = true }
    }
    HorizontalDivider(Modifier.padding(vertical = 12.dp))
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.ui_show_project_in_android_files), style = MaterialTheme.typography.bodyLarge)
            Text(name, style = MaterialTheme.typography.bodySmall)
        }
        Switch(published != null, modifier = Modifier.semantics { contentDescription = "Show project in Android Files" },
            enabled = ready, onCheckedChange = { enabled ->
            ready = false
            scope.launch {
                try {
                    published = withContext(Dispatchers.IO) { store.setShared(workspace, name, enabled) }
                    error = null
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) { error = failure.message ?: "Could not change sharing" }
                finally { ready = true }
            }
        })
    }
    published?.let { entry ->
        TextButton(enabled = ready, onClick = {
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW)
                    .setDataAndType(store.rootUri(entry), DocumentsContract.Root.MIME_TYPE_ITEM)
                    // The receiving Files app must be able to discover this provider on Android 11+.
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                error = null
            } catch (failure: ActivityNotFoundException) {
                error = "Open Android's system file picker and select Droide · ${entry.label}, or use Export in Explorer."
            } catch (failure: SecurityException) {
                error = "Android could not open this project in Files. Use the system file picker or Export in Explorer."
            }
        }) { Text(stringResource(R.string.ui_open_in_android_files)) }
    }
    Text(stringResource(R.string.ui_read_and_copy_saved_files_through_android_s),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
}
