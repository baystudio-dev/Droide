package com.baystudio.droide.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.stringResource
import com.baystudio.droide.R
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.baystudio.droide.core.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch





@Composable
fun GitPanel(git: GitManager, onOpen: (String) -> Unit = {}, onWorkspaceChanged: () -> Unit = {}) =
    GitPanel(git, 0L, onOpen, onWorkspaceChanged)

@Composable
internal fun GitPanel(git: GitManager, workspaceRevision: Long, onOpen: (String) -> Unit, onWorkspaceChanged: () -> Unit,
    commitDraft: MutableState<String> = rememberSaveable(git) { mutableStateOf("") }) {
    val scope = rememberWorkspaceCoroutineScope()
    var changes by remember(git) { mutableStateOf<List<GitChange>>(emptyList()) }
    var stashes by remember(git) { mutableStateOf<List<GitStash>>(emptyList()) }
    var history by remember(git) { mutableStateOf<List<GitCommitSummary>>(emptyList()) }
    var statusText by remember(git) { mutableStateOf("Loading source control…") }
    var repositoryReady by remember(git) { mutableStateOf<Boolean?>(null) }
    var directories by remember(git) { mutableStateOf(setOf("")) }
    var busy by remember(git) { mutableStateOf(false) }
    var branch by remember(git) { mutableStateOf("") }
    var commitMsg by commitDraft
    var merge by remember(git) { mutableStateOf<GitManager.StatusSnapshot?>(null) }
    var token by remember(git) { mutableStateOf("") }
    var identity by remember(git) { mutableStateOf<GitIdentity?>(null) }
    var identityName by remember(git) { mutableStateOf("") }
    var identityEmail by remember(git) { mutableStateOf("") }
    var identityEditing by remember(git) { mutableStateOf(false) }
    var pendingStash by remember(git) { mutableStateOf<GitStash?>(null) }
    var pendingDiscard by remember(git) { mutableStateOf<GitManager.DiscardSelection?>(null) }
    var pendingResolve by remember(git) { mutableStateOf<GitChange?>(null) }
    var conflictPreview by remember(git) { mutableStateOf<GitConflictPreview?>(null) }
    var conflictBusy by remember(git) { mutableStateOf(false) }
    var conflictError by remember(git) { mutableStateOf<String?>(null) }
    var diffTitle by remember(git) { mutableStateOf<String?>(null) }
    var diffText by remember(git) { mutableStateOf("") }
    var diffBusy by remember(git) { mutableStateOf(false) }

    suspend fun refreshState(): String {
        val snapshot = runSuspendCatching { git.panelStatus() }.getOrElse {
            return "git error: ${it.message}"
        }
        directories = snapshot?.directories ?: setOf("")
        repositoryReady = snapshot != null
        if (snapshot == null) {
            changes = emptyList(); stashes = emptyList(); history = emptyList(); branch = ""; merge = null
            return "This folder is not a Git repository."
        }
        changes = snapshot.changes
        // The message Git prepared for a merge is offered once and leaves with that merge.
        val prepared = merge?.mergeMessage
        if (snapshot.mergeMessage == null) { if (prepared != null && commitMsg == prepared) commitMsg = "" }
        else if (snapshot.mergeMessage != prepared && commitMsg.isBlank()) commitMsg = snapshot.mergeMessage
        merge = snapshot.takeIf { it.mergeMessage != null }
        val stashesResult = runSuspendCatching { git.stashes() }
        stashesResult.exceptionOrNull()?.let { if (it is ExportCaptureBusyException) return "git error: ${it.message}" }
        stashes = stashesResult.getOrDefault(emptyList())
        val historyResult = runSuspendCatching { git.history(50) }
        historyResult.exceptionOrNull()?.let { if (it is ExportCaptureBusyException) return "git error: ${it.message}" }
        history = historyResult.getOrDefault(emptyList())
        val identityResult = runSuspendCatching { git.identity() }
        identityResult.exceptionOrNull()?.let { if (it is ExportCaptureBusyException) return "git error: ${it.message}" }
        identity = identityResult.getOrNull()
        if (!identityEditing) {
            identityName = identity?.name.orEmpty()
            identityEmail = identity?.email.orEmpty()
        }
        return snapshot.summary
    }

    fun runOperation(block: suspend () -> String) {
        scope.launch {
            if (busy) return@launch
            busy = true
            try {
                val operationOutcome = runSuspendCatching { block() }.getOrElse { "git error: ${it.message}" }
                onWorkspaceChanged()
                val refreshOutcome = refreshState()
                statusText = GitOperationOutcomePolicy.settle(operationOutcome, refreshOutcome)
            } finally {
                busy = false
            }
        }
    }

    fun runRead(block: suspend () -> String) {
        if (busy) return
        busy = true
        scope.launchUiCatching(onError = { statusText = "git error: ${it.message}" }) {
            try { statusText = block() }
            finally { busy = false }
        }
    }

    fun showDiff(change: GitChange) {
        scope.launch {
            if (diffBusy) return@launch
            diffBusy = true
            diffTitle = "${if (change.staged) "Staged" else "Working tree"} · ${change.path}"
            diffText = "Loading diff…"
            diffText = if (change.kind == GitChangeKind.UNTRACKED) {
                "Untracked file. Stage it first to review its index diff, or open the file directly."
            } else runSuspendCatching { git.diffPath(change.path, staged = change.staged) }
                .getOrElse { "git error: ${it.message}" }
            diffBusy = false
        }
    }

    val resumed = rememberUiResumed()
    val changesOnDisk = remember(git) { Channel<Unit>(Channel.CONFLATED) }
    val currentRevision by rememberUpdatedState(workspaceRevision)
    LaunchedEffect(git, directories, resumed) {
        if (resumed) git.observePanelDirectories(directories) { changesOnDisk.trySend(Unit) }
    }
    LaunchedEffect(git, resumed) {
        if (!resumed) return@LaunchedEffect
        launch { snapshotFlow { currentRevision }.collect { changesOnDisk.trySend(Unit) } }
        for (hint in changesOnDisk) {
            if (repositoryReady != null) kotlinx.coroutines.delay(350)
            snapshotFlow { busy }.first { !it }
            changesOnDisk.tryReceive()
            busy = true
            try {
                val previouslyReady = repositoryReady
                val result = refreshState()
                if (previouslyReady != true || result.startsWith("git error:") || repositoryReady != true ||
                    statusText.startsWith("Added:")) statusText = result
            } finally { busy = false }
        }
    }

    if (repositoryReady == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = androidx.compose.ui.Alignment.Center) {
            if (busy || !statusText.startsWith("git error:")) CircularProgressIndicator()
            else Column {
                Text(statusText, style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { runRead { refreshState() } }) { Text(stringResource(R.string.ui_retry)) }
            }
        }
        return
    }
    if (repositoryReady == false) {
        Column(Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Default.Source, null, Modifier.size(36.dp), tint = MaterialTheme.colorScheme.primary)
            Text(stringResource(R.string.ui_start_source_control), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.ui_this_folder_is_not_a_git_repository_initiali), style = MaterialTheme.typography.bodyMedium)
            Button(onClick = { runOperation { git.init() } }, enabled = !busy) {
                Icon(Icons.Default.Add, null); Spacer(Modifier.width(6.dp)); Text(if (busy) stringResource(R.string.ui_initializing) else stringResource(R.string.ui_initialize_repository))
            }
            Text(statusText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }

    val staged = changes.filter { it.staged }
    val working = changes.filterNot { it.staged }

    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 12.dp),
        contentPadding = PaddingValues(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                IconButton(onClick = { runRead { refreshState() } }, enabled = !busy) { Icon(Icons.Default.Refresh, stringResource(R.string.ui_refresh)) }
                AssistChip(onClick = { runOperation { git.fetch(token = token.ifBlank { null }) } }, label = { Text(stringResource(R.string.ui_fetch)) }, enabled = !busy)
                AssistChip(onClick = { runOperation { git.pull(token = token.ifBlank { null }) } }, label = { Text(stringResource(R.string.ui_pull)) }, enabled = !busy)
                AssistChip(onClick = { runOperation { git.push(token = token.ifBlank { null }) } }, label = { Text(stringResource(R.string.ui_push)) }, enabled = !busy)
                AssistChip(onClick = { runRead { git.log() } }, label = { Text(stringResource(R.string.ui_log)) }, enabled = !busy)
                AssistChip(onClick = { runRead { git.diff(SensitivePathPolicy::isSecret) } }, label = { Text(stringResource(R.string.ui_diff)) }, enabled = !busy)
                AssistChip(onClick = { runRead { git.branches() } }, label = { Text(stringResource(R.string.ui_branches)) }, enabled = !busy)
            }
        }

        item {
            OutlinedTextField(
                token,
                { token = it.take(4_096) },
                Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.ui_pat_override_optional)) },
                supportingText = { Text(stringResource(R.string.ui_github_account_is_used_for_https_remotes_a_p)) },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
            )
        }

        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.ui_commit_identity), style = MaterialTheme.typography.titleSmall)
                            Text(
                                identity?.let { "${it.name} <${it.email}>" } ?: "Not configured for this repository",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (identity == null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (identity != null) {
                            TextButton(onClick = {
                                identityEditing = !identityEditing
                                identityName = identity?.name.orEmpty()
                                identityEmail = identity?.email.orEmpty()
                            }, enabled = !busy) { Text(if (identityEditing) stringResource(R.string.ui_cancel) else stringResource(R.string.ui_edit)) }
                        }
                    }
                    if (identityEditing || identity == null) {
                        OutlinedTextField(
                            identityName,
                            { identityName = it.take(200) },
                            Modifier.fillMaxWidth(),
                            label = { Text(stringResource(R.string.ui_git_user_name)) },
                            singleLine = true,
                            enabled = !busy,
                        )
                        OutlinedTextField(
                            identityEmail,
                            { identityEmail = it.take(320) },
                            Modifier.fillMaxWidth(),
                            label = { Text(stringResource(R.string.ui_git_user_email)) },
                            supportingText = { Text(stringResource(R.string.ui_this_is_commit_author_metadata_separate_from)) },
                            singleLine = true,
                            enabled = !busy,
                        )
                        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    val name = identityName
                                    val email = identityEmail
                                    runOperation {
                                        val result = git.configureIdentity(name, email)
                                        identityEditing = false
                                        result
                                    }
                                },
                                enabled = identityName.isNotBlank() && identityEmail.isNotBlank() && !busy,
                            ) { Text(stringResource(R.string.ui_save_identity)) }
                            if (identity != null) {
                                OutlinedButton(onClick = {
                                    runOperation {
                                        val result = git.clearIdentity()
                                        identityName = ""
                                        identityEmail = ""
                                        identityEditing = true
                                        result
                                    }
                                }, enabled = !busy) { Text(stringResource(R.string.ui_clear)) }
                            }
                        }
                    }
                }
            }
        }

        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(uiString(R.string.ui_changes_x, working.size), style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = { runOperation { git.stageAll() } }, enabled = working.isNotEmpty() && !busy) { Text(stringResource(R.string.ui_stage_all)) }
            }
        }
        items(working, key = { "w:${it.path}:${it.kind}" }) { change ->
            GitChangeRow(
                change = change,
                onOpen = { if (change.kind != GitChangeKind.DELETED) onOpen(change.path) },
                primaryAction = {
                    if (change.kind == GitChangeKind.CONFLICT) {
                        pendingResolve = change
                        conflictError = null
                        conflictPreview = null
                        scope.launch {
                            conflictBusy = true
                            conflictPreview = runSuspendCatching { git.conflictPreview(change.path) }
                                .getOrElse { conflictError = it.message ?: "Unable to parse conflict"; null }
                            conflictBusy = false
                        }
                    } else runOperation { git.stage(change.path) }
                },
                primaryLabel = if (change.kind == GitChangeKind.CONFLICT) "Resolve" else "Stage",
                onDiff = { showDiff(change) },
                onDiscard = if (change.kind == GitChangeKind.MODIFIED || change.kind == GitChangeKind.DELETED) {
                    { runRead {
                        pendingDiscard = git.prepareDiscard(change.path)
                        statusText
                    } }
                } else null,
                enabled = !busy,
            )
        }

        item { Text(uiString(R.string.ui_staged_changes_x, staged.size), style = MaterialTheme.typography.titleMedium) }
        items(staged, key = { "s:${it.path}:${it.kind}" }) { change ->
            GitChangeRow(
                change = change,
                onOpen = { if (change.kind != GitChangeKind.DELETED) onOpen(change.path) },
                primaryAction = { runOperation { git.unstage(change.path) } },
                primaryLabel = "Unstage",
                onDiff = { showDiff(change) },
                onDiscard = null,
                enabled = !busy,
            )
        }

        if (merge != null) item {
            Text(stringResource(if (merge?.mergeReady == true) R.string.git_merge_ready else R.string.git_merge_conflicts),
                style = MaterialTheme.typography.bodySmall)
        }
        item {
            OutlinedTextField(
                commitMsg,
                { commitMsg = it.take(MAX_COMMIT_MESSAGE_CHARS) },
                Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.ui_commit_message)) },
                placeholder = { Text("feat: update") },
                maxLines = 8,
            )
        }
        item {
            Button(
                onClick = {
                    val message = commitMsg
                    runOperation {
                        val result = git.commitStaged(message)
                        if (!result.startsWith("git error:")) commitMsg = ""
                        result
                    }
                },
                enabled = (staged.isNotEmpty() || merge?.mergeReady == true) && commitMsg.isNotBlank() && identity != null && !busy,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Default.Commit, null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.ui_commit_staged_changes))
            }
        }

        item { HorizontalDivider() }
        item { Text(stringResource(R.string.ui_branches), style = MaterialTheme.typography.titleMedium) }
        item {
            OutlinedTextField(
                branch,
                { branch = it.take(200) },
                Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.ui_branch)) },
                singleLine = true,
            )
        }
        item {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { runOperation { git.checkout(branch) } }, enabled = branch.isNotBlank() && !busy) { Text(stringResource(R.string.ui_switch)) }
                OutlinedButton(onClick = { runOperation { git.checkout(branch, create = true) } }, enabled = branch.isNotBlank() && !busy) { Text(stringResource(R.string.ui_create_switch)) }
            }
        }

        item { HorizontalDivider() }
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(uiString(R.string.ui_stashes_x, stashes.size), style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = { runOperation { git.stash(includeUntracked = true) } }, enabled = changes.isNotEmpty() && !busy) { Text(stringResource(R.string.ui_stash_changes)) }
            }
        }
        items(stashes, key = { "${it.index}:${it.id}" }) { stash ->
            ListItem(
                headlineContent = { Text("stash@{${stash.index}} · ${stash.id.take(12)}", fontFamily = FontFamily.Monospace) },
                supportingContent = { Text(stash.message, maxLines = 2) },
                trailingContent = {
                    Row {
                        TextButton(onClick = { runOperation { git.applyStash(stash) } }, enabled = !busy) { Text(stringResource(R.string.ui_apply)) }
                        IconButton(onClick = { pendingStash = stash }, enabled = !busy) { Icon(Icons.Default.DeleteOutline, stringResource(R.string.ui_drop_stash)) }
                    }
                },
            )
        }

        item { HorizontalDivider() }
        item { Text(uiString(R.string.ui_history_x, history.size), style = MaterialTheme.typography.titleMedium) }
        items(history, key = { it.id }) { commit ->
            ListItem(
                headlineContent = { Text(commit.subject.ifBlank { "(no subject)" }, maxLines = 2) },
                supportingContent = {
                    val whenText = remember(commit.epochMillis) {
                        java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(commit.epochMillis))
                    }
                    Text("${commit.shortId} · ${commit.author} · $whenText${if (commit.parentCount > 1) " · merge" else ""}", fontFamily = FontFamily.Monospace, maxLines = 2)
                },
                modifier = Modifier.clickable { statusText = "${commit.id}\n${commit.subject}\nAuthor: ${commit.author}" },
            )
        }

        item { HorizontalDivider() }
        item {
            Text(stringResource(R.string.ui_git_output), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(6.dp))
            Card(Modifier.fillMaxWidth()) {
                Text(
                    statusText.take(16_000),
                    Modifier.padding(10.dp),
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }

    diffTitle?.let { title ->
        AlertDialog(
            onDismissRequest = { if (!diffBusy) diffTitle = null },
            title = { Text(title, maxLines = 2) },
            text = {
                Surface(Modifier.fillMaxWidth().heightIn(max = 520.dp), color = MaterialTheme.colorScheme.surfaceContainerLowest) {
                    Box(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                        DiffText(diffText, scrollable = true)
                    }
                }
            },
            confirmButton = { TextButton(enabled = !diffBusy, onClick = { diffTitle = null }) { Text(stringResource(R.string.ui_close)) } },
        )
    }

    pendingResolve?.let { change ->
        val preview = conflictPreview?.takeIf { it.path == change.path }
        AlertDialog(
            onDismissRequest = { if (!conflictBusy) pendingResolve = null },
            title = { Text(stringResource(R.string.ui_resolve_merge_conflict), maxLines = 2) },
            text = {
                Column(
                    Modifier.fillMaxWidth().heightIn(max = 560.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    FileIdentityLabel(change.path, change.path, iconSize = 16.dp, monospaced = true)
                    conflictError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    if (conflictBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (!conflictBusy && preview?.blocks?.isEmpty() == true && conflictError == null) {
                        Text(stringResource(R.string.ui_no_conflict_markers_remain_review_the_file_t))
                    }
                    if (preview != null) preview.blocks.forEach { block ->
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(uiString(R.string.ui_conflict_x, block.index + 1), style = MaterialTheme.typography.titleSmall)
                                ConflictVersion("Current · ${block.currentLabel}", block.current)
                                block.base?.let { ConflictVersion("Base", it) }
                                ConflictVersion("Incoming · ${block.incomingLabel}", block.incoming)
                                Row(
                                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    listOf(
                                        ConflictChoice.CURRENT to "Accept Current",
                                        ConflictChoice.INCOMING to "Accept Incoming",
                                        ConflictChoice.BOTH to "Accept Both",
                                    ).forEach { (choice, label) ->
                                        OutlinedButton(
                                            enabled = !conflictBusy,
                                            onClick = {
                                                scope.launch {
                                                    if (conflictBusy) return@launch
                                                    conflictBusy = true
                                                    conflictError = null
                                                    val result = runSuspendCatching { git.resolveConflictBlock(preview, block.index, choice) }
                                                    conflictError = result.exceptionOrNull()?.message ?: result.getOrNull()?.takeIf { it.startsWith("git error:") }
                                                    conflictPreview = runSuspendCatching { git.conflictPreview(change.path) }.getOrElse { error ->
                                                        conflictError = conflictError ?: error.message ?: "Unable to refresh conflict"
                                                        null
                                                    }
                                                    conflictBusy = false
                                                    refreshState()
                                                }
                                            },
                                        ) { Text(label) }
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = !conflictBusy && preview?.blocks?.isEmpty() == true && conflictError == null,
                    onClick = {
                        pendingResolve = null
                        runOperation { git.stage(change.path, allowConflictResolution = true) }
                    },
                ) { Text(stringResource(R.string.ui_mark_resolved_stage)) }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { onOpen(change.path); pendingResolve = null }, enabled = !conflictBusy) { Text(stringResource(R.string.ui_open_file)) }
                    TextButton(onClick = { pendingResolve = null }, enabled = !conflictBusy) { Text(stringResource(R.string.ui_close)) }
                }
            },
        )
    }

    pendingStash?.let { stash ->
        AlertDialog(
            onDismissRequest = { pendingStash = null },
            title = { Text(stringResource(R.string.git_drop_stash_title)) },
            text = { Text("${stash.id.take(12)} · ${stash.message}") },
            confirmButton = { TextButton(enabled = !busy, onClick = {
                pendingStash = null
                runOperation { git.dropStash(stash) }
            }) { Text(stringResource(R.string.git_drop_stash_action)) } },
            dismissButton = { TextButton(onClick = { pendingStash = null }) { Text(stringResource(android.R.string.cancel)) } },
        )
    }
    pendingDiscard?.let { change ->
        AlertDialog(
            onDismissRequest = { pendingDiscard = null },
            title = { Text(stringResource(R.string.ui_discard_changes)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    FileIdentityLabel(change.path, change.path, iconSize = 18.dp, monospaced = true)
                    Text(stringResource(R.string.ui_discard_this_working_tree_change_it_cannot_b))
                }
            },
            confirmButton = {
                Button(onClick = {
                    pendingDiscard = null
                    runOperation { git.discardWorkingTree(change) }
                }) { Text(stringResource(R.string.ui_discard)) }
            },
            dismissButton = { TextButton(onClick = { pendingDiscard = null }) { Text(stringResource(R.string.ui_cancel)) } },
        )
    }
}

@Composable
private fun ConflictVersion(title: String, text: String) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainerLowest) {
            Text(
                text.ifEmpty { "(empty)" }.take(8_000),
                Modifier.padding(8.dp),
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun GitChangeRow(
    change: GitChange,
    onOpen: () -> Unit,
    primaryAction: () -> Unit,
    primaryLabel: String,
    onDiff: () -> Unit,
    onDiscard: (() -> Unit)?,
    enabled: Boolean,
) {
    val marker = when (change.kind) {
        GitChangeKind.ADDED -> "A"
        GitChangeKind.MODIFIED -> "M"
        GitChangeKind.DELETED -> "D"
        GitChangeKind.UNTRACKED -> "U"
        GitChangeKind.CONFLICT -> "!"
    }
    ListItem(
        headlineContent = { FileIdentityLabel(change.path, change.path, iconSize = 15.dp, maxLines = 2, monospaced = true) },
        leadingContent = { SuggestionChip(onClick = onOpen, enabled = change.kind != GitChangeKind.DELETED, label = { Text(marker) }) },
        trailingContent = {
            Row {
                IconButton(onClick = onDiff, enabled = enabled) { Icon(Icons.Default.Difference, stringResource(R.string.ui_view_diff)) }
                if (onDiscard != null) IconButton(onClick = onDiscard, enabled = enabled) { Icon(Icons.Default.Restore, stringResource(R.string.ui_discard)) }
                TextButton(onClick = primaryAction, enabled = enabled) { Text(primaryLabel) }
            }
        },
        modifier = Modifier.clickable(enabled = change.kind != GitChangeKind.DELETED, onClick = onOpen),
    )
}
