package com.baystudio.droide.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.baystudio.droide.R
import com.baystudio.droide.core.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.catch

private enum class ServerPage(val title: Int) {
    HOME(R.string.ports_title), TEST(R.string.ports_check_wifi), START(R.string.ports_create),
    TUNNEL(R.string.ports_tunnels), LOG(R.string.ports_logs)
}

@Composable
internal fun TerminalPortsDialog(session: ITerminalSession, onDismiss: () -> Unit) {
    val app = LocalContext.current.applicationContext
    val servers = remember(session) {
        when (session) {
            is NativePtyTerminalSession -> session.servers()
            is TerminalSession -> session.servers(app)
            else -> null
        }
    }
    val wifi = remember(session) { servers?.wifi ?: AndroidServerWifi(app) }
    val lan = if (rememberUiStarted()) remember(wifi) {
        wifi.changes.catch { emit(null) }
    }.collectAsState(initial = null).value else null
    val state = servers?.state?.collectAsState()?.value ?: TerminalServers.State()
    var page by remember(session) { mutableStateOf(ServerPage.HOME) }
    var testNetwork by remember(session) { mutableStateOf<WifiLan?>(null) }
    val home = { page = ServerPage.HOME }
    val back = { if (page == ServerPage.HOME) onDismiss() else home() }
    Dialog(onDismissRequest = back, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.widthIn(max = 520.dp).fillMaxWidth(.94f).padding(vertical = 12.dp)
                .imePadding().testTag("terminal-ports"),
            shape = MaterialTheme.shapes.extraLarge, tonalElevation = 4.dp,
        ) {
            Column(Modifier.padding(horizontal = 18.dp, vertical = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (page != ServerPage.HOME) TextButton(onClick = home) { Text(stringResource(R.string.ports_back)) }
                    Text(stringResource(page.title), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, stringResource(R.string.ui_close)) }
                }
                key(page) {
                    Column(
                        Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(bottom = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        when (page) {
                            ServerPage.HOME -> {
                                val network = lan
                                if (servers != null && state.phase != TerminalServers.Phase.IDLE) {
                                    ManagedServer(servers, state, network, { page = ServerPage.LOG }, { page = ServerPage.TUNNEL })
                                    HorizontalDivider()
                                }
                                if (network != null) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(stringResource(R.string.ports_wifi, network.host), Modifier.weight(1f),
                                            style = MaterialTheme.typography.titleSmall)
                                        CopyButton(network.host)
                                    }
                                    FilledTonalButton(onClick = { testNetwork = network; page = ServerPage.TEST }) {
                                        Text(stringResource(R.string.ports_check_wifi))
                                    }
                                    Note(R.string.ports_wifi_note)
                                } else Note(R.string.ports_no_wifi)
                                HorizontalDivider()
                                InspectPort(session, network, wifi)
                                if (!state.busy && state.issue != TerminalServers.Issue.CLEANUP) {
                                    HorizontalDivider()
                                    if (servers != null) {
                                        Button({ page = ServerPage.START }, Modifier.fillMaxWidth()) {
                                            Text(stringResource(R.string.ports_create))
                                        }
                                        Note(R.string.ports_server_tip)
                                    } else Note(R.string.ports_app_only)
                                }
                            }
                            ServerPage.TEST -> testNetwork?.let { WifiTest(wifi, it) }
                            ServerPage.START -> if (servers != null) {
                                ServerForm((session as TerminalDiagnosticsSession).diagnosticsWorkspace.absolutePath) {
                                    servers.start(it)
                                    home()
                                }
                            }
                            ServerPage.LOG -> {
                                var log by remember { mutableStateOf(servers?.logs().orEmpty()) }
                                TextButton({ log = servers?.logs().orEmpty() }) { Text(stringResource(R.string.ports_refresh)) }
                                CodeBlock(log.ifBlank { stringResource(R.string.ports_empty) })
                            }
                            ServerPage.TUNNEL -> {
                                val target = state.target
                                if (target != null && state.ready && state.phase == TerminalServers.Phase.ACTIVE)
                                    key(target) { TunnelCommands(ServerTunnel(target, state.https), target.port) }
                                else Note(R.string.ports_ended)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Note(label: Int, error: Boolean = false) {
    Text(stringResource(label), style = MaterialTheme.typography.bodySmall,
        color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun CodeBlock(text: String) {
    SelectionContainer {
        Text(text, Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerHighest,
            MaterialTheme.shapes.medium).padding(12.dp), fontFamily = FontFamily.Monospace,
            style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun CopyButton(text: String, label: Int = R.string.ui_copy) {
    val context = LocalContext.current
    TextButton({
        val copied = runCatching {
            requireNotNull(context.getSystemService(ClipboardManager::class.java))
                .setPrimaryClip(ClipData.newPlainText("Droide", text))
        }.isSuccess
        Toast.makeText(context, if (copied) R.string.ports_copied else R.string.ports_copy_error, Toast.LENGTH_SHORT).show()
    }) { Text(stringResource(label)) }
}

@Composable
private fun Address(url: String, local: Boolean = false, test: Boolean = false) {
    val context = LocalContext.current
    var showQr by remember(url) { mutableStateOf(test) }
    Text(stringResource(if (local) R.string.ports_local else R.string.ports_other), style = MaterialTheme.typography.labelLarge)
    CodeBlock(url)
    Row(verticalAlignment = Alignment.CenterVertically) {
        CopyButton(url)
        if (local) TextButton({ TerminalLinkOpener.open(context, url) }) { Text(stringResource(R.string.ui_open)) }
        else if (!test) FilterChip(showQr, { showQr = !showQr }, { Text(stringResource(R.string.ports_qr)) })
    }
    if (showQr) {
        val cells = remember(url) { LanQr.encode(url) }
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(204.dp).background(Color.White)) {
                val step = (size.minDimension / (LanQr.SIZE + 2 * LanQr.MARGIN)).toInt().coerceAtLeast(1).toFloat()
                val inset = ((size.minDimension - step * LanQr.SIZE) / 2).toInt().toFloat()
                cells.forEachIndexed { i, dark ->
                    if (dark) drawRect(Color.Black, Offset(inset + i % LanQr.SIZE * step, inset + i / LanQr.SIZE * step),
                        Size(step, step))
                }
            }
        }
        Note(R.string.ports_scan)
    }
}

@Composable
private fun WifiTest(wifi: ServerWifi, network: WifiLan) {
    var url by remember { mutableStateOf<String?>(null) }
    var reached by remember { mutableStateOf(false) }
    var label by remember { mutableIntStateOf(R.string.ports_checking) }
    LaunchedEffect(network) {
        try {
            withContext(Dispatchers.IO) {
                LanForwarder.test(wifi, network, { url = it }, { reached = true })
            }
            label = R.string.ports_expired
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: WifiChanged) { label = R.string.ports_error_network }
        catch (_: Exception) { label = R.string.ports_failed }
        finally { url = null }
    }
    if (reached) Text(stringResource(R.string.ports_passed), color = MaterialTheme.colorScheme.primary)
    val active = url
    if (active == null) Note(label) else {
        Address(active, test = true)
        Note(R.string.ports_isolation)
    }
}

@Composable
private fun PortField(value: String, label: Int = R.string.ports_port, onChange: (String) -> Unit) {
    OutlinedTextField(value, { if (it.length <= 5 && it.all { c -> c in '0'..'9' }) onChange(it) },
        label = { Text(stringResource(label)) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
}

@Composable
private fun InspectPort(session: ITerminalSession, lan: WifiLan?, wifi: ServerWifi) {
    // One bounded, on-demand snapshot. No continuous collector on the terminal hot path.
    val tail = remember(session) { session.output.value.takeLast(16_384) }
    val hints = remember(tail) { TerminalPorts.hints(tail) }
    var port by remember { mutableStateOf(hints.firstOrNull()?.port?.toString().orEmpty()) }
    var secure by remember { mutableStateOf(hints.firstOrNull()?.https == true) }
    Text(stringResource(R.string.ports_manual), style = MaterialTheme.typography.titleSmall)
    if (remember(tail) { TerminalPorts.invalidBind(tail) }) Note(R.string.ports_invalid_bind, true)
    var request by remember(lan) { mutableIntStateOf(0) }
    if (hints.isNotEmpty()) {
        Note(R.string.ports_hints)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            hints.forEach { hint ->
                SuggestionChip({
                    port = hint.port.toString()
                    secure = hint.https
                    request++
                }, { Text(hint.port.toString()) })
            }
        }
    }
    PortField(port) { port = it; request = 0 }
    val value = port.toIntOrNull()?.takeIf { it in 1..65535 }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(secure, { secure = it; request = 0 })
        Text("HTTPS", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
        FilledTonalButton({ request++ }, enabled = value != null) { Text(stringResource(R.string.ports_verify)) }
    }
    if (request > 0 && value != null) key(value, secure, request, lan) {
        val hint = TerminalPorts.Hint(value, secure)
        var local by remember { mutableStateOf<TerminalPorts.Probe?>(null) }
        var direct by remember { mutableStateOf<TerminalPorts.Probe?>(null) }
        LaunchedEffect(Unit) {
            local = withContext(Dispatchers.IO) { TerminalPorts.check(TerminalPorts.localhost, value) }
            if (lan != null) direct = withContext(Dispatchers.IO) {
                if (lan == wifi.current()) TerminalPorts.check(lan.ip, value) else TerminalPorts.Probe.UNAVAILABLE
            }
        }
        when (local) {
            TerminalPorts.Probe.OPEN -> Address(hint.url("127.0.0.1"), local = true)
            null -> Note(R.string.ports_checking)
            else -> Note(if (local == TerminalPorts.Probe.REFUSED) R.string.ports_no_listener else R.string.ports_unknown)
        }
        if (lan != null && direct == TerminalPorts.Probe.OPEN) {
            Address(hint.url(lan.host))
            Note(R.string.ports_direct)
        } else if (local == TerminalPorts.Probe.OPEN) Note(R.string.ports_loopback)
        if (direct == TerminalPorts.Probe.UNAVAILABLE) Note(R.string.ports_unknown)
        if (local != null && local != TerminalPorts.Probe.OPEN && direct != TerminalPorts.Probe.OPEN) Note(R.string.ports_no_peer)
    }
}
@Composable
private fun ServerForm(root: String, start: (TerminalServers.Request) -> Unit) {
    val examples = remember {
        val publicFolder = "test ! -L public && cd -- public && exec "
        listOf(
            "Python" to publicFolder + "python3 -I -u -m http.server \"\$PORT\" --bind \"\$HOST\"",
            "Vite" to "npm run dev -- --host \"\$HOST\" --port \"\$PORT\" --strictPort",
            "Next.js" to "npm run dev -- --hostname \"\$HOST\" --port \"\$PORT\"",
            "FastAPI" to "python3 -m uvicorn main:app --host \"\$HOST\" --port \"\$PORT\"",
            "PHP" to publicFolder + "php -S \"\$HOST:\$PORT\"",
        )
    }
    var port by remember { mutableStateOf("8888") }
    var command by remember { mutableStateOf("") }
    var secure by remember { mutableStateOf(false) }
    Note(R.string.ports_instruction)
    Note(R.string.ports_no_shell)
    Text(stringResource(R.string.ports_root, root), style = MaterialTheme.typography.bodySmall)
    Text(stringResource(R.string.ports_preset), style = MaterialTheme.typography.titleSmall)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        examples.forEach { (name, text) ->
            SuggestionChip({ command = text; secure = false }, { Text(name) })
        }
    }
    Note(R.string.ports_examples)
    OutlinedTextField(command, { if (it.length <= 2048 && it.none(Char::isISOControl)) command = it },
        modifier = Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.ports_command)) },
        minLines = 2, maxLines = 5, textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii))
    PortField(port) { port = it }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(secure, { secure = it })
        Text("HTTPS", style = MaterialTheme.typography.bodySmall)
    }
    Note(R.string.ports_start_tip)
    if ("0.0.0.0" in command || "::" in command) Note(R.string.ports_guard, error = true)
    val number = port.toIntOrNull()?.takeIf { it in 1024..65535 }
    Button({ start(TerminalServers.Request(command, requireNotNull(number), secure)) }, Modifier.fillMaxWidth(),
        enabled = command.isNotBlank() && number != null) { Text(stringResource(R.string.ui_start)) }
}

@Composable
private fun ManagedServer(servers: TerminalServers, state: TerminalServers.State, lan: WifiLan?,
                          log: () -> Unit, tunnels: () -> Unit) {
    val scope = rememberCoroutineScope()
    val target = state.target
    val running = state.phase == TerminalServers.Phase.ACTIVE
    val label = when (state.phase) {
        TerminalServers.Phase.STARTING -> stringResource(R.string.ports_starting)
        TerminalServers.Phase.ACTIVE -> stringResource(R.string.ports_active, requireNotNull(target).port)
        TerminalServers.Phase.STOPPING -> stringResource(R.string.ports_stopping)
        else -> state.exit?.let { stringResource(R.string.ports_exit_code, it) } ?: stringResource(R.string.ports_ended)
    }
    Text(label, style = MaterialTheme.typography.titleMedium)
    state.issue?.let {
        Note(when (it) {
            TerminalServers.Issue.SERVICE -> R.string.ports_error_service
            TerminalServers.Issue.START -> R.string.ports_error_start
            TerminalServers.Issue.PORT -> R.string.ports_error_port
            TerminalServers.Issue.ADDRESS_IN_USE -> R.string.ports_error_address
            TerminalServers.Issue.NOT_LISTENING -> R.string.ports_error_bind
            TerminalServers.Issue.WIFI -> R.string.ports_error_network
            TerminalServers.Issue.FORWARD -> R.string.ports_error_forward
            TerminalServers.Issue.CLEANUP -> R.string.ports_error_cleanup
        }, error = true)
    }
    if (running && state.ready) {
        Address(requireNotNull(state.localUrl), local = true)
        if (state.sharing != null && lan == state.sharing) Address(requireNotNull(state.lanUrl))
        if (state.changing) LinearProgressIndicator(Modifier.fillMaxWidth())
        else if (state.sharing != null) {
            FilledTonalButton(onClick = { servers.unshare() }) { Text(stringResource(R.string.ports_unshare)) }
        } else if (lan != null && target != null) {
            var confirm by remember(lan, target) { mutableStateOf(false) }
            Button({ confirm = true }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.ports_share)) }
            if (confirm) AlertDialog(
                onDismissRequest = { confirm = false },
                title = { Text(stringResource(R.string.ports_share)) },
                text = { Text(stringResource(R.string.ports_warn, lan.host + ":" + target.port)) },
                confirmButton = {
                    TextButton(onClick = { confirm = false; servers.share(target, lan) }) {
                        Text(stringResource(R.string.ports_share))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.ui_cancel)) }
                }
            )
        }
        OutlinedButton(tunnels, Modifier.fillMaxWidth()) { Text(stringResource(R.string.ports_tunnels)) }
    } else if (running) {
        if (state.issue == null) Note(R.string.ports_waiting)
        TextButton(onClick = { scope.launch { servers.recheck() } }) { Text(stringResource(R.string.ports_verify)) }
    }
    Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
        TextButton(log) { Text(stringResource(R.string.ports_logs)) }
        if (state.phase != TerminalServers.Phase.STOPPING && state.busy) {
            TextButton(onClick = { servers.stop() }) { Text(stringResource(R.string.ui_stop), color = MaterialTheme.colorScheme.error) }
        }
        if ((running || !state.busy) && state.issue != TerminalServers.Issue.CLEANUP) {
            TextButton(onClick = { scope.launch { servers.restart() } }) { Text(stringResource(R.string.ports_restart)) }
        }
    }
}

