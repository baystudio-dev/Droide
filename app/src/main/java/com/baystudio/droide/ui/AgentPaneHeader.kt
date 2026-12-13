package com.baystudio.droide.ui

import android.text.format.DateUtils
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.baystudio.droide.R
import com.baystudio.droide.core.DroideSession
import com.baystudio.droide.core.PluginConversationHistory
import com.baystudio.droide.core.PluginHistoryStatus
import com.baystudio.droide.core.PluginHistorySummary
import com.baystudio.droide.core.SessionManager
import com.baystudio.droide.core.SessionSummary
import com.baystudio.droide.core.WorkspaceAgentPluginCatalog
import com.baystudio.droide.core.runSuspendCatching

/** History operations shared by the header session switcher and the full history sheet, so both behave the same. */
@Stable
class AgentHistoryActions(
    val pickDroide: (DroideSession) -> Unit,
    val pickPlugin: (PluginHistorySummary) -> Unit,
    val droideDeleted: (String) -> Unit,
    val pluginDeleted: (PluginHistorySummary) -> Unit,
)

internal enum class AgentHeaderStatus(@StringRes val label: Int) {
    READY(R.string.agent_header_status_ready),
    WORKING(R.string.agent_header_status_working),
    ATTENTION(R.string.agent_header_status_attention),
    SETUP(R.string.agent_header_status_setup),
}

private val AgentHeaderStatus.color: Color
    get() = when (this) {
        AgentHeaderStatus.READY -> DroideColors.Success
        AgentHeaderStatus.WORKING -> DroideColors.Warning
        AgentHeaderStatus.ATTENTION -> DroideColors.Error
        AgentHeaderStatus.SETUP -> DroideColors.Muted
    }

/** Provider brand shown for a CLI plugin; null keeps the neutral agent mark. */
internal fun agentPluginBrandProvider(agentId: String): String? = when (agentId) {
    "claude" -> "anthropic"
    "codex" -> "openai"
    "gemini" -> "gemini"
    "copilot" -> "github-copilot"
    "deepseek" -> "deepseek"
    else -> null
}

internal fun agentPluginDisplayName(agentId: String): String =
    WorkspaceAgentPluginCatalog.entries.firstOrNull { it.id == agentId }?.displayName ?: agentId

@StringRes
internal fun pluginHistoryStatusLabel(status: PluginHistoryStatus): Int = when (status) {
    PluginHistoryStatus.RUNNING -> R.string.plugin_history_status_running
    PluginHistoryStatus.COMPLETED -> R.string.plugin_history_status_completed
    PluginHistoryStatus.STOPPED -> R.string.plugin_history_status_stopped
    PluginHistoryStatus.FAILED -> R.string.plugin_history_status_failed
    PluginHistoryStatus.INTERRUPTED -> R.string.plugin_history_status_interrupted
}

@Composable
private fun AgentMark(pluginId: String?, size: Int) {
    val brand = pluginId?.let(::agentPluginBrandProvider)
    when {
        pluginId == null -> Icon(painterResource(R.drawable.ic_stat_droide), null, Modifier.size((size + 4).dp), tint = DroideColors.Text)
        brand != null -> ProviderBrandMark(brand, null, size.dp, foreground = DroideColors.Text)
        else -> Icon(Icons.Default.SmartToy, null, Modifier.size(size.dp), tint = DroideColors.Text)
    }
}

/** Droide or plugin mark with a status dot; the dot's meaning is exposed as the avatar description. */
@Composable
internal fun AgentHeaderAvatar(pluginId: String?, status: AgentHeaderStatus, modifier: Modifier = Modifier) {
    val statusLabel = stringResource(status.label)
    Box(modifier.size(32.dp).semantics { contentDescription = statusLabel }) {
        Surface(
            Modifier.size(30.dp).align(Alignment.Center),
            shape = RoundedCornerShape(9.dp),
            color = DroideColors.Surface2,
            border = BorderStroke(1.dp, DroideColors.Border),
        ) {
            Box(contentAlignment = Alignment.Center) { AgentMark(pluginId, 17) }
        }
        Box(
            Modifier.align(Alignment.BottomEnd).size(11.dp).clip(CircleShape).background(DroideColors.Surface)
                .padding(2.dp).clip(CircleShape).background(status.color),
        )
    }
}

