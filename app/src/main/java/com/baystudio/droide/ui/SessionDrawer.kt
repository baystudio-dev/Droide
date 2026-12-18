package com.baystudio.droide.ui

import androidx.compose.ui.res.stringResource
import com.baystudio.droide.R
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
import androidx.compose.ui.unit.dp
import com.baystudio.droide.core.DroideSession
import com.baystudio.droide.core.SessionManager
import com.baystudio.droide.core.SessionSummary
import com.baystudio.droide.core.runSuspendCatching

// Local session browser: reopen, fork, and delete durable agent sessions.


@Composable
fun SessionDrawer(
    manager: SessionManager,
    onPick: (DroideSession) -> Unit,
    onDismiss: (() -> Unit)? = null,
    showHeader: Boolean = true,
    selectionEnabled: Boolean = true,
    onDeleted: (String) -> Unit = {},
) {
    var sessions by remember(manager) { mutableStateOf<List<SessionSummary>>(emptyList()) }
    val scope = rememberWorkspaceCoroutineScope()
    var actionError by remember(manager) { mutableStateOf<String?>(null) }
    var working by remember(manager) { mutableStateOf(false) }
    var query by rememberSaveable(manager) { mutableStateOf("") }
    // Deleting a saved conversation is permanent, so it always asks first (same as plugin history).
    var deleteTarget by remember(manager) { mutableStateOf<SessionSummary?>(null) }
    val titleRevision by manager.titleRevision.collectAsState()
    LaunchedEffect(manager, titleRevision) {
        runSuspendCatching { manager.listSummaries() }
            .onSuccess { sessions = it }.onFailure { actionError = it.message ?: "Cannot load saved sessions" }
    }
    // Title search stays in memory: the list is already loaded and small.
    val visible = remember(sessions, query) {
        val needle = query.trim()
        if (needle.isEmpty()) sessions else sessions.filter { it.title.contains(needle, ignoreCase = true) }
    }
    val titles = remember(sessions) { sessions.associate { it.id to it.title } }

    fun runAction(block: suspend () -> Unit) {
        if (working) return
        working = true
        actionError = null
        scope.launchUiCatching(onError = { actionError = it.message ?: "Session action failed" }) {
            try { block() } finally { working = false }
        }
    }
    fun refresh() { runAction { sessions = manager.listSummaries() } }
    fun open(s: SessionSummary) { runAction { onPick(manager.get(s.id) ?: error("This session is no longer available")) } }
    fun fork(s: SessionSummary) {
        runAction {
            checkNotNull(manager.fork(s.id)) { "Cannot fork this session. It needs a complete conversation history." }
            sessions = manager.listSummaries()
        }
    }

    Column(Modifier.fillMaxWidth()) {
        if (showHeader) DroidePanelHeader(title = stringResource(R.string.ui_header_agent_sessions), onClose = onDismiss, actions = {
            IconButton(onClick = { refresh() }, enabled = !working) { Icon(Icons.Default.Refresh, stringResource(R.string.ui_refresh_sessions)) }
        })
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = if (showHeader) 16.dp else 4.dp, top = 12.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            HistorySearchField(query, { query = it.take(200) }, stringResource(R.string.ui_history_search),
                stringResource(R.string.ui_search_droide_history), Modifier.weight(1f))
            if (!showHeader) IconButton(onClick = { refresh() }, enabled = !working) {
                Icon(Icons.Default.Refresh, stringResource(R.string.ui_refresh_droide_history), tint = DroideColors.Muted)
            }
        }
        HistoryProgress(working)
        actionError?.let {
            Box(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) { DismissibleNotice(it, color = MaterialTheme.colorScheme.error) }
        }
        // Keep a viewport while the asynchronous disk read replaces the empty
        // state. A zero-sized lazy list cannot compose its incoming rows.
        LazyColumn(Modifier.fillMaxWidth().heightIn(min = 80.dp, max = 420.dp), contentPadding = PaddingValues(bottom = 8.dp)) {
            items(visible, key = { it.id }) { s ->
                val messages = uiString(R.string.ui_history_messages_x, s.messageCount)
                val fork = s.parentId?.let { parent ->
                    titles[parent]?.let { uiString(R.string.ui_fork_of_x, it) } ?: stringResource(R.string.ui_history_forked)
                }
                val actionable = !working && selectionEnabled
                HistoryEntryRow(
                    title = s.title,
                    time = remember(s.createdAt) { historyTime(s.createdAt) },
                    meta = listOfNotNull(agentModeLabel(s.mode), messages, fork).joinToString(" · "),
                    openEnabled = actionable,
                    onOpen = { open(s) },
                    actionsLabel = uiString(R.string.ui_history_actions_x, s.title),
                    modifier = Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null),
                ) { close ->
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.ui_history_continue)) },
                        leadingIcon = { Icon(Icons.Default.PlayArrow, null) },
                        enabled = actionable,
                        onClick = { close(); open(s) },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.ui_fork)) },
                        leadingIcon = { Icon(Icons.Default.CallSplit, null) },
                        enabled = actionable,
                        onClick = { close(); fork(s) },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.ui_delete), color = MaterialTheme.colorScheme.error) },
                        leadingIcon = { Icon(Icons.Default.DeleteOutline, null, tint = MaterialTheme.colorScheme.error) },
                        enabled = actionable,
                        onClick = { close(); deleteTarget = s },
                    )
                }
            }
            if (visible.isEmpty()) item(key = "empty") {
                Text(
                    stringResource(if (sessions.isEmpty()) R.string.ui_no_saved_sessions else R.string.ui_history_no_match),
                    Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    style = MaterialTheme.typography.bodySmall, color = DroideColors.Muted,
                )
            }
        }
    }
    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text(stringResource(R.string.agent_header_delete_title)) },
            text = { Text(stringResource(R.string.agent_header_delete_droide_body, target.title)) },
            confirmButton = {
                TextButton(enabled = !working && selectionEnabled, onClick = {
                    deleteTarget = null
                    runAction {
                        manager.delete(target.id)
                        onDeleted(target.id)
                        sessions = manager.listSummaries()
                    }
                }) { Text(stringResource(R.string.ui_delete)) }
            },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text(stringResource(R.string.ui_cancel)) } },
        )
    }
}
