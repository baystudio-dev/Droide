package com.baystudio.droide.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.baystudio.droide.R
import com.baystudio.droide.core.DroideProject
import com.baystudio.droide.core.GitClonePolicy
import com.baystudio.droide.core.ProjectManager
import com.baystudio.droide.core.ProjectTemplateRegistry
import kotlinx.coroutines.launch

 
@Composable
fun ProjectDrawer(
    manager: ProjectManager,
    onPickSaf: () -> Unit,
    onSwitch: (String) -> Unit,
    onCreateProject: suspend (String, String) -> Pair<DroideProject, String?> = { name, template -> manager.createFromTemplate(name, template) },
    onDismiss: (() -> Unit)? = null,
    creationEdits: ProjectCreationEdits? = null,
) {
    val recentProjects by manager.recentProjects.collectAsState()
    val otherProjects by manager.otherProjects.collectAsState()
    val storedProjects by manager.storedProjects.collectAsState()
    val pendingFileDeletions by manager.pendingProjectDeletions.collectAsState()
    val active by manager.activeId.collectAsState()
    val scope = rememberWorkspaceCoroutineScope()
    var showNewProject by rememberSaveable(manager) { mutableStateOf(false) }
    var showCloneProject by remember { mutableStateOf(false) }
    var cloneUrl by remember { mutableStateOf("") }
    var cloneName by remember { mutableStateOf("") }
    var cloneToken by remember { mutableStateOf("") }
    var cloneError by remember { mutableStateOf<String?>(null) }
    var cloning by remember { mutableStateOf(false) }
    var newName by rememberSaveable(manager) { mutableStateOf("") }
    var templateId by rememberSaveable(manager) { mutableStateOf("empty") }
    var templateMenu by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var creating by remember { mutableStateOf(false) }
    var reviewed by remember(manager) { mutableStateOf<List<ProjectCreationEdits.Buffer>?>(null) }
    var submitAfterDecision by rememberSaveable(manager) { mutableStateOf(false) }
    var decisionOpen by rememberSaveable(manager) { mutableStateOf(false) }
    var resolving by remember(manager) { mutableStateOf(false) }
    var closingDecision by remember(manager) { mutableStateOf(false) }
    var continueDecision by remember(manager) { mutableStateOf(false) }
    var decisionError by rememberSaveable(manager) { mutableStateOf<String?>(null) }

    fun showDecision(pending: List<ProjectCreationEdits.Buffer>, submit: Boolean) {
        submitAfterDecision = submit
        showNewProject = false
        reviewed = pending
        decisionError = null
        decisionOpen = true
    }

    fun openOrCreate(submit: Boolean) {
        if (creating) return
        error = null
        val pending = try { creationEdits?.review().orEmpty() } catch (failure: Exception) {
            error = failure.message ?: "Cannot read the editor state"
            return
        }
        if (pending.isNotEmpty()) {
            showDecision(pending, submit)
        } else if (!submit) showNewProject = true
        else {
            creating = true
            scope.launch {
                try {
                    onCreateProject(newName, templateId)
                    showNewProject = false
                    newName = ""
                    templateId = "empty"
                } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                catch (failure: Exception) {
                    error = failure.message ?: "Project creation failed"
                    showNewProject = true
                } finally { creating = false }
            }
        }
    }

    fun resolveEdits(save: Boolean) {
        val edits = creationEdits ?: return
        val pending = reviewed ?: return
        if (resolving || closingDecision) return
        resolving = true
        decisionError = null
        scope.launch {
            try {
                edits.resolve(pending, save)
                continueDecision = true
                closingDecision = true
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (failure: Exception) {
                decisionError = failure.message ?: "Could not finish the editor changes"
                runCatching { edits.review() }.getOrNull()?.let { reviewed = it }
            } finally { resolving = false }
        }
    }
    // After Activity recreation, require a fresh decision for the current buffers.
    LaunchedEffect(decisionOpen) {
        if (decisionOpen && reviewed == null) {
            try {
                val changes = creationEdits?.review().orEmpty()
                if (changes.isNotEmpty() || decisionError != null) reviewed = changes else {
                    decisionOpen = false
                    showNewProject = true
                }
            }
            catch (failure: Exception) { error = failure.message; decisionOpen = false }
        }
    }
    var showOtherProjects by remember { mutableStateOf(false) }
    var showStoredProjects by remember { mutableStateOf(false) }
    var restoringId by remember { mutableStateOf<String?>(null) }
    var restoreError by remember { mutableStateOf<Pair<String, String>?>(null) }
    var projectMenuId by remember { mutableStateOf<String?>(null) }
    var pendingRemoval by remember { mutableStateOf<DroideProject?>(null) }
    var pendingDeletion by remember(manager) { mutableStateOf<DroideProject?>(null) }
    fun requestDeletion(project: DroideProject) {
        projectMenuId = null
        pendingDeletion = project
    }
    var removing by remember { mutableStateOf(false) }
    var removalError by remember { mutableStateOf<String?>(null) }
    var removalNotice by remember { mutableStateOf<Pair<String, DroideProject?>?>(null) }

    Column(Modifier.fillMaxWidth()) {
        DroidePanelHeader(title = stringResource(R.string.ui_projects), onClose = onDismiss)
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(androidx.compose.foundation.rememberScrollState()),
            horizontalArrangement = Arrangement.End,
        ) {
            OutlinedButton(onClick = { showCloneProject = true }) {
                Icon(Icons.Default.CloudDownload, null)
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.ui_clone_git))
            }
            Spacer(Modifier.width(8.dp))
            FilledTonalButton(onClick = { openOrCreate(false) }, enabled = !creating && !decisionOpen) {
                Icon(Icons.Default.Add, null)
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.ui_new_project))
            }
            ProjectCatalogRecoveryEntry(manager)
        }
        if (!showNewProject && !decisionOpen) error?.let { DismissibleNotice(it, color = MaterialTheme.colorScheme.error) }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(stringResource(R.string.ui_recent_projects), style = MaterialTheme.typography.titleSmall)
            TextButton(
                enabled = recentProjects.any { it.id != "default" && it.id != active },
                onClick = {
                    error = null
                    scope.launch {
                        runCatching { manager.clearRecent() }
                            .onFailure { error = it.message ?: "Could not clear recent projects" }
                    }
                },
            ) { Text(stringResource(R.string.ui_clear_recent)) }
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.heightIn(max = 420.dp)) {
            items(recentProjects, key = { "recent:${it.id}" }) { project ->
                ProjectHistoryRow(
                    project = project,
                    active = project.id == active,
                    menuExpanded = projectMenuId == project.id,
                    onMenuExpandedChange = { projectMenuId = if (it) project.id else null },
                    onOpen = { onSwitch(project.id) },
                    onRemoveRecent = if (project.id != "default" && project.id != active) {{
                        projectMenuId = null
                        error = null
                        scope.launch {
                            runCatching { manager.removeFromRecent(project.id) }
                                .onFailure { error = it.message ?: "Could not remove project from Recent" }
                        }
                    }} else null,
                    onRestoreRecent = null,
                    onDeleteProject = if (project.id != "default") ({ requestDeletion(project) }) else null,
                    onRemoveWorkspace = if (project.id != "default" && project.id != active) {{
                        projectMenuId = null
                        removalError = null
                        pendingRemoval = project
                    }} else null,
                )
            }
            if (otherProjects.isNotEmpty()) {
                item(key = "other-header") {
                    TextButton(onClick = { showOtherProjects = !showOtherProjects }, modifier = Modifier.fillMaxWidth()) {
                        Icon(if (showOtherProjects) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null)
                        Spacer(Modifier.width(6.dp))
                        Text(uiString(R.string.ui_other_projects_x, otherProjects.size))
                    }
                }
            }
            if (showOtherProjects) {
                items(otherProjects, key = { "other:${it.id}" }) { project ->
                    ProjectHistoryRow(
                        project = project,
                        active = false,
                        menuExpanded = projectMenuId == project.id,
                        onMenuExpandedChange = { projectMenuId = if (it) project.id else null },
                        onOpen = { onSwitch(project.id) },
                        onRemoveRecent = null,
                        onDeleteProject = { requestDeletion(project) },
                        onRestoreRecent = {
                            projectMenuId = null
                            error = null
                            scope.launch {
                                runCatching { manager.restoreToRecent(project.id) }
                                    .onFailure { error = it.message ?: "Could not restore project to Recent" }
                            }
                        },
                        onRemoveWorkspace = {
                            projectMenuId = null
                            removalError = null
                            pendingRemoval = project
                        },
                    )
                }
            }
            if (storedProjects.isNotEmpty()) {
                item(key = "stored-header") {
                    TextButton(onClick = { showStoredProjects = !showStoredProjects }, modifier = Modifier.fillMaxWidth()) {
                        Icon(if (showStoredProjects) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null)
                        Spacer(Modifier.width(6.dp))
                        Text(uiString(R.string.ui_stored_projects_x, storedProjects.size))
                    }
                }
                if (showStoredProjects) {
                    items(storedProjects, key = { "stored:${it.id}" }) { project ->
                        ListItem(
                            headlineContent = { Text(project.name) },
                            supportingContent = {
                                Column {
                                    Text(project.rootPath.takeLast(56), maxLines = 1)
                                    restoreError?.takeIf { it.first == project.id }?.let {
                                        DismissibleNotice(it.second, color = MaterialTheme.colorScheme.error, ownerKey = project.id)
                                    }
                                }
                            },
                            trailingContent = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    TextButton(enabled = restoringId == null, onClick = {
                                        restoringId = project.id
                                        restoreError = null
                                        scope.launch {
                                            runCatching { manager.restoreWorkspace(project.id) }
                                                .onSuccess { showOtherProjects = true }
                                                .onFailure { restoreError = project.id to (it.message ?: "Could not restore project") }
                                            restoringId = null
                                        }
                                    }) { Text(if (restoringId == project.id) stringResource(R.string.ui_restoring) else stringResource(R.string.ui_restore)) }
                                    IconButton(onClick = { requestDeletion(project) }, enabled = restoringId != project.id) {
                                        Icon(Icons.Default.DeleteOutline, stringResource(R.string.project_delete_action))
                                    }
                                }
                            },
                        )
                    }
                }
            }
            items(pendingFileDeletions.toList(), key = { "delete-pending:${it.first}" }) { (id, name) ->
                ProjectDeletionRetry(manager, id, name)
            }
        }
        OutlinedButton(onClick = onPickSaf, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Default.FolderOpen, null)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.ui_open_folder_from_device))
        }
        Text(
            stringResource(R.string.ui_external_folders_open_through_android_s_fold),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        }
    }

    if (decisionOpen) reviewed?.let { pending ->
        NewProjectChangesPanel(pending.map { it.path }, resolving, closingDecision, decisionError,
            onSave = { resolveEdits(true) }, onDiscard = { resolveEdits(false) },
            onCancel = {
                if (!resolving && !closingDecision) {
                    continueDecision = false
                    closingDecision = true
                }
            },
            onClosed = {
                val proceed = continueDecision
                val submit = submitAfterDecision
                decisionOpen = false
                closingDecision = false
                continueDecision = false
                reviewed = null
                if (proceed) openOrCreate(submit) else if (submit) showNewProject = true
            })
    }

    if (showNewProject) {
        val template = ProjectTemplateRegistry.byId(templateId) ?: ProjectTemplateRegistry.all.first()
        AlertDialog(
            onDismissRequest = { if (!creating) showNewProject = false },
            title = { Text(stringResource(R.string.ui_new_project)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                    OutlinedTextField(
                        value = newName,
                        onValueChange = { newName = it.take(120) },
                        label = { Text(stringResource(R.string.ui_project_name)) },
                        placeholder = { Text(template.name) },
                        singleLine = true,
                        enabled = !creating,
                    )
                    Box {
                        OutlinedButton(onClick = { templateMenu = true }, enabled = !creating) {
                            Text(template.name)
                            Icon(Icons.Default.ArrowDropDown, null)
                        }
                        DropdownMenu(expanded = templateMenu, onDismissRequest = { templateMenu = false }) {
                            ProjectTemplateRegistry.all.forEach { option ->
                                DropdownMenuItem(
                                    text = {
                                        Column {
                                            Text(option.name)
                                            Text(option.description, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    },
                                    onClick = { templateId = option.id; templateMenu = false },
                                )
                            }
                        }
                    }
                    Text(template.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        stringResource(R.string.ui_templates_create_project_files_only_toolchai),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = !creating,
                    onClick = { openOrCreate(true) },
                ) { Text(if (creating) stringResource(R.string.ui_creating) else stringResource(R.string.ui_create)) }
            },
            dismissButton = { TextButton(onClick = { showNewProject = false }, enabled = !creating) { Text(stringResource(R.string.ui_cancel)) } },
        )
    }

    if (showCloneProject) {
        val suggestedName = remember(cloneUrl) { GitClonePolicy.suggestProjectName(cloneUrl) }
        AlertDialog(
            onDismissRequest = {
                if (!cloning) {
                    showCloneProject = false
                    cloneToken = ""
                    cloneError = null
                }
            },
            title = { Text(stringResource(R.string.ui_clone_git_repository)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = cloneUrl,
                        onValueChange = { cloneUrl = it.take(2_000) },
                        label = { Text(stringResource(R.string.ui_repository_url)) },
                        placeholder = { Text("https://github.com/owner/repo.git") },
                        singleLine = true,
                        enabled = !cloning,
                    )
                    OutlinedTextField(
                        value = cloneName,
                        onValueChange = { cloneName = it.take(120) },
                        label = { Text(stringResource(R.string.ui_project_name_optional)) },
                        placeholder = { Text(suggestedName) },
                        singleLine = true,
                        enabled = !cloning,
                    )
                    OutlinedTextField(
                        value = cloneToken,
                        onValueChange = { cloneToken = it.take(4_096) },
                        label = { Text(stringResource(R.string.ui_pat_override_optional)) },
                        supportingText = {
                            Text(stringResource(R.string.ui_github_account_is_used_for_https_urls_a_pat))
                        },
                        singleLine = true,
                        enabled = !cloning,
                        visualTransformation = PasswordVisualTransformation(),
                    )
                    Text(
                        stringResource(R.string.ui_clones_into_a_private_workspace_failed_attem),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    cloneError?.let { DismissibleNotice(it, color = MaterialTheme.colorScheme.error) }
                    if (cloning) LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                Button(
                    enabled = cloneUrl.isNotBlank() && !cloning,
                    onClick = {
                        val url = cloneUrl
                        val name = cloneName
                        val token = cloneToken
                        cloning = true
                        cloneError = null
                        scope.launch {
                            runCatching { manager.cloneFromGit(name, url, token = token.ifBlank { null }) }
                                .onSuccess { project ->
                                    cloneToken = ""
                                    cloneUrl = ""
                                    cloneName = ""
                                    showCloneProject = false
                                    onSwitch(project.id)
                                }
                                .onFailure { throwable ->
                                    cloneToken = ""
                                    cloneError = throwable.message ?: "Clone failed"
                                }
                            cloning = false
                        }
                    },
                ) { Text(if (cloning) stringResource(R.string.ui_cloning) else stringResource(R.string.ui_clone)) }
            },
            dismissButton = {
                TextButton(
                    enabled = !cloning,
                    onClick = { showCloneProject = false; cloneToken = ""; cloneError = null },
                ) { Text(stringResource(R.string.ui_cancel)) }
            },
        )
    }

    pendingDeletion?.let { project ->
        key(manager, project) {
            ProjectDeletionDialog(manager, project, project.id == active,
                onSwitch = { pendingDeletion = null; onSwitch("default") }, onClose = { pendingDeletion = null })
        }
    }

    pendingRemoval?.let { project ->
        AlertDialog(
            onDismissRequest = { if (!removing) pendingRemoval = null },
            title = { Text(stringResource(R.string.ui_remove_workspace)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(uiString(R.string.ui_remove_x_from_droide_s_project_list, project.name))
                    Text(stringResource(R.string.ui_removes_this_project_from_the_list_only_file))
                    Text(stringResource(R.string.ui_you_can_restore_it_later_from_stored_project))
                    if (project.treeUri != null) {
                        Text(
                            stringResource(R.string.ui_the_original_external_folder_is_kept),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (removing) LinearProgressIndicator(Modifier.fillMaxWidth())
                    removalError?.let { DismissibleNotice(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                Button(
                    enabled = !removing,
                    onClick = {
                        removing = true
                        removalError = null
                        scope.launch {
                            runCatching { manager.removeWorkspace(project.id) }
                                .onSuccess { outcome ->
                                    pendingRemoval = null
                                    removalNotice = project.name to outcome
                                }
                                .onFailure { removalError = it.message ?: "Workspace removal failed" }
                            removing = false
                        }
                    },
                ) { Text(if (removing) stringResource(R.string.ui_removing) else stringResource(R.string.ui_remove_workspace_2)) }
            },
            dismissButton = {
                TextButton(enabled = !removing, onClick = { pendingRemoval = null }) { Text(stringResource(R.string.ui_cancel)) }
            },
        )
    }

    removalNotice?.let { (name, outcome) ->
        WorkspaceRemovalNotice(name, outcome) { removalNotice = null }
    }
}

@Composable
internal fun WorkspaceRemovalNotice(name: String, outcome: DroideProject?, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(if (outcome == null) stringResource(R.string.ui_workspace_not_registered) else stringResource(R.string.ui_workspace_removed)) },
        text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (outcome == null) uiString(R.string.ui_x_is_no_longer_registered_in_droide, name)
                    else uiString(R.string.ui_x_was_removed_from_droide_s_project_list, name))
                if (outcome != null) {
                    Text(stringResource(R.string.ui_this_action_does_not_move_or_delete_files_an))
                    Text(stringResource(R.string.ui_find_this_project_under_stored_projects_to_r))
                    Text(stringResource(R.string.ui_original_project_location), style = MaterialTheme.typography.bodySmall)
                    SelectionContainer { Text(outcome.rootPath, style = MaterialTheme.typography.bodySmall) }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.ui_close)) } },
    )
}

@Composable
private fun ProjectHistoryRow(
    project: DroideProject,
    active: Boolean,
    menuExpanded: Boolean,
    onMenuExpandedChange: (Boolean) -> Unit,
    onOpen: () -> Unit,
    onRemoveRecent: (() -> Unit)?,
    onRestoreRecent: (() -> Unit)?,
    onRemoveWorkspace: (() -> Unit)?,
    onDeleteProject: (() -> Unit)?,
) {
    ListItem(
        headlineContent = { Text(project.name) },
        supportingContent = {
            Text(
                if (onRestoreRecent != null) uiString(R.string.ui_not_in_recent_x, project.rootPath.takeLast(48)) else project.rootPath.takeLast(56),
                maxLines = 1,
            )
        },
        trailingContent = {
            Row {
                if (active) Icon(Icons.Default.Check, contentDescription = stringResource(R.string.ui_active_project))
                if (onRemoveRecent != null || onRestoreRecent != null || onRemoveWorkspace != null || onDeleteProject != null) {
                    Box {
                        IconButton(onClick = { onMenuExpandedChange(true) }) {
                            Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.ui_project_actions))
                        }
                        DropdownMenu(expanded = menuExpanded, onDismissRequest = { onMenuExpandedChange(false) }) {
                            onRemoveRecent?.let { action ->
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.ui_remove_from_recent)) },
                                    leadingIcon = { Icon(Icons.Default.History, null) },
                                    onClick = action,
                                )
                            }
                            onRestoreRecent?.let { action ->
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.ui_add_to_recent)) },
                                    leadingIcon = { Icon(Icons.Default.Restore, null) },
                                    onClick = action,
                                )
                            }
                            onRemoveWorkspace?.let { action ->
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.ui_remove_workspace_3)) },
                                    leadingIcon = { Icon(Icons.Default.RemoveCircleOutline, null) },
                                    onClick = action,
                                )
                            }
                            onDeleteProject?.let { action ->
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.project_delete_action), color = MaterialTheme.colorScheme.error) },
                                    leadingIcon = { Icon(Icons.Default.DeleteOutline, null, tint = MaterialTheme.colorScheme.error) },
                                    onClick = action,
                                )
                            }
                        }
                    }
                }
            }
        },
        modifier = Modifier.clickable(onClick = onOpen),
    )
}
