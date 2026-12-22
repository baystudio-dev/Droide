package com.baystudio.droide.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.baystudio.droide.R
import com.baystudio.droide.core.DroideProject
import com.baystudio.droide.core.GitClonePolicy
import com.baystudio.droide.core.ProjectManager
import com.baystudio.droide.core.ProjectNotOpenedException
import com.baystudio.droide.core.ProjectTemplateRegistry
import com.baystudio.droide.core.ThemeFileIcons
import com.baystudio.droide.core.runSuspendCatching
import kotlinx.coroutines.launch
import java.net.URLDecoder

 
// Panel proyek opsi B: alus, enteng, gak ngelag. Dibukak ae wes marem. Josjisss rek.
@Composable
fun ProjectDrawer(
    manager: ProjectManager,
    onPickSaf: () -> Unit,
    onSwitch: (String) -> Unit,
    onCreateProject: suspend (String, String) -> Pair<DroideProject, String?> = { name, template -> manager.createFromTemplate(name, template) },
    onDismiss: (() -> Unit)? = null,
    creationEdits: ProjectCreationEdits? = null,
    onCloneProject: suspend (String, String, String?) -> DroideProject = { name, url, token -> manager.cloneFromGit(name, url, token = token) },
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
    // Not saved on purpose: the creation survives rotation, and a restored form would offer a second one.
    var submitted by remember(manager) { mutableStateOf<Pair<String, String>?>(null) }
    val creating = submitted != null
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
        if (submitted != null) return
        error = null
        val pending = try { creationEdits?.review().orEmpty() } catch (failure: Exception) {
            error = failure.message ?: "Cannot read the editor state"
            return
        }
        if (pending.isNotEmpty()) {
            showDecision(pending, submit)
        } else if (!submit) showNewProject = true
        else {
            val request = newName to templateId
            submitted = request
            showNewProject = false
            newName = ""
            templateId = "empty"
            scope.launch {
                try { onCreateProject(request.first, request.second) }
                catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                catch (failure: Exception) {
                    error = failure.message ?: "Project creation failed"
                    // A registered project is opened from the list; creating it again would only duplicate it.
                    if (failure !is ProjectNotOpenedException) {
                        newName = request.first
                        templateId = request.second
                        showNewProject = true
                    }
                } finally { submitted = null }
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

    val activeProject = (recentProjects + otherProjects).firstOrNull { it.id == active }
    val recentOthers = recentProjects.filter { it.id != active }
    val icons = LocalWorkbenchArt.current?.icons
    fun removeFromRecent(project: DroideProject) {
        projectMenuId = null
        error = null
        scope.launch {
            runCatching { manager.removeFromRecent(project.id) }
                .onFailure { error = it.message ?: "Could not remove project from Recent" }
        }
    }
    fun restoreToRecent(project: DroideProject) {
        projectMenuId = null
        error = null
        scope.launch {
            runCatching { manager.restoreToRecent(project.id) }
                .onFailure { error = it.message ?: "Could not restore project to Recent" }
        }
    }
    fun removeWorkspace(project: DroideProject) {
        projectMenuId = null
        removalError = null
        pendingRemoval = project
    }
    // Default stays registered; the open project is removed only after switching away from it.
    fun recentActions(project: DroideProject): ProjectMenuActions {
        val removable = project.id != "default" && project.id != active
        return ProjectMenuActions(
            removeRecent = if (removable) ({ removeFromRecent(project) }) else null,
            removeWorkspace = if (removable) ({ removeWorkspace(project) }) else null,
            deleteProject = if (project.id != "default") ({ requestDeletion(project) }) else null,
        )
    }
    fun menuToggle(project: DroideProject): (Boolean) -> Unit = { projectMenuId = if (it) project.id else null }

    Column(Modifier.fillMaxWidth()) {
        DroidePanelHeader(title = stringResource(R.string.ui_projects), onClose = onDismiss)
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            activeProject?.let { project ->
                CurrentProjectHeader(project, recentActions(project), projectMenuId == project.id, menuToggle(project))
                HorizontalDivider(color = DroideColors.Border)
            }
            if (!showNewProject && !decisionOpen) error?.let {
                Box(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) { DismissibleNotice(it, color = MaterialTheme.colorScheme.error) }
            }
            if (recentOthers.isNotEmpty()) {
                ProjectSectionHeader(stringResource(R.string.ui_recent_projects), recentOthers.size) {
                    TextButton(
                        enabled = recentProjects.any { it.id != "default" && it.id != active },
                        colors = ButtonDefaults.textButtonColors(contentColor = DroideColors.Muted),
                        onClick = {
                            error = null
                            scope.launch {
                                runCatching { manager.clearRecent() }
                                    .onFailure { error = it.message ?: "Could not clear recent projects" }
                            }
                        },
                    ) { Text(stringResource(R.string.ui_clear_recent), maxLines = 1) }
                }
                Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    recentOthers.chunked(2).forEach { pair ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            pair.forEach { project ->
                                RecentProjectTile(project, icons, recentActions(project), projectMenuId == project.id,
                                    menuToggle(project), onOpen = { onSwitch(project.id) }, modifier = Modifier.weight(1f))
                            }
                            if (pair.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
            if (otherProjects.isNotEmpty() || storedProjects.isNotEmpty()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp)) {
                    if (otherProjects.isNotEmpty()) ProjectGroupToggle(stringResource(R.string.ui_other_projects),
                        otherProjects.size, showOtherProjects, Modifier.weight(1f)) { showOtherProjects = !showOtherProjects }
                    if (storedProjects.isNotEmpty()) ProjectGroupToggle(stringResource(R.string.ui_stored_projects),
                        storedProjects.size, showStoredProjects, Modifier.weight(1f)) { showStoredProjects = !showStoredProjects }
                }
            }
            ProjectGroupReveal(showOtherProjects && otherProjects.isNotEmpty()) {
                ProjectSectionHeader(stringResource(R.string.ui_other_projects), otherProjects.size)
                otherProjects.forEach { project ->
                    key("other:${project.id}") {
                        ProjectListRow(project, icons, onOpen = { onSwitch(project.id) }) {
                            ProjectMenuButton(
                                ProjectMenuActions(
                                    restoreRecent = { restoreToRecent(project) },
                                    removeWorkspace = { removeWorkspace(project) },
                                    deleteProject = { requestDeletion(project) },
                                ),
                                projectMenuId == project.id, menuToggle(project),
                            )
                        }
                    }
                }
            }
            ProjectGroupReveal(showStoredProjects && storedProjects.isNotEmpty()) {
                ProjectSectionHeader(stringResource(R.string.ui_stored_projects), storedProjects.size)
                storedProjects.forEach { project ->
                    key("stored:${project.id}") {
                        ProjectListRow(project, icons, onOpen = null,
                            notice = restoreError?.takeIf { it.first == project.id }?.second) {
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
                                Icon(Icons.Default.DeleteOutline, stringResource(R.string.project_delete_action), tint = DroideColors.Muted)
                            }
                        }
                    }
                }
            }
            pendingFileDeletions.toList().forEach { (id, name) ->
                key("delete-pending:$id") { ProjectDeletionRetry(manager, id, name) }
            }
            Box(Modifier.padding(horizontal = 8.dp)) { ProjectCatalogRecoveryEntry(manager) }
            Spacer(Modifier.height(8.dp))
        }
        HorizontalDivider(color = DroideColors.Border)
        Row(
            Modifier.fillMaxWidth().padding(start = 6.dp, end = 16.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                ProjectBarAction(Icons.Default.CloudDownload, stringResource(R.string.ui_clone_git)) { showCloneProject = true }
                ProjectBarAction(Icons.Default.FolderOpen, stringResource(R.string.ui_open_folder), onPickSaf)
            }
            Spacer(Modifier.width(8.dp))
            Button(onClick = { openOrCreate(false) }, enabled = !creating && !decisionOpen,
                contentPadding = PaddingValues(start = 14.dp, end = 18.dp)) {
                Icon(Icons.Default.Add, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.ui_new_project), maxLines = 1)
            }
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

    if (showNewProject || creating) {
        val (shownName, shownTemplate) = submitted ?: (newName to templateId)
        val template = ProjectTemplateRegistry.byId(shownTemplate) ?: ProjectTemplateRegistry.all.first()
        AlertDialog(
            onDismissRequest = { if (!creating) showNewProject = false },
            title = { Text(stringResource(R.string.ui_new_project)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                    OutlinedTextField(
                        value = shownName,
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
                            runSuspendCatching { onCloneProject(name, url, token.ifBlank { null }) }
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

private class ProjectMenuActions(
    val removeRecent: (() -> Unit)? = null,
    val restoreRecent: (() -> Unit)? = null,
    val removeWorkspace: (() -> Unit)? = null,
    val deleteProject: (() -> Unit)? = null,
) {
    val any: Boolean get() = removeRecent != null || restoreRecent != null || removeWorkspace != null || deleteProject != null
}

private val ProjectTileShape = RoundedCornerShape(12.dp)
private val ProjectMotionSpring = spring<Float>(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow)

/** Expands and collapses a project group with a short, non-bouncy reveal. */
@Composable
private fun ProjectGroupReveal(visible: Boolean, content: @Composable ColumnScope.() -> Unit) {
    AnimatedVisibility(
        visible = visible,
        enter = expandVertically(spring(stiffness = Spring.StiffnessMediumLow)) + fadeIn(tween(160)),
        exit = shrinkVertically(spring(stiffness = Spring.StiffnessMedium)) + fadeOut(tween(110)),
    ) { Column(Modifier.fillMaxWidth(), content = content) }
}

@Composable
private fun projectPathStyle(): TextStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)

/** The picked device folder for external projects; projects created in Droide have no device path to show. */
internal fun projectDeviceFolder(project: DroideProject): String? = project.treeUri?.let(::deviceFolderLabel)

internal fun deviceFolderLabel(treeUri: String): String? {
    val authority = treeUri.substringAfter("://", "").substringBefore('/')
    val encoded = treeUri.substringAfter("/tree/", "").substringBefore('/')
    if (encoded.isEmpty()) return null
    val documentId = runCatching { URLDecoder.decode(encoded, Charsets.UTF_8.name()) }.getOrNull() ?: return null
    if (documentId.startsWith("raw:")) {
        return documentId.removePrefix("raw:").trim('/').removePrefix("storage/emulated/0/").ifEmpty { null }
    }
    if (authority != "com.android.externalstorage.documents") return null
    val volume = documentId.substringBefore(':', "")
    val path = documentId.substringAfter(':').trim('/')
    return when {
        volume.isEmpty() -> path.ifEmpty { null }
        volume == "primary" -> path.ifEmpty { "/" }
        else -> if (path.isEmpty()) volume else "$volume/$path"
    }
}

@Composable
private fun ProjectLocation(project: DroideProject, modifier: Modifier = Modifier) {
    val device = remember(project.treeUri) { projectDeviceFolder(project) }
    when {
        device != null -> Text(device, modifier, style = projectPathStyle(), color = DroideColors.Muted,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        else -> Text(
            stringResource(if (project.treeUri != null) R.string.ui_project_device_folder else R.string.ui_project_droide_storage),
            modifier, style = MaterialTheme.typography.bodySmall, color = DroideColors.Muted,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ProjectMenuButton(actions: ProjectMenuActions, expanded: Boolean, onExpandedChange: (Boolean) -> Unit) {
    if (!actions.any) return
    Box {
        IconButton(onClick = { onExpandedChange(true) }) {
            Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.ui_project_actions), tint = DroideColors.Muted)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { onExpandedChange(false) }) {
            actions.removeRecent?.let { action ->
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.ui_remove_from_recent)) },
                    leadingIcon = { Icon(Icons.Default.History, null) },
                    onClick = action,
                )
            }
            actions.restoreRecent?.let { action ->
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.ui_add_to_recent)) },
                    leadingIcon = { Icon(Icons.Default.Restore, null) },
                    onClick = action,
                )
            }
            actions.removeWorkspace?.let { action ->
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.ui_remove_workspace_3)) },
                    leadingIcon = { Icon(Icons.Default.RemoveCircleOutline, null) },
                    onClick = action,
                )
            }
            actions.deleteProject?.let { action ->
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.project_delete_action), color = MaterialTheme.colorScheme.error) },
                    leadingIcon = { Icon(Icons.Default.DeleteOutline, null, tint = MaterialTheme.colorScheme.error) },
                    onClick = action,
                )
            }
        }
    }
}

