package com.baystudio.droide.ui

import androidx.compose.ui.res.stringResource
import com.baystudio.droide.R
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.baystudio.droide.core.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun TerminalExecutionDetails(session: TerminalDiagnosticsSession, onDismiss: () -> Unit) {
    val launches by ExecutionDiagnostics.launches.collectAsState()
    val recording by session.recording.state.collectAsState()
    val scope = rememberCoroutineScope()
    var error by remember(session) { mutableStateOf<String?>(null) }
    var starting by remember(session) { mutableStateOf(false) }
    var consent by remember(session) { mutableStateOf(false) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(stringResource(R.string.ui_execution_details)) },
        text = {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.ui_recent_launch_settings_for_this_workspace_a), style = MaterialTheme.typography.bodySmall)
                val entries = launches.filter { it.workspace == session.diagnosticsWorkspace.absolutePath }.asReversed()
                if (entries.isEmpty()) Text(stringResource(R.string.ui_no_local_launch_metadata_captured_yet))
                entries.forEach { launch ->
                    SelectionContainer { Text(launch.describe(), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
                    HorizontalDivider()
                }
                Text(stringResource(R.string.ui_output_recording), style = MaterialTheme.typography.titleSmall)
                Text(stringResource(R.string.ui_records_future_output_until_stopped_up_to_64), style = MaterialTheme.typography.bodySmall)
                recording.path?.let { path -> SelectionContainer { Text(uiString(R.string.ui_x_x_bytes_written, path, recording.bytes), style = MaterialTheme.typography.bodySmall) } }
                recording.problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (!session.recordingSupported) Text(stringResource(R.string.ui_raw_recording_requires_the_current_source_bu))
                else TextButton(enabled = !starting && !recording.saving, onClick = {
                    if (recording.active) session.recording.stop() else consent = true
                }) { Text(when { recording.active -> "Stop recording"; recording.saving -> "Saving recording…"; starting -> "Starting…"; else -> "Start recording…" }) }
            }
        }, confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ui_done)) } })
    if (consent) AlertDialog(onDismissRequest = { consent = false }, title = { Text(stringResource(R.string.ui_record_terminal_output)) },
        text = { Text(stringResource(R.string.ui_output_can_contain_passwords_tokens_private)) },
        dismissButton = { TextButton(onClick = { consent = false }) { Text(stringResource(R.string.ui_cancel)) } },
        confirmButton = { TextButton(onClick = {
            consent = false; starting = true; error = null
            scope.launch {
                try { session.recording.start() }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { error = "Could not start recording. Check workspace storage." }
                finally { starting = false }
            }
        }) { Text(stringResource(R.string.ui_start_recording)) } })
}
