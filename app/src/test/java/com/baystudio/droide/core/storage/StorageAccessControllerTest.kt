package com.baystudio.droide.core.storage

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Environment
import android.os.UserHandle
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import com.baystudio.droide.BuildConfig
import java.io.File
import java.util.concurrent.Executor
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowEnvironment
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowStorageManager
import org.robolectric.shadows.StorageVolumeBuilder

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class, shadows = [StorageEnvironmentShadow::class])
class StorageAccessControllerTest {
    private lateinit var context: Context
    private lateinit var controller: StorageAccessController
    @Before fun setup() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("device-storage", Context.MODE_PRIVATE).edit().clear().commit()
        controller = StorageAccessController(context)
        StorageEnvironmentShadow.granted = false
        ShadowEnvironment.setIsExternalStorageLegacy(false)
        ShadowEnvironment.setExternalStorageDirectory(File("/storage/emulated/10").toPath())
        ShadowEnvironment.setExternalStorageState(Environment.MEDIA_UNMOUNTED)
        shadowOf(context.getSystemService(StorageManager::class.java)).resetStorageVolumeList()
    }

    @Test @Config(sdk = [30, 35]) fun mountedPrimaryIsAvailableWhenStorageManagerOmitsIt() {
        if (!BuildConfig.DEVICE_STORAGE) return
        ShadowEnvironment.setExternalStorageState(Environment.MEDIA_MOUNTED_READ_ONLY)
        val requested = controller.setEnabled(true)
        assertTrue(requested.volumes.isEmpty())
        StorageEnvironmentShadow.granted = true
        val granted = controller.refresh()
        val primary = granted.volumes.single()
        assertTrue(primary.primary)
        assertFalse(primary.writable)
        assertEquals("/storage/emulated/10", primary.path)
        assertEquals(granted, controller.state.value)
        assertEquals(granted, controller.refresh())
        ShadowEnvironment.setExternalStorageState(Environment.MEDIA_UNMOUNTED)
        val unmounted = controller.refresh()
        assertTrue(unmounted.volumes.isEmpty())
        assertTrue(unmounted.generation > granted.generation)
        ShadowEnvironment.setExternalStorageState(Environment.MEDIA_MOUNTED)
        ShadowEnvironment.setExternalStorageDirectory(File("/data/user/10/private").toPath())
        assertTrue(controller.refresh().volumes.isEmpty())
    }

    @Test fun permissionSettingsTryTheAppFirstAndFallBackOnActualLaunchFailure() {
        if (!BuildConfig.DEVICE_STORAGE) return
        val opened = mutableListOf<Intent>()
        controller.openPermissionSettings { opened.add(it) }
        assertEquals(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, opened.single().action)
        assertEquals("package:${context.packageName}", opened.single().dataString)
        for (failure in listOf(ActivityNotFoundException(), SecurityException())) {
            opened.clear()
            controller.openPermissionSettings {
                opened.add(it)
                if (opened.size == 1) throw failure
            }
            assertEquals(listOf(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION), opened.map { it.action })
        }
        assertFalse(controller.refresh().granted)
    }

    @Test @Config(sdk = [30, 35], shadows = [StorageEnvironmentShadow::class, NotifyingStorageManagerShadow::class])
    fun volumeNotificationRefreshesAReadySessionWhenTheCardAppearsLater() {
        if (!BuildConfig.DEVICE_STORAGE) return
        StorageEnvironmentShadow.granted = true
        assertTrue(controller.setEnabled(true).volumes.isEmpty())
        val manager = shadowOf(context.getSystemService(StorageManager::class.java)) as NotifyingStorageManagerShadow
        val card = StorageVolumeBuilder("card", File("/storage/ABCD-1234"), "SD",
            UserHandle.getUserHandleForUid(0), Environment.MEDIA_MOUNTED).build()
        val watcher = requireNotNull(controller.observeVolumes { controller.refresh() })
        manager.addStorageVolume(card)
        manager.notifyChange(card)
        ShadowLooper.idleMainLooper()
        assertEquals("/storage/ABCD-1234", controller.state.value.volumes.single().path)
        val last = controller.state.value
        watcher.close()
        manager.resetStorageVolumeList()
        manager.notifyChange(card)
        ShadowLooper.idleMainLooper()
        assertEquals(last, controller.state.value)
    }

    @Test fun userChoiceAndOsGrantAreIndependentAndNeverSelfGranted() {
        val initial = controller.refresh()
        assertFalse(initial.enabled); assertFalse(initial.available)
        if (!BuildConfig.DEVICE_STORAGE) {
            assertFalse(initial.supported)
            assertThrows(IllegalStateException::class.java) { controller.setEnabled(true) }
            return
        }
        val requested = controller.setEnabled(true)
        assertTrue(requested.enabled); assertFalse(requested.granted)
        StorageEnvironmentShadow.granted = true
        val active = controller.refresh()
        assertTrue(active.available)
        assertTrue(active.generation > requested.generation)
        assertEquals(active, controller.refresh())
        val disabled = controller.setEnabled(false)
        assertFalse(disabled.available); assertTrue(disabled.granted)
    }

    @Test fun volumeMetadataUsesActualAndroidUserAndUnmountingChangesGeneration() {
        if (!BuildConfig.DEVICE_STORAGE) { assertFalse(controller.refresh().supported); return }
        StorageEnvironmentShadow.granted = true
        val manager = shadowOf(context.getSystemService(StorageManager::class.java))
        manager.addStorageVolume(StorageVolumeBuilder("primary", File("/storage/emulated/10"), "Shared", UserHandle.getUserHandleForUid(1_000_000), Environment.MEDIA_MOUNTED)
            .setIsPrimary(true).setIsEmulated(true).build())
        manager.addStorageVolume(StorageVolumeBuilder("card", File("/storage/A123-4567"), "SD", UserHandle.getUserHandleForUid(1_000_000), Environment.MEDIA_MOUNTED_READ_ONLY)
            .setIsPrimary(false).setIsRemovable(true).build())
        val active = controller.setEnabled(true)
        assertEquals(setOf("/storage/emulated/10", "/storage/A123-4567"), active.volumes.map { it.path }.toSet())
        assertFalse(active.volumes.single { !it.primary }.writable)
        manager.resetStorageVolumeList()
        val removed = controller.refresh()
        assertTrue(removed.volumes.isEmpty())
        assertTrue(removed.generation > active.generation)
        assertThrows(IllegalStateException::class.java) { controller.requireCurrent(active) }
    }

    @Test @Config(sdk = [29]) fun androidTenNeedsItsStoragePermissionAndThePathsOfOlderApps() {
        if (!BuildConfig.DEVICE_STORAGE) return
        ShadowEnvironment.setExternalStorageState(Environment.MEDIA_MOUNTED)
        assertArrayEquals(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE), controller.permissionDialog)
        val requested = controller.setEnabled(true)
        assertTrue(requested.supported); assertFalse(requested.granted); assertTrue(requested.volumes.isEmpty())
        ShadowEnvironment.setIsExternalStorageLegacy(true)
        assertFalse(controller.refresh().granted)
        val app = shadowOf(context as android.app.Application)
        app.grantPermissions(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        ShadowEnvironment.setIsExternalStorageLegacy(false)
        assertFalse("the permission alone shows only the app's own files", controller.refresh().granted)
        ShadowEnvironment.setIsExternalStorageLegacy(true)
        val granted = controller.refresh()
        assertEquals("/storage/emulated/10", granted.volumes.single().path); assertTrue(granted.volumes.single().writable)
        app.denyPermissions(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        assertTrue(controller.refresh().volumes.isEmpty())
        assertThrows(IllegalStateException::class.java) { controller.requireCurrent(granted) }
    }

    @Test @Config(sdk = [29]) fun androidTenOnlyReadsMemoryCards() {
        if (!BuildConfig.DEVICE_STORAGE) return
        ShadowEnvironment.setIsExternalStorageLegacy(true)
        shadowOf(context as android.app.Application).grantPermissions(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        val owner = UserHandle.getUserHandleForUid(1_000_000)
        val manager = shadowOf(context.getSystemService(StorageManager::class.java))
        manager.addStorageVolume(StorageVolumeBuilder("primary", File("/mnt/other"), "Shared", owner, Environment.MEDIA_MOUNTED).setIsPrimary(true).build())
        manager.addStorageVolume(StorageVolumeBuilder("card", File("/mnt/card"), "SD", owner, Environment.MEDIA_MOUNTED).setIsPrimary(false).setFsUuid("A123-4567").build())
        manager.addStorageVolume(StorageVolumeBuilder("ejected", File("/mnt/gone"), "Gone", owner, Environment.MEDIA_UNMOUNTED).setIsPrimary(false).setFsUuid("B123-4567").build())
        val volumes = controller.setEnabled(true).volumes
        assertEquals(mapOf("/storage/emulated/10" to true, "/storage/A123-4567" to false), volumes.associate { it.path to it.writable })
    }

    @Test @Config(sdk = [29]) fun androidTenOpensTheAppPageWhichHoldsItsPermission() {
        if (!BuildConfig.DEVICE_STORAGE) return
        val opened = mutableListOf<Intent>()
        controller.openPermissionSettings { opened.add(it) }
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, opened.single().action)
        assertEquals("package:${context.packageName}", opened.single().dataString)
    }

    @Test @Config(sdk = [30, 35]) fun laterVersionsNeverAskForTheOldPermission() {
        assertEquals(0, controller.permissionDialog.size)
        ShadowEnvironment.setIsExternalStorageLegacy(true)
        shadowOf(context as android.app.Application).grantPermissions(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        assertFalse(controller.refresh().granted)
    }
}

@Implements(StorageManager::class)
class NotifyingStorageManagerShadow : ShadowStorageManager() {
    private val callbacks = mutableMapOf<StorageManager.StorageVolumeCallback, Executor>()

    @Implementation(minSdk = 30)
    fun registerStorageVolumeCallback(executor: Executor, callback: StorageManager.StorageVolumeCallback) {
        callbacks[callback] = executor
    }

    @Implementation(minSdk = 30)
    fun unregisterStorageVolumeCallback(callback: StorageManager.StorageVolumeCallback) {
        callbacks.remove(callback)
    }

    fun notifyChange(volume: StorageVolume) {
        callbacks.forEach { (callback, executor) -> executor.execute { callback.onStateChanged(volume) } }
    }
}

@Implements(Environment::class)
class StorageEnvironmentShadow : ShadowEnvironment() {
    companion object {
        @JvmField var granted = false
        @JvmStatic @Implementation(minSdk = 30) fun isExternalStorageManager() = granted
    }
}
