package com.baystudio.droide.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.ArrowDropUp
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.baystudio.droide.R
import com.baystudio.droide.core.AgentMode
import com.baystudio.droide.core.ReasoningEffort

private val ComposerChipShape = RoundedCornerShape(50)

/** Pill chip for composer pickers; Surface keeps the 48 dp touch target around the 32 dp pill. */
@Composable
internal fun AgentComposerChip(
    height: Dp,
    compact: Boolean,
    active: Boolean,
    description: String?,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    leading: @Composable () -> Unit,
    label: String,
) {
    Surface(
        onClick = onClick,
        modifier = modifier
            .heightIn(min = textControlHeight(MaterialTheme.typography.labelSmall, height))
            .then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier),
        shape = ComposerChipShape,
        color = DroideColors.Surface2,
        contentColor = DroideColors.Text,
        border = BorderStroke(1.dp, if (active) DroideColors.Primary else DroideColors.Border),
    ) {
        Row(
            Modifier.padding(start = if (compact) 7.dp else 9.dp, end = if (compact) 1.dp else 3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            leading()
            Spacer(Modifier.width(if (compact) 4.dp else 5.dp))
            Text(label, Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall)
            Icon(if (active) Icons.Default.ArrowDropUp else Icons.Default.ArrowDropDown, null, Modifier.size(18.dp), tint = DroideColors.Muted)
        }
    }
}

@Composable
internal fun AgentModelControl(
    providerId: String,
    model: String,
    height: Dp,
    logoSize: Dp,
    compact: Boolean,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    onClick: () -> Unit,
) {
    val label = model.ifBlank { stringResource(R.string.agent_composer_model_fallback) }
    AgentComposerChip(
        height = height,
        compact = compact,
        active = active,
        description = stringResource(R.string.agent_composer_model_description, label),
        modifier = modifier.widthIn(max = if (compact) 150.dp else 190.dp),
        onClick = onClick,
        leading = { ModelBrandMark(providerId, model, null, logoSize) },
        label = label,
    )
}

@Composable
internal fun AgentControlButton(
    label: String,
    icon: ImageVector,
    height: Dp,
    compact: Boolean,
    modifier: Modifier = Modifier,
    description: String? = null,
    active: Boolean = false,
    onClick: () -> Unit,
) {
    AgentComposerChip(
        height = height,
        compact = compact,
        active = active,
        description = description,
        modifier = modifier,
        onClick = onClick,
        leading = { Icon(icon, null, Modifier.size(16.dp), tint = DroideColors.Muted) },
        label = label,
    )
}

@Composable
internal fun reasoningEffortLabel(effort: ReasoningEffort): String = stringResource(
    when (effort) {
        ReasoningEffort.LOW -> R.string.agent_composer_reasoning_low
        ReasoningEffort.HIGH -> R.string.agent_composer_reasoning_high
        ReasoningEffort.XTRA_HIGH -> R.string.agent_composer_reasoning_xtra_high
        ReasoningEffort.ULTRA -> R.string.agent_composer_reasoning_ultra
    },
)

/** Fades the clipped edge of a horizontally scrolled control row so hidden chips stay discoverable. */
internal fun Modifier.horizontalScrollFade(state: ScrollState, color: Color, width: Dp = 24.dp): Modifier = drawWithContent {
    drawContent()
    val fade = width.toPx().coerceAtMost(size.width / 3f)
    if (state.canScrollForward) drawRect(
        Brush.horizontalGradient(listOf(Color.Transparent, color), startX = size.width - fade, endX = size.width),
        topLeft = Offset(size.width - fade, 0f), size = Size(fade, size.height),
    )
    if (state.canScrollBackward) drawRect(
        Brush.horizontalGradient(listOf(color, Color.Transparent), startX = 0f, endX = fade),
        size = Size(fade, size.height),
    )
}

/** In-card run status; the trailing delivery control stays inside a scroll parent on narrow panes. */
@Composable
internal fun AgentComposerRunStatus(label: String, trailing: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = 10.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CircularProgressIndicator(
                Modifier.size(12.dp),
                color = DroideColors.Warning,
                strokeWidth = 2.dp,
                trackColor = DroideColors.Warning.copy(alpha = .25f),
            )
            Text(label, style = MaterialTheme.typography.labelMedium, color = DroideColors.Muted, maxLines = 1)
        }
        Spacer(Modifier.width(8.dp))
        trailing()
    }
}

@Composable
internal fun agentModeHintText(mode: AgentMode): String = stringResource(
    when (mode) {
        AgentMode.BUILD -> R.string.agent_composer_mode_build_hint
        AgentMode.PLAN -> R.string.agent_composer_mode_plan_hint
        AgentMode.REVIEW -> R.string.agent_composer_mode_review_hint
        AgentMode.EXPLORE -> R.string.agent_composer_mode_explore_hint
    },
)
