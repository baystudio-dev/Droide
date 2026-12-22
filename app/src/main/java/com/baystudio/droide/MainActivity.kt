package com.baystudio.droide

import com.baystudio.droide.core.deliverWorkspaceFailure

import android.content.Intent
import android.Manifest
import android.content.pm.PackageManager
import com.baystudio.droide.core.ApplicationWorkAdmission
import com.baystudio.droide.core.ApplicationExitDeadline
import com.baystudio.droide.core.ApplicationExitSequence
import com.baystudio.droide.core.DevelopmentForegroundService
import com.baystudio.droide.core.DeveloperSessionNotifications
import android.net.Uri
import android.os.Bundle
import android.os.Build
import android.util.Log
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.core.view.WindowCompat
import com.baystudio.droide.core.EditorRecoveryBridge
import com.baystudio.droide.core.SafMirrorPhase
import com.baystudio.droide.core.SafMirrorProgress
import com.baystudio.droide.core.storage.StorageAccessController
import com.baystudio.droide.ui.WorkspaceNoticeHost
import com.baystudio.droide.ui.IdeScreen
import com.baystudio.droide.ui.DroideTheme
import com.baystudio.droide.ui.DroideWindowInsetsHost
import com.baystudio.droide.ui.ProjectCatalogRecoveryEntry
import com.baystudio.droide.ui.WorkspaceLoadingScreen
import com.baystudio.droide.ui.WorkspaceStoppedScreen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.ensureActive

class MainActivity : ComponentActivity() {
    private lateinit var workspaceModel: WorkspaceViewModel
    private val editorRecoveryBridge = EditorRecoveryBridge()
    private var editorStatusBarRequest by mutableStateOf(EditorStatusBarRequest.FOLLOW_ORIENTATION)
    private var reviewExitDrafts by mutableStateOf(false)
    private var storageVolumeChanges: AutoCloseable? = null
    private val appOwner get() = application as DroideApplication

    private val notificationPermission = activityResultRegistry.register(
        "droide-notification-permission", this, ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (ApplicationWorkAdmission.isOpen) {
            if (granted) refreshSessionNotification()
            else Toast.makeText(this, "Notifications are off. WakeLock and Exit are in Settings → Notifications.", Toast.LENGTH_LONG).show()
        }
    }

    private fun openNotificationSettings() {
        runCatching {
            DeveloperSessionNotifications.openSettings(this)
        }.onFailure { Toast.makeText(this, "Notification settings are unavailable", Toast.LENGTH_LONG).show() }
    }

