package com.baystudio.droide.ui

import androidx.compose.ui.res.stringResource
import com.baystudio.droide.R
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.baystudio.droide.core.BuildDiagnostic
import com.baystudio.droide.core.FileRepository
import com.baystudio.droide.core.LspCodeAction
import com.baystudio.droide.core.LspDiagnostic
import com.baystudio.droide.core.LspManager
import com.baystudio.droide.core.LspWorkspaceEdit
import com.baystudio.droide.core.runSuspendCatching
import com.baystudio.droide.core.PathSecurity
import java.io.File
import java.net.URI
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private data class ProblemRow(
    val path: String,
    val line: Int,
    val column: Int,
    val severity: Int?,
    val message: String,
    val source: String?,
    val lspDiagnostic: LspDiagnostic? = null,
)

@Composable
fun ProblemsSheet(
    files: FileRepository,
    lsp: LspManager,
    buildDiagnostics: List<BuildDiagnostic> = emptyList(),
    onOpen: (String, Int, Int) -> Unit,
    onApplyWorkspaceEdit: (LspWorkspaceEdit, (Result<Int>) -> Boolean) -> Unit,
    onClose: (() -> Unit)? = null,
) {
    val diagnostics by lsp.diagnostics.collectAsState()
    val statusRevision by lsp.statusRevision.collectAsState()
    val scope = rememberWorkspaceCoroutineScope()
    var actionTarget by remember { mutableStateOf<ProblemRow?>(null) }
    var actions by remember { mutableStateOf<List<LspCodeAction>>(emptyList()) }
    var loadingActions by remember { mutableStateOf(false) }
    var actionError by remember { mutableStateOf<String?>(null) }
    var actionRequest by remember { mutableLongStateOf(0L) }
    var actionJob by remember { mutableStateOf<Job?>(null) }
    fun dismissActions() {
        actionRequest++
        actionJob?.cancel()
        actionJob = null
        actionTarget = null
        actions = emptyList()
        loadingActions = false
    }
    val rows = remember(diagnostics, buildDiagnostics, files.root.absolutePath, statusRevision) {
        val lspRows = diagnostics.entries.flatMap { (uri, list) ->
            val path = runCatching {
                val f = File(URI(uri)).canonicalFile
                if (!PathSecurity.contains(files.root, f)) return@runCatching null
                f.relativeTo(files.root.canonicalFile).invariantSeparatorsPath
            }.getOrNull() ?: return@flatMap emptyList()
            list.filter { it.reportGuard?.accepts() != false }.map { d -> ProblemRow(path, d.line, d.column, d.severity, d.message, d.source, d) }
        }
        val buildRows = buildDiagnostics.map { d ->
            ProblemRow(d.path, d.line, d.column, d.severity, d.message, d.source, null)
        }
        (lspRows + buildRows).distinctBy { "${it.path}:${it.line}:${it.column}:${it.message}:${it.source}" }
            .sortedWith(compareBy<ProblemRow>({ it.severity ?: 99 }, { it.path }, { it.line }))
    }

    LaunchedEffect(statusRevision) {
        if (actionError == null && (actionTarget?.lspDiagnostic?.reportGuard?.accepts() == false || actions.any { it.activationGuard?.accepts() == false })) {
            dismissActions()
        }
    }
    Column(Modifier.fillMaxWidth().fillMaxHeight(0.82f)) {
        if (onClose != null) {
            DroidePanelHeader(title = stringResource(R.string.ui_problems), subtitle = uiString(if (rows.size == 1) R.string.ui_header_problem_count_one else R.string.ui_header_problem_count_other, rows.size), onClose = { dismissActions(); onClose() })
        } else {
            Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text(stringResource(R.string.ui_problems), style = MaterialTheme.typography.titleLarge)
                Text("${rows.size}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            HorizontalDivider()
        }
        if (rows.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = androidx.compose.ui.Alignment.Center) {
                Text(stringResource(R.string.ui_no_reported_problems), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyColumn(Modifier.fillMaxSize()) {
                items(rows.take(2_000)) { row ->
                    ListItem(
                        leadingContent = {
                            Icon(
                                when (row.severity) {
                                    1 -> Icons.Default.ErrorOutline
                                    2 -> Icons.Default.WarningAmber
                                    else -> Icons.Default.Info
                                },
                                contentDescription = null,
                                tint = when (row.severity) {
                                    1 -> MaterialTheme.colorScheme.error
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        },
                        headlineContent = { Text(row.message, maxLines = 3) },
                        supportingContent = {
                            Column {
                            FileIdentityLabel(
                                path = row.path,
                                label = "${row.path}:${row.line}:${row.column}${row.source?.let { "  [$it]" } ?: ""}",
                                iconSize = 14.dp,
                                monospaced = true,
                            )
                            row.lspDiagnostic?.originNote?.let { Text(it, style = MaterialTheme.typography.labelSmall) }
                            }
                        },
                        trailingContent = row.lspDiagnostic?.let { diagnostic ->
                            {
                                IconButton(onClick = {
                                    if (diagnostic.reportGuard?.accepts() == false) return@IconButton
                                    dismissActions()
                                    val request = actionRequest
                                    actionTarget = row
                                    actions = emptyList()
                                    actionError = null
                                    loadingActions = true
                                    actionJob = scope.launch {
                                        val result = runSuspendCatching { lsp.codeActions(row.path, diagnostic) }
                                        if (request != actionRequest || actionTarget !== row) return@launch
                                        actions = result.getOrElse {
                                            actionError = it.userMessage()
                                            emptyList()
                                        }
                                        if (diagnostic.reportGuard?.accepts() == false || actionTarget !== row) actions = emptyList()
                                        else actions = actions.filter { it.activationGuard?.accepts() != false }
                                        loadingActions = false
                                    }
                                }) { Icon(Icons.Default.Build, contentDescription = stringResource(R.string.ui_quick_fix)) }
                            }
                        },
                        modifier = Modifier.clickable { if (row.lspDiagnostic?.reportGuard?.accepts() != false) onOpen(row.path, row.line, row.column) },
                    )
                    HorizontalDivider()
                }
            }
        }
    }

    val target = actionTarget
    if (target != null) {
        AlertDialog(
            onDismissRequest = ::dismissActions,
            title = { Text(stringResource(R.string.ui_quick_fix)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(target.message, maxLines = 3)
                    if (loadingActions) LinearProgressIndicator(Modifier.fillMaxWidth())
                    actionError?.let { DismissibleNotice(it, color = MaterialTheme.colorScheme.error) }
                    if (!loadingActions && actionError == null && actions.isEmpty()) {
                        Text(stringResource(R.string.ui_no_code_actions_available_for_this_diagnosti), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    LazyColumn(Modifier.heightIn(max = 280.dp)) {
                        items(actions) { action ->
                            val applicable = !loadingActions && target.lspDiagnostic?.reportGuard?.accepts() != false && action.activationGuard?.accepts() != false && action.disabledReason == null && (action.edit != null || !action.rawJson.isNullOrBlank())
                            ListItem(
                                headlineContent = { Text(action.title) },
                                supportingContent = {
                                    Text(
                                        action.disabledReason ?: when {
                                            action.edit != null -> listOfNotNull(action.kind, if (action.preferred) "preferred" else null).joinToString(" • ").ifBlank { "Workspace edit" }
                                            !action.rawJson.isNullOrBlank() -> "Resolve on selection"
                                            action.commandTitle != null -> "Server command requires explicit command support and was not executed"
                                            else -> "No transparent workspace edit returned"
                                        },
                                    )
                                },
                                modifier = if (applicable) Modifier.clickable {
                                    if (loadingActions || actionTarget !== target) return@clickable
                                    loadingActions = true
                                    val request = actionRequest
                                    actionJob = scope.launchUiCatching(onError = { failure ->
                                        if (request == actionRequest && actionTarget === target) {
                                            loadingActions = false
                                            actionError = failure.message ?: "Code action could not be applied"
                                        }
                                    }) {
                                        val result = runSuspendCatching { lsp.resolveCodeAction(target.path, action) }
                                        if (request != actionRequest || actionTarget !== target) return@launchUiCatching
                                        loadingActions = false
                                        if (target.lspDiagnostic?.reportGuard?.accepts() == false || action.activationGuard?.accepts() == false ||
                                            (action.activationGuard != null && result.isFailure)) {
                                            actionError = "Code action expired. Request it again."
                                            return@launchUiCatching
                                        }
                                        val resolved = result.getOrNull() ?: action
                                        if (resolved.activationGuard?.accepts() == false) return@launchUiCatching
                                        val edit = resolved.edit
                                        if (edit != null) {
                                            loadingActions = true
                                            onApplyWorkspaceEdit(edit) { applied ->
                                                if (!scope.isActive || request != actionRequest || actionTarget !== target) false
                                                else {
                                                    loadingActions = false
                                                    if (applied.isSuccess) dismissActions()
                                                    else actionError = applied.exceptionOrNull()?.message ?: "Quick Fix failed. Request it again."
                                                    true
                                                }
                                            }
                                        } else {
                                            actionError = resolved.disabledReason
                                                ?: if (resolved.commandTitle != null) "This action requires a server command; no opaque command was executed."
                                                else "Language server returned no applicable workspace edit."
                                        }
                                    }
                                } else Modifier,
                            )
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = ::dismissActions) { Text(stringResource(R.string.ui_close)) } },
        )
    }
}