@Composable
private fun CurrentProjectHeader(
    project: DroideProject,
    actions: ProjectMenuActions,
    menuExpanded: Boolean,
    onMenuExpandedChange: (Boolean) -> Unit,
) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, top = 14.dp, end = 4.dp, bottom = 14.dp)) {
        Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
            Text(stringResource(R.string.ui_project_open_now), style = MaterialTheme.typography.labelMedium,
                color = DroideColors.Primary)
            Text(project.name, Modifier.padding(top = 2.dp), style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            ProjectLocation(project, Modifier.padding(top = 2.dp))
        }
        ProjectMenuButton(actions, menuExpanded, onMenuExpandedChange)
    }
}

@Composable
private fun ProjectSectionHeader(title: String, count: Int, action: @Composable RowScope.() -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.labelLarge,
            color = DroideColors.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.width(8.dp))
        Text(count.toString(), style = projectPathStyle(), color = DroideColors.Muted)
        Spacer(Modifier.weight(1f))
        action()
    }
}

@Composable
private fun RecentProjectTile(
    project: DroideProject,
    icons: ThemeFileIcons?,
    actions: ProjectMenuActions,
    menuExpanded: Boolean,
    onMenuExpandedChange: (Boolean) -> Unit,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.97f else 1f, ProjectMotionSpring, label = "projectTilePress")
    // A neutral tint keeps tiles visible on every theme's sheet colour.
    Box(
        modifier.graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(ProjectTileShape).background(DroideColors.Text.copy(alpha = 0.06f))
            .clickable(interactionSource = interaction, indication = LocalIndication.current, onClick = onOpen),
    ) {
        Column(Modifier.fillMaxWidth().padding(start = 14.dp, top = 14.dp, end = 14.dp, bottom = 12.dp)) {
            FolderIconWithPack(project.rootPath, icons, 20.dp)
            Spacer(Modifier.height(18.dp))
            Text(project.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            ProjectLocation(project, Modifier.padding(top = 2.dp))
        }
        Box(Modifier.align(Alignment.TopEnd)) { ProjectMenuButton(actions, menuExpanded, onMenuExpandedChange) }
    }
}