    private val terminalHistoryExport = com.baystudio.droide.core.TerminalHistoryExportRequest()
    private val terminalHistoryPickers = mutableMapOf<String, androidx.activity.result.ActivityResultLauncher<String>>()
    private fun terminalHistoryPicker(requestId: String): androidx.activity.result.ActivityResultLauncher<String> {
        val launcher = activityResultRegistry.register("droide-terminal-history-$requestId",
            ActivityResultContracts.CreateDocument("text/plain")) { uri ->
            terminalHistoryPickers.remove(requestId)?.unregister()
            completeTerminalHistoryPicker(requestId, uri)
        }
        // A restored pending result may be delivered synchronously by register().
        if (terminalHistoryExport.pickerOutstanding == requestId) terminalHistoryPickers[requestId] = launcher
        else launcher.unregister()
        return launcher
    }
    private fun completeTerminalHistoryPicker(requestId: String, uri: Uri?) {
        val epoch = ApplicationWorkAdmission.currentEpoch.takeIf { ApplicationWorkAdmission.isOpen }
        val result = terminalHistoryExport.pickerResult(requestId, uri != null, epoch)
        result.message?.let { Toast.makeText(this, it, Toast.LENGTH_LONG).show() }
        val ticket = result.ticket
        if (uri != null && ticket != null) {
            lifecycleScope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                try {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        val owner = kotlinx.coroutines.currentCoroutineContext()
                        fun checkOwner() {
                            owner.ensureActive()
                            check(ApplicationWorkAdmission.isCurrentOpen(ticket.epoch)) { "Export owner retired" }
                        }
                        com.baystudio.droide.core.TerminalHistoryExportWriter.write(ticket.history,
                            open = { contentResolver.openOutputStream(uri, "wt") }, checkOwner = ::checkOwner)
                    }
                    Toast.makeText(this@MainActivity, "Retained terminal snapshot exported", Toast.LENGTH_LONG).show()
                } catch (cancelled: CancellationException) {
                    // No success publication; a provider may already contain a partial file.
                    if (!isFinishing) Toast.makeText(this@MainActivity,
                        "Terminal export interrupted. The chosen file may be incomplete.", Toast.LENGTH_LONG).show()
                    throw cancelled
                } catch (_: Exception) {
                    Toast.makeText(this@MainActivity,
                        "Terminal export failed. The chosen file may be incomplete; check it before retrying.", Toast.LENGTH_LONG).show()
                } finally {
                    terminalHistoryExport.finish(ticket)
                }
            }
        }
    }

    /** Explicit user export of immutable retained text; never recaptures the currently selected tab. */
    internal fun exportTerminalHistory(history: com.baystudio.droide.core.TerminalRetainedHistory) {
        val epoch = ApplicationWorkAdmission.currentEpoch
        ApplicationWorkAdmission.withOpen(epoch) {
            val previousRequest = terminalHistoryExport.pickerOutstanding
            if (terminalHistoryExport.retireUnavailableSnapshot()) {
                terminalHistoryPickers.remove(previousRequest)?.unregister()
                Toast.makeText(this, "The previous snapshot was lost. Starting a new export; its old destination may be empty.", Toast.LENGTH_LONG).show()
            }
            val ticket = terminalHistoryExport.begin(history, epoch)
            try { terminalHistoryPicker(ticket.requestId).launch("droide-terminal-history-${System.currentTimeMillis()}.txt") }
            catch (failure: Exception) {
                terminalHistoryPickers.remove(ticket.requestId)?.unregister()
                terminalHistoryExport.launchFailed(ticket)
                throw failure
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("terminal-history-picker-pending", terminalHistoryExport.pickerOutstanding)
        outState.putBoolean("terminal-history-write-active", terminalHistoryExport.writeActive)
        super.onSaveInstanceState(outState)
    }

    private val pickTree = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null && ApplicationWorkAdmission.isOpen) {
            val permission = runCatching {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
            if (permission.isFailure) {
                Toast.makeText(this, "Cannot persist folder access: ${permission.exceptionOrNull()?.message}", Toast.LENGTH_LONG).show()
                return@registerForActivityResult
            }
            workspaceModel.projectChanges.openFolder(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        terminalHistoryExport.restoreOutstanding(savedInstanceState?.getString("terminal-history-picker-pending"))
        terminalHistoryExport.pickerOutstanding?.let(::terminalHistoryPicker)
        if (savedInstanceState?.getBoolean("terminal-history-write-active") == true) {
            Toast.makeText(this, "Previous terminal export result is unavailable. Check the chosen file before retrying.", Toast.LENGTH_LONG).show()
        }
        // Stable for the Activity lifetime. Compose owns main-window safe space on every
        // supported API, rather than changing decor fitting when the editor hides a bar.
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            // DEFAULT changes legacy window bounds when a status-bar cutout enters immersive
            // mode. Keep those bounds stable; the root still pads every physical cutout edge.
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            // Android 15 draws both bars transparently. Earlier releases paint the platform theme's
            // opaque bar colors over the bands the root colors to continue the UI beside them.
            @Suppress("DEPRECATION")
            window.statusBarColor = android.graphics.Color.TRANSPARENT
            @Suppress("DEPRECATION")
            window.navigationBarColor = android.graphics.Color.TRANSPARENT
        }
        appOwner.attachUserInterface(this)
        if (ApplicationWorkAdmission.isOpen) lifecycleScope.coroutineContext[Job]?.let { appOwner.uiWorkOwner?.register(it) }
        workspaceModel = ViewModelProvider(this)[WorkspaceViewModel::class.java]
        applyDroideOrientationStatusBar(window, resources.configuration.orientation, editorStatusBarRequest)
        handleGitHubOAuthCallback(intent)
        handleExitIntent(intent)
        handleExplorerExportIntent(intent)

        setContent {
            val epoch by appOwner.interfaceEpoch.collectAsState()
            val exit by appOwner.exitState.collectAsState()
            val releaseUi by appOwner.releaseWorkspaceUi.collectAsState()
            val closeUi by appOwner.closeWorkspaceUi.collectAsState()
            val startFailure by appOwner.startupFailure.collectAsState()
            var finishWhenExitCompletes by remember { mutableStateOf(appOwner.mayPresentWorkspace(this@MainActivity) && !exit.completed) }
            LaunchedEffect(exit.started, exit.completed, closeUi) {
                if (exit.started && !exit.completed && appOwner.mayPresentWorkspace(this@MainActivity)) finishWhenExitCompletes = true
                if (closeUi && appOwner.shouldCloseUserInterface(this@MainActivity)) finishAndRemoveTask()
            }
            if (epoch == null) {
                DroideTheme { Surface(Modifier.fillMaxSize()) {
                    DroideWindowInsetsHost {
                        WorkspaceStoppedScreen(
                            canOpen = (!exit.started || exit.completed) && !(exit.completed && finishWhenExitCompletes),
                            failure = startFailure,
                            onOpen = open@{
                                // The retiring Activity owns a cancelled lifecycle scope; only a
                                // fresh stopped Activity may reopen after this one finishes.
                                if (exit.completed && finishWhenExitCompletes) return@open
                                try {
                                    appOwner.openFromUser()
                                    // Rearm synchronously: a fast later Exit may conflate its running state.
                                    finishWhenExitCompletes = true
                                    appOwner.attachUserInterface(this@MainActivity)
                                    refreshSessionNotification()
                                    lifecycleScope.coroutineContext[Job]?.let { appOwner.uiWorkOwner?.register(it) }
                                }
                                catch (failure: Exception) { appOwner.startupFailure.value = failure.message?.take(300) ?: "Could not open Droide" }
                            },
                        )
                    }
                } }
                return@setContent
            }
            val runtime by workspaceModel.coordinator.runtime.collectAsState()
            val error by workspaceModel.initError.collectAsState()
            val runtimeFailure by workspaceModel.runtimeFailure.collectAsState()
            LaunchedEffect(runtimeFailure) {
                runtimeFailure?.let { event ->
                    // Report the failed operation without closing the active editor/terminal.
                    event.deliverWorkspaceFailure(
                        showMessage = { message -> Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show() },
                        consume = workspaceModel::consumeRuntimeFailure,
                    )
                }
            }
            val projectChanges = workspaceModel.projectChanges
            val projectNotice by projectChanges.notice.collectAsState()
            LaunchedEffect(projectNotice) {
                projectNotice?.let { shown ->
                    Toast.makeText(this@MainActivity, getString(shown.message, shown.detail), Toast.LENGTH_LONG).show()
                    projectChanges.consume(shown)
                }
            }
            val folderSyncQuestion by projectChanges.folderSyncQuestion.collectAsState()
            val importingFolder by projectChanges.folderImport.collectAsState()
            DroideTheme {
                Surface(Modifier.fillMaxSize()) {
                    DroideWindowInsetsHost(editorStatusBarRequest) {
                    com.baystudio.droide.ui.EnvironmentSetupHost(workspaceModel.environmentSetup,
                        allowed = !exit.started && !releaseUi && appOwner.mayPresentWorkspace(this@MainActivity)) {
                    val rt = runtime
                    if (releaseUi || !appOwner.mayPresentWorkspace(this@MainActivity)) {
                        ExitStatusContent(exit, appOwner::retryExit, onReviewDrafts = { if (appOwner.exitDraftUi != null) reviewExitDrafts = true })
                    } else if (rt == null) {
                        Column(Modifier.fillMaxSize()) {
                        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                            if (error == null) {
                                // Subscribe only while no runtime exists. A ready/warm workspace
                                // skips welcome entirely; readiness never waits for UI animation.
                                val startup by workspaceModel.coordinator.startup.collectAsState()
                                WorkspaceLoadingScreen(startup.phase)
                            } else Column(
                                Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                val reviewedGeneration by workspaceModel.emptySetupGeneration.collectAsState()
                                val missingProjects by workspaceModel.missingProjects.collectAsState()
                                WorkspaceStartupFailureContent(
                                    error = error ?: "Unknown error",
                                    onRetry = workspaceModel::initializeWorkspace,
                                    onTemporaryBuiltins = workspaceModel::initializeWithBuiltinsTemporarily,
                                    onFinishEmptySetup = reviewedGeneration?.let { generation ->
                                        { workspaceModel.finishEmptySetup(generation) }
                                    },
                                    missingProjects = missingProjects,
                                    onRemoveMissing = { workspaceModel.removeMissingProjects(missingProjects) },
                                )
                                ProjectCatalogRecoveryEntry(workspaceModel.coordinator.projects)
                            }
                        }
                        }
                    } else {
                        Column(Modifier.fillMaxSize()) {
                            if (rt.startupMode == com.baystudio.droide.core.WorkspaceStartupMode.TEMPORARY_BUILTINS) {
                                Text(
                                    stringResource(R.string.ui_temporary_built_in_startup) + com.baystudio.droide.core.TEMPORARY_COMPONENTS_UNAVAILABLE +
                                        " Normal startup returns after the app process restarts.",
                                    modifier = Modifier.fillMaxWidth().padding(8.dp),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            Box(Modifier.weight(1f)) {
                        // Every new abnormal exit gets a different key, including consecutive crash restarts.
                        // Rotation retains the process decision.
                        key(rt.project.id, rt.files.root.canonicalPath, workspaceModel.startupRecovery.deferEditorReopen,
                            workspaceModel.startupRecovery.recoveryGeneration) {
                            WorkspaceNoticeHost(rt.project.id) {
                            CompositionLocalProvider(com.baystudio.droide.ui.LocalExitUiWorkOwner provides appOwner.uiWorkOwner) {
                            IdeScreen(
                                files = rt.files,
                                imports = rt.imports,
                                exports = rt.exports,
                                exportWorkspaceName = rt.project.name,
                                documents = rt.documentAuthority,
                                terminalManager = rt.terminals,
                                git = rt.git,
                                lsp = rt.lsp,
                                debugger = rt.debugger,
                                agent = rt.agent,
                                agentUiState = workspaceModel.agentUiStateFor(rt),
                                agentBrowser = rt.agentBrowser,
                                agentPlugins = rt.agentPlugins,
                                githubAccount = workspaceModel.coordinator.githubAccount,
                                providerConnections = workspaceModel.coordinator.providerConnections,
                                localLlamaModels = workspaceModel.coordinator.localLlamaAgentModels,
                                androidDevelopment = rt.androidDevelopment,
                                extensions = rt.extensions,
                                execution = rt.execution,
                                deviceBridge = workspaceModel.coordinator.deviceBridge,
                                approvals = workspaceModel.coordinator.approvals(),
                                projectManager = workspaceModel.coordinator.projects,
                                recoveryBridge = editorRecoveryBridge,
                                recoveryStore = workspaceModel.editorRecoveryStoreFor(rt),
                                editorState = workspaceModel.editorStateFor(rt),
                                explorerState = workspaceModel.explorerStateFor(rt),
                                explorerRefresh = workspaceModel.explorerRefreshFor(rt),
                                startupRecovery = workspaceModel.startupRecovery,
                                onNotificationSettings = ::openNotificationSettings,
                                onExitSession = epoch?.let { session ->
                                    { if (ApplicationWorkAdmission.isCurrentOpen(session)) appOwner.requestExit(session, this@MainActivity) }
                                },
                                onEditorStatusBarChange = ::updateEditorStatusBar,
                                onPickSaf = {
                                    runCatching { pickTree.launch(null) }.onFailure { failure ->
                                        Toast.makeText(this@MainActivity, "Cannot open folder picker: ${failure.message ?: "unavailable"}", Toast.LENGTH_LONG).show()
                                    }
                                },
                                safLinked = rt.safMirror != null,
                                onReconcileSaf = { workspaceModel.coordinator.reconcileActiveSaf() },
                                onProjectSwitch = projectChanges::switch,
                                onProjectCreate = projectChanges::create,
                                onProjectClone = projectChanges::clone,
                                onPermissionRuleChange = { action, effect -> workspaceModel.coordinator.updateActivePermissionSetting(rt.project.id, action, effect) },
                            )
                            }
                            }
                        }
                            }
                        }
                    }
                    if (!exit.started) importingFolder?.let { progress ->
                        FolderImportProgressDialog(progress, onCancel = projectChanges::cancelFolder)
                    }
                    if (!exit.started) folderSyncQuestion?.let { FolderSyncQuestionDialog(it) }
                    }
                    }
                    if (reviewExitDrafts) appOwner.exitDraftUi?.let { draftState ->
                        com.baystudio.droide.ui.RecoveredExitDraftsDialog(draftState) { reviewExitDrafts = false }
                    }

                }
            }
        }
    }


    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleGitHubOAuthCallback(intent)
        handleExitIntent(intent)
        handleExplorerExportIntent(intent)
    }

    override fun onDestroy() {
        terminalHistoryPickers.values.toList().forEach { it.unregister() }
        terminalHistoryPickers.clear()
        appOwner.beforeActivityDestroyed(this)
        super.onDestroy()
    }

    override fun onStart() {
        super.onStart()
        if (ApplicationWorkAdmission.isOpen && BuildConfig.DEVICE_STORAGE && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            storageVolumeChanges = try {
                StorageAccessController.get(this).observeVolumes(::refreshDeviceStorage)
            } catch (error: RuntimeException) {
                Log.w("DroideStorage", "Android volume notifications are unavailable", error)
                null
            }
        }
    }

    private fun refreshDeviceStorage() {
        if (!ApplicationWorkAdmission.isOpen) return
        lifecycleScope.launch(Dispatchers.IO) {
            try { StorageAccessController.get(this@MainActivity).refresh() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { Log.w("DroideStorage", "Could not refresh Android file access", error) }
        }
    }

    override fun onResume() {
        super.onResume()
        if (BuildConfig.DEVICE_STORAGE && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            refreshDeviceStorage()
        }
        refreshSessionNotification()
    }

    private fun refreshSessionNotification() {
        if (!ApplicationWorkAdmission.isOpen || isFinishing || !appOwner.mayPresentWorkspace(this)) return
        DevelopmentForegroundService.ensureSession(this)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            val preferences = getSharedPreferences("notification-access", MODE_PRIVATE)
            if (!preferences.getBoolean("requested", false)) {
                preferences.edit().putBoolean("requested", true).apply()
                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun handleExitIntent(intent: Intent?) {
        if (intent?.action != ApplicationWorkAdmission.ACTION_REQUEST_EXIT) return
        val epoch = intent.getStringExtra(ApplicationWorkAdmission.EXTRA_EXIT_EPOCH).orEmpty()
        intent.action = null
        if (ApplicationWorkAdmission.isCurrentOpen(epoch)) appOwner.requestExit(epoch, this)
    }

    private fun handleExplorerExportIntent(intent: Intent?) {
        if (intent?.action != com.baystudio.droide.core.ExportForegroundService.ACTION_SHOW) return
        val id = intent.getStringExtra(com.baystudio.droide.core.ExportForegroundService.EXTRA_ID).orEmpty()
        val epoch = intent.getStringExtra(com.baystudio.droide.core.ExportForegroundService.EXTRA_EPOCH).orEmpty()
        // Consume one-shot navigation only. A stale notification never reopens work
        // admission or retargets an export to the currently selected project.
        intent.action = null
        if (id.isNotEmpty() && ApplicationWorkAdmission.isCurrentOpen(epoch)) {
            com.baystudio.droide.core.ExportController.requestOpen(id, epoch)
        }
    }

    private fun handleGitHubOAuthCallback(intent: Intent?) {
        if (intent?.action != GitHubOAuthCallbackActivity.ACTION_GITHUB_OAUTH_CALLBACK) return
        if (!ApplicationWorkAdmission.isOpen) { intent.action = null; intent.data = null; return }
        val callback = intent.data?.toString() ?: return
        // Activity recreation must not replay a one-shot authorization code after GitHubAccountManager has already claimed it.

        intent.action = null
        intent.data = null
        lifecycleScope.launch { workspaceModel.coordinator.githubAccount.handleCallback(callback) }
    }

    private fun updateEditorStatusBar(request: EditorStatusBarRequest) {
        if (editorStatusBarRequest == request) return
        editorStatusBarRequest = request
        applyDroideOrientationStatusBar(window, resources.configuration.orientation, request)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            

            applyDroideOrientationStatusBar(window, resources.configuration.orientation, editorStatusBarRequest)
        }
    }

    override fun onStop() {
        try { storageVolumeChanges?.close() }
        catch (error: RuntimeException) { Log.w("DroideStorage", "Could not unregister Android volume notifications", error) }
        storageVolumeChanges = null

        try {
            if (ApplicationWorkAdmission.isOpen && ::workspaceModel.isInitialized) {
                editorRecoveryBridge.captureRequest()?.let(workspaceModel::persistEditorRecovery)
                workspaceModel.persistTerminalRecovery()
                workspaceModel.persistAgentDrafts()
            }
        } catch (error: Exception) {
            Log.w("DroideLifecycle", "Best-effort onStop recovery skipped", error)
        } finally {
            super.onStop()
        }
    }
}

@Composable
private fun FolderImportProgressDialog(
    progress: SafMirrorProgress,
    onCancel: () -> Unit,
) {
    val phaseLabel = when (progress.phase) {
        SafMirrorPhase.PREPARING -> "Preparing folder…"
        SafMirrorPhase.COPYING_EXTERNAL -> "Importing folder…"
        SafMirrorPhase.SCANNING_LOCAL -> "Checking workspace…"
        SafMirrorPhase.RESOLVING -> "Resolving changes…"
        SafMirrorPhase.CANCELLING -> "Cancelling safely…"
        SafMirrorPhase.APPLYING -> "Applying changes safely…"
        SafMirrorPhase.FINALIZING -> "Finishing safely…"
    }
    val detail = when (progress.phase) {
        SafMirrorPhase.COPYING_EXTERNAL -> "${progress.filesProcessed} files · ${formatImportBytes(progress.bytesProcessed)} copied"
        SafMirrorPhase.SCANNING_LOCAL -> "${progress.filesProcessed} files · ${formatImportBytes(progress.bytesProcessed)} checked"
        SafMirrorPhase.RESOLVING,
        SafMirrorPhase.APPLYING,
        SafMirrorPhase.FINALIZING -> "${progress.filesProcessed} files · ${formatImportBytes(progress.bytesProcessed)} prepared"
        else -> "Droide is keeping the workspace responsive while this runs."
    }

    AlertDialog(
        onDismissRequest = {},
        title = { Text(stringResource(R.string.ui_opening_folder)) },
        text = {
            Column(verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
                Text(phaseLabel, style = MaterialTheme.typography.bodyMedium)
                LinearProgressIndicator(Modifier.fillMaxWidth().height(4.dp))
                Text(detail, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                progress.currentPath?.let { path ->
                    Text(
                        path,
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            if (progress.cancellable) TextButton(onClick = onCancel) { Text(stringResource(R.string.ui_cancel)) }
        },
    )
}

@Composable
internal fun FolderSyncQuestionDialog(question: WorkspaceProjectChanges.FolderSyncQuestion) {
    AlertDialog(
        onDismissRequest = { question.answer(false) },
        title = { Text(stringResource(if (question.opening) R.string.project_open_unsynced_title else R.string.project_sync_pending_title, question.project)) },
        text = {
            Column(verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
                Text(stringResource(if (question.opening) R.string.project_open_unsynced_note else R.string.project_sync_pending_note))
                if (question.detail.isNotBlank()) Text(question.detail, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = { question.answer(true) }) { Text(stringResource(if (question.opening) R.string.project_open_unsynced_open else R.string.project_sync_pending_leave)) } },
        dismissButton = { TextButton(onClick = { question.answer(false) }) { Text(stringResource(if (question.opening) R.string.ui_cancel else R.string.project_sync_pending_stay)) } },
    )
}

private fun formatImportBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024L * 1024L -> java.lang.String.format(java.util.Locale.US, "%.2f GiB", bytes / (1024.0 * 1024.0 * 1024.0))
    bytes >= 1024L * 1024L -> java.lang.String.format(java.util.Locale.US, "%.1f MiB", bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> java.lang.String.format(java.util.Locale.US, "%.1f KiB", bytes / 1024.0)
    else -> "$bytes B"
}

/** Actions are explicit and displayed only while no runtime exists and startup has failed. */
@Composable
internal fun WorkspaceStartupFailureContent(
    error: String,
    onRetry: () -> Unit,
    onTemporaryBuiltins: () -> Unit,
    onFinishEmptySetup: (() -> Unit)? = null,
    missingProjects: List<com.baystudio.droide.core.DroideProject> = emptyList(),
    onRemoveMissing: () -> Unit = {},
) {
    Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(stringResource(R.string.ui_cannot_initialize_workspace), style = MaterialTheme.typography.titleMedium)
        Text(error, style = MaterialTheme.typography.bodySmall)
        if (onFinishEmptySetup != null) {
            Button(onClick = onFinishEmptySetup) { Text(stringResource(R.string.ui_finish_setup_for_empty_workspace)) }
        }
        if (missingProjects.isNotEmpty()) {
            val defaultMissing = missingProjects.any { it.id == "default" }
            val onlyDefault = defaultMissing && missingProjects.size == 1
            Text(stringResource(R.string.project_missing_folders, missingProjects.joinToString { it.name }),
                Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(if (onlyDefault) R.string.project_missing_only_default_note else R.string.project_missing_note),
                style = MaterialTheme.typography.bodySmall)
            if (defaultMissing && !onlyDefault) Text(stringResource(R.string.project_missing_default_note), style = MaterialTheme.typography.bodySmall)
            Button(onClick = onRemoveMissing) {
                Text(stringResource(if (onlyDefault) R.string.project_missing_new_default else R.string.project_missing_remove))
            }
        }
        Button(onClick = onRetry) { Text(stringResource(R.string.ui_retry_normal_startup)) }
        if (onFinishEmptySetup != null) return@Column
        Text(
            stringResource(R.string.ui_you_can_open_the_saved_project_temporarily_w) +
                "Installed extensions, language servers and automatic tool setup will be unavailable. " +
                "Extensions and project data will not be deleted. Normal startup returns after the app process restarts.",
            style = MaterialTheme.typography.bodySmall,
        )
        OutlinedButton(onClick = onTemporaryBuiltins) { Text(stringResource(R.string.ui_open_temporarily_with_built_ins)) }
    }
}

@Composable
private fun ExitStatusContent(state: ApplicationExitSequence.State, retry: () -> Unit, onReviewDrafts: () -> Unit) {
    Column(Modifier.padding(16.dp), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp)) {
        Text(state.stage.ifBlank { "Preserving drafts and stopping work" }, style = MaterialTheme.typography.titleMedium)
        if (state.running) LinearProgressIndicator(Modifier.fillMaxWidth())
        Text(stringResource(R.string.session_exit_time_limit, ApplicationExitDeadline.TIMEOUT_SECONDS))
        state.failure?.let { Text(it) }
        if (!state.running && !state.completed) {
            Button(onClick = retry) { Text(stringResource(R.string.ui_retry_exit)) }
            TextButton(onClick = onReviewDrafts) { Text(stringResource(R.string.ui_review_saved_chat_drafts)) }
        }
    }
}

