package com.baystudio.droide.ui

import androidx.compose.ui.res.stringResource
import com.baystudio.droide.R
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.baystudio.droide.core.CMakeAnalysisSelections
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Staging is local UI state. Cancel/Back never saves or enables a selection. */
@Composable
internal fun CMakeAnalysisSelectionDialog(
    status: CMakeAnalysisSelections.Status,
    onDismiss: () -> Unit,
    onSave: suspend (sourcePath: String, configuredBuildPath: String?) -> Unit,
) {
    var source by remember { mutableStateOf(status.selection?.sourceLocalCanonical ?: status.suggestedSourcePath) }
    var configured by remember { mutableStateOf(status.selection?.buildMode == CMakeAnalysisSelections.BuildMode.EXISTING_CONFIGURED) }
    var build by remember { mutableStateOf(status.selection?.configuredBuildLocalCanonical.orEmpty()) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text(stringResource(R.string.ui_cmake_source_and_build)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.ui_save_validates_existing_directories_and_the))
                OutlinedTextField(source, { if (it.length <= CMakeAnalysisSelections.MAX_PATH_CHARS) source = it },
                    label = { Text(stringResource(R.string.ui_source_directory)) }, enabled = !saving, singleLine = true, modifier = Modifier.fillMaxWidth())
                if (status.nestedSourceAmbiguity) Text(stringResource(R.string.ui_the_document_directory_is_a_suggestion_revie), style = MaterialTheme.typography.bodySmall)
                Row {
                    RadioButton(!configured, { configured = false }, enabled = !saving)
                    Text(stringResource(R.string.ui_builtin_documentation_private_session_build), Modifier.padding(top = 12.dp))
                }
                Row {
                    RadioButton(configured, { configured = true }, enabled = !saving)
                    Text(stringResource(R.string.ui_explicit_existing_configured_build), Modifier.padding(top = 12.dp))
                }
                if (configured) {
                    OutlinedTextField(build, { if (it.length <= CMakeAnalysisSelections.MAX_PATH_CHARS) build = it },
                        label = { Text(stringResource(R.string.ui_existing_build_directory)) }, enabled = !saving, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Text(stringResource(R.string.ui_requires_a_regular_cmakecache_txt_associated), style = MaterialTheme.typography.bodySmall)
                } else Text(stringResource(R.string.ui_no_project_build_is_selected_after_explicit), style = MaterialTheme.typography.bodySmall)
                Text(status.message, style = MaterialTheme.typography.bodySmall)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(enabled = !saving && source.isNotBlank() && (!configured || build.isNotBlank()), onClick = {
                saving = true
                error = null
                scope.launch {
                    try { onSave(source, if (configured) build else null); onDismiss() }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (failure: Exception) { error = failure.message ?: "Selection validation failed. The previous selection is unchanged." }
                    finally { saving = false }
                }
            }) { Text(if (saving) stringResource(R.string.ui_validating) else stringResource(R.string.ui_save_selection)) }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !saving) { Text(stringResource(R.string.ui_cancel)) } },
    )
}
