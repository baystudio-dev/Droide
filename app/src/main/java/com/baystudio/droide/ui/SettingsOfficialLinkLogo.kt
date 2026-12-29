package com.baystudio.droide.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.baystudio.droide.R

/** The platform of an official link. The row title names it, so the picture has no description. */
@Composable
internal fun SettingsOfficialLinkLogo(link: SettingsOfficialLink) = Box(Modifier.size(30.dp), contentAlignment = Alignment.Center) {
    val platform = when (link) {
        SettingsOfficialLink.SOURCE, SettingsOfficialLink.GITHUB -> R.drawable.link_github
        SettingsOfficialLink.BLUESKY -> R.drawable.link_bluesky
        SettingsOfficialLink.INSTAGRAM -> R.drawable.link_instagram
        SettingsOfficialLink.DISCORD -> R.drawable.link_discord
        else -> null
    }
    when {
        // The brand rules allow plain white or black, not a theme tint. Instagram asks for at least 29 units.
        platform != null -> Image(painterResource(platform), null, Modifier.size(30.dp), colorFilter = ColorFilter.tint(
            if (MaterialTheme.colorScheme.surface.luminance() > .5f) Color.Black else Color.White))
        link == SettingsOfficialLink.SUPPORT -> Icon(Icons.Default.Email, null)
        link == SettingsOfficialLink.SOCIABUZZ -> Icon(Icons.Default.Favorite, null)
        // The launcher drawable keeps a wide safe margin around the mark.
        else -> Image(painterResource(R.drawable.ic_droide_foreground), null, Modifier.requiredSize(64.dp))
    }
}
