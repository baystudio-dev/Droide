package com.baystudio.droide.ui

import androidx.compose.ui.res.stringResource
import com.baystudio.droide.R
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.baystudio.droide.core.WorktreeManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun IsolatedWorkspacesSheet(manager: WorktreeManager, onDismiss: () -> Unit) {
    val scope = rememberWorkspaceCoroutineScope()
    var workspaces by remember(manager) { mutableStateOf(manager.list()) }
    var name by remember(manager) { mutableStateOf("") }
    var branch by remember(manager) { mutableStateOf("") }
    var busy by remember(manager) { mutableStateOf(false) }
    var status by remember(manager) { mutableStateOf<String?>(null) }
    var reviewing by remember(manager) { mutableStateOf<String?>(null) }
    var reviewText by remember(manager) { mutableStateOf("") }
    var pendingRemove by remember(manager) { mutableStateOf<String?>(null) }

    fun create() {
        val workspaceName = name.trim()
        if (workspaceName.isBlank() || busy) return
        scope.launch {
            busy = true
            try {
                status = manager.create(workspaceName, branch.trim().ifBlank { workspaceName })
                workspaces = manager.list()
                if (status?.startsWith("Isolated workspace ") == true) { name = ""; branch = "" }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { status = "Workspace create failed: ${failure.message}" }
            finally { busy = false }
        }
    }

    fun review(workspace: String) {
        if (busy) return
        scope.launch {
            busy = true
            try {
                reviewText = manager.reviewChanges(workspace)
                reviewing = workspace
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { status = "Review failed: ${failure.message}" }
            finally { busy = false }
        }
    }

    fun remove(workspace: String) {
        if (busy) return
        scope.launch {
            busy = true
            pendingRemove = null
            try {
                status = manager.remove(workspace, force = false)
                workspaces = manager.list()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { status = "Remove refused: ${failure.message}" }
            finally { busy = false }
        }
    }

    Column(Modifier.fillMaxWidth().fillMaxHeight(.86f)) {
        DroidePanelHeader(title = stringResource(R.string.ui_header_isolated_workspaces), onClose = onDismiss)
        Text(stringResource(R.string.ui_create_an_isolated_local_git_workspace_for_p), Modifier.padding(horizontal = 16.dp), color = DroideColors.Muted)
        Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(name, { name = it.take(80) }, Modifier.weight(1f), label = { Text(stringResource(R.string.ui_workspace_name)) }, singleLine = true)
            OutlinedTextField(branch, { branch = it.take(200) }, Modifier.weight(1f), label = { Text(stringResource(R.string.ui_branch_optional)) }, singleLine = true)
        }
        Button(onClick = ::create, enabled = name.isNotBlank() && !busy, modifier = Modifier.padding(horizontal = 16.dp)) {
            Icon(Icons.Default.Add, null); Spacer(Modifier.width(6.dp)); Text(if (busy) stringResource(R.string.ui_creating) else stringResource(R.string.ui_create_isolated_workspace))
        }
        status?.let { DismissibleNotice(it, ownerKey = manager) }
        HorizontalDivider()
        Text(uiString(R.string.ui_existing_isolated_workspaces_x, workspaces.size), Modifier.padding(16.dp), style = MaterialTheme.typography.titleMedium)
        LazyColumn(Modifier.weight(1f)) {
            if (workspaces.isEmpty()) item { Text(stringResource(R.string.ui_none_yet), Modifier.padding(horizontal = 16.dp), color = DroideColors.Muted) }
            items(workspaces, key = { it }) { workspace ->
                ListItem(
                    leadingContent = { Icon(Icons.Default.AccountTree, null) },
                    headlineContent = { Text(workspace) },
                    supportingContent = { Text(".droide/worktrees/$workspace", fontFamily = FontFamily.Monospace) },
                    trailingContent = {
                        Row {
                            TextButton(onClick = { review(workspace) }, enabled = !busy) { Text(stringResource(R.string.ui_review)) }
                            IconButton(onClick = { pendingRemove = workspace }, enabled = !busy) {
                                Icon(Icons.Default.DeleteOutline, uiString(R.string.ui_remove_x, workspace))
                            }
                        }
                    },
                )
            }
        }
    }

    reviewing?.let { workspace ->
        AlertDialog(
            onDismissRequest = { reviewing = null },
            title = { Text(uiString(R.string.ui_review_x, workspace)) },
            text = { Text(reviewText, Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) },
            confirmButton = { TextButton(onClick = { reviewing = null }) { Text(stringResource(R.string.ui_close)) } },
        )
    }
    pendingRemove?.let { workspace ->
        AlertDialog(
            onDismissRequest = { pendingRemove = null },
            title = { Text(stringResource(R.string.ui_remove_isolated_workspace)) },
            text = { Text(uiString(R.string.ui_remove_x_only_if_it_has_no_uncommitted_chang, workspace)) },
            confirmButton = { TextButton(onClick = { remove(workspace) }) { Text(stringResource(R.string.ui_remove)) } },
            dismissButton = { TextButton(onClick = { pendingRemove = null }) { Text(stringResource(R.string.ui_cancel)) } },
        )
    }
}
