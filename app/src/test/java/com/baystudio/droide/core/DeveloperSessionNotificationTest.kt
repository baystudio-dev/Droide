package com.baystudio.droide.core

import android.Manifest
import android.app.Activity
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Build
import android.os.Looper
import android.provider.Settings
import java.time.Duration
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowPowerManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29, 33, 34, 35], application = Application::class)
class DeveloperSessionNotificationTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val manager get() = app.getSystemService(NotificationManager::class.java)
    private val controller by lazy { Robolectric.buildService(DevelopmentForegroundService::class.java).create() }
    private val service get() = controller.get()
    private val channel = "droide.developer.operations"

    @Before fun open() {
        ApplicationWorkAdmission.initialize(app)
        DevelopmentForegroundSessionRegistry.closeForExit().getOrThrow()
        DevelopmentForegroundSessionRegistry.openForEpoch(ApplicationWorkAdmission.reopenFromUser())
        // Android grants the merged AndroidX signature permission to the installed app itself.
        shadowOf(app).grantPermissions("${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        if (Build.VERSION.SDK_INT >= 33) shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        shadowOf(manager).setNotificationsEnabled(true)
    }

    @After fun close() {
        controller.destroy()
        DevelopmentForegroundSessionRegistry.closeForExit().getOrThrow()
    }

    private fun startResident(): Notification {
        assertTrue(DevelopmentForegroundService.ensureSession(app))
        val request = checkNotNull(shadowOf(app).nextStartedService)
        service.onStartCommand(request, 0, 1)
        return shadowOf(service).lastForegroundNotification
    }

    private fun command(action: String) = Intent(app, DevelopmentForegroundService::class.java)
        .setAction(action).putExtra(DevelopmentForegroundService.EXTRA_EPOCH, ApplicationWorkAdmission.currentEpoch)

    @Test fun blockedAppOrChannelNeverStartsAnIdleForegroundService() {
        shadowOf(manager).setNotificationsEnabled(false)
        DevelopmentForegroundService.ensureSession(app)
        assertNull(shadowOf(app).nextStartedService)
        shadowOf(manager).setNotificationsEnabled(true)
        manager.createNotificationChannel(NotificationChannel(channel, "Developer operations", NotificationManager.IMPORTANCE_NONE))
        DevelopmentForegroundService.ensureSession(app)
        assertNull(shadowOf(app).nextStartedService)
    }

    @Test @Config(sdk = [33, 34, 35]) fun missingRuntimePermissionDoesNotStartAnIdleService() {
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        DevelopmentForegroundService.ensureSession(app)
        assertNull(shadowOf(app).nextStartedService)
    }

    @Test fun notificationIsOngoingImmediateAndHasBothSessionActions() {
        val notification = startResident()
        assertTrue(notification.flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertTrue(notification.flags and Notification.FLAG_NO_CLEAR != 0)
        if (Build.VERSION.SDK_INT >= 31) {
            // Android exposes a public setter but no getter for the posting policy.
            assertEquals(Notification.FOREGROUND_SERVICE_IMMEDIATE,
                org.robolectric.util.ReflectionHelpers.getField<Int>(notification, "mFgsDeferBehavior"))
        }
        assertEquals(listOf("Acquire WakeLock", "Exit"), notification.actions.map { it.title })
    }

    @Test fun shadeDismissalRetiresIdleResidencyWithoutExitingOrRestarting() {
        val notification = startResident()
        val dismissal = checkNotNull(notification.deleteIntent) { "A shade dismissal never reaches Droide" }
        dismissal.send()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(shadowOf(service).isStoppedBySelf)
        assertTrue(ApplicationWorkAdmission.isOpen)
        assertNull(shadowOf(app).nextStartedService)
    }

    @Test fun losingShadeAccessInBackgroundDropsOnlyIdleResidency() {
        startResident()
        shadowOf(manager).setNotificationsEnabled(false)
        app.sendBroadcast(Intent(NotificationManager.ACTION_APP_BLOCK_STATE_CHANGED).setPackage(app.packageName))
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(shadowOf(service).isStoppedBySelf)
        assertTrue(ApplicationWorkAdmission.isOpen)
        assertNull(ShadowPowerManager.getLatestWakeLock())
    }

    @Test fun removingTheUiTaskKeepsAVisibleNotificationButReleasesAnUnlistedIdleSession() {
        startResident()
        assertEquals(true, DeveloperSessionNotifications.isPosted(app))
        service.onTaskRemoved(Intent())
        assertFalse(shadowOf(service).isStoppedBySelf)
        assertTrue(DevelopmentForegroundService.ensureSession(app))
        assertNull(shadowOf(app).nextStartedService)
        manager.cancel(DeveloperSessionNotifications.ID)
        service.onTaskRemoved(Intent())
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(11))
        assertTrue(shadowOf(service).isStoppedBySelf)
        assertTrue(ApplicationWorkAdmission.isOpen)
    }

    @Test fun aNotificationPostedAfterTaskRemovalIsStillKept() {
        val notice = startResident()
        manager.cancel(DeveloperSessionNotifications.ID)
        service.onTaskRemoved(Intent())
        manager.notify(DeveloperSessionNotifications.ID, notice)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(11))
        assertFalse(shadowOf(service).isStoppedBySelf)
    }

    @Test fun dismissingDuringWorkKeepsItsCpuProtectionUntilTheOwnerFinishes() {
        val notice = startResident()
        var cancelled = 0
        val handle = checkNotNull(DevelopmentForegroundService.start(app, "Build") { cancelled++ })
        service.onStartCommand(shadowOf(app).nextStartedService, 0, 2)
        val lock = ShadowPowerManager.getLatestWakeLock()
        manager.cancel(DeveloperSessionNotifications.ID)
        notice.deleteIntent.send()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(shadowOf(service).isStoppedBySelf)
        assertTrue(lock.isHeld)
        DevelopmentForegroundService.setCpuWork(handle, false)
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(lock.isHeld)
        assertEquals(false, DeveloperSessionNotifications.isPosted(app))
        DevelopmentForegroundService.finish(app, handle)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, cancelled)
        assertTrue(shadowOf(service).isStoppedBySelf)
    }

    @Test fun enablingNotificationsDuringWorkRestoresTheControlsOnlyForThisSessionChannel() {
        val notice = startResident()
        val handle = checkNotNull(DevelopmentForegroundService.start(app, "Build") {})
        service.onStartCommand(shadowOf(app).nextStartedService, 0, 2)
        val lock = ShadowPowerManager.getLatestWakeLock()
        manager.cancel(DeveloperSessionNotifications.ID)
        notice.deleteIntent.send()
        shadowOf(Looper.getMainLooper()).idle()

        fun channelEnabled(id: String) {
            app.sendBroadcast(Intent(NotificationManager.ACTION_NOTIFICATION_CHANNEL_BLOCK_STATE_CHANGED)
                .setPackage(app.packageName).putExtra(NotificationManager.EXTRA_NOTIFICATION_CHANNEL_ID, id)
                .putExtra(NotificationManager.EXTRA_BLOCKED_STATE, false))
            shadowOf(Looper.getMainLooper()).idle()
        }
        channelEnabled("other-channel")
        assertEquals(false, DeveloperSessionNotifications.isPosted(app))
        channelEnabled(channel)
        assertTrue(lock.isHeld)
        val restored = manager.activeNotifications.single { it.id == DeveloperSessionNotifications.ID }.notification
        assertNotEquals(notice.deleteIntent, restored.deleteIntent)
        assertEquals(listOf("Acquire WakeLock", "Exit"), restored.actions.map { it.title })
        DevelopmentForegroundService.finish(app, handle)
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(lock.isHeld)
        assertFalse(shadowOf(service).isStoppedBySelf)
    }

    @Test fun hiddenManualWakeLockSurvivesALateStartAndCanBeReleasedFromTheApp() {
        val notice = startResident()
        service.onStartCommand(command(DevelopmentForegroundService.ACTION_ACQUIRE_WAKE_LOCK), 0, 2)
        val manual = ShadowPowerManager.getLatestWakeLock()
        notice.deleteIntent.send()
        shadowOf(Looper.getMainLooper()).idle()
        service.onStartCommand(null, 0, 3)
        service.onStartCommand(command(DevelopmentForegroundService.ACTION_RELEASE_WAKE_LOCK)
            .putExtra(DevelopmentForegroundService.EXTRA_EPOCH, "retired"), 0, 4)
        assertTrue(manual.isHeld)
        assertFalse(shadowOf(service).isStoppedBySelf)
        assertTrue(DevelopmentForegroundService.setManualWakeLock(app, false))
        service.onStartCommand(shadowOf(app).nextStartedService, 0, 5)
        assertFalse(manual.isHeld)
        assertTrue(shadowOf(service).isStoppedBySelf)
    }

    @Test fun returningToTheAppRestoresAMissingNoticeAndIgnoresItsOlderDismissAction() {
        val original = startResident()
        manager.cancel(DeveloperSessionNotifications.ID)
        val restored = startResident()
        assertNotEquals(original.deleteIntent, restored.deleteIntent)
        original.deleteIntent.send()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(shadowOf(service).isStoppedBySelf)
        assertEquals(true, DeveloperSessionNotifications.isPosted(app))
        restored.deleteIntent.send()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(shadowOf(service).isStoppedBySelf)
    }

    @Test fun simultaneousResumeAndPermissionResultKeepTheSameDismissAction() {
        assertTrue(DevelopmentForegroundService.ensureSession(app))
        assertTrue(DevelopmentForegroundService.ensureSession(app))
        service.onStartCommand(shadowOf(app).nextStartedService, 0, 1)
        val dismissal = shadowOf(service).lastForegroundNotification.deleteIntent
        service.onStartCommand(shadowOf(app).nextStartedService, 0, 2)
        assertEquals(dismissal, shadowOf(service).lastForegroundNotification.deleteIntent)
    }

    @Test fun revocationBetweenRequestAndDeliveryCannotLeaveAnIdleService() {
        val visibleUi = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun startForegroundService(service: Intent): ComponentName? =
                error("An optional idle request cannot promise foreground promotion after revocation")
        }
        assertTrue(DevelopmentForegroundService.ensureSession(visibleUi))
        val queued = shadowOf(app).nextStartedService
        shadowOf(manager).setNotificationsEnabled(false)
        service.onStartCommand(queued, 0, 1)
        assertTrue(shadowOf(service).isStoppedBySelf)
        assertNull(shadowOf(service).lastForegroundNotification)
    }

    @Test fun settingsTargetsTheSpecificBlockedChannelOrTheAppAsAppropriate() {
        manager.createNotificationChannel(NotificationChannel(channel, "Developer operations", NotificationManager.IMPORTANCE_NONE))
        val activity = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            DeveloperSessionNotifications.openSettings(activity.get())
            val channelSettings = shadowOf(app).nextStartedActivity
            assertEquals(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS, channelSettings.action)
            assertEquals(channel, channelSettings.getStringExtra(Settings.EXTRA_CHANNEL_ID))
            assertEquals(app.packageName, channelSettings.getStringExtra(Settings.EXTRA_APP_PACKAGE))
            shadowOf(manager).setNotificationsEnabled(false)
            DeveloperSessionNotifications.openSettings(activity.get())
            assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, shadowOf(app).nextStartedActivity.action)
        } finally { activity.pause().stop().destroy() }
    }
}
