package com.baystudio.droide.core.storage

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import android.provider.Settings
import androidx.annotation.RequiresApi
import com.baystudio.droide.BuildConfig
import java.io.File
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

class StorageAccessController internal constructor(context: Context) : StorageAccessSource {
    private val context = context.applicationContext
    private val preferences = this.context.getSharedPreferences("device-storage", Context.MODE_PRIVATE)
    private val supported = BuildConfig.DEVICE_STORAGE
    private val liveMounts = supported && BuildConfig.FDROID_NATIVE_SOURCE
    private val mutableState = MutableStateFlow(StorageAccessSnapshot(supported, false, false, emptyList()))
    val state = mutableState.asStateFlow()
    private var lastRefreshNanos = 0L
    private val portal by lazy { LiveStoragePortal(this.context.noBackupFilesDir) }
    private var publishedPortal = false

    /** What Android 10 asks in a dialog. Later versions grant access on a settings page, so this is empty there. */
    val permissionDialog: Array<String> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) emptyArray()
        else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE)

    private fun allFilesGranted(): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Environment.isExternalStorageManager()
        else context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED &&
            Environment.isExternalStorageLegacy()

    @Synchronized
    override fun refresh(): StorageAccessSnapshot {
        val enabled = preferences.getBoolean("enabled", false)
        val granted = supported && allFilesGranted()
        val volumes = if (enabled && granted) mountedVolumes() else emptyList()
        val before = mutableState.value
        val observed = StorageAccessSnapshot(supported, enabled, granted, volumes, before.generation)
        val next = if (observed == before) before else observed.copy(generation = before.generation + 1)
        if (liveMounts && (!publishedPortal || next != before)) {
            publishedPortal = false
            portal.publish(next)
            publishedPortal = true
        }
        mutableState.value = next
        lastRefreshNanos = System.nanoTime()
        return next
    }

    private fun directory(volume: StorageVolume): File? = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> volume.directory
        volume.isPrimary -> Environment.getExternalStorageDirectory()
        else -> volume.uuid?.let { File("/storage", it) }
    }

    // Android 10 lets apps only read memory cards through their path.
    private fun writable(state: String?, primary: Boolean) = state == Environment.MEDIA_MOUNTED &&
        (primary || Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)

    private fun mountedVolumes(): List<SharedStorageVolume> {
        val manager = context.getSystemService(StorageManager::class.java)
        val volumes = try {
            manager?.storageVolumes.orEmpty()
        } catch (_: SecurityException) {
            emptyList()
        }
        val result = volumes.mapNotNull { volume ->
            val state = volume.state
            if (!isMounted(state)) return@mapNotNull null
            val path = volumePath(directory(volume)) ?: return@mapNotNull null
            SharedStorageVolume(path, volume.getDescription(context), volume.isPrimary,
                writable(state, volume.isPrimary))
        }.toMutableList()
        // Some storage services omit the primary entry or return a null directory.
        // Environment exposes the current Android user's primary volume and mount state.
        if (result.none { it.primary }) {
            val state = Environment.getExternalStorageState()
            if (isMounted(state)) {
                volumePath(Environment.getExternalStorageDirectory())?.let { path ->
                    result.removeAll { it.path == path }
                    result.add(SharedStorageVolume(path, "Primary shared storage", true, state == Environment.MEDIA_MOUNTED))
                }
            }
        }
        return result.distinctBy { it.path }.sortedBy { it.path }
    }

    private fun isMounted(state: String?) = state == Environment.MEDIA_MOUNTED || state == Environment.MEDIA_MOUNTED_READ_ONLY

    private fun volumePath(directory: File?): String? {
        if (directory == null || !directory.isAbsolute) return null
        // The usual Android paths already identify the user or volume. Resolve OEM
        // aliases as needed without doing filesystem I/O on every ordinary tool call.
        if (directVolumePath.matches(directory.path)) return directory.path
        val path = try { directory.canonicalPath }
        catch (_: IOException) { return null }
        catch (_: SecurityException) { return null }
        return path.takeIf(ExternalMountPlan::validVolumePath)
    }

    @Synchronized
    fun setEnabled(enabled: Boolean): StorageAccessSnapshot {
        check(!enabled || supported) { "This build uses the system file picker instead" }
        check(preferences.edit().putBoolean("enabled", enabled).commit()) { "Could not save storage preference" }
        return refresh()
    }

    fun openPermissionSettings(launch: (Intent) -> Unit) {
        check(supported)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            launch(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
            return
        }
        val specific = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
            Uri.parse("package:${context.packageName}"))
        // Package visibility can hide an activity from queries even though launching succeeds.
        try {
            launch(specific)
            return
        } catch (_: ActivityNotFoundException) {
            // Some devices expose only the global all-files settings page.
        } catch (_: SecurityException) {
            // The OEM settings activity may be present but not exported.
        }
        launch(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
    }

    @RequiresApi(Build.VERSION_CODES.R)
    internal fun observeVolumes(onChange: () -> Unit): AutoCloseable? {
        val manager = context.getSystemService(StorageManager::class.java) ?: return null
        val callback = object : StorageManager.StorageVolumeCallback() {
            override fun onStateChanged(volume: StorageVolume) = onChange()
        }
        manager.registerStorageVolumeCallback(context.mainExecutor, callback)
        return AutoCloseable { manager.unregisterStorageVolumeCallback(callback) }
    }

    @Synchronized
    override fun requireCurrent(snapshot: StorageAccessSnapshot) {
        val observed = if ((liveMounts && !publishedPortal) || System.nanoTime() - lastRefreshNanos >= 250_000_000L) refresh() else mutableState.value
        check(observed == snapshot && snapshot.available) { "Device storage access changed; refresh and retry" }
    }

    companion object {
        private val directVolumePath = Regex("/storage/(?:emulated/[0-9]+|[0-9a-fA-F]{4}-[0-9a-fA-F]{4})")
        @Volatile private var instance: StorageAccessController? = null
        fun get(context: Context): StorageAccessController = instance ?: synchronized(this) {
            instance ?: StorageAccessController(context).also { instance = it }
        }
    }
}
