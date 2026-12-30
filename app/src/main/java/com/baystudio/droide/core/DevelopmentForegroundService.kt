package com.baystudio.droide.core

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.core.content.ContextCompat
import com.baystudio.droide.MainActivity
import com.baystudio.droide.DroideApplication
import com.baystudio.droide.core.DeveloperSessionNotifications.CHANNEL_ID
import com.baystudio.droide.core.DeveloperSessionNotifications.ID as NOTIFICATION_ID
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

class DevelopmentForegroundService : Service() {
    internal data class Handle(val token: String)
    private val activeSessions = linkedMapOf<String, String>()
    private var residentEpoch: String? = null
    private val hasResidentOwner get() = residentEpoch != null || _manualWakeLock.value
    private val ownerless get() = activeSessions.isEmpty() && !hasResidentOwner
    private var serviceEpoch: String? = null
    private var exitShutdown = false
    private var foregroundPromoted = false
    private var foregroundPromised = false
    private var lastStartId = 0
    private var shadeHidden = false
    private var noticeId = UUID.randomUUID().toString()
    private var observingShade = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private val checkRemovedTask = Runnable {
        if (residentEpoch != null && DeveloperSessionNotifications.isPosted(this) == false) retireShadeResidency()
    }
    private val shadeChanges = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                ACTION_DISMISSED -> if (intent.identifier == noticeId && intent.getStringExtra(EXTRA_EPOCH) == serviceEpoch) {
                    retireShadeResidency()
                }
                NotificationManager.ACTION_APP_BLOCK_STATE_CHANGED, NotificationManager.ACTION_NOTIFICATION_CHANNEL_BLOCK_STATE_CHANGED -> {
                    if (intent.action == NotificationManager.ACTION_NOTIFICATION_CHANNEL_BLOCK_STATE_CHANGED &&
                        intent.getStringExtra(NotificationManager.EXTRA_NOTIFICATION_CHANNEL_ID) != CHANNEL_ID) return
                    val epoch = serviceEpoch ?: return
                    if (activeInstance !== this@DevelopmentForegroundService || exitShutdown || !ApplicationWorkAdmission.isCurrentOpen(epoch)) return
                    if (DeveloperSessionNotifications.access(context) != DeveloperSessionNotifications.Access.ALLOWED) retireShadeResidency()
                    else if (foregroundPromoted && !intent.getBooleanExtra(NotificationManager.EXTRA_BLOCKED_STATE, true)) {
                        // The user explicitly re-enabled this channel/app while a real operation was running.
                        showResidentNotification(epoch)
                    }
                }
            }
        }
    }
    private val destruction = kotlinx.coroutines.CompletableDeferred<Unit>()
    private fun maintainOwnedLease(action: () -> Unit) {
        check(activeInstance === this && !exitShutdown && serviceEpoch == ApplicationWorkAdmission.currentEpoch) {
            "CPU lease belongs to a retired developer service"
        }
        // Closing new work is not retirement of existing work. Preserve CPU protection
        // during the coordinator's durable-save phase, including a slow failed save.
        action()
    }
    private val cpuLease by lazy { DevelopmentCpuWakeLease(getSystemService(PowerManager::class.java), onFailure = {
        if (ApplicationWorkAdmission.isOpen) {
            DevelopmentForegroundSessionRegistry.protectionLostAll(activeSessions.keys.toList(), "Automatic CPU protection became unavailable")
            activeSessions.clear()
        } else _sessionFailure.value = "CPU protection failed while Exit is preserving work"
        refreshOrStop()
    }, acquireAdmission = ::maintainOwnedLease) }
    private val manualLease by lazy { DevelopmentCpuWakeLease(getSystemService(PowerManager::class.java),
        onFailure = {
            _manualWakeLock.value = false
            _sessionFailure.value = "Manual CPU wake lock could not be renewed"
            Log.e("DroideLifecycle", "Manual CPU wake lock could not be renewed")
            refreshOrStop()
        }, tag = "Droide:manual-session-wake-lock",
        acquireAdmission = ::maintainOwnedLease) }

    override fun onCreate() {
        super.onCreate()
        runCatching { ApplicationWorkAdmission.initialize(applicationContext) }.onFailure(::reportFailure)
        activeInstance = this
        serviceEpoch = ApplicationWorkAdmission.currentEpoch
        try {
            ContextCompat.registerReceiver(this, shadeChanges, IntentFilter().apply {
                addAction(ACTION_DISMISSED)
                addAction(NotificationManager.ACTION_APP_BLOCK_STATE_CHANGED)
                addAction(NotificationManager.ACTION_NOTIFICATION_CHANNEL_BLOCK_STATE_CHANGED)
            }, ContextCompat.RECEIVER_NOT_EXPORTED)
            observingShade = true
        } catch (failure: RuntimeException) {
            // Foreground promotion and the independent checks on resume/task removal still work.
            Log.w("DroideLifecycle", "Could not observe session notification changes", failure)
        }
    }
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        val request = intent ?: run { if (ownerless) stopSelf(startId); return START_NOT_STICKY }
        val epoch = request.getStringExtra(EXTRA_EPOCH)
        if (request.action in PROMISED_ACTIONS) foregroundPromised = true
        if (request.action == ACTION_REQUEST_EXIT) {
            if (epoch != null && epoch == ApplicationWorkAdmission.currentEpoch && !exitShutdown) {
                runCatching { (application as? DroideApplication)?.requestExitFromNotification(epoch) }
                    .onFailure(::reportFailure)
            }
            if (ownerless && !foregroundPromoted) stopSelf(startId)
            return START_NOT_STICKY
        }
        if (epoch == null || !ApplicationWorkAdmission.isCurrentOpen(epoch)) {
            if (epoch == serviceEpoch && epoch == ApplicationWorkAdmission.currentEpoch && !exitShutdown) {
                if (stopUnpromotedOwnerlessService(foregroundPromoted, activeSessions.isNotEmpty(), hasResidentOwner)) {
                    // A rejected start with no established owner must not wait for promotion.
                    keepForegroundPromise()
                    stopSelf(startId)
                    return START_NOT_STICKY
                }
                // Late completion may release its own lease; no late start or acquire may
                // cancel existing owners or tear down foreground protection during Save.
                if (request.action == ACTION_FINISH) finishToken(request.getStringExtra(EXTRA_TOKEN).orEmpty())
                if (request.action == ACTION_RELEASE_WAKE_LOCK) applyManualWakeLock(false)
            } else if (ownerless) { keepForegroundPromise(); stopSelf(startId) }
            return START_NOT_STICKY
        }
        try { ApplicationWorkAdmission.withOpen(epoch) { when (request.action) {
            ACTION_RESIDENT -> {
                if (DeveloperSessionNotifications.access(this) == DeveloperSessionNotifications.Access.ALLOWED) {
                    if (!hasPostedResidentNotification(epoch)) showResidentNotification(epoch)
                } else {
                    shadeHidden = true
                    residentEpoch = null
                    refreshOrStop()
                }
            }
            ACTION_ACQUIRE_WAKE_LOCK, ACTION_RELEASE_WAKE_LOCK -> {
                if (!shadeHidden && DeveloperSessionNotifications.access(this) == DeveloperSessionNotifications.Access.ALLOWED) residentEpoch = epoch
                else residentEpoch = null
                try { applyManualWakeLock(request.action == ACTION_ACQUIRE_WAKE_LOCK) }
                catch (failure: RuntimeException) { reportFailure(failure) }
                refreshOrStop()
            }
            ACTION_START -> {
                val token = request.getStringExtra(EXTRA_TOKEN).orEmpty()
                val label = request.getStringExtra(EXTRA_LABEL).orEmpty().take(120)
                if (!token.matches(Regex("[A-Za-z0-9_-]{12,100}")) || label.isBlank()) {
                    DevelopmentForegroundSessionRegistry.remove(token)
                    refreshOrStop()
                    return@withOpen
                }
                if (!DevelopmentForegroundSessionRegistry.isRegistered(token)) {
                    refreshOrStop()
                    return@withOpen
                }
                activeSessions[token] = label
                try {
                    ensureChannel()
                    promoteOrRefreshForeground()
                    DevelopmentForegroundSessionRegistry.acquired(token)
                    if (!DevelopmentForegroundSessionRegistry.isRegistered(token)) finishToken(token)
                } catch (error: RuntimeException) {
                    activeSessions.remove(token)
                    DevelopmentForegroundSessionRegistry.protectionLost(token, "Automatic CPU protection could not start")
                    reportFailure(error)
                    refreshOrStop()
                }
            }
            ACTION_STOP -> {
                val token = request.getStringExtra(EXTRA_TOKEN).orEmpty()
                activeSessions.remove(token)
                DevelopmentForegroundSessionRegistry.cancel(token)
                refreshOrStop()
            }
            ACTION_FINISH -> finishToken(request.getStringExtra(EXTRA_TOKEN).orEmpty())
        } } } catch (failure: RuntimeException) {
            reportFailure(failure)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        try {
            mainHandler.removeCallbacks(checkRemovedTask)
            if (observingShade) {
                observingShade = false
                runCatching { unregisterReceiver(shadeChanges) }.onFailure(::reportFailure)
            }
            if (activeInstance === this) { activeInstance = null; _manualWakeLock.value = false }
            DevelopmentForegroundSessionRegistry.protectionLostAll(activeSessions.keys.toList(), "Automatic CPU protection became unavailable")
            activeSessions.clear()
            residentEpoch = null
            val cleanup = OwnedResourceCleanup.run({ cpuLease.release() }, { manualLease.release() })
            cleanup.onFailure(::reportFailure)
            super.onDestroy()
            if (cleanup.isSuccess) destruction.complete(Unit)
            else destruction.completeExceptionally(checkNotNull(cleanup.exceptionOrNull()))
        } catch (failure: Throwable) {
            destruction.completeExceptionally(failure)
            throw failure
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        if (residentEpoch == null) return
        if (DeveloperSessionNotifications.access(this) != DeveloperSessionNotifications.Access.ALLOWED) retireShadeResidency()
        else if (DeveloperSessionNotifications.isPosted(this) == false) {
            // ActivityManager may still be posting the first notification when Recents removes the task.
            // Recheck once after Android's foreground-notification deferral window.
            mainHandler.removeCallbacks(checkRemovedTask)
            mainHandler.postDelayed(checkRemovedTask, 10_000)
        }
    }

    private fun hasPostedResidentNotification(epoch: String) = residentEpoch == epoch && foregroundPromoted &&
        !shadeHidden && DeveloperSessionNotifications.isPosted(this) == true

    private fun showResidentNotification(epoch: String) {
        mainHandler.removeCallbacks(checkRemovedTask)
        noticeId = UUID.randomUUID().toString()
        shadeHidden = false
        residentEpoch = epoch
        refreshOrStop()
    }

    private fun retireShadeResidency() {
        if (activeInstance !== this || exitShutdown || serviceEpoch?.let(ApplicationWorkAdmission::isCurrentOpen) != true) return
        mainHandler.removeCallbacks(checkRemovedTask)
        shadeHidden = true
        residentEpoch = null
        // A swipe retires only the notification's idle owner. Work and a user-held CPU lease still own the service.
        if (foregroundPromoted && ownerless) refreshOrStop()
    }

    private fun applyManualWakeLock(held: Boolean) {
        if (held) {
            // First promote, then acquire. A denied foreground service never grants CPU residency.
            ensureChannel()
            promoteOrRefreshForeground()
            manualLease.hold()
            _manualWakeLock.value = true
            _sessionFailure.value = null
        } else {
            try { manualLease.release(); _sessionFailure.value = null } finally { _manualWakeLock.value = false }
        }
    }
    private fun finishToken(token: String) {
        DevelopmentForegroundSessionRegistry.remove(token)
        activeSessions.remove(token)
        refreshOrStop()
    }
    private fun refreshOrStop() {
        if (!ApplicationWorkAdmission.isOpen && !exitShutdown) {
            // Existing owners are still being preserved/stopped by the Exit coordinator.
            // Do not interpret its admission fence as a service or wake-lock failure.
            if (activeSessions.keys.none(DevelopmentForegroundSessionRegistry::cpuWork)) cpuLease.release()
            return
        } else if (ownerless) {
            cpuLease.release()
            keepForegroundPromise()
            stopForeground(STOP_FOREGROUND_REMOVE)
            foregroundPromoted = false
            stopSelf(lastStartId)
        } else {
            runCatching { ensureChannel(); promoteOrRefreshForeground() }.onFailure { failure ->
                reportFailure(failure)
                DevelopmentForegroundSessionRegistry.protectionLostAll(activeSessions.keys.toList(), "Automatic CPU protection became unavailable")
                stopForExitRequests().onFailure(::reportFailure)
            }
        }
    }
    private fun stopForExitRequests(): Result<Unit> {
        exitShutdown = true
        activeSessions.clear()
        residentEpoch = null
        _manualWakeLock.value = false
        return OwnedResourceCleanup.run(
            { cpuLease.release() }, { manualLease.release() },
            { stopForeground(STOP_FOREGROUND_REMOVE) }, { stopSelf() },
        )
    }
    private fun promoteOrRefreshForeground() = ApplicationWorkAdmission.withOpen {
        if (!foregroundPromoted || !shadeHidden) {
            showForeground()
            foregroundPromoted = true
            if (_sessionFailure.value == NOTIFICATION_START_FAILURE) _sessionFailure.value = null
        }
        if (activeSessions.keys.any(DevelopmentForegroundSessionRegistry::cpuWork)) cpuLease.hold() else cpuLease.release()
    }
    private fun showForeground() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= 34) startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(NOTIFICATION_ID, notification)
        foregroundPromised = false
    }
    /** Android ends the app when a service started for the foreground stops unseen, even if its work ended before it began. */
    private fun keepForegroundPromise() {
        val owed = foregroundPromised && !foregroundPromoted
        foregroundPromised = false
        if (!owed) return
        try {
            ensureChannel()
            showForeground()
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (failure: RuntimeException) {
            Log.w("DroideLifecycle", "A finished operation could not be shown before its service stopped", failure)
        }
    }
    private fun ensureChannel() {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Developer operations", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Droide session, developer operations and CPU wake-lock controls"
                setShowBadge(false)
            },
        )
    }
    private fun buildNotification(exit: ApplicationExitSequence.State? = null): Notification {
        val epoch = ApplicationWorkAdmission.currentEpoch
        val manual = _manualWakeLock.value
        val text = when {
            exit?.failure != null -> "Exit needs attention · saved drafts retained"
            exit?.started == true -> exit.stage.ifBlank { "Stopping Droide" }
            activeSessions.isEmpty() -> if (manual) "CPU wake lock acquired" else "Session available · CPU wake lock released"
            activeSessions.size == 1 -> activeSessions.values.last()
            else -> "${activeSessions.size} developer operations active · ${activeSessions.values.last()}"
        }
        val open = PendingIntent.getActivity(this, REQUEST_OPEN,
            Intent(this, MainActivity::class.java).setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                .setData(sessionUri(epoch, "open")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val wakeAction = if (manual) ACTION_RELEASE_WAKE_LOCK else ACTION_ACQUIRE_WAKE_LOCK
        val wake = PendingIntent.getService(this, REQUEST_WAKE,
            Intent(this, DevelopmentForegroundService::class.java).setAction(wakeAction)
                .setData(sessionUri(epoch, if (manual) "release" else "acquire")).putExtra(EXTRA_EPOCH, epoch),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val exitAction = PendingIntent.getService(this, REQUEST_EXIT,
            Intent(this, DevelopmentForegroundService::class.java).setAction(ACTION_REQUEST_EXIT)
                .setData(sessionUri(epoch, "exit")).putExtra(EXTRA_EPOCH, epoch),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        // A process-local receiver cannot restart Droide after Exit or act on a newer presentation.
        val dismissed = PendingIntent.getBroadcast(this, REQUEST_DISMISSED,
            Intent(ACTION_DISMISSED).setPackage(packageName).setIdentifier(noticeId).putExtra(EXTRA_EPOCH, epoch),
            PendingIntent.FLAG_IMMUTABLE)
        val builder = Notification.Builder(this, CHANNEL_ID).withDroideIcons(this)
            .setContentTitle(if (exit?.started == true) "Stopping Droide" else "Droide developer session")
            .setContentText(text).setOngoing(true).setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_SERVICE).setContentIntent(open).setDeleteIntent(dismissed)
        if (Build.VERSION.SDK_INT >= 31) builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        if (exit?.started != true) builder.addAction(Notification.Action.Builder(android.R.drawable.ic_lock_idle_lock,
            if (manual) "Release WakeLock" else "Acquire WakeLock", wake).build())
        if (exit?.started != true || exit?.failure != null) builder.addAction(Notification.Action.Builder(
            android.R.drawable.ic_menu_close_clear_cancel, if (exit?.failure != null) "Retry Exit" else "Exit", exitAction).build())
        return builder.build().apply { flags = flags or Notification.FLAG_NO_CLEAR }
    }
    private fun reportFailure(error: Throwable) {
        _sessionFailure.value = error.message ?: "Developer-session lifecycle request failed"
        Log.e("DroideLifecycle", "Developer-session lifecycle request failed", error)
    }

    companion object {
        const val ACTION_REQUEST_EXIT = ApplicationWorkAdmission.ACTION_REQUEST_EXIT
        const val EXTRA_EXIT_EPOCH = ApplicationWorkAdmission.EXTRA_EXIT_EPOCH
        internal const val ACTION_ACQUIRE_WAKE_LOCK = "com.baystudio.droide.DEV_FGS_ACQUIRE_WAKE_LOCK"
        internal const val ACTION_RELEASE_WAKE_LOCK = "com.baystudio.droide.DEV_FGS_RELEASE_WAKE_LOCK"
        internal const val EXTRA_EPOCH = "application_epoch"
        private const val NOTIFICATION_START_FAILURE = "Session notification could not start. Check Android notification settings."
        private const val REQUEST_OPEN = 1702
        private const val REQUEST_WAKE = 1703
        private const val REQUEST_EXIT = 1704
        private const val REQUEST_DISMISSED = 1705
        private const val ACTION_DISMISSED = "com.baystudio.droide.DEV_SESSION_NOTIFICATION_DISMISSED"
        private const val ACTION_START = "com.baystudio.droide.DEV_FGS_START"
        private const val ACTION_STOP = "com.baystudio.droide.DEV_FGS_STOP"
        private const val ACTION_FINISH = "com.baystudio.droide.DEV_FGS_FINISH"
        private const val ACTION_RESIDENT = "com.baystudio.droide.DEV_FGS_RESIDENT"
        /** Only these are sent with startForegroundService(). */
        private val PROMISED_ACTIONS = setOf(ACTION_START, ACTION_ACQUIRE_WAKE_LOCK, ACTION_RELEASE_WAKE_LOCK)
        private const val EXTRA_TOKEN = "token"
        private const val EXTRA_LABEL = "label"
        @Volatile private var activeInstance: DevelopmentForegroundService? = null
        private val _manualWakeLock = MutableStateFlow(false)
        val manualWakeLock: StateFlow<Boolean> = _manualWakeLock.asStateFlow()
        private val _sessionFailure = MutableStateFlow<String?>(null)
        val sessionFailure: StateFlow<String?> = _sessionFailure.asStateFlow()
        private fun sessionUri(epoch: String, operation: String) = Uri.parse("droide://developer-session/$epoch/$operation")

        internal fun updateExitStatus(state: ApplicationExitSequence.State) {
            val service = activeInstance ?: return
            if (!state.started || state.completed || service.exitShutdown || service.shadeHidden || !service.foregroundPromoted) return
            runCatching {
                service.getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, service.buildNotification(state))
            }.onFailure(service::reportFailure)
        }

        /** Called from the visible UI on Main. Never start an idle service when Android hides its controls. */
        @androidx.annotation.MainThread
        internal fun ensureSession(context: Context, expectedEpoch: String? = null): Boolean {
            return runCatching {
                ApplicationWorkAdmission.initialize(context)
                ApplicationWorkAdmission.withOpen(expectedEpoch) {
                    val epoch = ApplicationWorkAdmission.requireOpen()
                    val service = activeInstance?.takeIf { it.serviceEpoch == epoch && !it.exitShutdown }
                    if (DeveloperSessionNotifications.access(context) != DeveloperSessionNotifications.Access.ALLOWED) {
                        service?.retireShadeResidency()
                        return@withOpen false
                    }
                    if (service?.hasPostedResidentNotification(epoch) == true) return@withOpen true
                    DevelopmentForegroundSessionRegistry.openForEpoch(epoch)
                    // Requested from the visible workspace. Permission or the channel can change
                    // before delivery; an idle request must be able to stop without an FGS promotion deadline.
                    checkNotNull(context.applicationContext.startService(
                        Intent(context.applicationContext, DevelopmentForegroundService::class.java)
                            .setAction(ACTION_RESIDENT).putExtra(EXTRA_EPOCH, epoch).setData(sessionUri(epoch, "resident")))) { "Developer session service was not found" }
                    true
                }
            }.onFailure {
                _sessionFailure.value = NOTIFICATION_START_FAILURE
                Log.e("DroideLifecycle", "Session notification was not admitted", it)
            }.getOrDefault(false)
        }
        internal fun setManualWakeLock(context: Context, held: Boolean, epoch: String = ApplicationWorkAdmission.currentEpoch): Boolean {
            return runCatching {
                ApplicationWorkAdmission.initialize(context)
                ApplicationWorkAdmission.withOpen(epoch) {
                    checkNotNull(ContextCompat.startForegroundService(context.applicationContext,
                        Intent(context.applicationContext, DevelopmentForegroundService::class.java)
                            .setAction(if (held) ACTION_ACQUIRE_WAKE_LOCK else ACTION_RELEASE_WAKE_LOCK)
                            .setData(sessionUri(epoch, if (held) "acquire" else "release")).putExtra(EXTRA_EPOCH, epoch))) { "Developer session service was not found" }
                }
            }.onFailure {
                _sessionFailure.value = it.message ?: "CPU wake-lock request was not admitted"
                Log.e("DroideLifecycle", "CPU wake-lock request was not admitted", it)
            }.isSuccess
        }
        internal fun start(context: Context, label: String, cancel: () -> Unit): Handle? = startWithCpuPolicy(context, label, true, cancel)
        internal fun startWithoutCpu(context: Context, label: String, cancel: () -> Unit): Handle? = startWithCpuPolicy(context, label, false, cancel)
        internal fun startHumanCommand(context: Context, onAcquired: () -> Unit,
            onProtectionLost: (String) -> Unit, cancel: () -> Unit): Handle? =
            startWithCpuPolicy(context, "User terminal command", true, cancel, onAcquired, onProtectionLost)
        private fun startWithCpuPolicy(context: Context, label: String, cpuWork: Boolean, cancel: () -> Unit,
            onAcquired: (() -> Unit)? = null, onProtectionLost: ((String) -> Unit)? = null): Handle? {
            val token = UUID.randomUUID().toString().replace("-", "")
            return try {
                ApplicationWorkAdmission.initialize(context)
                ApplicationWorkAdmission.withOpen {
                    val epoch = ApplicationWorkAdmission.requireOpen()
                    DevelopmentForegroundSessionRegistry.openForEpoch(epoch)
                    DevelopmentForegroundSessionRegistry.registerWithCpuPolicy(token, cpuWork, cancel, onAcquired, onProtectionLost)
                    checkNotNull(ContextCompat.startForegroundService(context.applicationContext,
                        Intent(context.applicationContext, DevelopmentForegroundService::class.java).setAction(ACTION_START)
                            .putExtra(EXTRA_TOKEN, token).putExtra(EXTRA_LABEL, label.take(120)).putExtra(EXTRA_EPOCH, epoch))) { "Developer session service was not found" }
                    Handle(token)
                }
            } catch (error: RuntimeException) {
                DevelopmentForegroundSessionRegistry.remove(token)
                _sessionFailure.value = "Automatic CPU protection could not start; work may pause with the screen off"
                runCatching { onProtectionLost?.invoke("Automatic CPU protection could not start") }
                    .onFailure { Log.e("DroideLifecycle", "CPU protection loss observer failed", it) }
                Log.e("DroideLifecycle", "Developer operation foreground session was not admitted", error)
                null
            }
        }
        internal fun startRequired(context: Context, label: String, cancel: () -> Unit): Handle =
            checkNotNull(start(context, label, cancel)) { "Android did not allow the required foreground developer session to start" }
        internal fun setCpuWork(handle: Handle, required: Boolean) {
            if (required && !ApplicationWorkAdmission.isOpen) return
            DevelopmentForegroundSessionRegistry.setCpuWork(handle.token, required)
            val service = activeInstance ?: return
            Handler(Looper.getMainLooper()).post { if (activeInstance === service) service.refreshOrStop() }
        }
        internal fun finish(context: Context, handle: Handle?) {
            val token = handle?.token ?: return
            DevelopmentForegroundSessionRegistry.remove(token)
            val service = activeInstance
            if (service != null) {
                Handler(Looper.getMainLooper()).post { if (activeInstance === service) service.finishToken(token) }
            }
            // No cleanup start intent: a queued ACTION_START rejects an already removed registration.
        }
        /** Cancels admissions and sends stop requests. Individual operation owners must still be joined. */
        internal suspend fun shutdownForExit(context: Context): Unit = withContext(NonCancellable) {
            check(!ApplicationWorkAdmission.isOpen) { "Close application work admission before stopping developer sessions" }
            val cancellation = DevelopmentForegroundSessionRegistry.closeForExit()
            var retiring: DevelopmentForegroundService? = null
            val serviceResult = withContext(Dispatchers.Main.immediate) {
                retiring = activeInstance
                OwnedResourceCleanup.run(
                    { retiring?.stopForExitRequests()?.getOrThrow() },
                    { _manualWakeLock.value = false },
                    { context.applicationContext.stopService(Intent(context.applicationContext, DevelopmentForegroundService::class.java)); Unit },
                    { context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID) },
                )
            }
            OwnedResourceCleanup.run({ cancellation.getOrThrow() }, { serviceResult.getOrThrow() }).getOrThrow()
            retiring?.destruction?.await()
            check(activeInstance == null || activeInstance === retiring) { "A late service instance still needs retirement; retry Exit" }
        }
    }
}
