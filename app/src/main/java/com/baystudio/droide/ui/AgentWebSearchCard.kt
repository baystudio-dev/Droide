package com.baystudio.droide.ui

import androidx.compose.ui.res.stringResource
import com.baystudio.droide.R
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Language
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.baystudio.droide.core.AgentStreamPart
import com.baystudio.droide.core.AgentStreamPartState
import com.baystudio.droide.core.AgentToolResultSemantics
import com.baystudio.droide.core.AgentWebSources
import okhttp3.HttpUrl

private const val INITIAL_SITES = 12

private fun HttpUrl.siteLabel(): String {
    val name = if (':' in host) "[$host]" else host
    return if (port == HttpUrl.defaultPort(scheme)) name else "$name:$port"
}

private fun HttpUrl.pageLabel() = buildString {
    append(encodedPath)
    encodedQuery?.let { append('?').append(it) }
    encodedFragment?.let { append('#').append(it) }
}

@Composable
private fun SearchSiteChip(site: String, pages: List<HttpUrl>, open: (HttpUrl) -> Unit) {
    var choosingPage by remember { mutableStateOf(false) }
    Box(contentAlignment = Alignment.CenterStart) {
        Box(Modifier.heightIn(min = 36.dp).widthIn(max = 280.dp)
            .clickable(role = Role.Button, onClickLabel = if (pages.size == 1) "Open result on $site" else "Choose a page on $site") {
                if (pages.size == 1) open(pages.first()) else choosingPage = true
            }, contentAlignment = Alignment.CenterStart) {
            Row(Modifier.background(DroideColors.Surface3, CircleShape).padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                AgentSiteIcon(pages.first(), Modifier.size(16.dp))
                Text(site, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodySmall,
                    color = DroideColors.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (pages.size > 1) Text("×${pages.size}", style = MaterialTheme.typography.labelSmall, color = DroideColors.Muted)
            }
        }
        if (choosingPage) DropdownMenu(expanded = true, onDismissRequest = { choosingPage = false },
            modifier = Modifier.widthIn(max = 320.dp).heightIn(max = 320.dp)) {
            val mixedSchemes = pages.any { it.scheme != pages.first().scheme }
            pages.forEach { url ->
                DropdownMenuItem(text = { Text(if (mixedSchemes) url.toString() else url.pageLabel(), maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    onClick = { choosingPage = false; open(url) })
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AgentWebSearchCard(part: AgentStreamPart, sources: List<String>, showDetails: Boolean, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val live = part.state == AgentStreamPartState.RUNNING || part.state == AgentStreamPartState.PENDING
    var expanded by rememberSaveable(part.id) { mutableStateOf(live) }
    var showAll by rememberSaveable(part.id) { mutableStateOf(false) }
    var openError by remember(part.id) { mutableStateOf<String?>(null) }
    val motion = rememberAgentDisclosureMotion(listOf(part.id, part.state, part.detail, part.input, sources))
    val beforeResize = LocalAgentDisclosureStarted.current
    val query = remember(part.input) { AgentWebSources.query(part.input) }
    // Validate retained legacy/plugin data before either rendering an icon or dispatching an Intent.
    val sites = remember(sources) { AgentWebSources.displayPages(sources).groupBy { it.siteLabel() } }
    val state = toolUiState(part)
    val count = if (sites.size == 1) "1 site" else "${sites.size} sites"
    val heading = when (state) {
        ToolUiState.PREPARING -> "Preparing web search"
        ToolUiState.RUNNING -> "Searching the web"
        ToolUiState.SUCCEEDED -> "Web search"
        else -> "Web search · ${toolUiStateLabel(state)}"
    }
    val tint = when (state) {
        ToolUiState.FAILED -> DroideColors.Error
        ToolUiState.WAITING_APPROVAL, ToolUiState.DENIED, ToolUiState.UNAVAILABLE -> DroideColors.Warning
        else -> DroideColors.Muted
    }
    Column(modifier.fillMaxWidth().agentDisclosureSize(motion)) {
        Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small)
            .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" }
            .clickable(role = Role.Button, onClickLabel = if (expanded) "Hide search sources" else "Show search sources") {
                beforeResize(); motion.begin(); expanded = !expanded
            }.heightIn(min = 44.dp).padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            Icon(Icons.Default.Language, null, Modifier.size(17.dp), tint = tint)
            Text(if (sites.isEmpty()) heading else "$heading · $count", style = MaterialTheme.typography.bodyMedium,
                color = tint, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false))
            Icon(Icons.Default.KeyboardArrowDown, null, Modifier.size(16.dp).rotate(if (expanded) 180f else 0f), tint = DroideColors.Muted)
        }
        if (expanded) {
            Column(Modifier.fillMaxWidth().padding(start = 8.dp, end = 6.dp, bottom = 5.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                query?.takeIf { live || sites.isEmpty() || showDetails }?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = DroideColors.Text,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                if (sites.isNotEmpty()) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        val visible = if (showAll) sites.entries else sites.entries.take(INITIAL_SITES)
                        visible.forEach { (site, pages) ->
                            key(site) {
                                SearchSiteChip(site, pages) { url -> openError = openAgentChatLink(context, url.toString()) }
                            }
                        }
                    }
                    if (sites.size > INITIAL_SITES) {
                        TextButton(onClick = { beforeResize(); motion.begin(); showAll = !showAll }) {
                            Text(if (showAll) stringResource(R.string.ui_show_fewer_sites) else uiString(R.string.ui_show_all_x_sites, sites.size))
                        }
                    }
                } else if (!live && state == ToolUiState.SUCCEEDED) {
                    Text(stringResource(R.string.ui_no_source_links_reported), style = MaterialTheme.typography.bodySmall, color = DroideColors.Muted)
                }
                if (state !in setOf(ToolUiState.SUCCEEDED, ToolUiState.RUNNING, ToolUiState.PREPARING)) {
                    val detail = remember(part.output, part.detail) { AgentWebSources.resultDetail(part) }
                    if (detail.isNotBlank()) Text(detail, style = MaterialTheme.typography.bodySmall, color = tint,
                        maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
                openError?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = DroideColors.Warning) }
                if (showDetails || part.id.startsWith("durable:")) {
                    val detail = remember(part.input, part.output) {
                        listOf(part.input, AgentToolResultSemantics.stripAnnotation(part.output)).filter(String::isNotBlank)
                            .joinToString("\n\n").take(12_000)
                    }
                    if (detail.isNotEmpty()) Text(detail,
                        Modifier.fillMaxWidth().heightIn(max = 180.dp).clip(RoundedCornerShape(6.dp))
                            .background(DroideColors.Background).verticalScroll(rememberScrollState()).padding(8.dp),
                        style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace, color = DroideColors.Muted)
                }
            }
        }
    }
}
