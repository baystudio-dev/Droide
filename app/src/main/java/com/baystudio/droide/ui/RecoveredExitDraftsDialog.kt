package com.baystudio.droide.ui

import androidx.compose.ui.res.stringResource
import com.baystudio.droide.R
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.baystudio.droide.core.ExitDraftRecord
import kotlinx.coroutines.launch

/** Shared by AgentPane and the paused Exit dialog, so a full archive is recoverable while fenced. */
@Composable
internal fun RecoveredExitDraftsDialog(uiState: AgentWorkspaceUiState, onDismiss: () -> Unit) {
    val drafts by uiState.recoveredExitDrafts
    val unconfirmedMedia by uiState.unconfirmedExitMediaDrafts
    val busy by uiState.exitDraftOperationBusy
    val loading by uiState.exitDraftLoading
    val frozen by uiState.exitDraftsFrozen
    val error by uiState.exitDraftError
    val notice by uiState.exitDraftNotice
    val input by uiState.input
    val attachments by uiState.attachments
    val importing by uiState.mediaImporting
    val picker by uiState.mediaPickerPending
    val preflight by uiState.preflightJob
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    fun copySavedText(text: String) {
        try {
            clipboard.setText(AnnotatedString(text))
            uiState.exitDraftError.value = null
            uiState.exitDraftNotice.value = "Complete saved text copied to the clipboard. The saved copy is unchanged."
        } catch (_: Exception) {
            uiState.exitDraftError.value = "Could not copy the saved text. The saved copy is unchanged; try again."
        }
    }
    var pendingDelete by remember(uiState) { mutableStateOf<ExitDraftRecord?>(null) }
    var confirmReferencesOnly by remember(uiState) { mutableStateOf<List<ExitDraftRecord>?>(null) }
    val canRestore = !frozen && !busy && !loading && input.isEmpty() && attachments.isEmpty() &&
        !importing && !picker && preflight?.isCompleted != false

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(R.string.ui_saved_unsent_drafts)) },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 460.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(if (frozen) stringResource(R.string.ui_exit_is_paused_delete_selected_saved_copies)
                            else stringResource(R.string.ui_restore_all_message_text_into_an_empty_compo),
                            style = MaterialTheme.typography.bodySmall)
                        if (!frozen && !canRestore && !busy && !loading) Text(stringResource(R.string.ui_empty_the_composer_and_finish_attachments_be), style = MaterialTheme.typography.labelSmall)
                        error?.let { DismissibleNotice(it, color = MaterialTheme.colorScheme.error) }
                        notice?.let { DismissibleNotice(it) }
                        if (loading || busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                        if (unconfirmedMedia.isNotEmpty()) {
                            Text(stringResource(R.string.ui_these_exit_drafts_are_not_confirmed_saved_at), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                            TextButton(enabled = !busy && !loading, onClick = { confirmReferencesOnly = unconfirmedMedia.toList() }) { Text(stringResource(R.string.ui_review_unavailable_attachment_copies)) }
                        }
                        if (!loading && drafts.isEmpty()) Text(stringResource(R.string.ui_no_saved_unsent_drafts))
                    }
                }
                itemsIndexed(drafts, key = { _, draft -> draft.identity }) { index, draft ->
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(uiString(R.string.ui_saved_draft_x_x, index + 1, draft.backend), style = MaterialTheme.typography.titleSmall)
                        draft.session?.let { Text(uiString(R.string.ui_original_session_x, it), style = MaterialTheme.typography.labelSmall) }
                        val preview = exitDraftDisplayPreview(draft.text)
                        Text(if (draft.text.isEmpty()) stringResource(R.string.ui_no_message_text_attachment_metadata_only)
                            else if (preview.length < draft.text.length) uiString(R.string.ui_text_preview_x_of_x_utf_16_units_restore_cop, preview.length, draft.text.length)
                            else uiString(R.string.ui_complete_message_text_x_utf_16_units, draft.text.length), style = MaterialTheme.typography.labelSmall)
                        if (preview.isNotEmpty()) Text(preview, style = MaterialTheme.typography.bodySmall)
                        draft.attachments.forEach { attachment ->
                            Text(exitDraftAttachmentDescription(attachment, System.currentTimeMillis()), style = MaterialTheme.typography.labelSmall)
                            if (attachment.preview.isNotEmpty()) {
                                val attachmentPreview = exitDraftDisplayPreview(attachment.preview, 160)
                                Text("Saved attachment preview${if (attachment.previewTruncated) " (already incomplete at capture)" else ""}: " + attachmentPreview +
                                    if (attachmentPreview.length < attachment.preview.length) " [Display excerpt; ${attachment.preview.length} UTF-16 units saved.]" else "",
                                    style = MaterialTheme.typography.bodySmall)
                                TextButton(onClick = { copySavedText(attachment.preview) }) { Text(stringResource(R.string.ui_copy_full_saved_preview)) }
                            }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            TextButton(enabled = canRestore && draft.text.isNotEmpty(), onClick = { if (uiState.restoreExitDraft(draft)) onDismiss() }) { Text(stringResource(R.string.ui_restore_text_here)) }
                            TextButton(enabled = !busy && !loading, onClick = { pendingDelete = draft }) { Text(stringResource(R.string.ui_delete_saved_copy)) }
                        }
                        HorizontalDivider()
                    }
                }
            }
        },
        confirmButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text(stringResource(R.string.ui_done)) } },
    )

    confirmReferencesOnly?.let { selected ->
        AlertDialog(
            onDismissRequest = { confirmReferencesOnly = null },
            title = { Text(stringResource(R.string.ui_save_attachment_references_only)) },
            text = {
                LazyColumn(Modifier.heightIn(max = 360.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    item { Text(stringResource(R.string.ui_attachment_copies_could_not_be_saved_retry_e)) }
                    error?.let { message -> item { DismissibleNotice(message, color = MaterialTheme.colorScheme.error) } }
                    itemsIndexed(selected) { index, draft ->
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(uiString(R.string.ui_current_draft_x_x_x_utf_16_units, index + 1, draft.backend, draft.text.length))
                            Text(stringResource(R.string.ui_message_preview) + exitDraftDisplayPreview(draft.text), style = MaterialTheme.typography.bodySmall)
                            draft.attachments.forEach { attachment ->
                                Text(exitDraftAttachmentDescription(attachment, System.currentTimeMillis()), style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(enabled = !busy && !loading, onClick = {
                if (uiState.allowReferenceOnlyExitDrafts(selected)) confirmReferencesOnly = null
            }) { Text(stringResource(R.string.ui_allow_reference_only_recovery)) } },
            dismissButton = { TextButton(onClick = { confirmReferencesOnly = null }) { Text(stringResource(R.string.ui_keep_paused)) } },
        )
    }

    pendingDelete?.let { selected ->
        AlertDialog(
            onDismissRequest = { if (!busy) pendingDelete = null },
            title = { Text(stringResource(R.string.ui_delete_this_saved_copy)) },
            text = {
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(uiString(R.string.ui_x_x_utf_16_units_x_attachment_references_pre, selected.backend, selected.text.length, selected.attachments.size))
                    selected.session?.let { Text(uiString(R.string.ui_original_session_x, it), style = MaterialTheme.typography.labelSmall) }
                    Text(stringResource(R.string.ui_message_preview) + exitDraftDisplayPreview(selected.text), style = MaterialTheme.typography.bodySmall)
                    Text(stringResource(R.string.ui_permanently_deletes_only_this_saved_copy_you))
                    error?.let { DismissibleNotice(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                TextButton(enabled = !busy && !loading, onClick = {
                    scope.launch { if (uiState.deleteSavedExitDraft(selected)) pendingDelete = null }
                }) { Text(stringResource(R.string.ui_delete_saved_copy)) }
            },
            dismissButton = { TextButton(enabled = !busy, onClick = { pendingDelete = null }) { Text(stringResource(R.string.ui_keep_saved_copy)) } },
        )
    }
}
