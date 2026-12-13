package com.baystudio.droide.ui

import androidx.compose.ui.res.stringResource
import com.baystudio.droide.R
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.baystudio.droide.core.*
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.delay

/** One workspace history entry point; the builtin protocol archive stays separate from CLI transcripts. */
@Composable
fun AgentHistoryDrawer(
    manager: SessionManager,
    pluginHistory: PluginConversationHistory?,
    selectedBackendId: String,
    selectionEnabled: Boolean,
    onPickDroide: (DroideSession) -> Unit,
    onPickPlugin: (PluginHistorySummary) -> Unit,
    onDismiss: () -> Unit,
    onDroideDeleted: (String) -> Unit = {},
    onPluginDeleted: (PluginHistorySummary) -> Unit = {},
) {
    var tab by rememberSaveable { mutableStateOf(if (selectedBackendId == "droide") 0 else 1) }
    Column(Modifier.fillMaxWidth()) {
        DroidePanelHeader(title = stringResource(R.string.ui_header_agent_history), onClose = onDismiss)
        TabRow(selectedTabIndex = tab) {
            Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text(stringResource(R.string.ui_droide_history)) })
            Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text(stringResource(R.string.ui_plugin_history)) })
        }
        if (!selectionEnabled) Text(
            stringResource(R.string.ui_a_task_is_running_you_can_browse_history_fin),
            Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.bodySmall,
        )
        if (tab == 0) SessionDrawer(manager, onPickDroide, showHeader = false, selectionEnabled = selectionEnabled, onDeleted = onDroideDeleted)
        else if (pluginHistory != null) PluginHistoryDrawer(
            pluginHistory, selectedBackendId.takeUnless { it == "droide" }, selectionEnabled, onPickPlugin, onPluginDeleted,
        )
        else Text(stringResource(R.string.ui_plugin_history_is_unavailable_in_this_worksp), Modifier.padding(16.dp))
    }
}

