package com.baystudio.droide.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.baystudio.droide.R
import com.baystudio.droide.core.DroideProject
import com.baystudio.droide.core.ProjectDeletionSelection
import com.baystudio.droide.core.ProjectManager
import com.baystudio.droide.core.runSuspendCatching
import kotlinx.coroutines.launch

@Composable
internal fun ProjectDeletionDialog(manager: ProjectManager, project: DroideProject, active: Boolean,
                                  onSwitch: () -> Unit, onClose: () -> Unit) {
    val scope = rememberWorkspaceCoroutineScope()
    val fallback = stringResource(R.string.project_delete_failed)
    val changed = stringResource(R.string.project_delete_changed)
    var selection by remember(active) { mutableStateOf<ProjectDeletionSelection?>(null) }
    var failure by remember(active) { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(manager, project, active) {
        if (!active) runSuspendCatching { manager.reviewProjectDeletion(project.id).also { check(it.project == project) { changed } } }
            .onSuccess { selection = it }
            .onFailure { failure = it.message ?: fallback }
    }
    AlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        title = { Text(stringResource(R.string.project_delete_title, project.name)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(when {
                    active -> R.string.project_delete_active
                    selection?.let { it.directoryKey == null } == true -> R.string.project_delete_missing
                    project.treeUri != null -> R.string.project_delete_mirror
                    else -> R.string.project_delete_local
                }))
                if (!active) SelectionContainer { Text(project.rootPath, style = MaterialTheme.typography.bodySmall) }
                if (busy || !active && selection == null && failure == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                failure?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            if (active) {
                TextButton(onClick = onSwitch) { Text(stringResource(R.string.project_delete_switch)) }
            } else {
                Button(
                    enabled = selection != null && !busy,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    onClick = {
                        val reviewed = selection
                        if (reviewed != null && !busy) {
                            busy = true
                            failure = null
                            scope.launch {
                                try {
                                    runSuspendCatching { manager.deleteProject(reviewed) }
                                        .onSuccess { onClose() }
                                        .onFailure { failure = it.message ?: fallback }
                                } finally { busy = false }
                            }
                        }
                    },
                ) { Text(stringResource(R.string.project_delete_confirm)) }
            }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = onClose) { Text(stringResource(R.string.project_delete_cancel)) }
        },
    )
}

@Composable
internal fun ProjectDeletionRetry(manager: ProjectManager, id: String, name: String) {
    val scope = rememberWorkspaceCoroutineScope()
    val fallback = stringResource(R.string.project_delete_failed)
    var busy by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    ListItem(
        headlineContent = { Text(stringResource(R.string.project_delete_pending)) },
        supportingContent = { Column {
            Text(name, style = MaterialTheme.typography.bodySmall)
            failure?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        } },
        trailingContent = {
            TextButton(enabled = !busy, onClick = {
                if (!busy) {
                    busy = true
                    failure = null
                    scope.launch {
                        try { runSuspendCatching { manager.retryProjectDeletion(id) }.onFailure { failure = it.message ?: fallback } }
                        finally { busy = false }
                    }
                }
            }) { Text(stringResource(R.string.project_delete_retry)) }
        },
    )
}
