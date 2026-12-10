package com.baystudio.droide.core

import android.Manifest
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings

internal object DeveloperSessionNotifications {
    const val CHANNEL_ID = "droide.developer.operations"
    const val ID = 1701

    enum class Access { ALLOWED, APP_BLOCKED, CHANNEL_BLOCKED }

    fun access(context: Context): Access {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return Access.APP_BLOCKED
        if (!manager.areNotificationsEnabled()) return Access.APP_BLOCKED
        if (manager.getNotificationChannel(CHANNEL_ID)?.importance == NotificationManager.IMPORTANCE_NONE) return Access.CHANNEL_BLOCKED
        return Access.ALLOWED
    }

    fun isPosted(context: Context): Boolean? = try {
        context.getSystemService(NotificationManager::class.java).activeNotifications
            .any { it.id == ID && it.tag == null && it.notification.channelId == CHANNEL_ID }
    } catch (_: RuntimeException) { null }

    fun openSettings(context: Context) {
        if (access(context) == Access.CHANNEL_BLOCKED) {
            try {
                context.startActivity(Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    .putExtra(Settings.EXTRA_CHANNEL_ID, CHANNEL_ID))
                return
            } catch (_: ActivityNotFoundException) { /* Some Android builds only expose app settings. */ }
        }
        context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
    }
}
