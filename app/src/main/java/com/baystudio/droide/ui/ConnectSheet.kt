package com.baystudio.droide.ui

import androidx.compose.ui.res.stringResource
import com.baystudio.droide.R
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.Configuration
import android.os.SystemClock
import androidx.compose.foundation.clickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.Login
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.baystudio.droide.BuildConfig
import com.baystudio.droide.core.OpenRouterFree
import com.baystudio.droide.core.ProviderAuthMethodDescriptor
import com.baystudio.droide.core.ProviderAuthMethodKind
import com.baystudio.droide.core.ProviderConnectionBackend
import com.baystudio.droide.core.ModelsDevCatalog
import com.baystudio.droide.core.NineRouterProvider
import com.baystudio.droide.core.ProviderRegistry
import com.baystudio.droide.core.UserProviderDefinition
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch






@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProviderConnectionSheet(
    connectionBackend: ProviderConnectionBackend,
    initialProviderId: String? = null,
    githubOAuthClientId: String = BuildConfig.GITHUB_OAUTH_CLIENT_ID,
    onConnected: (providerId: String, validatedModel: String) -> Unit,
    onDisconnected: (providerId: String) -> Unit = {},
    onDismiss: () -> Unit,
) {
    // A form must use the full available viewport, including after the IME opens.
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    DroideModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) { dismiss ->
        ConnectSheet(
            connectionBackend = connectionBackend,
            initialProviderId = initialProviderId,
            githubOAuthClientId = githubOAuthClientId,
            onConnected = onConnected,
            onDisconnected = onDisconnected,
            onDismiss = dismiss,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun ConnectSheet(
    connectionBackend: ProviderConnectionBackend,
    modifier: Modifier = Modifier,
    initialProviderId: String? = null,
    githubOAuthClientId: String = BuildConfig.GITHUB_OAUTH_CLIENT_ID,
    onConnected: (providerId: String, validatedModel: String) -> Unit,
    onDisconnected: (providerId: String) -> Unit = {},
    onDismiss: () -> Unit,
) {
    val configuration = LocalConfiguration.current
    val context = LocalContext.current
    val backendRevision by connectionBackend.revision.collectAsState()
    val catalogRevision by ModelsDevCatalog.revision.collectAsState()
    val userRevision by ProviderRegistry.userRevision.collectAsState()
    val landscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    val twoPane = landscape && configuration.screenWidthDp >= 600
    val scope = rememberWorkspaceCoroutineScope()
    val uriHandler = LocalUriHandler.current
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val credentialVisibility = remember { BringIntoViewRequester() }
    val detailVisibility = remember { BringIntoViewRequester() }
    val noticeVisibility = remember { BringIntoViewRequester() }
    val modelsVisibility = remember { BringIntoViewRequester() }
    var detailRequests by remember { mutableIntStateOf(0) }
    var credentialFocused by remember { mutableStateOf(false) }
    var detailViewportHeight by remember { mutableIntStateOf(0) }

    var query by rememberSaveable { mutableStateOf("") }
    var selectedProviderId by rememberSaveable(initialProviderId) {
        mutableStateOf(initialProviderId?.takeIf { ProviderRegistry.findById(it) != null })
    }
    var selectedMethodId by rememberSaveable { mutableStateOf<String?>(null) }
    var credential by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var info by remember { mutableStateOf<String?>(null) }
    val requestFence = remember { ProviderFormRequestFence() }
    var validatedProviderId by remember { mutableStateOf<String?>(null) }
    var validatedModels by remember { mutableStateOf<List<String>>(emptyList()) }
    var modelQuery by rememberSaveable { mutableStateOf("") }
    var selectedModel by rememberSaveable { mutableStateOf<String?>(null) }
    var oauthChallenge by remember { mutableStateOf<ProviderConnectionBackend.OAuthChallenge?>(null) }
    var oauthJob by remember { mutableStateOf<Job?>(null) }
    var oauthRemainingSeconds by remember { mutableLongStateOf(0L) }
    var customEditor by remember { mutableStateOf(false) }
    var editingProvider by remember { mutableStateOf<UserProviderDefinition?>(null) }

    DisposableEffect(Unit) { onDispose { requestFence.invalidate(); oauthJob?.cancel() } }
    DisposableEffect(oauthChallenge?.sessionId) {
        val sessionId = oauthChallenge?.sessionId
        onDispose { sessionId?.let(connectionBackend::cancelOAuth) }
    }
    LaunchedEffect(oauthChallenge?.sessionId) {
        val challenge = oauthChallenge ?: run { oauthRemainingSeconds = 0L; return@LaunchedEffect }
        val deadline = SystemClock.elapsedRealtime() + challenge.expiresInSeconds.coerceIn(1, 1800) * 1_000L
        while (oauthChallenge?.sessionId == challenge.sessionId) {
            val remaining = ((deadline - SystemClock.elapsedRealtime() + 999L) / 1_000L).coerceAtLeast(0L)
            oauthRemainingSeconds = remaining
            if (remaining <= 0L) {
                requestFence.invalidate()
                connectionBackend.cancelOAuth(challenge.sessionId)
                oauthJob?.cancel()
                oauthJob = null
                oauthChallenge = null
                busy = false
                error = "GitHub login code expired. Start a new login."
                break
            }
            delay(1_000L)
        }
    }

    val showingFree = selectedProviderId == OpenRouterFree.ID
    val providers = remember(query, backendRevision, catalogRevision, userRevision, showingFree) {
        if (showingFree) return@remember emptyList()
        ProviderRegistry.all
            .filter { query.isBlank() || it.name.contains(query, true) || it.id.contains(query, true) }
            .sortedWith(compareByDescending<com.baystudio.droide.core.AiProvider> {
                connectionBackend.snapshot(it.id).status == ProviderConnectionBackend.Status.CONNECTED
            }.thenBy { it.name.lowercase() })
    }
    val selectedProvider = selectedProviderId?.let(ProviderRegistry::findById)
    val authMethods = remember(selectedProviderId, backendRevision, catalogRevision, userRevision) {
        selectedProviderId?.let { runCatching { connectionBackend.authMethods(it) }.getOrDefault(emptyList()) }.orEmpty()
    }
    val selectedMethod = authMethods.firstOrNull { it.id == selectedMethodId }
    LaunchedEffect(credentialFocused, detailViewportHeight, selectedProviderId, selectedMethod?.id) {
        if (credentialFocused && selectedMethod?.storesSecret == true && detailViewportHeight > 0) {
            // The scroll viewport is measured after insets are consumed. This also
            // covers IME animations and rotation without guessing keyboard height.
            withFrameNanos { }
            credentialVisibility.bringIntoView()
        }
    }
    // The provider list sits above the details, so a choice made there would otherwise stay off a short screen.
    LaunchedEffect(detailRequests) { if (detailRequests > 0) { withFrameNanos { }; detailVisibility.bringIntoView() } }
    // The button for the selected model is always visible, so the model it stands for has to be visible as well.
    LaunchedEffect(error, info, validatedModels) {
        if (error == null && info == null) return@LaunchedEffect
        withFrameNanos { }
        (if (error == null && validatedModels.isNotEmpty()) modelsVisibility else noticeVisibility).bringIntoView()
    }
    val snapshot = remember(selectedProviderId, backendRevision, userRevision) {
        if (showingFree) null else selectedProviderId?.let(connectionBackend::snapshot)
    }
    val visibleModels = remember(validatedModels, modelQuery) {
        if (modelQuery.isBlank()) validatedModels else validatedModels.filter { it.contains(modelQuery, ignoreCase = true) }
    }

    fun preferredMethodId(methods: List<ProviderAuthMethodDescriptor>, currentMethodId: String? = null): String? =
        currentMethodId?.takeIf { current -> methods.any { it.id == current } }
            ?: methods.firstOrNull { it.id == "device-oauth" && githubOAuthClientId.isNotBlank() }?.id
            ?: methods.firstOrNull()?.id

    fun openGitHubVerification(challenge: ProviderConnectionBackend.OAuthChallenge): Boolean =
        runCatching {
            uriHandler.openUri(challenge.verificationUri)
            true
        }.getOrDefault(false)

    fun oauthFailureMessage(reason: String): String = when (reason) {
        "oauth_session_expired" -> "GitHub login expired. Start a new login."
        "oauth_session_not_found" -> "GitHub login session ended. Start a new login."
        "access_denied" -> "GitHub login was cancelled or denied."
        "device_flow_disabled" -> "GitHub device login is not enabled for Droide's registered OAuth application."
        "incorrect_client_credentials" -> "Droide's configured GitHub OAuth client ID was rejected."
        else -> "GitHub login failed: ${reason.take(160)}"
    }

    fun clearTransient(keepModels: Boolean = false) {
        requestFence.invalidate()
        oauthJob?.cancel()
        oauthJob = null
        oauthChallenge = null
        credential = ""
        error = null
        info = null
        if (!keepModels) {
            validatedProviderId = null
            validatedModels = emptyList()
            selectedModel = null
            modelQuery = ""
        }
    }

    LaunchedEffect(catalogRevision, userRevision, initialProviderId) {
        val requested = initialProviderId?.takeIf { ProviderRegistry.findById(it) != null }
        if ((selectedProviderId == null && requested != null) ||
            (selectedProviderId != null && ProviderRegistry.findById(selectedProviderId!!) == null)) {
            clearTransient()
            busy = false
            selectedProviderId = requested
        }
    }

    fun selectProvider(id: String) {
        if (busy) return
        focusManager.clearFocus()
        selectedProviderId = id
        val current = connectionBackend.snapshot(id)
        val methods = runCatching { connectionBackend.authMethods(id) }.getOrDefault(emptyList())
        selectedMethodId = preferredMethodId(methods, current.authMethodId)
        clearTransient()
        detailRequests++
    }

    LaunchedEffect(selectedProviderId, authMethods, snapshot?.authMethodId) {
        if (selectedProviderId != null && (selectedMethodId == null || authMethods.none { it.id == selectedMethodId })) {
            clearTransient()
            busy = false
            selectedMethodId = preferredMethodId(authMethods, snapshot?.authMethodId)
        }
    }

    fun acceptConnected(providerId: String, connected: ProviderConnectionBackend.Connected) {
        validatedProviderId = providerId
        validatedModels = connected.models.distinct().sorted()
        selectedModel = connected.models.firstOrNull { it == ProviderRegistry.byId(providerId).model }
            ?: connected.models.firstOrNull()
        credential = ""
        error = null
        info = "Connected with ${connected.snapshot.authMethodId ?: "provider authentication"}. Choose a model to use."
    }

    fun runConnect(method: ProviderAuthMethodDescriptor) {
        val id = selectedProviderId ?: return
        if (busy) return
        val ticket = requestFence.begin(id, method.id)
        val candidate = credential
        busy = true
        error = null
        info = null
        scope.launchUiCatching(onError = {
            if (requestFence.isCurrent(ticket, selectedProviderId, selectedMethodId)) {
                error = it.message ?: "Provider action failed"
            }
        }) {
            try {
                val result = connectionBackend.connect(ticket.providerId, method.id, candidate)
                requestFence.currentResult(ticket, selectedProviderId, selectedMethodId, result)
                    ?.onSuccess { acceptConnected(ticket.providerId, it) }
                    ?.onFailure { error = it.message ?: "Could not connect provider." }
            } finally {
                if (requestFence.isCurrent(ticket, selectedProviderId, selectedMethodId)) busy = false
            }
        }
    }

    fun beginDeviceOAuth() {
        val id = selectedProviderId ?: return
        if (githubOAuthClientId.isBlank()) {
            error = "GitHub device login is not configured. Use a GitHub OAuth token for now."
            return
        }
        if (busy) return
        val ticket = requestFence.begin(id, selectedMethodId)
        busy = true
        error = null
        info = null
        oauthJob?.cancel()
        oauthJob = scope.launchUiCatching(onError = {
            if (requestFence.isCurrent(ticket, selectedProviderId, selectedMethodId)) {
                busy = false; error = it.message ?: "Provider action failed"
            }
        }) {
            try {
                val started = connectionBackend.beginGitHubDeviceOAuth(ticket.providerId, githubOAuthClientId)
                val current = requestFence.currentResult(ticket, selectedProviderId, selectedMethodId, started)
                if (current == null) {
                    started.getOrNull()?.let { connectionBackend.cancelOAuth(it.sessionId) }
                    return@launchUiCatching
                }
                val challenge = current.getOrElse {
                    busy = false
                    error = it.message ?: "Could not start GitHub login."
                    return@launchUiCatching
                }
                oauthChallenge = challenge
                busy = false
                info = if (openGitHubVerification(challenge)) {
                    "GitHub opened in your browser. Approve access, then return to Droide."
                } else {
                    "Login started. Tap Open GitHub to continue in your browser."
                }
                while (true) {
                    val polled = connectionBackend.pollGitHubDeviceOAuth(challenge.sessionId)
                    if (!requestFence.isCurrent(ticket, selectedProviderId, selectedMethodId)) return@launchUiCatching
                    when (polled) {
                        is ProviderConnectionBackend.OAuthPoll.Pending -> delay(polled.retryAfterSeconds.coerceIn(1, 60) * 1_000L)
                        is ProviderConnectionBackend.OAuthPoll.Success -> {
                            oauthChallenge = null
                            acceptConnected(id, polled.connected)
                            return@launchUiCatching
                        }
                        is ProviderConnectionBackend.OAuthPoll.Failed -> {
                            oauthChallenge = null
                            error = oauthFailureMessage(polled.reason)
                            return@launchUiCatching
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                if (requestFence.isCurrent(ticket, selectedProviderId, selectedMethodId)) oauthChallenge = null
                throw cancelled
            } finally {
                if (requestFence.isCurrent(ticket, selectedProviderId, selectedMethodId)) busy = false
            }
        }
    }

    if (showingFree) {
        OpenRouterFreePanel(
            backend = connectionBackend,
            modifier = modifier,
            onUse = { model -> onConnected(OpenRouterFree.ID, model); onDismiss() },
            onDisconnected = onDisconnected,
            onBack = {
                clearTransient()
                selectedMethodId = null
                selectedProviderId = null
            },
            onClose = onDismiss,
        )
        return
    }

    val setupRouter = selectedProviderId == NineRouterProvider.ID && connectionBackend.customProvider(NineRouterProvider.ID) == null
    if (customEditor || setupRouter) {
        CustomProviderForm(
            backend = connectionBackend, initial = if (setupRouter) null else editingProvider, modifier = modifier,
            nineRouter = setupRouter || editingProvider?.id == NineRouterProvider.ID,
            onSaved = { saved ->
                editingProvider = null
                customEditor = false
                selectProvider(saved.id)
                info = "Provider saved. Connect and validate to choose a model."
            },
            onRemoved = { id ->
                editingProvider = null
                clearTransient(); selectedProviderId = null; selectedMethodId = null
                customEditor = false; onDisconnected(id)
            },
            onCancel = {
                if (setupRouter) selectedProviderId = null
                customEditor = false
                editingProvider = null
            },
        )
        return
    }

    val providerPane: @Composable ColumnScope.() -> Unit = {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it.take(160) },
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text(stringResource(R.string.ui_search_provider)) },
            leadingIcon = { Icon(Icons.Default.Search, null) },
            singleLine = true,
        )
        TextButton(onClick = {
            clearTransient(); editingProvider = null; customEditor = true
        }, enabled = !busy) {
            Icon(Icons.Default.Add, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.ui_add_custom_provider))
        }
        connectionBackend.customProviderLoadError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        LazyColumn(
            modifier = if (twoPane) Modifier.fillMaxWidth().weight(1f) else Modifier.fillMaxWidth().heightIn(max = 220.dp),
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            items(providers, key = { it.id }) { provider ->
                val connected = connectionBackend.snapshot(provider.id).status == ProviderConnectionBackend.Status.CONNECTED
                ListItem(
                    headlineContent = { ProviderIdentityLabel(provider.id, provider.name, iconSize = 20.dp) },
                    supportingContent = {
                        Text(
                            if (connected) stringResource(R.string.ui_connected) else provider.note,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (connected) DroideColors.Success else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = if (connected) 1 else 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    trailingContent = {
                        when {
                            selectedProviderId == provider.id -> Icon(Icons.Default.Check, stringResource(R.string.ui_selected_provider), tint = MaterialTheme.colorScheme.primary)
                            connected -> Icon(Icons.Default.CheckCircle, stringResource(R.string.ui_connected), tint = DroideColors.Success, modifier = Modifier.size(18.dp))
                            else -> Unit
                        }
                    },
                    modifier = Modifier.clickable(enabled = !busy) { selectProvider(provider.id) },
                )
                HorizontalDivider(color = DroideColors.Border.copy(alpha = .65f))
            }
        }
    }

    val isConnected = snapshot?.status == ProviderConnectionBackend.Status.CONNECTED
    val canConnect = selectedProvider != null && !isConnected && selectedMethod != null && selectedMethod.id != "device-oauth"
    val canReplace = isConnected && selectedMethod != null && selectedMethod.id != "device-oauth" &&
        (selectedMethod.id != snapshot?.authMethodId || (selectedMethod.storesSecret && credential.isNotBlank()))
    val credentialReady = selectedMethod != null && (!selectedMethod.storesSecret || credential.isNotBlank())
    val connectButton: @Composable () -> Unit = {
        Button(onClick = { selectedMethod?.let(::runConnect) }, enabled = !busy && credentialReady, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.ui_connect_validate))
        }
    }
    val replaceButton: @Composable () -> Unit = {
        Button(onClick = { selectedMethod?.let(::runConnect) }, enabled = !busy && credentialReady, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.ui_replace_connection))
        }
    }
    val useModelButton: @Composable () -> Unit = {
        Button(
            onClick = {
                if (!busy && validatedProviderId == selectedProviderId) {
                    selectedModel?.let { onConnected(requireNotNull(selectedProviderId), it); onDismiss() }
                }
            },
            enabled = selectedModel != null && validatedProviderId == selectedProviderId && !busy,
            modifier = Modifier.fillMaxWidth(),
        ) { Text(stringResource(R.string.ui_use_selected_model)) }
    }
    val primaryButton = when {
        canConnect -> connectButton
        canReplace -> replaceButton
        selectedProvider != null && validatedModels.isNotEmpty() -> useModelButton
        else -> null
    }

    val detailPane: @Composable ColumnScope.(Boolean) -> Unit = detail@{ pinned ->
        val provider = selectedProvider
        if (provider == null) {
            Box(Modifier.fillMaxWidth().height(96.dp), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.ui_choose_a_provider_to_continue), style = MaterialTheme.typography.bodyMedium, color = DroideColors.Muted)
            }
            return@detail
        }

        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                ProviderIdentityLabel(provider.id, provider.name, iconSize = 22.dp)
                Text(
                    if (snapshot?.status == ProviderConnectionBackend.Status.CONNECTED) uiString(R.string.ui_connected_x, snapshot.authMethodId) else stringResource(R.string.ui_choose_how_droide_should_authenticate),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (snapshot?.status == ProviderConnectionBackend.Status.CONNECTED) DroideColors.Success else DroideColors.Muted,
                )
            }
            if (snapshot?.status == ProviderConnectionBackend.Status.CONNECTED) {
                Icon(Icons.Default.CheckCircle, stringResource(R.string.ui_connected), tint = DroideColors.Success)
            }
            connectionBackend.customProvider(provider.id)?.let { definition ->
                IconButton(onClick = { clearTransient(); editingProvider = definition; customEditor = true }, enabled = !busy) {
                    Icon(Icons.Default.Edit, stringResource(R.string.ui_edit_custom_provider))
                }
            }
        }

        if (provider.id.startsWith("user.") && provider.configuredModels.isNotEmpty()) Text(
            stringResource(R.string.ui_validation_sends_a_short_request_for_each_co),
            style = MaterialTheme.typography.labelSmall, color = DroideColors.Muted,
        )

        if (authMethods.size > 1) {
            Text(stringResource(R.string.ui_authentication), style = MaterialTheme.typography.labelMedium, color = DroideColors.Muted)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                authMethods.forEach { method ->
                    FilterChip(
                        selected = selectedMethodId == method.id,
                        onClick = {
                            if (!busy) {
                                focusManager.clearFocus()
                                selectedMethodId = method.id
                                clearTransient()
                            }
                        },
                        enabled = !busy,
                        label = { Text(method.label) },
                    )
                }
            }
        }

        selectedMethod?.let { method ->
            when {
                method.id == "device-oauth" -> {
                    Surface(color = DroideColors.Surface2, shape = MaterialTheme.shapes.small) {
                        Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(stringResource(R.string.ui_github_device_login), style = MaterialTheme.typography.labelLarge)
                            oauthChallenge?.let { challenge ->
                                Text(challenge.verificationUri, style = MaterialTheme.typography.bodySmall, color = DroideColors.Primary)
                                Text(uiString(R.string.ui_code_x, challenge.userCode), style = MaterialTheme.typography.titleMedium)
                                Text(
                                    uiString(R.string.ui_waiting_for_authorization_expires_in_x, formatDuration(oauthRemainingSeconds)),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = DroideColors.Muted,
                                )
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    OutlinedButton(onClick = {
                                        if (openGitHubVerification(challenge)) {
                                            info = "GitHub opened. Approve access, then return to Droide."
                                            error = null
                                        } else {
                                            error = "Could not open the GitHub verification page. You can copy the URL and code manually."
                                        }
                                    }) { Text(stringResource(R.string.ui_open_github)) }
                                    OutlinedButton(onClick = {
                                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                        clipboard?.setPrimaryClip(ClipData.newPlainText("GitHub device code", challenge.userCode))
                                        info = "Verification code copied."
                                    }) { Text(stringResource(R.string.ui_copy_code)) }
                                    TextButton(onClick = {
                                        oauthJob?.cancel()
                                        oauthJob = null
                                        requestFence.invalidate()
                                        connectionBackend.cancelOAuth(challenge.sessionId)
                                        oauthChallenge = null
                                        busy = false
                                        info = "Login cancelled."
                                    }) { Text(stringResource(R.string.ui_cancel_login)) }
                                }
                            } ?: run {
                                Text(
                                    if (githubOAuthClientId.isBlank()) stringResource(R.string.ui_github_device_login_is_not_configured_in_thi)
                                    else stringResource(R.string.ui_github_sign_in_opens_in_your_browser_droide),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = DroideColors.Muted,
                                )
                                Button(onClick = ::beginDeviceOAuth, enabled = !busy && githubOAuthClientId.isNotBlank()) {
                                    Icon(Icons.Default.Login, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.ui_continue_with_github))
                                }
                            }
                        }
                    }
                }
                method.kind == ProviderAuthMethodKind.DEFAULT_CHAIN -> {
                    Text(
                        stringResource(R.string.ui_uses_the_provider_s_default_credential_chain),
                        style = MaterialTheme.typography.labelSmall,
                        color = DroideColors.Muted,
                    )
                }
                method.kind == ProviderAuthMethodKind.NONE -> {
                    Text(stringResource(R.string.ui_no_credential_required_the_endpoint_is_check), style = MaterialTheme.typography.labelSmall, color = DroideColors.Muted)
                }
                method.storesSecret -> {
                    OutlinedTextField(
                        value = credential,
                        onValueChange = { credential = it.take(262_144); error = null },
                        modifier = Modifier.fillMaxWidth()
                            .bringIntoViewRequester(credentialVisibility)
                            .onFocusChanged { credentialFocused = it.isFocused },
                        label = { Text(credentialLabel(method)) },
                        placeholder = { Text(if (method.kind == ProviderAuthMethodKind.CREDENTIAL_BUNDLE) stringResource(R.string.ui_paste_credential_json_bundle) else "••••••••") },
                        singleLine = method.kind != ProviderAuthMethodKind.CREDENTIAL_BUNDLE,
                        minLines = if (method.kind == ProviderAuthMethodKind.CREDENTIAL_BUNDLE) 3 else 1,
                        maxLines = if (method.kind == ProviderAuthMethodKind.CREDENTIAL_BUNDLE) 6 else 1,
                        visualTransformation = if (method.kind == ProviderAuthMethodKind.API_KEY || method.id == "github-token") PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
                        keyboardOptions = KeyboardOptions(
                            autoCorrectEnabled = false,
                            keyboardType = if (method.kind == ProviderAuthMethodKind.CREDENTIAL_BUNDLE) KeyboardType.Text else KeyboardType.Password,
                            imeAction = if (method.kind == ProviderAuthMethodKind.CREDENTIAL_BUNDLE) ImeAction.Default else ImeAction.Done,
                        ),
                        keyboardActions = KeyboardActions(onDone = {
                            focusManager.clearFocus()
                            keyboard?.hide()
                        }),
                    )
                }
            }
        }

        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        error?.let { DismissibleNotice(it, modifier = Modifier.bringIntoViewRequester(noticeVisibility), color = MaterialTheme.colorScheme.error, ownerKey = provider.id) }
        info?.let { DismissibleNotice(it, modifier = Modifier.bringIntoViewRequester(noticeVisibility), color = DroideColors.Success, ownerKey = provider.id) }

        if (isConnected) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        val ticket = requestFence.begin(provider.id, selectedMethodId)
                        busy = true; error = null; info = null
                        scope.launchUiCatching(onError = {
                            if (requestFence.isCurrent(ticket, selectedProviderId, selectedMethodId)) {
                                error = it.message ?: "Provider action failed"
                            }
                        }) {
                            try {
                                val result = connectionBackend.revalidate(ticket.providerId)
                                requestFence.currentResult(ticket, selectedProviderId, selectedMethodId, result)
                                    ?.onSuccess { acceptConnected(ticket.providerId, it) }
                                    ?.onFailure { error = it.message ?: "Could not revalidate provider." }
                            } finally {
                                if (requestFence.isCurrent(ticket, selectedProviderId, selectedMethodId)) busy = false
                            }
                        }
                    },
                    enabled = !busy,
                    modifier = Modifier.weight(1f),
                ) { Icon(Icons.Default.Refresh, null, Modifier.size(17.dp)); Spacer(Modifier.width(5.dp)); Text(stringResource(R.string.ui_refresh)) }
                OutlinedButton(
                    onClick = {
                        val ticket = requestFence.begin(provider.id, selectedMethodId)
                        busy = true; error = null
                        scope.launchUiCatching(onError = {
                            if (requestFence.isCurrent(ticket, selectedProviderId, selectedMethodId)) {
                                error = it.message ?: "Provider action failed"
                            }
                        }) {
                            try {
                                val result = connectionBackend.disconnect(ticket.providerId)
                                requestFence.currentResult(ticket, selectedProviderId, selectedMethodId, result)
                                    ?.onSuccess {
                                        busy = false
                                        clearTransient()
                                        selectedMethodId = authMethods.firstOrNull()?.id
                                        onDisconnected(ticket.providerId)
                                        info = "Disconnected from ${provider.name}."
                                    }?.onFailure { error = it.message ?: "Could not disconnect provider." }
                            } finally {
                                if (requestFence.isCurrent(ticket, selectedProviderId, selectedMethodId)) busy = false
                            }
                        }
                    },
                    enabled = !busy,
                    modifier = Modifier.weight(1f),
                ) { Icon(Icons.Default.LinkOff, null, Modifier.size(17.dp)); Spacer(Modifier.width(5.dp)); Text(stringResource(R.string.ui_disconnect)) }
            }
        } else if (canConnect && !pinned) connectButton()
        if (canReplace && !pinned) replaceButton()

        if (validatedModels.isNotEmpty()) {
            HorizontalDivider(color = DroideColors.Border)
            OutlinedTextField(
                value = modelQuery,
                onValueChange = { modelQuery = it.take(200) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.ui_search_models_2)) },
                leadingIcon = { Icon(Icons.Default.Search, null) },
                singleLine = true,
            )
            LazyColumn(
                modifier = Modifier.fillMaxWidth().bringIntoViewRequester(modelsVisibility).heightIn(max = 220.dp),
            ) {
                items(visibleModels, key = { it }) { model ->
                    ListItem(
                        headlineContent = { ModelIdentityLabel(provider.id, model, iconSize = 19.dp) },
                        trailingContent = { if (selectedModel == model) Icon(Icons.Default.Check, stringResource(R.string.ui_selected_model)) },
                        modifier = Modifier.clickable { selectedModel = model },
                    )
                }
            }
            if (!pinned || primaryButton !== useModelButton) useModelButton()
        }
    }

    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .heightIn(max = (configuration.screenHeightDp.dp * if (landscape) .88f else .90f))
            .navigationBarsPadding()
            .imePadding()
            .padding(horizontal = 16.dp, vertical = if (landscape) 8.dp else 12.dp),
    ) {
        // The main button stays in view, except when a keyboard leaves barely enough room for the field being typed in.
        val pinned = primaryButton != null && maxHeight >= PINNED_BUTTON_MIN_HEIGHT
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.ui_connect_provider_2), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.ui_byok_credentials_are_validated_before_droide), style = MaterialTheme.typography.labelSmall, color = DroideColors.Muted)
                }
                IconButton(onClick = onDismiss, enabled = !busy) { Icon(Icons.Default.Close, stringResource(R.string.ui_close_connect_provider)) }
            }

            if (twoPane) {
                Row(Modifier.fillMaxWidth().weight(1f, fill = false), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(.42f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(8.dp), content = providerPane)
                    VerticalDivider(color = DroideColors.Border)
                    Column(Modifier.weight(.58f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(
                            Modifier.fillMaxWidth().weight(1f, fill = false)
                                .onSizeChanged { detailViewportHeight = it.height }
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) { detailPane(pinned) }
                        if (pinned) primaryButton?.invoke()
                    }
                }
            } else {
                Column(
                    Modifier.fillMaxWidth().weight(1f, fill = false)
                        .onSizeChanged { detailViewportHeight = it.height }
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp), content = providerPane)
                    HorizontalDivider(color = DroideColors.Border)
                    Column(Modifier.fillMaxWidth().bringIntoViewRequester(detailVisibility),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) { detailPane(pinned) }
                }
                if (pinned) primaryButton?.invoke()
            }
        }
    }
}

private val PINNED_BUTTON_MIN_HEIGHT = 280.dp

private fun formatDuration(seconds: Long): String {
    val safe = seconds.coerceAtLeast(0L)
    val minutes = safe / 60L
    val remainder = safe % 60L
    return if (minutes > 0L) "${minutes}m ${remainder}s" else "${remainder}s"
}

private fun credentialLabel(method: ProviderAuthMethodDescriptor): String = when (method.kind) {
    ProviderAuthMethodKind.API_KEY -> "API key"
    ProviderAuthMethodKind.CREDENTIAL_BUNDLE -> method.label
    ProviderAuthMethodKind.OAUTH -> if (method.id == "github-token") "GitHub OAuth token" else method.label
    ProviderAuthMethodKind.DEFAULT_CHAIN -> "Default credentials"
    ProviderAuthMethodKind.NONE -> "No authentication"
}