/**
 * Agent pane header: avatar with status, a tappable session title that opens [titleMenu], the pane [actions] and close.
 * One row; actions scroll inside their own budget so close stays reachable on narrow panes.
 */
@Composable
internal fun AgentPaneHeader(
    title: String,
    subtitle: String,
    subtitleBusy: Boolean,
    status: AgentHeaderStatus,
    pluginId: String?,
    onTitleClick: () -> Unit,
    onClose: (() -> Unit)?,
    titleMenu: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val closeWidth = if (onClose != null) 44.dp else 0.dp
        val titleBudget = minOf(120.dp, maxWidth * .38f)
        val actionsBudget = (maxWidth - 14.dp - 42.dp - closeWidth - titleBudget).coerceAtLeast(0.dp)
        Row(
            Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(start = 10.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AgentHeaderAvatar(pluginId, status)
            Spacer(Modifier.width(8.dp))
            Box(Modifier.weight(1f)) {
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                        .clickable(onClickLabel = stringResource(R.string.agent_header_recent_sessions), role = Role.Button, onClick = onTitleClick)
                        .padding(horizontal = 2.dp, vertical = 4.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            title, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        Icon(Icons.Default.ExpandMore, null, Modifier.size(18.dp), tint = DroideColors.Muted)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (subtitleBusy) {
                            CircularProgressIndicator(Modifier.size(10.dp), color = DroideColors.Warning, strokeWidth = 1.5.dp)
                            Spacer(Modifier.width(5.dp))
                        }
                        Text(
                            subtitle, style = MaterialTheme.typography.labelSmall,
                            color = if (subtitleBusy) DroideColors.Warning else DroideColors.Muted,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                titleMenu()
            }
            Row(
                Modifier.widthIn(max = actionsBudget).horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically, content = actions,
            )
            if (onClose != null) DroideIconButton(Icons.Default.Close, stringResource(R.string.agent_header_close, title), onClose, size = 44.dp)
        }
    }
    HorizontalDivider(color = DroideColors.Border)
}

private sealed interface SwitcherDeleteTarget {
    val title: String
    data class Droide(val summary: SessionSummary) : SwitcherDeleteTarget { override val title get() = summary.title }
    data class Plugin(val summary: PluginHistorySummary) : SwitcherDeleteTarget { override val title get() = summary.title }
}

private const val SWITCHER_RECENT_LIMIT = 5

/**
 * Quick session switcher under the header title. Droide and plugin sessions are listed in separate sections; each row
 * can be deleted after confirmation. Picking and deleting go through [actions], the same path as the full history sheet.
 */
@Composable
internal fun AgentSessionSwitcherMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    sessions: SessionManager,
    pluginHistory: PluginConversationHistory?,
    currentDroideId: String?,
    currentPluginId: String?,
    selectionEnabled: Boolean,
    actions: AgentHistoryActions,
    onAllHistory: () -> Unit,
) {
    val scope = rememberWorkspaceCoroutineScope()
    var droide by remember(sessions) { mutableStateOf<List<SessionSummary>>(emptyList()) }
    var plugins by remember(pluginHistory) { mutableStateOf<List<PluginHistorySummary>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var deleteTarget by remember { mutableStateOf<SwitcherDeleteTarget?>(null) }
    val loadFailed = stringResource(R.string.agent_header_load_failed)

    LaunchedEffect(expanded, refresh, sessions, pluginHistory) {
        if (!expanded) return@LaunchedEffect
        loading = true
        errorText = null
        try {
            val droideResult = runSuspendCatching { sessions.listSummaries().take(SWITCHER_RECENT_LIMIT) }
            val pluginResult = runSuspendCatching { pluginHistory?.listPage(limit = SWITCHER_RECENT_LIMIT)?.entries.orEmpty() }
            droideResult.onSuccess { droide = it }
            pluginResult.onSuccess { plugins = it.take(SWITCHER_RECENT_LIMIT) }
            (droideResult.exceptionOrNull() ?: pluginResult.exceptionOrNull())?.let { errorText = "$loadFailed: ${it.userMessage()}" }
        } finally { loading = false }
    }

    val enabled = selectionEnabled && !working
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = { if (deleteTarget == null) onDismiss() },
        modifier = Modifier.widthIn(min = 264.dp, max = 320.dp),
    ) {
        if (!selectionEnabled) Text(
            stringResource(R.string.agent_header_busy_note), Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
            style = MaterialTheme.typography.labelSmall, color = DroideColors.Warning,
        )
        if (loading || working) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp))
        errorText?.let {
            Text(it, Modifier.padding(horizontal = 14.dp, vertical = 6.dp), style = MaterialTheme.typography.labelSmall, color = DroideColors.Error)
        }

        SwitcherSectionHeader(stringResource(R.string.agent_header_section_droide)) { AgentMark(null, 12) }
        if (droide.isEmpty() && !loading) SwitcherEmpty(stringResource(R.string.agent_header_no_droide))
        droide.forEach { summary ->
            val current = summary.id == currentDroideId
            SwitcherRow(
                title = summary.title,
                supporting = listOf(messageCountText(summary.messageCount), relativeTime(summary.createdAt)).joinToString(" · "),
                isSelected = current,
                enabled = enabled,
                deleteDescription = stringResource(R.string.agent_header_delete_session, summary.title),
                deleteEnabled = enabled,
                onDelete = { deleteTarget = SwitcherDeleteTarget.Droide(summary) },
                onClick = {
                    if (current) onDismiss()
                    else {
                        working = true
                        scope.launchUiCatching(onError = { errorText = it.userMessage() }) {
                            try {
                                val saved = sessions.get(summary.id) ?: error("This session is no longer available")
                                onDismiss()
                                actions.pickDroide(saved)
                            } finally { working = false }
                        }
                    }
                },
                leading = {
                    if (current) Icon(Icons.Default.Check, null, Modifier.size(18.dp), tint = DroideColors.Primary)
                    else Icon(Icons.Outlined.ChatBubbleOutline, null, Modifier.size(18.dp), tint = DroideColors.Muted)
                },
            )
        }

        HorizontalDivider(Modifier.padding(vertical = 4.dp), color = DroideColors.Border)
        SwitcherSectionHeader(stringResource(R.string.agent_header_section_plugin)) {
            Icon(Icons.Default.SmartToy, null, Modifier.size(12.dp), tint = DroideColors.Muted)
        }
        when {
            pluginHistory == null -> SwitcherEmpty(stringResource(R.string.ui_plugin_history_is_unavailable_in_this_worksp))
            plugins.isEmpty() && !loading -> SwitcherEmpty(stringResource(R.string.agent_header_no_plugin))
        }
        plugins.forEach { entry ->
            val current = entry.id == currentPluginId
            SwitcherRow(
                title = entry.title,
                supporting = listOf(agentPluginDisplayName(entry.agentId), messageCountText(entry.messageCount), relativeTime(entry.updatedAt))
                    .joinToString(" · "),
                isSelected = current,
                enabled = enabled,
                deleteDescription = uiString(R.string.ui_delete_plugin_conversation_x, entry.title),
                deleteEnabled = enabled && entry.status != PluginHistoryStatus.RUNNING,
                onDelete = { deleteTarget = SwitcherDeleteTarget.Plugin(entry) },
                onClick = { onDismiss(); if (!current) actions.pickPlugin(entry) },
                leading = {
                    if (current) Icon(Icons.Default.Check, null, Modifier.size(18.dp), tint = DroideColors.Primary)
                    else AgentMark(entry.agentId, 16)
                },
            )
        }

        HorizontalDivider(Modifier.padding(vertical = 4.dp), color = DroideColors.Border)
        DropdownMenuItem(
            text = { Text(stringResource(R.string.agent_header_all_history)) },
            leadingIcon = { Icon(Icons.Default.History, null, Modifier.size(20.dp), tint = DroideColors.Muted) },
            onClick = { onDismiss(); onAllHistory() },
        )
    }

    deleteTarget?.let { target ->
        val history = pluginHistory
        AlertDialog(
            onDismissRequest = { if (!working) deleteTarget = null },
            title = { Text(stringResource(if (target is SwitcherDeleteTarget.Plugin) R.string.ui_delete_saved_conversation else R.string.agent_header_delete_title)) },
            text = {
                Text(
                    if (target is SwitcherDeleteTarget.Plugin) uiString(R.string.ui_delete_x_from_droide_history_the_cli_s_own_h, target.title)
                    else stringResource(R.string.agent_header_delete_droide_body, target.title),
                )
            },
            confirmButton = {
                TextButton(enabled = selectionEnabled && !working, onClick = {
                    working = true
                    scope.launchUiCatching(onError = { errorText = it.userMessage() }) {
                        try {
                            when (target) {
                                is SwitcherDeleteTarget.Droide -> {
                                    sessions.delete(target.summary.id)
                                    actions.droideDeleted(target.summary.id)
                                }
                                is SwitcherDeleteTarget.Plugin -> {
                                    checkNotNull(history) { "Plugin history is unavailable" }.delete(target.summary.id)
                                    actions.pluginDeleted(target.summary)
                                }
                            }
                            // Reload only after a successful delete; a reload clears the error a failed delete just showed.
                            refresh++
                        } finally {
                            working = false
                            deleteTarget = null
                        }
                    }
                }) { Text(stringResource(R.string.ui_delete)) }
            },
            dismissButton = { TextButton(enabled = !working, onClick = { deleteTarget = null }) { Text(stringResource(R.string.ui_cancel)) } },
        )
    }
}

