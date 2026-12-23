package com.baystudio.droide.ui

import androidx.compose.ui.res.stringResource
import com.baystudio.droide.R
import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.baystudio.droide.core.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive

internal data class ExplorerExportActions(
    val open: (String, Boolean) -> Unit,
    val showStatus: (() -> Unit)?,
    val statusLabel: String?,
    val dismissStatus: (() -> Unit)?,
    val statusShown: () -> Unit = {},
)

private data class ExportConfiguration(
    val admission: ExportSourceAdmission,
    val ticket: ExportSourceTicket,
    val workspaceName: String,
    val directory: Boolean,
    val linked: Boolean,
    val format: ExportFormat,
    val names: ExportOutputNames,
    val saveChanges: Boolean? = null,
    val quiescent: Boolean = false,
) {
    val name: String get() = names.selected(format)
}
private data class ExportPickerRequest(val configuration: ExportConfiguration)
private data class ExportPickedDestination(val request: ExportPickerRequest, val uri: Uri, val flags: Int)

/** Job ownership is in ExportController, not this sheet, a tab, or the editor's coroutine scope. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun rememberExplorerExportUi(
    admission: ExportSourceAdmission,
    workspaceName: String,
    safLinked: Boolean,
    saveScope: suspend (String) -> EditorSaveReport,
    captureEditor: () -> Unit,
): ExplorerExportActions {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val resumed = rememberUiResumed()
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val job by ExportController.state.collectAsState()
    val openRequest by ExportController.openRequest.collectAsState()
    var opened by remember { mutableStateOf(false) }
    val acknowledged by ExportController.acknowledged.collectAsState()
    var shownResult by remember { mutableStateOf<String?>(null) }
    var configuration by remember(admission) { mutableStateOf<ExportConfiguration?>(null) }
    var picker by remember { mutableStateOf<ExportPickerRequest?>(null) }
    var destination by remember { mutableStateOf<ExportPickedDestination?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var preflightBlockers by remember(admission) { mutableStateOf<List<String>>(emptyList()) }
    var discardJobId by remember { mutableStateOf<String?>(null) }
    var historyVisible by remember { mutableStateOf(false) }
    var historyLoading by remember { mutableStateOf(false) }
    var previousJobs by remember { mutableStateOf<List<ExportJobState>>(emptyList()) }
    var reviewUri by remember { mutableStateOf<Uri?>(null) }

    fun reviewDestination(id: String) {
        scope.launch {
            try {
                val recorded = ExportController.destinationForReview(context, id)
                check(recorded == null || recorded.scheme == "content") { "Destination record is not a document-provider URI" }
                reviewUri = recorded
                if (reviewUri == null) error = "No destination URI was recorded for this job. If the picker created a file, inspect the folder you selected in your Files app."
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { error = failure.message ?: "Destination record is unavailable; no files were removed" }
        }
    }


    LaunchedEffect(context) {
        try { withContext(Dispatchers.IO) { ExportController.initialize(context) { ensureActive() } } }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { error = failure.message ?: "Previous export status is unavailable; retained data was not removed" }
    }

    fun startPicked(picked: ExportPickedDestination) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                val config = picked.request.configuration
                val prepared = config.admission.prepare(config.ticket, allowDirtySavedVersion = config.saveChanges != true)
                ExportController.start(context, config.admission, prepared, config.format, picked.uri,
                    picked.flags, config.quiescent, outputName = config.name)
                destination = null; configuration = null; error = null; opened = true
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                error = "${failure.message ?: "Export could not start"}. The picker may have created an empty file; inspect the selected destination before trying again."
                destination = null
            } finally { busy = false }
        }
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val request = picker
        picker = null
        if (result.resultCode == Activity.RESULT_OK && result.data?.data != null) {
            if (request == null) {
                error = "This destination belongs to an expired export request. No export was started. The picker may have created an empty file."
                opened = true
            } else {
                destination = ExportPickedDestination(request, checkNotNull(result.data?.data), result.data?.flags ?: 0)
                opened = true
            }
        }
        // Cancellation leaves the original configuration intact; it is not an export success/failure.
    }
    // Returning from DocumentsUI may precede onResume. Do not start a foreground service in background.
    LaunchedEffect(destination, resumed) {
        val selected = destination
        if (selected != null && resumed) startPicked(selected)
    }
    LaunchedEffect(openRequest) { if (openRequest > 0L) opened = true }
    LaunchedEffect(opened) { if (opened) { focus.clearFocus(); keyboard?.hide() } }

    val open: (String, Boolean) -> Unit = { path, directory ->
        if (!ExportRolloutPolicy.newExportsEnabled) {
            configuration = null; opened = true
            error = "New exports are disabled in this build pending Android acceptance. Existing export recovery and history remain available."
        } else if (exportNeedsPriorResolution(job) || busy || picker != null || destination != null) { configuration = null; opened = true }
        else {
            opened = true; error = null; preflightBlockers = emptyList(); busy = true; configuration = null
            scope.launch {
                try {
                    captureEditor()
                    val ticket = admission.ticket(ExportScope(path))
                    val baseName = ExportFileNames.suggested(path, workspaceName)
                    configuration = ExportConfiguration(admission, ticket, workspaceName, directory, safLinked,
                        if (directory) ExportFormat.TAR else ExportFormat.RAW_FILE,
                        ExportOutputNames(baseName))
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) { error = failure.message ?: "Export source is unavailable" }
                finally { busy = false }
            }
        }
    }

    if (opened) DroideModalBottomSheet(
        onDismissRequest = { opened = false },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = DroideColors.Surface,
    ) { dismiss ->
        Column(Modifier.fillMaxWidth().navigationBarsPadding().imePadding()
            .heightIn(max = 650.dp).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp)
            .testTag("explorer-export-sheet"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val config = configuration
            Text(if (config != null) exportScopeTitle(config.ticket.scope.relativePath, config.directory) else stringResource(R.string.ui_export_status),
                style = MaterialTheme.typography.titleLarge)
            if (config != null && job?.terminal != false && job?.retainedCapture != true) {
                Text("${config.workspaceName} · /${config.ticket.scope.relativePath}", style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(R.string.ui_exports_saved_files_in_this_selection_includ),
                    style = MaterialTheme.typography.bodySmall, color = DroideColors.Muted)
                if (config.linked) Text(stringResource(R.string.ui_exports_the_local_copy_not_the_linked_folder), style = MaterialTheme.typography.bodySmall)
                Text(stringResource(R.string.ui_unsynced_cli_files_are_excluded_check_pendin), style = MaterialTheme.typography.bodySmall, color = DroideColors.Muted)
                Text(stringResource(R.string.ui_format), style = MaterialTheme.typography.titleSmall)
                val formats = if (config.directory) listOf(ExportFormat.TAR, ExportFormat.TREE) else listOf(ExportFormat.RAW_FILE, ExportFormat.TAR)
                formats.forEach { format ->
                    Row(Modifier.fillMaxWidth().clickable(enabled = !busy && picker == null) {
                        configuration = config.copy(format = format)
                    }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = config.format == format, onClick = null)
                        Text(when (format) { ExportFormat.RAW_FILE -> "Original file"; ExportFormat.TREE -> "Ordinary folder"; ExportFormat.TAR -> "TAR archive" })
                    }
                }
                Text(when (config.format) {
                    ExportFormat.RAW_FILE -> "File contents only; permissions, ownership and timestamps are not preserved."
                    ExportFormat.TREE -> "Creates a new folder. Symlinks are unsupported; hardlink identity, permissions, ownership and timestamps are not preserved. Use TAR for Linux metadata."
                    ExportFormat.TAR -> "Preserves supported host file metadata and links, not virtual PRoot ownership. ACLs, xattrs and sparse allocation are not preserved; special entries may be rejected."
                }, style = MaterialTheme.typography.bodySmall, color = DroideColors.Muted)
                OutlinedTextField(config.name, { configuration = config.copy(names = config.names.renamed(config.format, it)) },
                    label = { Text(if (config.format == ExportFormat.TREE) stringResource(R.string.ui_folder_name) else stringResource(R.string.ui_file_name)) },
                    modifier = Modifier.fillMaxWidth(), singleLine = true, enabled = !busy && picker == null,
                    isError = !validExportName(config.name))
                if (config.format == ExportFormat.TREE) Text(stringResource(R.string.ui_creates_a_new_folder_at_your_chosen_location), style = MaterialTheme.typography.bodySmall)
                if (config.ticket.dirtyVersions.isNotEmpty()) {
                    Text(uiString(R.string.ui_x_unsaved_editor_buffer_s_in_this_scope, config.ticket.dirtyVersions.size), style = MaterialTheme.typography.titleSmall)
                    listOf(true to "Save scoped changes, then export", false to "Export saved disk version").forEach { (save, label) ->
                        Row(Modifier.fillMaxWidth().clickable(enabled = !busy && picker == null) { configuration = config.copy(saveChanges = save) }, verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(config.saveChanges == save, onClick = null); Text(label, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    Text(stringResource(R.string.ui_exporting_the_saved_version_excludes_unsaved), style = MaterialTheme.typography.bodySmall, color = DroideColors.Muted)
                }
                if (config.ticket.concurrentFileCapture) {
                    Text(stringResource(R.string.ui_other_tasks_can_keep_running_if_this_file_ch), style = MaterialTheme.typography.bodySmall)
                    Text(stringResource(R.string.ui_exports_this_saved_file_only_choose_a_truste), style = MaterialTheme.typography.bodySmall, color = DroideColors.Muted)
                } else {
                    Text(stringResource(R.string.ui_stop_tools_writing_to_this_selection_before), style = MaterialTheme.typography.bodySmall)
                    Row(Modifier.fillMaxWidth().clickable(enabled = !busy && picker == null) { configuration = config.copy(quiescent = !config.quiescent) }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(config.quiescent, onCheckedChange = null)
                        Text(stringResource(R.string.ui_external_tools_will_not_write_during_capture), style = MaterialTheme.typography.bodyMedium)
                    }
                    Text(stringResource(R.string.ui_external_writes_cannot_be_ruled_out_automati), style = MaterialTheme.typography.bodySmall, color = DroideColors.Muted)
                }
                Text(stringResource(R.string.ui_cancelled_or_failed_exports_may_leave_an_emp), style = MaterialTheme.typography.bodySmall, color = DroideColors.Muted)
                if (preflightBlockers.isNotEmpty()) {
                    Text(stringResource(R.string.ui_destination_picker_was_not_opened), style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.testTag("export-preflight-blocked"))
                    preflightBlockers.forEach { blocker ->
                        Text(blocker, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    Text(stringResource(R.string.ui_resolve_these_issues_then_retry_no_tasks_wer),
                        style = MaterialTheme.typography.bodySmall)
                }
                Text(if (config.ticket.concurrentFileCapture) stringResource(R.string.ui_file_readiness_is_checked_again_before_expor) else stringResource(R.string.ui_keep_external_tools_from_writing_to_this_sel),
                    style = MaterialTheme.typography.bodySmall, color = DroideColors.Muted)
                Button(onClick = {
                    busy = true; error = null; preflightBlockers = emptyList()
                    scope.launch {
                        try {
                            ExportRolloutPolicy.requireNewExportEnabled()
                            withContext(Dispatchers.IO) { config.admission.validate(config.ticket) }
                            var sourceTicket = config.ticket
                            if (config.saveChanges == true) {
                                val report = saveScope(config.ticket.scope.relativePath)
                                check(report.ready) { report.continuationFailure()?.second?.message ?: "Scoped save needs attention" }
                                sourceTicket = config.admission.refreshAfterScopedSave(config.ticket, report.savedPaths.toSet())
                                configuration = config.copy(ticket = sourceTicket)
                            }
                            val prepared = config.admission.prepare(sourceTicket, config.saveChanges != true)
                            val request = ExportPickerRequest(config.copy(ticket = prepared))
                            val intent = exportPickerIntent(config.format, config.name, config.ticket.scope.relativePath)
                            val readiness = chooseExportDestinationIfReady(config.admission, prepared) {
                                picker = request
                                launcher.launch(intent)
                            }
                            preflightBlockers = readiness.blockers
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (failure: Exception) { picker = null; error = failure.message ?: "Cannot open export destination" }
                        finally { busy = false }
                    }
                }, enabled = !busy && picker == null && destination == null && (config.ticket.concurrentFileCapture || config.quiescent) && validExportName(config.name) &&
                    (config.ticket.dirtyVersions.isEmpty() || config.saveChanges != null), modifier = Modifier.fillMaxWidth()) {
                    Text(when {
                        picker != null -> "Choosing destination…"
                        preflightBlockers.isNotEmpty() -> "Retry checks and choose destination"
                        else -> "Choose destination and start"
                    })
                }
            } else if (job != null && (job?.terminal == false || job?.retainedCapture == true || (!busy && error == null))) {
                ExportJobSummary(checkNotNull(job))
                if (job?.terminal == true) TextButton(onClick = { reviewDestination(checkNotNull(job).id) }, enabled = !busy) { Text(stringResource(R.string.ui_review_destination)) }
                if (job?.terminal == true && job?.retainedCapture == true) {
                    Text(stringResource(R.string.ui_a_private_capture_is_retained_for_this_job_d), style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(onClick = { discardJobId = checkNotNull(job).id }, enabled = !busy,
                        modifier = Modifier.fillMaxWidth().testTag("discard-export-staging")) { Text(stringResource(R.string.ui_discard_local_export_staging)) }
                }
                if (job?.terminal == false) TextButton(onClick = { ExportController.cancel(checkNotNull(job).id) },
                    enabled = job?.phase != ExportJobPhase.CANCELLING, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.ui_cancel_export)) }
            }
            if (busy || destination != null) { LinearProgressIndicator(Modifier.fillMaxWidth()); Text(if (discardJobId != null) stringResource(R.string.ui_discarding_local_staging) else if (!resumed && destination != null) stringResource(R.string.ui_return_to_this_app_to_start_export) else stringResource(R.string.ui_preparing_export), style = MaterialTheme.typography.bodySmall) }
            TextButton(onClick = {
                historyVisible = !historyVisible
                if (historyVisible) {
                    historyLoading = true
                    scope.launch {
                        try {
                            val snapshot = ExportController.historySnapshot(context)
                            previousJobs = snapshot.jobs.filter { it.id != job?.id }
                            if (snapshot.currentUnreadable || snapshot.unreadableRecords > 0 || snapshot.preservedPointers > 0) {
                                error = (if (snapshot.preservedPointers > 0) "Earlier damaged export metadata is preserved for review. " else "Some export recovery records could not be read. ") +
                                    "Healthy history is shown; all local staging and output are preserved." +
                                    if (snapshot.currentUnreadable) " Current export recovery needs review before starting another export." else ""
                            }
                        }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (failure: Exception) { error = failure.message ?: "Export history could not be read" }
                        finally { historyLoading = false }
                    }
                }
            }, enabled = !historyLoading) { Text(if (historyVisible) stringResource(R.string.ui_hide_previous_exports) else stringResource(R.string.ui_previous_exports)) }
            if (historyVisible) {
                if (historyLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
                else if (previousJobs.isEmpty()) Text(stringResource(R.string.ui_no_previous_export_records), style = MaterialTheme.typography.bodySmall)
                previousJobs.forEach { previous ->
                    HorizontalDivider()
                    Text(previous.sourceLabel.ifBlank { "Previous export" }, style = MaterialTheme.typography.titleSmall)
                    Text(exportPhaseLabel(previous.phase), style = MaterialTheme.typography.bodySmall)
                    if (previous.providerAuthority.isNotBlank()) Text(previous.providerAuthority, style = MaterialTheme.typography.bodySmall, color = DroideColors.Muted)
                    if (previous.detail.isNotBlank()) Text(previous.detail, style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { reviewDestination(previous.id) }) { Text(stringResource(R.string.ui_review_destination)) }
                }
            }
            error?.let { DismissibleNotice(it, color = MaterialTheme.colorScheme.error) }
            TextButton(onClick = dismiss, modifier = Modifier.fillMaxWidth()) { Text(if (job?.terminal == false) stringResource(R.string.ui_minimize) else stringResource(R.string.ui_close)) }
        }
    }
    reviewUri?.let { uri ->
        AlertDialog(
            onDismissRequest = { reviewUri = null },
            title = { Text(stringResource(R.string.ui_export_destination)) },
            text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.ui_this_is_the_recorded_output_document_or_expo))
                SelectionContainer { Text(uri.toString(), style = MaterialTheme.typography.bodySmall) }
            } },
            confirmButton = { TextButton(onClick = {
                try { context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)); reviewUri = null }
                catch (failure: Exception) { error = "Could not open this destination. Review it in your Files app: ${failure.message ?: "access unavailable"}"; reviewUri = null }
            }) { Text(stringResource(R.string.ui_open_destination)) } },
            dismissButton = { TextButton(onClick = { reviewUri = null }) { Text(stringResource(R.string.ui_close)) } },
        )
    }
    discardJobId?.let { selectedId ->
        AlertDialog(
            onDismissRequest = { if (!busy) discardJobId = null },
            title = { Text(stringResource(R.string.ui_discard_local_export_staging_2)) },
            text = { Text(stringResource(R.string.ui_delete_only_droide_s_private_captured_copy_f)) },
            confirmButton = { TextButton(enabled = !busy, onClick = {
                busy = true; error = null
                scope.launch {
                    try {
                        ExportController.discardRetainedCapture(context, selectedId)
                        discardJobId = null
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (failure: Exception) { error = failure.message ?: "Could not discard local staging; retained data needs review"; discardJobId = null }
                    finally { busy = false }
                }
            }) { Text(stringResource(R.string.ui_discard_local_copy)) } },
            dismissButton = { TextButton(enabled = !busy, onClick = { discardJobId = null }) { Text(stringResource(R.string.ui_keep)) } },
        )
    }
    // An outcome that needs no action is told once: it stays here until closed, but never greets a later visit.
    val statusShown: () -> Unit = {
        job?.takeIf { resumed && exportNeedsOnlyOneNotice(it) }?.let { finished ->
            shownResult = finished.resultKey
            ExportController.acknowledge(context, finished)
        }
    }
    if (opened) LaunchedEffect(job?.resultKey, resumed) { statusShown() }
    val current = job
    val result = current?.resultKey
    val visible = current?.takeIf { result == null || result != acknowledged || result == shownResult }
    return ExplorerExportActions(open, if (job != null || configuration != null || error != null) ({ opened = true }) else null,
        visible?.let { exportPhaseLabel(it.phase) },
        if (visible?.terminal == true) ({ shownResult = null; ExportController.acknowledge(context, visible) }) else null,
        statusShown)
}

/** Failed or partial output and a retained private copy stay announced until the user closes them. */
internal fun exportNeedsOnlyOneNotice(job: ExportJobState): Boolean =
    job.phase in setOf(ExportJobPhase.COMPLETED_VERIFIED, ExportJobPhase.CANCELLED) && !job.retainedCapture

