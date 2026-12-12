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
import com.baystudio.droide.core.CSharpAnalysisSelections
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Staging is local UI state. Cancel/Back never saves or enables a selection. */
@Composable
internal fun CSharpAnalysisSelectionDialog(
    status: CSharpAnalysisSelections.Status,
    onDismiss: () -> Unit,
    onSave: suspend (rootPath: String, mode: CSharpAnalysisSelections.Mode, solutionPath: String?) -> Unit,
) {
    var source by remember { mutableStateOf(status.selection?.rootPath ?: status.suggestedRootPath) }
    var configured by remember { mutableStateOf(status.selection?.mode != CSharpAnalysisSelections.Mode.NATIVE_DIRECTORY_DISCOVERY) }
    var build by remember { mutableStateOf(status.selection?.solutionPath.orEmpty()) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text(stringResource(R.string.ui_c_analysis_selection)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.ui_save_performs_metadata_only_checks_of_the_ex))
                OutlinedTextField(source, { if (it.length <= CSharpAnalysisSelections.MAX_PATH_CHARS) source = it },
                    label = { Text(stringResource(R.string.ui_analysis_directory)) }, enabled = !saving, singleLine = true, modifier = Modifier.fillMaxWidth())
                Text(stringResource(R.string.ui_one_explicit_selection_lasts_until_this_work), style = MaterialTheme.typography.bodySmall)
                Row {
                    RadioButton(!configured, { configured = false }, enabled = !saving)
                    Text(stringResource(R.string.ui_native_recursive_directory_discovery), Modifier.padding(top = 12.dp))
                }
                Row {
                    RadioButton(configured, { configured = true }, enabled = !saving)
                    Text(stringResource(R.string.ui_explicit_existing_sln_or_slnx), Modifier.padding(top = 12.dp))
                }
                if (configured) {
                    OutlinedTextField(build, { if (it.length <= CSharpAnalysisSelections.MAX_PATH_CHARS) build = it },
                        label = { Text(stringResource(R.string.ui_solution_file_sln_or_slnx)) }, enabled = !saving, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Text(stringResource(R.string.ui_the_solution_must_be_a_regular_file_inside_t), style = MaterialTheme.typography.bodySmall)
                } else Text(stringResource(R.string.ui_after_enable_native_recursive_discovery_pref), style = MaterialTheme.typography.bodySmall)
                Text(status.message, style = MaterialTheme.typography.bodySmall)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(enabled = !saving && source.isNotBlank() && (!configured || build.isNotBlank()), onClick = {
                saving = true
                error = null
                scope.launch {
                    try { onSave(source, if (configured) CSharpAnalysisSelections.Mode.EXPLICIT_SOLUTION else CSharpAnalysisSelections.Mode.NATIVE_DIRECTORY_DISCOVERY, if (configured) build else null); onDismiss() }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (failure: Exception) { error = failure.message ?: "Selection validation failed. The previous selection is unchanged." }
                    finally { saving = false }
                }
            }) { Text(if (saving) stringResource(R.string.ui_validating) else stringResource(R.string.ui_save_selection)) }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !saving) { Text(stringResource(R.string.ui_cancel)) } },
    )
}
