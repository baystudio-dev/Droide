package com.baystudio.droide.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupProperties
import com.baystudio.droide.R

/** Transient, bounded suggestions anchored to the composer; typing keeps IME focus. */
@Composable
internal fun AgentComposerSuggestions(
    choices: List<AgentComposerChoice>,
    emptyMessage: String? = null,
    onDismiss: () -> Unit,
    onSelect: (AgentComposerChoice) -> Unit,
) {
    DropdownMenu(
        expanded = choices.isNotEmpty() || emptyMessage != null, onDismissRequest = onDismiss,
        modifier = Modifier.widthIn(max = 320.dp).heightIn(max = 216.dp),
        properties = PopupProperties(focusable = false),
    ) {
        if (emptyMessage != null) DropdownMenuItem(enabled = false, text = { Text(emptyMessage, style = MaterialTheme.typography.bodySmall) }, onClick = {})
        // Project files and folders use the Explorer's icons, including the theme's icon pack.
        val icons = LocalWorkbenchArt.current?.icons
        val projectRoot = stringResource(R.string.agent_composer_mention_project_root)
        choices.forEach { choice ->
            val path = choice.path
            DropdownMenuItem(
                onClick = { onSelect(choice) },
                leadingIcon = path?.let {
                    {
                        if (choice.isDirectory) FolderIconWithPack(path, icons, MENTION_ICON_SIZE)
                        else FileIconWithPack(path, icons, MENTION_ICON_SIZE)
                    }
                },
                text = {
                    Column {
                        Text(choice.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val detail = when {
                            path == null -> choice.detail
                            choice.detail.isEmpty() -> projectRoot
                            else -> mentionFolderLabel(choice.detail)
                        }
                        Text(detail, style = MaterialTheme.typography.bodySmall, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
            )
        }
    }
}

private val MENTION_ICON_SIZE = 18.dp

/** A deep folder keeps its nearest part, the part that tells similar names apart. */
internal fun mentionFolderLabel(folder: String, maxChars: Int = 44): String =
    if (folder.length <= maxChars) folder else "…" + folder.takeLast(maxChars - 1)
