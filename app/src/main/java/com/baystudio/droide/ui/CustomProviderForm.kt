package com.baystudio.droide.ui

import androidx.compose.ui.res.stringResource
import com.baystudio.droide.R
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.baystudio.droide.core.ProviderConnectionBackend
import com.baystudio.droide.core.NineRouterProvider
import com.baystudio.droide.core.ProviderWireProtocol
import com.baystudio.droide.core.UserProviderDefinition
import com.baystudio.droide.core.label

/** Replaces the provider list while editing, preserving room for the keyboard on small devices. */
@Composable
internal fun CustomProviderForm(
    backend: ProviderConnectionBackend,
    initial: UserProviderDefinition?,
    modifier: Modifier = Modifier,
    nineRouter: Boolean = false,
    onSaved: (UserProviderDefinition) -> Unit,
    onRemoved: (String) -> Unit,
    onCancel: () -> Unit,
) {
    var name by rememberSaveable(initial?.id) { mutableStateOf(initial?.name.orEmpty()) }
    var id by rememberSaveable(initial?.id) { mutableStateOf(initial?.id?.removePrefix("user.").orEmpty()) }
    var url by rememberSaveable(initial?.id, nineRouter) { mutableStateOf(initial?.baseUrl ?: if (nineRouter) NineRouterProvider.LOCAL_URL else "") }
    var protocol by rememberSaveable(initial?.id) { mutableStateOf(initial?.protocol ?: ProviderWireProtocol.OPENAI_CHAT_COMPLETIONS) }
    var needsKey by rememberSaveable(initial?.id) { mutableStateOf(initial?.requiresKey ?: true) }
    var models by rememberSaveable(initial?.id) { mutableStateOf(initial?.models?.joinToString("\n").orEmpty()) }
    var protocolsOpen by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberWorkspaceCoroutineScope()
    val focus = LocalFocusManager.current
    val height = LocalConfiguration.current.screenHeightDp.dp * .90f
    Column(
        modifier.fillMaxWidth().heightIn(max = height).navigationBarsPadding().imePadding().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onCancel, enabled = !busy) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.ui_back_to_providers)) }
            Text(if (nineRouter) NineRouterProvider.NAME else if (initial == null) stringResource(R.string.ui_add_custom_provider) else stringResource(R.string.ui_edit_custom_provider), style = MaterialTheme.typography.titleMedium)
        }
        Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(if (nineRouter) stringResource(R.string.ui_use_localhost_on_this_device_a_private_ipv4)
                else stringResource(R.string.ui_available_across_your_projects_save_the_endp), style = MaterialTheme.typography.bodySmall, color = DroideColors.Muted)
            if (!nineRouter) {
                OutlinedTextField(name, { name = it.take(160); error = null }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.ui_provider_name)) }, singleLine = true, enabled = !busy)
                OutlinedTextField(id, { id = it.take(80); error = null }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.ui_provider_id)) },
                    supportingText = { Text(stringResource(R.string.ui_unique_name_for_example_my_provider)) }, singleLine = true, enabled = !busy && initial == null,
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false))
            }
            OutlinedTextField(url, { url = it.take(2048); error = null }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.ui_api_base_url)) },
                placeholder = { Text("https://api.example.com/v1") }, singleLine = true, enabled = !busy,
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri))
            if (!nineRouter) {
                Text(stringResource(R.string.ui_api_protocol), style = MaterialTheme.typography.labelMedium)
                Box {
                    OutlinedButton(onClick = { protocolsOpen = true }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                        Text(protocol.label, Modifier.weight(1f)); Icon(Icons.Default.ArrowDropDown, null)
                    }
                    DropdownMenu(expanded = protocolsOpen, onDismissRequest = { protocolsOpen = false }) {
                        ProviderWireProtocol.entries.forEach { item ->
                            DropdownMenuItem(text = { Text(item.label) }, onClick = { protocol = item; protocolsOpen = false; error = null })
                        }
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(needsKey, { needsKey = it; error = null }, enabled = !busy)
                Text(stringResource(R.string.ui_requires_api_key), style = MaterialTheme.typography.bodyMedium)
            }
            if (nineRouter) Text(stringResource(R.string.ui_models_and_combo_aliases_are_loaded_from_you), style = MaterialTheme.typography.bodySmall)
            else OutlinedTextField(models, { models = it.take(4096); error = null }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.ui_model_ids_optional)) },
                supportingText = { Text(stringResource(R.string.ui_one_id_per_line_leave_empty_to_discover_mode)) }, minLines = 2, maxLines = 4, enabled = !busy,
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false))
            if (models.isNotBlank()) Text(
                stringResource(R.string.ui_connecting_with_manual_ids_sends_a_short_val),
                style = MaterialTheme.typography.bodySmall, color = DroideColors.Muted,
            )
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            Button(onClick = {
                focus.clearFocus(); busy = true; error = null
                scope.launchUiCatching(onError = { error = it.message ?: "Could not save custom provider."; busy = false }) {
                    try {
                        val candidate = if (nineRouter) NineRouterProvider.defaults.copy(baseUrl = url, requiresKey = needsKey)
                            else UserProviderDefinition("user.$id", name, url, protocol, needsKey, models.lines().map(String::trim).filter(String::isNotEmpty))
                        backend.saveCustomProvider(candidate, initial)
                            .onSuccess(onSaved).onFailure { error = it.message ?: "Could not save custom provider." }
                    } finally { busy = false }
                }
            }, enabled = !busy && url.isNotBlank() && (nineRouter || (name.isNotBlank() && id.isNotBlank())), modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.ui_save_connect))
            }
            if (initial != null) TextButton(onClick = { removing = true }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                Text(if (nineRouter) stringResource(R.string.ui_reset_9router_connection) else stringResource(R.string.ui_remove_custom_provider), color = MaterialTheme.colorScheme.error)
            }
        }
    }
    if (removing && initial != null) AlertDialog(
        onDismissRequest = { if (!busy) removing = false },
        title = { Text(if (nineRouter) stringResource(R.string.ui_reset_9router) else uiString(R.string.ui_remove_x_2, initial.name)) },
        text = { Text(if (nineRouter) stringResource(R.string.ui_clears_the_saved_server_address_and_credenti)
            else stringResource(R.string.ui_removes_this_provider_and_its_saved_credenti)) },
        confirmButton = { TextButton(enabled = !busy, onClick = {
            busy = true; error = null
            scope.launchUiCatching(onError = { error = it.message ?: "Could not remove provider."; busy = false; removing = false }) {
                try {
                    backend.removeCustomProvider(initial).onSuccess { onRemoved(initial.id) }
                        .onFailure { error = it.message ?: "Could not remove provider." }
                } finally { busy = false; removing = false }
            }
        }) { Text(if (nineRouter) stringResource(R.string.ui_reset) else stringResource(R.string.ui_remove)) } },
        dismissButton = { TextButton(onClick = { removing = false }, enabled = !busy) { Text(stringResource(R.string.ui_cancel)) } },
    )
}
