package com.baystudio.droide.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.baystudio.droide.core.ThemeAssetSource
import com.baystudio.droide.core.ThemeButtons
import com.baystudio.droide.core.ThemeContrastPolicy

// Fixed slots only. Permission controls, dismissals, errors and destructive actions keep their native glyphs.
internal fun actionSlot(icon: ImageVector): String? = when (icon.name.substringAfterLast('.')) {
    "Menu" -> "menu"
    "Settings" -> "settings"
    "MoreVert" -> "more"
    "PlayArrow" -> "run"
    "Save" -> "save"
    "PhoneAndroid" -> "device"
    "SmartToy" -> "agent"
    "Build" -> "build"
    "BugReport" -> "debug"
    "Tune" -> "tools"
    "Search" -> "search"
    "Folder" -> "files"
    "Edit" -> "editor"
    "Terminal" -> "terminal"
    "Source" -> "git"
    "Language" -> "web"
    "Extension" -> "extensions"
    else -> null
}

@Composable
internal fun ActionGlyph(icon: ImageVector, description: String?, size: Dp, tint: Color = LocalContentColor.current) {
    val visuals = LocalWorkbenchArt.current?.visuals
    val icons = visuals?.buttons?.icons
    val path = if (icons.isNullOrEmpty()) null else remember(icon, icons) { actionSlot(icon)?.let(icons::get) }
    if (visuals != null && path != null) {
        ThemeImageIcon(visuals.assets, path, description, Modifier.size(size), tint) {
            Icon(icon, description, Modifier.size(size), tint = tint)
        }
    } else Icon(icon, description, Modifier.size(size), tint = tint)
}

@Composable
internal fun ThemeButtons.readableTint(background: Color, fallback: Color): Color {
    val requested = foreground?.let { Color(it) } ?: fallback
    val surface = background.compositeOver(DroideColors.Surface)
    return remember(surface, requested) {
        Color(ThemeContrastPolicy.ensureTextContrast(surface.toArgb(), requested.toArgb()))
    }
}

@Composable
internal fun StyledActionButton(icon: ImageVector, description: String, onClick: () -> Unit,
                                enabled: Boolean, size: Dp, style: ThemeButtons,
                                assets: ThemeAssetSource, iconPath: String?) {
    val animate = enabled && style.pressScale < 1f && LocalThemeMotion.current && LocalWorkspacePresented.current
    val changesFill = enabled && style.pressed != null && style.pressed != style.background
    // Material still owns the ripple. Only observe input for effects this theme actually uses.
    val interaction = if (animate || changesFill) remember { MutableInteractionSource() } else null
    val pressed = interaction?.collectIsPressedAsState()?.value == true
    val hovered = changesFill && interaction?.collectIsHoveredAsState()?.value == true
    val fill = (if (pressed || hovered) style.pressed else null) ?: style.background
    val color = if (enabled && fill != null) Color(fill) else Color.Transparent
    val shape = remember(style.radius) { RoundedCornerShape((style.radius ?: 8).dp) }
    val tint = if (enabled) style.readableTint(color, LocalContentColor.current)
        else DroideColors.Muted.copy(alpha = .5f)
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(size), interactionSource = interaction) {
        val motion = if (animate) {
            val scale = animateFloatAsState(if (pressed) style.pressScale else 1f, tween(110), label = "themePress")
            Modifier.graphicsLayer { scaleX = scale.value; scaleY = scale.value }
        } else Modifier
        val outline = style.border
        Box(Modifier.size((size - 8.dp).coerceIn(20.dp, 34.dp)).then(motion).background(color, shape)
            .then(if (enabled && outline != null) Modifier.border(1.dp, Color(outline), shape) else Modifier),
            contentAlignment = Alignment.Center) {
            if (enabled && iconPath != null) {
                ThemeImageIcon(assets, iconPath, description, Modifier.size(20.dp), tint) {
                    Icon(icon, description, Modifier.size(20.dp), tint = tint)
                }
            } else Icon(icon, description, Modifier.size(20.dp), tint = tint)
        }
    }
}
