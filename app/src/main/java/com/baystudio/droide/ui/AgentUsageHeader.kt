package com.baystudio.droide.ui

import androidx.compose.ui.res.stringResource
import com.baystudio.droide.R
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Compress
import androidx.compose.material.icons.filled.ReceiptLong
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.baystudio.droide.core.TokenUsage
import com.baystudio.droide.core.AgentContextUsage
import com.baystudio.droide.core.AgentCompactionActivity
import com.baystudio.droide.core.WorkspaceAgentUsageSnapshot
import java.util.Locale

 
@Composable
internal fun AgentUsageHeaderButton(context: AgentContextUsage?, paneWidth: Dp, onClick: () -> Unit,
    compaction: AgentCompactionActivity? = null) {
    val label = if (compaction?.running == true) "…"
        else if (context == null && compaction?.afterTokens != null) "✓" else agentContextLabel(context)
    val fraction = context?.contextLimit?.takeIf { it > 0 }?.let { limit -> context.usedTokens.toFloat() / limit.toFloat() }
    AgentUsageHeaderBadge(label, null, "Usage and billing", paneWidth, onClick, compaction?.running == true, fraction)
}

internal fun isCompactContextCommand(text: String, hasAttachments: Boolean, external: Boolean): Boolean =
    !external && !hasAttachments && text.trim() == "/compact"

@Composable
internal fun AgentCompactionSummary(activity: AgentCompactionActivity) {
    Text(activity.detail, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
    if (activity.running) {
        LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 4.dp))
        Text(stringResource(R.string.ui_keeping_recent_requests_and_task_state), style = MaterialTheme.typography.labelSmall, color = DroideColors.Muted)
    } else activity.afterTokens?.let { after ->
        Text(uiString(R.string.ui_history_x_x_tokens, formatUsageTokenCount(activity.beforeTokens.toLong()), formatUsageTokenCount(after.toLong())),
            style = MaterialTheme.typography.labelSmall, color = DroideColors.Muted)
        Text(stringResource(R.string.ui_full_chat_history_is_preserved), style = MaterialTheme.typography.labelSmall, color = DroideColors.Muted)
    }
}

internal fun agentContextLabel(context: AgentContextUsage?): String {
    if (context == null) return UNKNOWN_CONTEXT_LABEL
    val prefix = if (context.isEstimated) "≈" else ""
    val limit = context.contextLimit?.toLong() ?: return prefix + formatUsageTokenCount(context.usedTokens)
    val percentage = when {
        context.usedTokens > limit -> ">100%"
        context.usedTokens == limit -> "100%"
        context.usedTokens > 0 && context.usedTokens * 100L < limit -> "<1%"
        else -> "${(context.usedTokens * 100L / limit).coerceAtMost(99L)}%"
    }
    return prefix + percentage
}

