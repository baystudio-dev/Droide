package com.baystudio.droide.ui

import androidx.compose.ui.res.stringResource
import com.baystudio.droide.R
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.baystudio.droide.core.FileEntry
import com.baystudio.droide.core.ThemeFileIcons

internal data class ExplorerEntryStyle(
    val minimumHeight: Dp, val iconSize: Dp, val chevronSize: Dp,
    val actionSize: Dp, val actionIconSize: Dp, val label: TextStyle,
    val paneWidth: Dp, val icons: ThemeFileIcons?,
) {
    // Keep 88 dp for the label, 8 dp of row padding and the 6 dp icon/label gap.
    private val reservedWidth = chevronSize + iconSize + actionSize + 88.dp + 8.dp + 6.dp
    fun indent(depth: Int): Dp = explorerIndent(depth, paneWidth, reservedWidth)
}

// All rows share the constraints of the full-width list, including in split panes.
@Composable
internal fun explorerEntryStyle(portrait: Boolean, paneWidth: Dp): ExplorerEntryStyle {
    val label = if (portrait) MaterialTheme.typography.labelLarge else MaterialTheme.typography.labelMedium
    val icons = LocalWorkbenchArt.current?.icons
    return remember(portrait, paneWidth, label, icons) {
        if (portrait) ExplorerEntryStyle(40.dp, 20.dp, 17.dp, 40.dp, 18.dp, label, paneWidth, icons)
        else ExplorerEntryStyle(32.dp, 17.dp, 15.dp, 30.dp, 16.dp, label, paneWidth, icons)
    }
}

/** Presentation only; the Explorer owner retains selection, directory loading and mutation authority. */
@Composable
internal fun ExplorerEntryRow(
    entry: FileEntry, depth: Int, expanded: Boolean, selected: Boolean, style: ExplorerEntryStyle,
    onOpen: () -> Unit, onActions: () -> Unit,
) {
    // The Explorer already paints the surface and optional wallpaper once behind the list.
    val highlight = if (selected) Modifier.background(MaterialTheme.colorScheme.primary.copy(alpha = .12f)) else Modifier
    Row(
        Modifier.fillMaxWidth().heightIn(min = style.minimumHeight)
            .semantics { this.selected = selected }
            .then(highlight)
            .clickable(onClick = onOpen)
            .padding(start = 6.dp + style.indent(depth), end = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (entry.isDir) {
            Icon(if (expanded) Icons.Default.ExpandMore else Icons.Default.ChevronRight,
                if (expanded) stringResource(R.string.ui_collapse) else stringResource(R.string.ui_expand), Modifier.size(style.chevronSize), tint = DroideColors.Muted)
            val pack = style.icons
            val folder = pack?.folderIcon(expanded, entry.path)
            if (pack != null && folder != null) {
                ThemeImageIcon(pack.assets, folder, null, Modifier.size(style.iconSize), DroideColors.Warning) {
                    Icon(Icons.Default.Folder, null, Modifier.size(style.iconSize), tint = DroideColors.Warning)
                }
            } else Icon(Icons.Default.Folder, null, Modifier.size(style.iconSize), tint = DroideColors.Warning)
        } else {
            Spacer(Modifier.width(style.chevronSize))
            FileIconWithPack(entry.path, style.icons, style.iconSize)
        }
        Spacer(Modifier.width(6.dp))
        Text(entry.path.substringAfterLast('/'), Modifier.weight(1f), style = style.label,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        IconButton(onClick = onActions, Modifier.size(style.actionSize)) {
            Icon(Icons.Default.MoreVert, stringResource(R.string.ui_file_actions), Modifier.size(style.actionIconSize), tint = DroideColors.Muted)
        }
    }
}
