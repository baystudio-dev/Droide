package com.baystudio.droide.ui

import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.text.DateFormat

internal val HistoryControlShape = RoundedCornerShape(10.dp)

/** Today's entries show the time; older ones show the date, in the device's locale. */
internal fun historyTime(millis: Long, now: Long = System.currentTimeMillis()): String =
    DateUtils.formatSameDayTime(millis, now, DateFormat.SHORT, DateFormat.SHORT).toString()

// Golek riwayat chat saiki cepet, ngetik sitik langsung ketemu. Josjisss.
/** Compact 44 dp search box shared by both history tabs. */
@Composable
internal fun HistorySearchField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    label: String,
    modifier: Modifier = Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val textStyle = MaterialTheme.typography.bodyLarge.copy(color = DroideColors.Text)
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.semantics { contentDescription = label },
        singleLine = true,
        textStyle = textStyle,
        cursorBrush = SolidColor(DroideColors.Primary),
        interactionSource = interaction,
        decorationBox = { field ->
            Row(
                Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(HistoryControlShape)
                    .background(DroideColors.Background)
                    .border(1.dp, if (focused) DroideColors.Primary else DroideColors.Border, HistoryControlShape)
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Default.Search, null, Modifier.size(18.dp), tint = DroideColors.Muted)
                Spacer(Modifier.width(10.dp))
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty()) Text(placeholder, style = textStyle, color = DroideColors.Muted,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    field()
                }
            }
        },
    )
}

/** One saved conversation: the row opens it, the trailing button holds the rarer actions. */
@Composable
internal fun HistoryEntryRow(
    title: String,
    time: String,
    meta: String,
    openEnabled: Boolean,
    onOpen: () -> Unit,
    actionsLabel: String,
    modifier: Modifier = Modifier,
    status: String? = null,
    statusColor: Color = DroideColors.Muted,
    menu: @Composable ColumnScope.(close: () -> Unit) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(
            Modifier.weight(1f).clickable(enabled = openEnabled, onClick = onOpen)
                .padding(start = 16.dp, top = 10.dp, end = 4.dp, bottom = 10.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(time, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = DroideColors.Muted, maxLines = 1)
                if (status != null) {
                    Spacer(Modifier.width(8.dp))
                    Text(status, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium,
                        color = statusColor, maxLines = 1)
                }
                Spacer(Modifier.width(8.dp))
                Text(meta, style = MaterialTheme.typography.bodySmall, color = DroideColors.Muted,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Box {
            IconButton(onClick = { expanded = true }) {
                Icon(Icons.Default.MoreVert, actionsLabel, tint = DroideColors.Muted)
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                menu { expanded = false }
            }
        }
    }
}

/** Fixed-height progress slot, so rows do not jump when a load starts or ends. */
@Composable
internal fun HistoryProgress(working: Boolean) {
    Box(Modifier.fillMaxWidth().height(2.dp)) {
        if (working) LinearProgressIndicator(Modifier.fillMaxSize(), color = DroideColors.Primary,
            trackColor = Color.Transparent)
    }
}
