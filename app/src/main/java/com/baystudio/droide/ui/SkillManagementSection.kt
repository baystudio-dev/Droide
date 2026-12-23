package com.baystudio.droide.ui

import androidx.compose.ui.res.stringResource
import com.baystudio.droide.R
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.baystudio.droide.core.SkillDocument
import com.baystudio.droide.core.SkillImport
import com.baystudio.droide.core.SkillManagement
import com.baystudio.droide.core.SkillSummary
import com.baystudio.droide.core.runSuspendCatching
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Uses the existing Settings scope and on-demand loading; no work at application startup. */
@Composable
internal fun SkillManagementSection(management: SkillManagement, storageScope: String) {
    val context = LocalContext.current
    val coroutineScope = rememberWorkspaceCoroutineScope()
    var catalog by remember(management, storageScope) { mutableStateOf<List<SkillSummary>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var loaded by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var visibleCount by remember(query) { mutableIntStateOf(20) }
    var editorOpen by remember { mutableStateOf(false) }
    var original by remember { mutableStateOf<SkillDocument?>(null) }
    var removing by remember { mutableStateOf(false) }
    var resources by remember { mutableStateOf<List<String>>(emptyList()) }
    var fileCount by remember { mutableIntStateOf(1) }
    var imported by remember(management, storageScope) { mutableStateOf<SkillImport?>(null) }
    var replacing by remember(management, storageScope) { mutableStateOf<Uri?>(null) }

    fun perform(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        imported = null
        coroutineScope.launchUiCatching(onError = { error = it.message ?: "Skill operation failed" }) {
            try { action() } finally { busy = false }
        }
    }
    suspend fun refresh() { catalog = management.catalog(storageScope); loaded = true }
    LaunchedEffect(management, storageScope) { perform { refresh() } }

    fun importSkills(uri: Uri, replace: Boolean) = perform {
        val result = withContext(Dispatchers.IO) {
            requireNotNull(context.contentResolver.openInputStream(uri)) { "Could not open the selected skill" }.use { management.importFile(it, storageScope, replace) }
        }
        imported = result
        replacing = uri.takeIf { result.existing.isNotEmpty() }
        refresh()
    }
    val importFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importSkills(uri, replace = false)
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(if (storageScope == "user") stringResource(R.string.ui_personal_skills) else stringResource(R.string.ui_project_plugin_skills), Modifier.weight(1f),
                style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            IconButton(enabled = !busy, onClick = { error = null; original = null; resources = emptyList(); editorOpen = true }) { Icon(Icons.Default.Add, stringResource(R.string.ui_create_skill)) }
            IconButton(enabled = !busy, onClick = { importFile.launch(arrayOf("*/*")) }) { Icon(Icons.Default.FileOpen, stringResource(R.string.ui_import_skill)) }
            IconButton(enabled = !busy, onClick = { perform { refresh() } }) { Icon(Icons.Default.Refresh, stringResource(R.string.ui_refresh_skills)) }
        }
        Text(if (storageScope == "user") stringResource(R.string.ui_available_across_your_projects_a_project_ski)
            else stringResource(R.string.ui_saved_in_droide_skills_standard_project_fold), style = MaterialTheme.typography.bodySmall)
        Text(stringResource(R.string.ui_import_skill_md_or_a_zip_containing_one_skil),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(stringResource(R.string.ui_select_skill_name_or_skill_name_in_chat_conn),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.ui_find_skills)) }, singleLine = true)
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        imported?.let { result ->
            result.installed.forEach { Text(stringResource(R.string.skill_imported, it.document.skill.name, it.files), style = MaterialTheme.typography.bodySmall) }
            result.rejected.forEach { Text(stringResource(R.string.skill_not_imported, it), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        }
        val matching = catalog.filter { it.name.contains(query, true) || it.description.contains(query, true) }
        if (loaded && matching.isEmpty()) Text(if (query.isBlank()) stringResource(R.string.ui_no_skills_in_this_scope_yet) else stringResource(R.string.ui_no_matching_skills), style = MaterialTheme.typography.bodyMedium)
        matching.take(visibleCount).forEach { item ->
            key(item.name, item.sourceLabel) {
                Surface(shape = MaterialTheme.shapes.medium, tonalElevation = 1.dp) {
                    Column(Modifier.fillMaxWidth().clickable(enabled = !busy) {
                        perform {
                            val document = management.document(item.name, storageScope)
                            fileCount = management.fileCount(document)
                            // A folder that cannot be listed must not keep its instructions from opening.
                            resources = runSuspendCatching { management.resources(item.name, storageScope) }.getOrDefault(emptyList())
                            original = document
                            editorOpen = true
                        }
                    }.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(item.name, style = MaterialTheme.typography.titleSmall)
                        Text(item.description, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(item.sourceLabel, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        if (matching.size > visibleCount) TextButton(onClick = { visibleCount += 20 }) { Text(stringResource(R.string.ui_show_more)) }
        if (catalog.size >= 160) Text(stringResource(R.string.ui_discovery_is_limited_to_160_skills_narrow_yo), style = MaterialTheme.typography.bodySmall)
    }

    if (editorOpen) key(original?.skill?.name) {
        SkillEditor(original, resources, storageScope, busy, error,
            onDismiss = { if (!busy) { editorOpen = false; error = null } },
            onRemove = { removing = true },
            onSave = { markdown -> perform {
                management.save(markdown, storageScope, original?.version?.sha256)
                editorOpen = false
                refresh()
            } },
        )
    }
    replacing?.let { uri ->
        val names = imported?.existing.orEmpty()
        if (names.isNotEmpty()) AlertDialog(onDismissRequest = { replacing = null }, title = { Text(stringResource(R.string.skill_replace_title)) },
            text = { Text(stringResource(R.string.skill_replace_effect, names.joinToString())) },
            confirmButton = { TextButton(enabled = !busy, onClick = { replacing = null; importSkills(uri, replace = true) }) {
                Text(stringResource(R.string.skill_replace), color = MaterialTheme.colorScheme.error)
            } },
            dismissButton = { TextButton(onClick = { replacing = null }) { Text(stringResource(R.string.ui_cancel)) } },
        )
    }
    if (removing) original?.let { document ->
        AlertDialog(onDismissRequest = { if (!busy) removing = false }, title = { Text(uiString(R.string.ui_remove_x_2, document.skill.name)) },
            text = { Column { Text(stringResource(R.string.skill_remove_effect, fileCount)); error?.let { Text(it, color = MaterialTheme.colorScheme.error) } } },
            confirmButton = { TextButton(enabled = !busy, onClick = { perform {
                management.remove(document.skill.name, storageScope, document.version.sha256)
                removing = false; editorOpen = false; refresh()
            } }) { Text(stringResource(R.string.ui_remove)) } },
            dismissButton = { TextButton(enabled = !busy, onClick = { removing = false }) { Text(stringResource(R.string.ui_cancel)) } },
        )
    }
}

@Composable
private fun SkillEditor(original: SkillDocument?, resources: List<String>, storageScope: String, busy: Boolean, error: String?,
    onDismiss: () -> Unit, onRemove: () -> Unit, onSave: (String) -> Unit) {
    var markdown by rememberSaveable { mutableStateOf(original?.markdown ?: "---\nname: my-skill\ndescription: Describe when to use this skill\n---\n\nWrite the instructions here.\n") }
    val editable = original == null || original.managedScope == storageScope
    val reviewedVersion = rememberSaveable { original?.version?.sha256.orEmpty() }
    val currentVersion = reviewedVersion == original?.version?.sha256.orEmpty()
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(if (original == null) stringResource(R.string.ui_create_skill) else original.skill.name) },
        text = {
            Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!editable) Text(stringResource(if (original?.bundled == true) R.string.skill_built_in else R.string.ui_managed_by_its_project_folder_or_plugin_edit), style = MaterialTheme.typography.bodySmall)
                else Text(uiString(R.string.ui_skill_md_x_use_a_lowercase_name_with_hyphens, storageScope), style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(markdown, { markdown = it }, Modifier.fillMaxWidth(), readOnly = !editable, enabled = !busy,
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace), minLines = 8, maxLines = 16)
                if (resources.isNotEmpty()) {
                    Text(stringResource(R.string.skill_files, resources.size + 1), style = MaterialTheme.typography.labelMedium)
                    Text(resources.take(100).joinToString("\n") + if (resources.size > 100) "\n…" else "",
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
                }
                if (!currentVersion) Text(stringResource(R.string.ui_skill_changed_while_this_form_was_open_close), color = MaterialTheme.colorScheme.error)
                if (original != null && editable) TextButton(enabled = !busy && currentVersion, onClick = onRemove) { Text(stringResource(R.string.ui_remove_skill), color = MaterialTheme.colorScheme.error) }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = { if (editable) TextButton(enabled = !busy && currentVersion && markdown.isNotBlank(), onClick = { onSave(markdown) }) { Text(stringResource(R.string.ui_save)) } },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text(if (editable) stringResource(R.string.ui_cancel) else stringResource(R.string.ui_close)) } },
    )
}