@Composable
private fun PluginHistoryDrawer(
    history: PluginConversationHistory,
    initialAgentId: String?,
    selectionEnabled: Boolean,
    onPick: (PluginHistorySummary) -> Unit,
    onDeleted: (PluginHistorySummary) -> Unit,
) {
    var filter by rememberSaveable { mutableStateOf(initialAgentId) }
    var query by rememberSaveable { mutableStateOf("") }
    var filterMenu by remember { mutableStateOf(false) }
    var entries by remember(history) { mutableStateOf<List<PluginHistorySummary>>(emptyList()) }
    var cursor by remember(history) { mutableStateOf<PluginHistoryCursor?>(null) }
    var loading by remember(history) { mutableStateOf(false) }
    var actionWorking by remember(history) { mutableStateOf(false) }
    var error by remember(history) { mutableStateOf<String?>(null) }
    var refresh by remember(history) { mutableIntStateOf(0) }
    var olderPages by remember(history) { mutableIntStateOf(0) }
    var deleteTarget by remember(history) { mutableStateOf<PluginHistorySummary?>(null) }
    val scope = rememberWorkspaceCoroutineScope()
    val formatter = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
    val working = loading || actionWorking

    LaunchedEffect(history, filter, query, refresh) {
        loading = true
        error = null
        entries = emptyList()
        cursor = null
        olderPages = 0
        try {
            if (query.isNotEmpty()) delay(180)
            val result = history.listPage(filter, query)
            entries = result.entries
            cursor = result.nextCursor
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (failure: Exception) { error = failure.message ?: "Cannot load saved plugin conversations" }
        finally { loading = false }
    }

    fun olderPage() {
        val next = cursor ?: return
        if (working) return
        val requestedFilter = filter
        val requestedQuery = query
        actionWorking = true
        scope.launchUiCatching(onError = { if (filter == requestedFilter && query == requestedQuery) error = it.message ?: "Cannot load older conversations" }) {
            try {
                val result = history.listPage(requestedFilter, requestedQuery, next)
                if (filter == requestedFilter && query == requestedQuery) {
                    entries = (entries + result.entries).distinctBy { it.id }.takeLast(160)
                    cursor = result.nextCursor
                    olderPages++
                }
            } finally { actionWorking = false }
        }
    }

    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Box {
                TextButton(onClick = { filterMenu = true }) {
                    Text(WorkspaceAgentPluginCatalog.entries.firstOrNull { it.id == filter }?.displayName ?: filter ?: stringResource(R.string.ui_all_plugins))
                    Icon(Icons.Default.ArrowDropDown, stringResource(R.string.ui_filter_plugin_history))
                }
                DropdownMenu(expanded = filterMenu, onDismissRequest = { filterMenu = false }) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.ui_all_plugins)) }, onClick = { filter = null; filterMenu = false })
                    WorkspaceAgentPluginCatalog.entries.forEach { spec ->
                        DropdownMenuItem(text = { Text(spec.displayName) }, onClick = { filter = spec.id; filterMenu = false })
                    }
                }
            }
            IconButton(onClick = { refresh++ }, enabled = !working) { Icon(Icons.Default.Refresh, stringResource(R.string.ui_refresh_plugin_history)) }
        }
        OutlinedTextField(
            value = query, onValueChange = { query = it.take(200) }, modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.ui_search_plugin_history)) }, singleLine = true,
            leadingIcon = { Icon(Icons.Default.Search, null) },
        )
        if (working) LinearProgressIndicator(Modifier.fillMaxWidth())
        error?.let { DismissibleNotice(it, color = MaterialTheme.colorScheme.error) }
        if (olderPages > 0) TextButton(onClick = { refresh++ }, enabled = !working) { Text(stringResource(R.string.ui_latest_conversations)) }
        LazyColumn(Modifier.fillMaxWidth().heightIn(min = 100.dp, max = 420.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(entries, key = { it.id }) { entry ->
                val agentName = WorkspaceAgentPluginCatalog.entries.firstOrNull { it.id == entry.agentId }?.displayName ?: entry.agentId
                ElevatedCard(Modifier.fillMaxWidth()) {
                    Row(Modifier.fillMaxWidth()) {
                        ListItem(
                            headlineContent = { Text(entry.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall) },
                            supportingContent = {
                                Column {
                                    Text(uiString(R.string.ui_x_x_messages, agentName, entry.messageCount), style = MaterialTheme.typography.labelSmall)
                                    Text("${formatter.format(Date(entry.updatedAt))} · ${stringResource(pluginHistoryStatusLabel(entry.status))}", style = MaterialTheme.typography.labelSmall)
                                }
                            },
                            modifier = Modifier.weight(1f).clickable(enabled = selectionEnabled && !working) { onPick(entry) },
                        )
                        IconButton(
                            onClick = { deleteTarget = entry }, enabled = selectionEnabled && !working && entry.status != PluginHistoryStatus.RUNNING,
                        ) { Icon(Icons.Default.Delete, uiString(R.string.ui_delete_plugin_conversation_x, entry.title)) }
                    }
                }
            }
            if (entries.isEmpty() && !working && error == null) item {
                Text(stringResource(R.string.ui_no_saved_plugin_conversations_match_this_fil), style = MaterialTheme.typography.bodySmall)
            }
            if (cursor != null) item {
                TextButton(onClick = { olderPage() }, enabled = !working, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.ui_older_conversations)) }
            }
        }
    }
    deleteTarget?.let { entry ->
        AlertDialog(
            onDismissRequest = { if (!actionWorking) deleteTarget = null },
            title = { Text(stringResource(R.string.ui_delete_saved_conversation)) },
            text = { Text(uiString(R.string.ui_delete_x_from_droide_history_the_cli_s_own_h, entry.title)) },
            confirmButton = {
                TextButton(enabled = selectionEnabled && !actionWorking, onClick = {
                    actionWorking = true
                    scope.launchUiCatching(onError = { error = it.message ?: "Cannot delete saved conversation" }) {
                        try { history.delete(entry.id); onDeleted(entry); deleteTarget = null; refresh++ }
                        finally { actionWorking = false }
                    }
                }) { Text(stringResource(R.string.ui_delete)) }
            },
            dismissButton = { TextButton(enabled = !actionWorking, onClick = { deleteTarget = null }) { Text(stringResource(R.string.ui_cancel)) } },
        )
    }
}
