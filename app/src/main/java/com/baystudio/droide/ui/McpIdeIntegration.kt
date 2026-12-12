package com.baystudio.droide.ui

import androidx.compose.ui.res.stringResource
import com.baystudio.droide.R
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.baystudio.droide.core.*

internal const val MCP_WORKSPACE_CONFIG = ".droide/mcp.json"

internal suspend fun retryMcpForUi(agent: AgentService, server: String): String {
    val snapshot = agent.refreshMcpHealth(server)
    return snapshot?.let { "${it.serverName}: ${it.message}" } ?: "MCP server not found: $server"
}

internal suspend fun ensureMcpWorkspaceConfig(files: FileRepository) {
    if (!files.exists(MCP_WORKSPACE_CONFIG)) files.writeTextIfUnchanged(MCP_WORKSPACE_CONFIG, "{\n  \"servers\": {}\n}\n", DiskFileVersion.fromText(null))
}

@Composable
internal fun AndroidDevelopmentSheet(
    androidDevelopment: AndroidDevelopmentManager,
    deviceBridge: DeviceBridgeManager,
    onDismiss: () -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        DroidePanelHeader(
            title = stringResource(R.string.ui_header_android_device),
            subtitle = stringResource(R.string.ui_header_android_device_subtitle),
            onClose = onDismiss,
        )
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            AndroidDevelopmentSettingsSection(androidDevelopment, deviceBridge)
            Spacer(Modifier.navigationBarsPadding())
        }
    }
}
