package com.baystudio.droide.ui

import androidx.compose.ui.res.stringResource
import com.baystudio.droide.R
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog

@Composable
internal fun NewProjectChangesPanel(
    paths: List<String>, busy: Boolean, closing: Boolean, error: String?,
    onSave: () -> Unit, onDiscard: () -> Unit, onCancel: () -> Unit, onClosed: () -> Unit,
) {
    val motion = rememberDroideMotionEnabled()
    val progress = remember { Animatable(if (motion) 0f else 1f) }
    val closed by rememberUpdatedState(onClosed)
    LaunchedEffect(closing, motion) {
        val target = if (closing) 0f else 1f
        if (!motion) progress.snapTo(target)
        else if (closing) progress.animateTo(target, tween(DroideMotion.SelectionMillis, easing = FastOutLinearInEasing))
        else progress.animateTo(target, DroideMotion.ContentSpring)
        if (closing) closed()
    }
    val enabled = !busy && !closing
    val finishing = paths.isEmpty()
    var expanded by remember { mutableStateOf(false) }
    Dialog(onDismissRequest = { if (enabled) onCancel() }) {
        val travel = with(LocalDensity.current) { DroideMotion.ContentTravel.toPx() }
        Surface(
            modifier = Modifier.widthIn(max = 380.dp).fillMaxWidth().graphicsLayer {
                val fraction = if (motion) progress.value else 1f
                alpha = fraction
                scaleX = .97f + .03f * fraction
                scaleY = scaleX
                translationY = travel * (1f - fraction)
            },
            shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(if (finishing) stringResource(R.string.ui_finish_preparing_project) else stringResource(R.string.ui_save_changes), Modifier.weight(1f),
                        style = MaterialTheme.typography.titleLarge)
                    IconButton(onClick = onCancel, enabled = enabled) { Icon(Icons.Default.Close, stringResource(R.string.ui_cancel), Modifier.size(20.dp)) }
                }
                Text(if (finishing) stringResource(R.string.ui_your_editor_buffers_are_clean_retry_to_conti)
                    else if (paths.size == 1) stringResource(R.string.ui_1_file_has_unsaved_work_in_this_project)
                    else uiString(R.string.ui_x_files_have_unsaved_work_in_this_project, paths.size), style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(10.dp))
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 136.dp), userScrollEnabled = expanded) {
                    items(if (expanded) paths else paths.take(3), key = { it }) { path ->
                        Text(path, maxLines = if (expanded) 2 else 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (paths.size > 3) TextButton(onClick = { expanded = !expanded }, enabled = enabled) {
                    Text(if (expanded) stringResource(R.string.ui_show_less) else uiString(R.string.ui_show_all_x_files, paths.size))
                }
                error?.let { Text(it, Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall) }
                Spacer(Modifier.height(16.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!finishing) OutlinedButton(onClick = onDiscard, enabled = enabled, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.ui_discard)) }
                    Button(onClick = onSave, enabled = enabled, modifier = Modifier.weight(1f)) { Text(if (finishing) stringResource(R.string.ui_retry) else stringResource(R.string.ui_save_all)) }
                }
            }
        }
    }
}
