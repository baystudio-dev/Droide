package com.baystudio.droide.core.storage

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.DocumentsContract
import android.util.Log
import com.baystudio.droide.core.ProjectWorkspacePolicy
import com.baystudio.droide.core.StorageRenumbering
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID
import kotlinx.serialization.json.*

internal class SharedWorkspaceStore(context: Context) {
    private val context = context.applicationContext
    private val prefs = this.context.getSharedPreferences("shared-workspaces", Context.MODE_PRIVATE)
    private val provider = ComponentName(this.context, DroideDocumentsProvider::class.java)
    private val authority = "${this.context.packageName}.documents"
    val rootsUri = DocumentsContract.buildRootsUri(authority)
    data class Entry(val id: String, val label: String, val root: File, val identity: String)

    fun rootUri(entry: Entry) = DocumentsContract.buildRootUri(authority, entry.id)

    fun entries(): List<Entry> = synchronized(lock) {
        val text = prefs.getString("entries", "[]").orEmpty()
        if (text.length > 65536) return@synchronized emptyList()
        runCatching { Json.parseToJsonElement(text).jsonArray.take(32).mapNotNull { value ->
            runCatching {
            val item = value.jsonObject
            val root = ProjectWorkspacePolicy.requireDirectChild(ProjectWorkspacePolicy.projectsRoot(context.filesDir), File(item.getValue("root").jsonPrimitive.content))
            val saved = item.getValue("identity").jsonPrimitive.content
            val attrs = Files.readAttributes(root.toPath(), BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            val key = attrs.fileKey().toString()
            // Projects stay in app storage, whose device number may change. A replaced folder has another inode.
            require(attrs.isDirectory && StorageRenumbering(saved, key).convert(saved) == key)
            val id = item.getValue("id").jsonPrimitive.content
            UUID.fromString(id)
            Entry(id, item.getValue("label").jsonPrimitive.content.take(120), root, key)
            }.getOrNull()
        } }.getOrDefault(emptyList())
    }

    fun setShared(root: File, label: String, enabled: Boolean): Entry? = synchronized(lock) {
        val canonical = ProjectWorkspacePolicy.requireDirectChild(ProjectWorkspacePolicy.projectsRoot(context.filesDir), root)
        val all = entries().toMutableList()
        val old = all.firstOrNull { it.root == canonical }
        if (old == null && !enabled) return@synchronized null
        all.removeAll { it.root == canonical }
        val published = if (enabled) {
            require(all.size < 32) { "At most 32 projects can be shared" }
            val attrs = Files.readAttributes(canonical.toPath(), BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            require(attrs.isDirectory)
            Entry(old?.id ?: UUID.randomUUID().toString(), label.take(120), canonical, requireNotNull(attrs.fileKey()).toString())
        } else null
        if (published != null) all += published
        val encoded = buildJsonArray { all.forEach { entry -> add(buildJsonObject {
            put("id", entry.id); put("label", entry.label); put("root", entry.root.path); put("identity", entry.identity)
        }) } }.toString()
        check(prefs.edit().putString("entries", encoded).commit()) { "Could not save project sharing" }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (published != null) makeVisibleToSystemPicker(listOf(published), announce = old == null && all.size == 1)
            else if (old != null) context.revokeUriPermission(rootUri(old), Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.contentResolver.notifyChange(rootsUri, null, 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && old != null && all.isEmpty()) {
            // Keep the provider binder alive to return an empty root list and serve the next opt-in.
            context.packageManager.setComponentEnabledSetting(provider, PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, PackageManager.DONT_KILL_APP)
        }
        published
    }

    fun restorePickerVisibility() = synchronized(lock) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || !prefs.contains("entries")) return@synchronized
        val active = entries()
        if (active.isEmpty()) return@synchronized
        makeVisibleToSystemPicker(active, announce = true)
        context.contentResolver.notifyChange(rootsUri, null, 0)
    }

    private fun makeVisibleToSystemPicker(active: List<Entry>, announce: Boolean) {
        // Android 11 package visibility can otherwise hide this provider from an already-open picker.
        val picker = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
        val pm = context.packageManager
        val flags = PackageManager.MATCH_DEFAULT_ONLY or PackageManager.MATCH_SYSTEM_ONLY
        for (handler in pm.queryIntentActivities(picker, flags)) {
            val target = handler.activityInfo.packageName
            if (pm.checkPermission(Manifest.permission.MANAGE_DOCUMENTS, target) != PackageManager.PERMISSION_GRANTED) continue
            for (entry in active) {
                try {
                    // Only the metadata URI, with no prefix, child-document, write or persistable grant.
                    context.grantUriPermission(target, rootUri(entry), Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (failure: SecurityException) {
                    Log.w("SharedWorkspaceStore", "System picker could not receive the project root URI", failure)
                }
            }
        }
        if (announce) {
            // A cold Files process has no roots observer until it discovers this provider.
            // A component change after the grant refreshes its provider list. Both states
            // keep the manifest-enabled binder available, including after a reboot or update.
            val state = when (pm.getComponentEnabledSetting(provider)) {
                PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
                else -> return
            }
            pm.setComponentEnabledSetting(provider, state, PackageManager.DONT_KILL_APP)
        }
    }

    companion object { private val lock = Any() }
}
