package com.baystudio.droide.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.baystudio.droide.R
import com.baystudio.droide.core.*
import kotlinx.coroutines.*

private fun openBrowser(context: Context, url: String) {
    // Standard Custom Tabs session hint. Browsers without support can still handle ACTION_VIEW.
    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
        addCategory(Intent.CATEGORY_BROWSABLE)
        putExtras(Bundle().apply { putBinder("android.support.customtabs.extra.SESSION", null) })
    })
}

private fun problem(error: Throwable): Int = when (error) {
    is ActivityNotFoundException -> R.string.or_browser_error
    is OpenRouterLogin.Expired -> R.string.or_expired
    is OpenRouterLogin.Denied -> R.string.or_denied
    is OpenRouterLogin.InvalidCode -> R.string.or_code_error
    is OpenRouterApi.NoFreeModels -> R.string.or_unavailable
    is OpenRouterApi.Failure -> when (error.status) {
        400 -> R.string.or_code_error
        401 -> R.string.or_reconnect
        402, 403 -> R.string.or_access
        429 -> R.string.or_limit
        else -> R.string.or_retry
    }
    else -> R.string.or_retry
}

@Composable
internal fun OpenRouterFreePanel(
    backend: ProviderConnectionBackend,
    modifier: Modifier,
    onUse: (String) -> Unit,
    onDisconnected: (String) -> Unit,
    onBack: () -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var connected by remember { mutableStateOf(false) }
    var models by remember { mutableStateOf(emptyList<String>()) }
    var quota by remember { mutableStateOf<OpenRouterApi.Quota?>(null) }
    var prompt by remember { mutableStateOf<OpenRouterLogin.Prompt?>(null) }
    var problemId by remember { mutableStateOf<Int?>(null) }
    var busy by remember { mutableStateOf(true) }
    var operation by remember { mutableStateOf<Job?>(null) }

    fun runAction(block: suspend () -> Unit) {
        if (operation?.isActive == true) return
        busy = true
        problemId = null
        operation = scope.launch {
            try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                problemId = problem(failure)
            } finally {
                busy = false
                prompt = null
            }
        }
    }

    suspend fun refresh(force: Boolean) {
        models = emptyList()
        quota = null
        val result = withContext(Dispatchers.IO) {
            if (force) backend.refreshFreeModels() else backend.revalidate(OpenRouterFree.ID)
        }.getOrThrow()
        models = result.models
        quota = backend.freeQuota
    }

    fun login(mode: OpenRouterLogin.Mode) = runAction {
        if (mode == OpenRouterLogin.Mode.RESUME) {
            connected = withContext(Dispatchers.IO) {
                backend.snapshot(OpenRouterFree.ID).status == ProviderConnectionBackend.Status.CONNECTED
            }
            if (connected) {
                refresh(false)
                return@runAction
            }
        }
        val outcome = backend.openRouterLogin.signIn(mode, onReceived = {
            withContext(Dispatchers.Main.immediate) { prompt = null }
        }) { next ->
            withContext(Dispatchers.Main.immediate) {
                prompt = next
                next.url?.let { openBrowser(context, it) }
            }
        } ?: return@runAction
        connected = true
        models = outcome.models
        quota = backend.freeQuota
        onUse(outcome.models.first())
    }

    LaunchedEffect(backend) { login(OpenRouterLogin.Mode.RESUME) }

    fun cancelLogin(after: () -> Unit = {}) {
        val id = prompt?.id ?: return after()
        prompt = null
        val pending = operation
        pending?.cancel()
        operation = scope.launch {
            pending?.join()
            busy = true
            val result = runSuspendCatching { backend.openRouterLogin.cancel(id) }
            busy = false
            operation = null
            result.onFailure { problemId = problem(it) }.onSuccess { after() }
        }
    }

    Column(
        modifier.fillMaxWidth().navigationBarsPadding().imePadding()
            .verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { cancelLogin(onBack) }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.ui_back)) }
            ProviderIdentityLabel(OpenRouterFree.ID, "OpenRouter Free", Modifier.weight(1f), iconSize = 22.dp)
            IconButton(onClick = { cancelLogin(onClose) }) { Icon(Icons.Default.Close, stringResource(R.string.ui_close)) }
        }
        val current = prompt
        Text(stringResource(R.string.or_description), style = MaterialTheme.typography.bodyMedium)
        Text(stringResource(R.string.or_privacy), style = MaterialTheme.typography.bodySmall, color = DroideColors.Muted)
        problemId?.let { Text(stringResource(it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        if (busy && current == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        when {
            current != null -> {
                Text(stringResource(if (current.manual) R.string.or_copy_code else R.string.or_waiting))
                if (current.manual) {
                    var code by remember(current) { mutableStateOf("") }
                    OutlinedTextField(
                        value = code, onValueChange = { if (it.length <= 4096) code = it },
                        modifier = Modifier.fillMaxWidth(), singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        label = { Text(stringResource(R.string.or_code)) },
                    )
                    Button(
                        onClick = { if (current.submit(code)) { code = ""; prompt = null } },
                        enabled = code.isNotBlank(), modifier = Modifier.fillMaxWidth(),
                    ) { Text(stringResource(R.string.ui_continue)) }
                } else {
                    TextButton(onClick = { cancelLogin { login(OpenRouterLogin.Mode.CODE) } }) {
                        Text(stringResource(R.string.or_sign_in_code))
                    }
                }
                TextButton(onClick = { cancelLogin() }) { Text(stringResource(R.string.ui_cancel_login)) }
            }
            connected -> {
                quota?.let {
                    Text(stringResource(R.string.or_quota, it.remaining, it.limit),
                        color = if (it.remaining == 0L) MaterialTheme.colorScheme.error else DroideColors.Primary,
                        style = MaterialTheme.typography.labelLarge)
                }
                val first = models.firstOrNull()
                if (first != null) {
                    Text(if (first == OpenRouterFree.AUTO) stringResource(R.string.or_automatic) else first,
                        style = MaterialTheme.typography.labelMedium)
                    Button(onClick = { onUse(first) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.or_use))
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = { runAction { refresh(true) } }, enabled = !busy) {
                        Icon(Icons.Default.Refresh, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.ui_refresh))
                    }
                    TextButton(
                        enabled = !busy,
                        onClick = {
                            runAction {
                                withContext(Dispatchers.IO) { backend.disconnect(OpenRouterFree.ID) }.getOrThrow()
                                connected = false
                                quota = null
                                models = emptyList()
                                onDisconnected(OpenRouterFree.ID)
                            }
                        },
                    ) { Text(stringResource(R.string.ui_disconnect)) }
                }
            }
            !busy -> {
                Button(
                    onClick = { login(OpenRouterLogin.Mode.BROWSER) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.or_sign_in))
                    Spacer(Modifier.width(8.dp))
                    Icon(Icons.AutoMirrored.Filled.OpenInNew, null, Modifier.size(16.dp))
                }
                TextButton(onClick = { login(OpenRouterLogin.Mode.CODE) }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.or_sign_in_code))
                }
            }
        }
        if (connected || problemId != null) {
            TextButton(onClick = {
                try { openBrowser(context, "https://openrouter.ai/keys") }
                catch (_: ActivityNotFoundException) { problemId = R.string.or_browser_error }
            }) { Text(stringResource(R.string.or_manage)) }
        }
    }
}