internal fun exportNeedsPriorResolution(job: ExportJobState?): Boolean =
    job != null && (!job.terminal || job.retainedCapture)

internal fun exportPhaseLabel(phase: ExportJobPhase): String = when (phase) {
    ExportJobPhase.QUEUED -> "Preparing export"
    ExportJobPhase.CAPTURING -> "Capturing stable copy"
    ExportJobPhase.WRITING -> "Writing export"
    ExportJobPhase.VERIFYING -> "Verifying destination bytes"
    ExportJobPhase.COMPLETED_VERIFIED -> "Completed · bytes verified"
    ExportJobPhase.CANCELLING -> "Cancelling export"
    ExportJobPhase.CANCELLED -> "Export cancelled"
    ExportJobPhase.FAILED -> "Export failed"
    ExportJobPhase.PARTIAL -> "Partial export · incomplete output"
    ExportJobPhase.UNVERIFIED -> "Unverified · integrity not established"
    ExportJobPhase.INTERRUPTED -> "Export interrupted"
}

@Composable
private fun ExportJobSummary(job: ExportJobState) {
    Text(exportPhaseLabel(job.phase), style = MaterialTheme.typography.titleMedium)
    if (job.sourceLabel.isNotBlank()) Text(job.sourceLabel, style = MaterialTheme.typography.bodyMedium)
    if (job.providerAuthority.isNotBlank()) Text(uiString(R.string.ui_destination_provider_x, job.providerAuthority), style = MaterialTheme.typography.bodySmall, color = DroideColors.Muted)
    if (job.createdCount > 0) Text(uiString(R.string.ui_x_destination_object_s_recorded_for_this_job, job.createdCount), style = MaterialTheme.typography.bodySmall)
    Text(uiString(R.string.ui_x_entries_x_bytes, job.entries, job.bytes), style = MaterialTheme.typography.bodyMedium)
    if (!job.terminal) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (job.detail.isNotBlank()) Text(job.detail, style = MaterialTheme.typography.bodySmall)
    Text(stringResource(R.string.ui_closing_this_sheet_does_not_cancel_the_job_o), style = MaterialTheme.typography.bodySmall, color = DroideColors.Muted)
    if (job.phase == ExportJobPhase.CANCELLING) Text(stringResource(R.string.ui_a_provider_operation_may_take_time_to_return), style = MaterialTheme.typography.bodySmall)
    if (job.phase == ExportJobPhase.COMPLETED_VERIFIED) Text(stringResource(R.string.ui_exported_contents_verified_the_selected_form), style = MaterialTheme.typography.bodySmall)
    if (job.terminal && job.phase != ExportJobPhase.COMPLETED_VERIFIED) Text(stringResource(R.string.ui_check_the_destination_for_partial_files_to_r), style = MaterialTheme.typography.bodySmall)
}