@Composable
private fun messageCountText(count: Int): String =
    if (count <= 0) stringResource(R.string.agent_header_messages_none)
    else pluralStringResource(R.plurals.agent_header_message_count, count, count)

/** "Just now" under a minute (instead of "0 min. ago"), then the platform's localized relative time. */
@Composable
private fun relativeTime(timeMs: Long): String {
    val now = System.currentTimeMillis()
    return if (now - timeMs in 0 until DateUtils.MINUTE_IN_MILLIS) stringResource(R.string.agent_header_just_now)
    else DateUtils.getRelativeTimeSpanString(timeMs, now, DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE).toString()
}

@Composable
private fun SwitcherSectionHeader(label: String, icon: @Composable () -> Unit) {
    Row(Modifier.padding(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        icon()
        Spacer(Modifier.width(6.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, color = DroideColors.Muted, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun SwitcherEmpty(text: String) {
    Text(text, Modifier.padding(horizontal = 14.dp, vertical = 8.dp), style = MaterialTheme.typography.bodySmall, color = DroideColors.Muted)
}

@Composable
private fun SwitcherRow(
    title: String,
    supporting: String,
    isSelected: Boolean,
    enabled: Boolean,
    deleteDescription: String,
    deleteEnabled: Boolean,
    onDelete: () -> Unit,
    onClick: () -> Unit,
    leading: @Composable () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 6.dp).heightIn(min = 52.dp).clip(RoundedCornerShape(8.dp))
            .background(if (isSelected) DroideColors.Primary.copy(alpha = .12f) else Color.Transparent)
            .semantics { selected = isSelected }
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(start = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) { leading() }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
            Text(
                title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = if (enabled || isSelected) DroideColors.Text else DroideColors.Muted,
            )
            Text(supporting, style = MaterialTheme.typography.labelSmall, color = DroideColors.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        IconButton(onClick = onDelete, enabled = deleteEnabled) {
            Icon(
                Icons.Outlined.DeleteOutline, deleteDescription, Modifier.size(20.dp),
                tint = if (deleteEnabled) DroideColors.Muted else DroideColors.Muted.copy(alpha = .4f),
            )
        }
    }
}
