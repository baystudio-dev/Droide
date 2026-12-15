package com.baystudio.droide.core

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import java.io.File
import java.io.FileNotFoundException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.BasicFileAttributes
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** One file exactly as the person reviewed it. A later change to that file is refused, not uploaded. */
internal class BrowserUploadFile(
    val path: String,
    val file: File,
    val name: String,
    val bytes: Long,
    private val key: Any?,
    private val modifiedMs: Long,
) {
    fun isUnchanged(): Boolean = try {
        val now = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        now.isRegularFile && now.size() == bytes && now.lastModifiedTime().toMillis() == modifiedMs &&
            (key == null || now.fileKey() == key)
    } catch (_: Exception) { false }
}

/** The files of one approved upload call. Passed to the browser controller as invocation-local context. */
internal class BrowserUploadRequest(val files: List<BrowserUploadFile>) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<BrowserUploadRequest> {
        const val MAX_FILES = 10
    }

    init { require(files.size in 1..MAX_FILES) { "Choose between 1 and $MAX_FILES files" } }
}

internal object BrowserUploadFiles {
    const val MAX_FILE_BYTES = 4L * 1024 * 1024 * 1024
    private const val CHAT_MEDIA = ".droide/chat-media/blobs/"

    fun paths(args: JsonObject): List<String> {
        val value = args["files"] ?: throw IllegalArgumentException("upload requires files: workspace-relative paths")
        val array = value as? JsonArray ?: throw IllegalArgumentException("files must be an array of workspace-relative paths")
        require(array.size in 1..BrowserUploadRequest.MAX_FILES) { "Choose between 1 and ${BrowserUploadRequest.MAX_FILES} files" }
        val paths = array.map { item ->
            (item as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() }
                ?: throw IllegalArgumentException("files must contain workspace-relative paths")
        }
        require(paths.distinct().size == paths.size) { "files contains the same path twice" }
        return paths
    }

    /** Visible project files, or a chat attachment owned by this conversation. Never secrets, internal state or links. */
    fun resolve(workDir: File, path: String, owner: String?): BrowserUploadFile {
        require(path.length <= 500 && path.none { it.code < 32 || it.code == 127 } && '\\' !in path) { "Invalid upload path" }
        if (path.startsWith(CHAT_MEDIA)) {
            val store = ChatMediaStore(workDir)
            val ref = requireNotNull(store.findByPath(path)) { "Attachment is expired or unavailable; ask the user to send it again." }
            require(owner != null && store.ownerRefs(owner).any { it.id == ref.id }) { "This attachment does not belong to the active conversation" }
            val file = requireNotNull(store.resolvePath(path)) { "Attachment is expired or unavailable; ask the user to send it again." }
            return identity(path, file, ref.name)
        }
        require(AgentWorkspacePathPolicy.visible(path)) {
            "Use a visible workspace-relative path; internal state, secrets and dependency directories cannot be uploaded"
        }
        val file = File(workDir, path)
        AgentWorkspaceArtifacts.requireRegular(workDir, file)
        val canonical = PathSecurity.resolveWithin(workDir, path).relativeTo(workDir.canonicalFile).invariantSeparatorsPath
        require(AgentWorkspacePathPolicy.visible(canonical)) { "Path resolves outside the visible workspace" }
        return identity(path, file, file.name)
    }

    private fun identity(path: String, file: File, name: String): BrowserUploadFile {
        val attributes = try {
            Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        } catch (_: Exception) { throw IllegalArgumentException("Upload file is unavailable: $path") }
        require(attributes.isRegularFile) { "Upload source must be an ordinary file: $path" }
        require(attributes.size() in 1..MAX_FILE_BYTES) { "Upload files must be nonempty and at most 4 GiB: $path" }
        return BrowserUploadFile(path, file.absoluteFile, displayName(name), attributes.size(), attributes.fileKey(),
            attributes.lastModifiedTime().toMillis())
    }

    fun displayName(name: String): String = name.filterNot { it.code < 32 || it.code == 127 || it == '/' || it == '\\' }
        .trim().take(200).ifBlank { "upload" }

    fun size(bytes: Long): String {
        val units = listOf("B", "KB", "MB", "GB")
        var value = bytes.toDouble()
        var unit = 0
        while (value >= 1024 && unit < units.lastIndex) { value /= 1024; unit++ }
        return if (unit == 0) "$bytes B" else String.format(Locale.ROOT, "%.1f %s", value, units[unit])
    }

    fun describe(files: List<BrowserUploadFile>): String = files.joinToString("\n") { file ->
        "${file.name} · ${size(file.bytes)}" + if (file.path != file.name) " · ${file.path}" else ""
    }
}

/** Opaque tokens for files the person approved for one upload. Only this process can open them. */
internal object BrowserUploadGrants {
    private const val MAX_GRANTS = 64
    private val TOKEN = Regex("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}")
    private val grants = object : LinkedHashMap<String, BrowserUploadFile>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, BrowserUploadFile>?) = size > MAX_GRANTS
    }

    fun authority(context: Context): String = "${context.packageName}.browser-upload"

    fun register(context: Context, file: BrowserUploadFile): Uri {
        val token = UUID.randomUUID().toString()
        synchronized(grants) { grants[token] = file }
        return Uri.Builder().scheme("content").authority(authority(context))
            .appendPath("v1").appendPath(token).appendPath(file.name).build()
    }

    fun lookup(context: Context, uri: Uri): BrowserUploadFile {
        val parts = uri.pathSegments
        if (uri.scheme != "content" || uri.authority != authority(context) || uri.query != null || uri.fragment != null ||
            parts.size != 3 || parts[0] != "v1" || !TOKEN.matches(parts[1])) throw FileNotFoundException("Upload is unavailable")
        val file = synchronized(grants) { grants[parts[1]] } ?: throw FileNotFoundException("Upload is unavailable")
        if (parts[2] != file.name || !file.isUnchanged()) throw FileNotFoundException("The file changed after approval; ask again")
        return file
    }

    fun mediaType(name: String): String = name.substringAfterLast('.', "").lowercase(Locale.ROOT).takeIf { it.isNotEmpty() }
        ?.let { MimeTypeMap.getSingleton().getMimeTypeFromExtension(it) } ?: "application/octet-stream"
}

/** Read-only, non-exported: the browser in this app reads approved files without a path or a shared grant. */
class BrowserUploadContentProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    private fun file(uri: Uri) = BrowserUploadGrants.lookup(requireNotNull(context).applicationContext, uri)

    override fun getType(uri: Uri): String = BrowserUploadGrants.mediaType(file(uri).name)

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        val file = file(uri)
        val columns = projection?.filter { it == OpenableColumns.DISPLAY_NAME || it == OpenableColumns.SIZE }
            ?.toTypedArray() ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(columns, 1).apply {
            addRow(columns.map<String, Any> { if (it == OpenableColumns.DISPLAY_NAME) file.name else file.bytes }.toTypedArray())
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("Uploads are read-only")
        val file = file(uri)
        val descriptor = ParcelFileDescriptor.open(file.file, ParcelFileDescriptor.MODE_READ_ONLY)
        // The path was checked before opening; check again so a swapped file is never streamed.
        if (!file.isUnchanged()) {
            descriptor.close()
            throw FileNotFoundException("The file changed after approval; ask again")
        }
        return descriptor
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri = throw UnsupportedOperationException("Uploads are read-only")
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException("Uploads are read-only")
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException("Uploads are read-only")
}
