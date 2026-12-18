package com.baystudio.droide.ui

import androidx.compose.ui.res.stringResource
import com.baystudio.droide.R
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.baystudio.droide.core.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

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
    // A short rise-and-fade on tab change; GPU-only, and only the selected tab is ever composed.
    val reveal = remember { Animatable(1f) }
    val motion = rememberCoroutineScope()
    fun select(next: Int) {
        if (next == tab) return
        tab = next
        motion.launch {
            reveal.snapTo(0f)
            reveal.animateTo(1f, tween(durationMillis = 220, easing = FastOutSlowInEasing))
        }
    }
    Column(Modifier.fillMaxWidth()) {
        DroidePanelHeader(title = stringResource(R.string.ui_header_agent_history), onClose = onDismiss)
        TabRow(
            selectedTabIndex = tab,
            containerColor = Color.Transparent,
            contentColor = DroideColors.Text,
            indicator = { positions ->
                if (tab < positions.size) with(TabRowDefaults) {
                    PrimaryIndicator(Modifier.tabIndicatorOffset(positions[tab]), width = 48.dp, color = DroideColors.Primary)
                }
            },
            divider = { HorizontalDivider(color = DroideColors.Border) },
        ) {
            HistoryTab(stringResource(R.string.ui_history_tab_droide), tab == 0) { select(0) }
            HistoryTab(stringResource(R.string.ui_history_tab_plugins), tab == 1) { select(1) }
        }
        if (!selectionEnabled) Text(
            stringResource(R.string.ui_a_task_is_running_you_can_browse_history_fin),
            Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.bodySmall,
            color = DroideColors.Muted,
        )
        Box(Modifier.fillMaxWidth().graphicsLayer {
            alpha = reveal.value
            translationY = (1f - reveal.value) * 6.dp.toPx()
        }) {
            if (tab == 0) SessionDrawer(manager, onPickDroide, showHeader = false, selectionEnabled = selectionEnabled, onDeleted = onDroideDeleted)
            else if (pluginHistory != null) PluginHistoryDrawer(
                pluginHistory, selectedBackendId.takeUnless { it == "droide" }, selectionEnabled, onPickPlugin, onPluginDeleted,
            )
            else Text(stringResource(R.string.ui_plugin_history_is_unavailable_in_this_worksp), Modifier.padding(16.dp),
                color = DroideColors.Muted)
        }
    }
}

@Composable
private fun HistoryTab(label: String, selected: Boolean, onClick: () -> Unit) {
    Tab(
        selected = selected, onClick = onClick,
        selectedContentColor = DroideColors.Text, unselectedContentColor = DroideColors.Muted,
        text = { Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1) },
    )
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

    val filterLabel = WorkspaceAgentPluginCatalog.entries.firstOrNull { it.id == filter }?.displayName ?: filter
        ?: stringResource(R.string.ui_all_plugins)
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 12.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            HistorySearchField(query, { query = it.take(200) }, stringResource(R.string.ui_history_search),
                stringResource(R.string.ui_search_plugin_history), Modifier.weight(1f))
            Spacer(Modifier.width(8.dp))
            Box {
                Row(
                    Modifier.heightIn(min = 44.dp).clip(HistoryControlShape)
                        .border(1.dp, DroideColors.Border, HistoryControlShape)
                        .clickable(role = Role.Button) { filterMenu = true }
                        .padding(start = 12.dp, end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(filterLabel, Modifier.widthIn(max = 112.dp), style = MaterialTheme.typography.labelLarge,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Icon(Icons.Default.ArrowDropDown, stringResource(R.string.ui_filter_plugin_history), tint = DroideColors.Muted)
                }
                DropdownMenu(expanded = filterMenu, onDismissRequest = { filterMenu = false }) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.ui_all_plugins)) }, onClick = { filter = null; filterMenu = false })
                    WorkspaceAgentPluginCatalog.entries.forEach { spec ->
                        DropdownMenuItem(text = { Text(spec.displayName) }, onClick = { filter = spec.id; filterMenu = false })
                    }
                }
            }
            IconButton(onClick = { refresh++ }, enabled = !working) {
                Icon(Icons.Default.Refresh, stringResource(R.string.ui_refresh_plugin_history), tint = DroideColors.Muted)
            }
        }
        HistoryProgress(working)
        error?.let {
            Box(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) { DismissibleNotice(it, color = MaterialTheme.colorScheme.error) }
        }
        if (olderPages > 0) TextButton(onClick = { refresh++ }, enabled = !working, modifier = Modifier.padding(horizontal = 8.dp)) {
            Text(stringResource(R.string.ui_latest_conversations))
        }
        LazyColumn(Modifier.fillMaxWidth().heightIn(min = 100.dp, max = 420.dp), contentPadding = PaddingValues(bottom = 8.dp)) {
            items(entries, key = { it.id }) { entry ->
                val agentName = WorkspaceAgentPluginCatalog.entries.firstOrNull { it.id == entry.agentId }?.displayName ?: entry.agentId
                val actionable = selectionEnabled && !working
                HistoryEntryRow(
                    title = entry.title,
                    time = remember(entry.updatedAt) { historyTime(entry.updatedAt) },
                    meta = uiString(R.string.ui_x_x_messages, agentName, entry.messageCount),
                    status = if (entry.status == PluginHistoryStatus.COMPLETED) null else stringResource(pluginHistoryStatusLabel(entry.status)),
                    statusColor = when (entry.status) {
                        PluginHistoryStatus.RUNNING -> DroideColors.Primary
                        PluginHistoryStatus.FAILED -> MaterialTheme.colorScheme.error
                        else -> DroideColors.Muted
                    },
                    openEnabled = actionable,
                    onOpen = { onPick(entry) },
                    actionsLabel = uiString(R.string.ui_history_actions_x, entry.title),
                    modifier = Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null),
                ) { close ->
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.ui_history_continue)) },
                        leadingIcon = { Icon(Icons.Default.PlayArrow, null) },
                        enabled = actionable,
                        onClick = { close(); onPick(entry) },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.ui_delete), color = MaterialTheme.colorScheme.error) },
                        leadingIcon = { Icon(Icons.Default.DeleteOutline, null, tint = MaterialTheme.colorScheme.error) },
                        enabled = actionable && entry.status != PluginHistoryStatus.RUNNING,
                        onClick = { close(); deleteTarget = entry },
                    )
                }
            }
            if (entries.isEmpty() && !working && error == null) item(key = "empty") {
                Text(stringResource(R.string.ui_no_saved_plugin_conversations_match_this_fil),
                    Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    style = MaterialTheme.typography.bodySmall, color = DroideColors.Muted)
            }
            if (cursor != null) item(key = "older") {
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
