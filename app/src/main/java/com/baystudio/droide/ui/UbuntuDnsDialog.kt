package com.baystudio.droide.ui

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.baystudio.droide.R
import com.baystudio.droide.core.FoundryUbuntuGuestEnvironmentManager
import com.baystudio.droide.core.UbuntuDnsRecovery
import com.baystudio.droide.core.UbuntuGuestDns.Result
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun UbuntuDnsIndicator(open: () -> Unit) {
    val notice by UbuntuDnsRecovery.notice.collectAsState()
    val issue = notice ?: return
    if (issue == Result.RESTORED) {
        val app = LocalContext.current.applicationContext
        LaunchedEffect(issue) {
            if (UbuntuDnsRecovery.dismiss(issue)) {
                Toast.makeText(app, R.string.ubuntu_dns_restored, Toast.LENGTH_SHORT).show()
            }
        }
    } else {
        TextButton(onClick = { UbuntuDnsRecovery.dismiss(issue); open() }, contentPadding = PaddingValues(4.dp)) {
            val label = when (issue) {
                Result.PROTECTED, Result.OFFLINE, Result.BROKEN_LINK, Result.UNSAFE -> R.string.ubuntu_dns_details
                else -> R.string.ubuntu_dns_repair
            }
            Text(stringResource(label), color = MaterialTheme.colorScheme.error, maxLines = 1)
        }
    }
}

@Composable
internal fun UbuntuDnsDialog(onDismiss: () -> Unit) {
    val app = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<Result?>(null) }
    var busy by remember { mutableStateOf(true) }
    var lookup by remember { mutableStateOf<Boolean?>(null) }
    suspend fun refresh(repair: Boolean) {
        lookup = null
        status = UbuntuDnsRecovery.check(app, repair)
        busy = false
    }
    LaunchedEffect(app) { refresh(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.ubuntu_dns_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(when (status) {
                    null -> R.string.ubuntu_dns_checking
                    Result.DEFAULT -> R.string.ubuntu_dns_default
                    Result.CUSTOM -> R.string.ubuntu_dns_custom
                    Result.RESTORED -> R.string.ubuntu_dns_restored
                    Result.MISSING, Result.INCOMPLETE -> R.string.ubuntu_dns_missing
                    Result.UNKNOWN_EMPTY, Result.CUSTOM_MISSING -> R.string.ubuntu_dns_unknown
                    Result.LINKED -> R.string.ubuntu_dns_link
                    Result.BROKEN_LINK -> R.string.ubuntu_dns_broken_link
                    Result.UNSAFE -> R.string.ubuntu_dns_unsafe
                    Result.PROTECTED -> R.string.ubuntu_dns_protected
                    Result.OFFLINE -> R.string.ubuntu_dns_offline
                    Result.BUSY -> R.string.ubuntu_dns_busy
                    Result.FAILED -> R.string.ubuntu_dns_failed
                }))
                if (busy && status != null) Text(stringResource(R.string.ubuntu_dns_checking))
                lookup?.let { resolved ->
                    Text(stringResource(if (resolved) R.string.ubuntu_dns_resolved else R.string.ubuntu_dns_unresolved))
                }
                TextButton(enabled = !busy, onClick = {
                    busy = true
                    lookup = null
                    scope.launch {
                        try {
                            lookup = withContext(Dispatchers.IO) { FoundryUbuntuGuestEnvironmentManager(app).testDnsLookup() }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            status = Result.FAILED
                        } finally {
                            busy = false
                        }
                    }
                }) { Text(stringResource(R.string.ubuntu_dns_test)) }
            }
        },
        confirmButton = {
            val repair = when (status) {
                Result.MISSING, Result.INCOMPLETE, Result.UNKNOWN_EMPTY, Result.CUSTOM_MISSING -> true
                else -> false
            }
            TextButton(enabled = !busy, onClick = {
                busy = true
                scope.launch { refresh(repair) }
            }) { Text(stringResource(if (repair) R.string.ubuntu_dns_repair else R.string.ubuntu_dns_refresh)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ui_close)) } },
    )
}