@Composable
internal fun AgentContextSummary(context: AgentContextUsage?) {
    Text(stringResource(R.string.ui_context_last_request), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
    if (context == null) {
        Text(stringResource(R.string.ui_available_after_a_request_with_the_selected), style = MaterialTheme.typography.labelSmall, color = DroideColors.Muted)
    } else {
        val prefix = if (context.isEstimated) "≈" else ""
        val limit = context.contextLimit?.let { " / ${formatUsageTokenCount(it.toLong())}" }.orEmpty()
        Text(uiString(R.string.ui_x_x_x_tokens, prefix, formatUsageTokenCount(context.usedTokens), limit), style = MaterialTheme.typography.titleSmall)
        Text(if (context.isEstimated) stringResource(R.string.ui_estimated_request_input_provider_breakdown_u)
            else stringResource(R.string.ui_provider_reported_input_output_including_cac),
            style = MaterialTheme.typography.labelSmall, color = DroideColors.Muted)
        if (context.contextLimit == null) Text(stringResource(R.string.ui_model_context_capacity_unavailable),
            style = MaterialTheme.typography.labelSmall, color = DroideColors.Muted)
    }
}

@Composable
internal fun ExternalAgentUsageHeaderButton(usage: WorkspaceAgentUsageSnapshot?, paneWidth: Dp, onClick: () -> Unit) {
    val reported = usage?.takeIf { it.used >= 0L && it.size > 0L }
    val label = when {
        reported == null -> UNKNOWN_CONTEXT_LABEL
        reported.used > reported.size -> ">100%"
        reported.used == reported.size -> "100%"
        else -> "${(reported.used.toDouble() / reported.size.toDouble() * 100.0).toInt().coerceAtMost(99)}%"
    }
    val fraction = reported?.let { (it.used.toDouble() / it.size.toDouble()).toFloat() }
    AgentUsageHeaderBadge(label, null, "CLI context usage", paneWidth, onClick, fraction = fraction)
}

/** Shown before any request reports context usage. */
internal const val UNKNOWN_CONTEXT_LABEL = "—"

/** Ring colour follows how full the context window is: calm, then warning from 70%, error from 90%. */
internal fun contextRingColor(fraction: Float?): Color = when {
    fraction == null -> DroideColors.Muted
    fraction >= .9f -> DroideColors.Error
    fraction >= .7f -> DroideColors.Warning
    else -> DroideColors.Primary
}

@Composable
private fun AgentUsageHeaderBadge(label: String, cost: String?, description: String, paneWidth: Dp, onClick: () -> Unit,
    loading: Boolean = false, fraction: Float? = null) {
    val showCost = paneWidth >= 320.dp
    val showTokens = paneWidth >= 280.dp
    val ringColor = contextRingColor(fraction)
    val critical = fraction != null && fraction >= .9f
    Box(
        modifier = Modifier
            .heightIn(min = 40.dp)
            .widthIn(min = 36.dp, max = 120.dp)
            .clip(RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            modifier = Modifier.heightIn(min = 28.dp).widthIn(min = 28.dp, max = 112.dp),
            color = if (critical) DroideColors.Error.copy(alpha = .10f) else DroideColors.Surface2,
            border = BorderStroke(1.dp, if (critical) DroideColors.Error.copy(alpha = .55f) else DroideColors.Border),
            shape = RoundedCornerShape(50),
        ) {
            Row(
                Modifier.padding(start = 6.dp, end = if (showTokens) 9.dp else 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                if (loading) CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                else CircularProgressIndicator(
                    progress = { (fraction ?: 0f).coerceIn(0f, 1f) },
                    modifier = Modifier.size(14.dp),
                    color = ringColor,
                    strokeWidth = 2.dp,
                    trackColor = DroideColors.BorderStrong,
                    strokeCap = StrokeCap.Round,
                )
                if (showTokens) {
                    Spacer(Modifier.width(5.dp))
                    Text(label, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Medium, maxLines = 1,
                        color = if (fraction != null && fraction >= .7f) ringColor else LocalContentColor.current)
                }
                if (showTokens && showCost && cost != null) {
                    Text(" · $cost", style = MaterialTheme.typography.labelSmall, color = DroideColors.Muted, maxLines = 1)
                }
            }
        }
    }
}

@Composable
internal fun ExternalAgentUsageQuickMenu(usage: WorkspaceAgentUsageSnapshot?) {
    val reported = usage?.takeIf { it.used >= 0L && it.size > 0L }
    Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.ui_last_reported_context_usage), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
        if (reported == null) {
            Text(stringResource(R.string.ui_this_cli_has_not_reported_context_usage), style = MaterialTheme.typography.labelSmall, color = DroideColors.Muted)
        } else {
            Text(uiString(R.string.ui_x_x_tokens, formatUsageTokenCount(reported.used), formatUsageTokenCount(reported.size)),
                style = MaterialTheme.typography.titleSmall)
            val amount = reported.costAmount?.takeIf { it.isFinite() && it >= 0.0 }
            val currency = reported.costCurrency?.trim()?.takeIf { it.length in 3..12 && it.all { ch -> ch.isLetter() } }
            if (amount != null && currency != null) {
                Text(stringResource(R.string.ui_cli_reported_cost), style = MaterialTheme.typography.labelSmall, color = DroideColors.Muted)
                Text("$currency ${String.format(Locale.US, "%.2f", amount)}", style = MaterialTheme.typography.titleSmall)
            }
        }
    }
}