@Composable
private fun ProjectGroupToggle(label: String, count: Int, expanded: Boolean, modifier: Modifier, onToggle: () -> Unit) {
    TextButton(
        onClick = onToggle,
        modifier = modifier,
        colors = ButtonDefaults.textButtonColors(contentColor = DroideColors.Text),
        contentPadding = PaddingValues(horizontal = 8.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.width(6.dp))
            Text(count.toString(), style = projectPathStyle(), color = DroideColors.Muted)
            val turn by animateFloatAsState(if (expanded) 180f else 0f, ProjectMotionSpring, label = "projectGroupChevron")
            Icon(Icons.Default.ExpandMore, null,
                Modifier.padding(start = 2.dp).size(18.dp).graphicsLayer { rotationZ = turn }, tint = DroideColors.Muted)
        }
    }
}

@Composable
private fun ProjectListRow(
    project: DroideProject,
    icons: ThemeFileIcons?,
    onOpen: (() -> Unit)?,
    notice: String? = null,
    trailing: @Composable RowScope.() -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp)
                .then(if (onOpen != null) Modifier.clickable(onClick = onOpen) else Modifier)
                .padding(start = 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FolderIconWithPack(project.rootPath, icons, 20.dp)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                Text(project.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                ProjectLocation(project, Modifier.padding(top = 2.dp))
            }
            trailing()
        }
        notice?.let {
            Box(Modifier.padding(start = 50.dp, end = 16.dp, bottom = 8.dp)) {
                DismissibleNotice(it, color = MaterialTheme.colorScheme.error, ownerKey = project.id)
            }
        }
    }
}

@Composable
private fun ProjectBarAction(icon: ImageVector, label: String, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        colors = ButtonDefaults.textButtonColors(contentColor = DroideColors.Text),
        contentPadding = PaddingValues(horizontal = 10.dp),
    ) {
        Icon(icon, null, Modifier.size(18.dp), tint = DroideColors.Muted)
        Spacer(Modifier.width(6.dp))
        Text(label, maxLines = 1)
    }
}
