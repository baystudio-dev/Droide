package com.baystudio.droide.ui

import androidx.compose.ui.res.stringResource
import com.baystudio.droide.R
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import java.security.MessageDigest

// Save only small identifiers for notices the user actually closed. A workspace can
// have many conversations and searches, but none of their views or error text belongs here.
internal class WorkspaceNoticeDismissals {
    private var closed by mutableStateOf<Map<String, String>>(emptyMap())

    fun lastDismissed(slot: String): String? = closed[slot]

    fun dismiss(slot: String, identity: String) {
        closed = LinkedHashMap(closed).apply {
            remove(slot)
            put(slot, identity)
            if (size > 128) remove(keys.first())
        }
    }

    fun clear(slot: String) {
        if (slot in closed) closed = closed - slot
    }

    companion object {
        val Saver = listSaver<WorkspaceNoticeDismissals, String>(
            save = { state -> state.closed.flatMap { (slot, identity) -> listOf(slot, identity) } },
            restore = { saved -> WorkspaceNoticeDismissals().apply {
                closed = saved.chunked(2).associate { (slot, identity) -> slot to identity }
            } },
        )
    }
}

internal val LocalWorkspaceNoticeDismissals = staticCompositionLocalOf<WorkspaceNoticeDismissals?> { null }

@Composable
internal fun WorkspaceNoticeHost(workspace: String, content: @Composable () -> Unit) {
    val dismissals = key(workspace) {
        rememberSaveable(saver = WorkspaceNoticeDismissals.Saver) { WorkspaceNoticeDismissals() }
    }
    CompositionLocalProvider(LocalWorkspaceNoticeDismissals provides dismissals, content = content)
}

/** For replayed workspace state. A null message means the producer observed resolution. */
@Composable
internal fun WorkspaceNotice(
    slot: String,
    message: String?,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    owner: String = "",
    identity: String? = message,
    actions: (@Composable () -> Unit)? = null,
) {
    val dismissals = LocalWorkspaceNoticeDismissals.current
    if (dismissals == null) {
        if (!message.isNullOrBlank()) key(slot, owner) {
            DismissibleNotice(message, identity ?: message, modifier, color, owner, actions)
        }
        return
    }
    val stream = remember(slot, owner) { noticeSlot(slot, owner) }
    val closed = dismissals.lastDismissed(stream)
    val fingerprint = remember(closed, identity) {
        if (closed != null && identity != null) noticeFingerprint(identity) else null
    }
    if (closed != null && closed != fingerprint) SideEffect {
        if (dismissals.lastDismissed(stream) == closed) dismissals.clear(stream)
    }
    if (message.isNullOrBlank()) return
    NoticeRow(message, modifier, color, actions, closed != null && closed == fingerprint) {
        dismissals.dismiss(stream, noticeFingerprint(identity ?: message))
    }
}

internal fun noticeSlot(slot: String, owner: String): String =
    if (owner.isEmpty()) slot else "$slot/${noticeFingerprint(owner)}"

private fun noticeFingerprint(value: String): String =
    MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)).toHexString()

/** A one-shot message can be consumed at its owner. The next operation may emit the same text. */
@Composable
internal fun PendingNotice(pending: MutableState<String?>, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    val message = pending.value?.takeIf { it.isNotBlank() } ?: return
    NoticeRow(message, Modifier, color, actions = null, dismissed = false) {
        if (pending.value == message) pending.value = null
    }
}

@Composable
internal fun DismissibleNotice(
    message: String,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    ownerKey: Any? = null,
    actions: (@Composable () -> Unit)? = null,
    keepActions: Boolean = true,
) = DismissibleNotice(message = message, dismissalKey = message, modifier = modifier,
    color = color, ownerKey = ownerKey, keepActions = keepActions, actions = actions)

@Composable
internal fun DismissibleNotice(
    message: String,
    dismissalKey: Any,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    ownerKey: Any? = null,
    actions: (@Composable () -> Unit)? = null,
    /** Whether the actions stay after the message is dismissed. */
    keepActions: Boolean = true,
) {
    var dismissed by rememberSaveable(ownerKey, dismissalKey) { mutableStateOf(false) }
    if (message.isBlank() || dismissed && !keepActions) return
    NoticeRow(message, modifier, color, actions, dismissed) { dismissed = true }
}

@Composable
private fun NoticeRow(message: String, modifier: Modifier, color: Color, actions: (@Composable () -> Unit)?,
                      dismissed: Boolean, onDismiss: () -> Unit) {
    if (!dismissed) {
        Row(modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(message, Modifier.weight(1f).padding(vertical = 4.dp), style = MaterialTheme.typography.labelSmall,
                color = color)
            actions?.invoke()
            IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Default.Close, stringResource(R.string.ui_dismiss_message), Modifier.size(18.dp))
            }
        }
    } else if (actions != null) {
        Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { actions() }
    }
}

@Composable
internal fun DismissibleSnackbarHost(state: SnackbarHostState, modifier: Modifier = Modifier) {
    SnackbarHost(state, modifier) { data ->
        Snackbar(
            action = data.visuals.actionLabel?.let { label ->
                { TextButton(onClick = data::performAction) { Text(label) } }
            },
            dismissAction = {
                IconButton(onClick = data::dismiss) { Icon(Icons.Default.Close, stringResource(R.string.ui_dismiss_message)) }
            },
        ) { Text(data.visuals.message) }
    }
}