@Composable
internal fun AgentUsageQuickMenu(
    usage: TokenUsage,
    canCompact: Boolean,
    onViewBilling: () -> Unit,
    onCompact: () -> Unit,
    context: AgentContextUsage? = null,
    compaction: AgentCompactionActivity? = null,
) {
    Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (compaction != null) {
            AgentCompactionSummary(compaction)
            HorizontalDivider(color = DroideColors.Border)
        }
        AgentContextSummary(context)
        HorizontalDivider(color = DroideColors.Border)
        Text(AGENT_USAGE_SCOPE, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
        Text(AGENT_USAGE_CONTEXT_NOTE, style = MaterialTheme.typography.labelSmall, color = DroideColors.Muted)
        AgentUsageSummary(usage)
    }
    HorizontalDivider(color = DroideColors.Border)
    DropdownMenuItem(
        text = { Text(stringResource(R.string.ui_view_usage_billing)) },
        leadingIcon = { Icon(Icons.Default.ReceiptLong, null) },
        onClick = onViewBilling,
    )
    DropdownMenuItem(
        text = { Text(stringResource(R.string.ui_compact_session)) },
        leadingIcon = { Icon(Icons.Default.Compress, null) },
        enabled = canCompact && compaction?.running != true,
        onClick = onCompact,
    )
}

@Composable
internal fun AgentUsageSummary(usage: TokenUsage) {
    Text(usageRequestCountLabel(usage.requestCount), style = MaterialTheme.typography.labelSmall, color = DroideColors.Muted)
    if (usageHasKnownTokens(usage)) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(usageTokenValue(usage), style = MaterialTheme.typography.titleSmall)
            Text(stringResource(R.string.ui_tokens), style = MaterialTheme.typography.labelSmall, color = DroideColors.Muted)
        }
    }
    Text(usageTokenAuthorityLabel(usage), style = MaterialTheme.typography.labelSmall, color = DroideColors.Muted)
    usageTokenCoverageLabel(usage)?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = DroideColors.Muted) }
    Text(usageCostSummary(usage), style = MaterialTheme.typography.labelSmall, color = DroideColors.Muted)
    usageCostCoverageLabel(usage)?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = DroideColors.Muted) }
    HorizontalDivider(color = DroideColors.Border)
    if (usage.breakdownComplete) {
        AgentUsageRow("Input", usage.prompt)
        AgentUsageRow("Output", usage.completion)
        if (usage.reasoning > 0) AgentUsageRow("Reasoning", usage.reasoning)
        if (usage.cacheRead > 0) AgentUsageRow("Cache read", usage.cacheRead)
        if (usage.cacheWrite > 0) AgentUsageRow("Cache write", usage.cacheWrite)
    } else {
        Text(AGENT_USAGE_BREAKDOWN_NOTE, style = MaterialTheme.typography.labelSmall, color = DroideColors.Muted)
    }
    if (usage.breakdownMismatch) Text(AGENT_USAGE_TOTAL_NOTE, style = MaterialTheme.typography.labelSmall, color = DroideColors.Muted)
}

@Composable
private fun AgentUsageRow(label: String, value: Int) {
    Row(Modifier.fillMaxWidth()) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = DroideColors.Muted)
        Spacer(Modifier.weight(1f))
        Text(formatUsageTokenCount(value.toLong()), style = MaterialTheme.typography.labelMedium, color = DroideColors.Text)
    }
}