@Composable
private fun TunnelCommands(recipe: ServerTunnel, port: Int) {
    val context = LocalContext.current
    Note(R.string.ports_tunnel_help)
    HorizontalDivider()
    Text(stringResource(R.string.ports_cloud), style = MaterialTheme.typography.titleSmall)
    Note(R.string.ports_cloud_hint)
    TextButton(onClick = { TerminalLinkOpener.open(context, "https://developers.cloudflare.com/tunnel/downloads/") }) {
        Text(stringResource(R.string.ports_cloud_doc))
    }
    CodeBlock(recipe.cloudflare)
    CopyButton(recipe.cloudflare, R.string.ports_copy)
    HorizontalDivider()
    Text(stringResource(R.string.ports_ssh), style = MaterialTheme.typography.titleSmall)
    Note(R.string.ports_ssh_tip)
    CodeBlock("droide pkg install cli.ssh")
    CopyButton("droide pkg install cli.ssh", R.string.ports_copy)
    var host by remember { mutableStateOf("") }
    var remotePort by remember { mutableStateOf(port.toString()) }
    Note(R.string.ports_remote_note)
    OutlinedTextField(host, { if (it.length <= 320) host = it }, label = { Text(stringResource(R.string.ports_ssh_host)) },
        modifier = Modifier.fillMaxWidth(), singleLine = true,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii))
    PortField(remotePort, R.string.ports_ssh_port) { remotePort = it }
    val command = recipe.ssh(host, remotePort.toIntOrNull() ?: 0)
    if (command != null) {
        CodeBlock(command)
        CopyButton(command, R.string.ports_copy)
    }
}
