package com.baystudio.droide.ui

import androidx.compose.ui.res.stringResource
import com.baystudio.droide.R
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** What the user can do next. Nothing has failed, so these are not drawn as errors. */
internal object CliNextStep {
    const val RECOVERY_STARTING = "Pending prompt recovery is starting. Keep this draft and retry."
    const val NOT_RESUMABLE = "This saved conversation has no resumable CLI session. Start a new session to continue working."
    const val REMOVE_BEFORE_CHANGE = "Remove pending inputs before changing the CLI model or Reasoning."
    const val REMOVE_BEFORE_SESSION = "Remove pending inputs before starting a new CLI session."
    const val QUEUE_FULL = "The pending prompt queue is full. Remove an input or wait; this draft was not sent."
    const val INPUTS_PAUSED = "Pending inputs are paused because CLI session, model, Reasoning, or history state changed. " +
        "Review or remove them before continuing."
    private val all = setOf(RECOVERY_STARTING, NOT_RESUMABLE, REMOVE_BEFORE_CHANGE,
        REMOVE_BEFORE_SESSION, QUEUE_FULL, INPUTS_PAUSED)
    operator fun contains(message: String?): Boolean = message in all
}

@Composable
internal fun ExternalAgentConnectionNotice(error: String?, readOnlyReason: String? = null) {
    WorkspaceNotice("agent.connection", remember(error) { error?.take(2_000) }, owner = LocalAgentNoticeOwner.current,
        color = if (error in CliNextStep || error == readOnlyReason) DroideColors.Warning else DroideColors.Error, identity = error)
}

@Composable
internal fun ExternalAgentReasoningMenu(
    expanded: Boolean,
    state: ExternalAgentConversationState,
    busy: Boolean,
    onPick: (String) -> Unit,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit,
) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss,
        modifier = Modifier.widthIn(min = 220.dp, max = 320.dp).heightIn(max = 360.dp)) {
        Text(stringResource(R.string.ui_cli_reasoning), Modifier.padding(horizontal = 12.dp, vertical = 8.dp), style = MaterialTheme.typography.titleSmall)
        ExternalAgentConnectionNotice(state.connectionError)
        if (state.configuration?.reasoningOptions.isNullOrEmpty()) {
            Text(if (busy) stringResource(R.string.ui_loading_cli_configuration) else stringResource(R.string.ui_this_cli_has_not_reported_reasoning_choices),
                Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall)
        }
        state.configuration?.reasoningOptions.orEmpty().forEach { option ->
            DropdownMenuItem(
                text = { Column {
                    Text(option.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (option.description.isNotBlank()) Text(option.description, maxLines = 2,
                        overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall, color = DroideColors.Muted)
                } },
                enabled = !busy,
                trailingIcon = if (state.configuration?.currentReasoningId == option.id) {{ Icon(Icons.Default.Check, null) }} else null,
                onClick = { onPick(option.id) },
            )
        }
        HorizontalDivider(color = DroideColors.Border)
        DropdownMenuItem(text = { Text(if (busy) stringResource(R.string.ui_loading) else stringResource(R.string.ui_refresh_configuration)) }, enabled = !busy, onClick = onRefresh)
    }
}
