package com.baystudio.droide.core

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Process
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.util.AtomicFile
import android.webkit.MimeTypeMap
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.Charset
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.Locale
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

/** A single document selected in another app. Provider names are labels, never local paths. */
internal class ExternalDocument private constructor(
    val uri: Uri, val editRequested: Boolean, private val offeredWrite: Boolean,
) {
    enum class Kind { TEXT, TEXT_PREVIEW, PDF, DOCX, IMAGE }

    data class Opened(val name: String, val kind: Kind, val original: File, val writable: Boolean,
        val encoding: TextEncoding?, val mimeType: String, val preview: String? = null)

    class TextEncoding(private val charset: Charset, private val prefix: ByteArray) {
        fun read(file: File): String = file.inputStream().buffered().use { input ->
            repeat(prefix.size) { input.read() }
            InputStreamReader(input, charset.newDecoder()).use { it.readText() }.also(EditorTextAdmission::requireNoNul)
        }

        fun store(file: File, text: String) {
            EditorTextAdmission.requireNoNul(text)
            val length = if (charset == Charsets.UTF_8) EditorLargeFilePolicy.utf8Bytes(text) else text.length * 2L
            require(length + prefix.size <= EditorLargeFilePolicy.MAX_EDITABLE_BYTES) { "Text exceeds the editor size limit" }
            val bytes = charset.newEncoder().encode(java.nio.CharBuffer.wrap(text))
            val output = AtomicFile(file)
            val stream = output.startWrite()
            try {
                stream.write(prefix)
                while (bytes.hasRemaining()) stream.channel.write(bytes)
                output.finishWrite(stream)
            } catch (failure: Throwable) {
                output.failWrite(stream)
                throw failure
            }
        }

        companion object {
            fun detect(file: File): TextEncoding {
                val prefix = file.inputStream().use { intArrayOf(it.read(), it.read(), it.read()) }
                return detect(prefix)
            }

            private fun detect(prefix: IntArray): TextEncoding {
                return when {
                    prefix[0] == 0xff && prefix[1] == 0xfe -> TextEncoding(Charsets.UTF_16LE, byteArrayOf(-1, -2))
                    prefix[0] == 0xfe && prefix[1] == 0xff -> TextEncoding(Charsets.UTF_16BE, byteArrayOf(-2, -1))
                    prefix.contentEquals(intArrayOf(0xef, 0xbb, 0xbf)) -> TextEncoding(Charsets.UTF_8, byteArrayOf(-17, -69, -65))
                    else -> TextEncoding(Charsets.UTF_8, byteArrayOf())
                }
            }
            /** Read at most 256 KiB, including when a log is one unbroken line or comes from a remote pipe. */
            fun preview(input: InputStream, expectedSize: Long?, checkActive: () -> Unit): String {
                val bytes = ByteArray(256 * 1024)
                var used = 0
                while (used < bytes.size) {
                    checkActive()
                    val n = input.read(bytes, used, minOf(16 * 1024, bytes.size - used))
                    if (n < 0) break
                    check(n > 0) { "The file manager returned an empty read" }
                    used += n
                }
                check(used == bytes.size || expectedSize == null || used.toLong() >= expectedSize) {
                    "The file changed or its download was interrupted. Reopen the document."
                }
                val encoding = detect(IntArray(3) { i -> if (i < used) bytes[i].toInt() and 255 else -1 })
                val chars = java.nio.CharBuffer.allocate(used)
                val data = java.nio.ByteBuffer.wrap(bytes, encoding.prefix.size, used - encoding.prefix.size)
                val result = encoding.charset.newDecoder().decode(data, chars, used < bytes.size)
                if (result.isError) result.throwException()
                chars.flip()
                val sample = chars.toString()
                EditorTextAdmission.requireNoNul(sample)
                // lineSequence handles LF, CRLF and CR; the editor supplies the line-number gutter.
                return buildString {
                    for ((index, line) in sample.lineSequence().take(EditorLargeFilePolicy.PREVIEW_LINES).withIndex()) {
                        if (length >= 64 * 1024) break
                        if (index > 0) append('\n')
                        var count = minOf(line.length, 2_000, 64 * 1024 - length)
                        if (count > 0 && count < line.length && line[count - 1].isHighSurrogate()) count--
                        append(line, 0, count)
                        if (count < line.length && length < 64 * 1024) append('…')
                    }
                }
            }
        }
    }

    suspend fun open(context: Context, cache: File, mimeHint: String?, recover: Boolean): Opened {
        val resolver = context.contentResolver
        val original = File(cache, "original")
        // Recovery only points to a private immutable baseline paired with this document's dirty draft.
        val useSnapshot = recover && original.isFile
        val raw = if (!useSnapshot && uri.scheme == ContentResolver.SCHEME_FILE) publicFile(context) else null
        if (!useSnapshot && raw == null) {
            val owner = context.packageManager.resolveContentProvider(requireNotNull(uri.authority), 0)
            if (owner != null && (!owner.exported || owner.readPermission != null || !owner.pathPermissions.isNullOrEmpty() ||
                    owner.applicationInfo?.uid == Process.myUid())) {
                check(context.checkUriPermission(uri, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION) ==
                    PackageManager.PERMISSION_GRANTED) { "The file manager did not grant access to this document" }
            }
        }
        val metadata = if (raw != null) raw.file.name to raw.file.length() else runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
                if (!it.moveToFirst()) return@use null
                val name = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val size = it.getColumnIndex(OpenableColumns.SIZE)
                (if (name >= 0) it.getString(name) else null) to (if (size >= 0 && !it.isNull(size)) it.getLong(size) else null)
            }
        }.getOrNull()
        val name = (metadata?.first ?: uri.lastPathSegment).orEmpty().replace('\\', '/').substringAfterLast('/')
            .filterNot { it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' }.take(160).ifBlank { "Document" }
        val type = (mimeHint?.takeUnless { it == "*/*" || it == "application/octet-stream" }
            ?: if (raw == null) runCatching { resolver.getType(uri) }.getOrNull() else null)?.lowercase(Locale.ROOT)
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val kind = when {
            useSnapshot -> Kind.TEXT // Only an editable text document can have an unsaved draft.
            type == "application/pdf" || ext == "pdf" -> Kind.PDF
            type == DOCX || ext == "docx" -> Kind.DOCX
            type in IMAGE_TYPES || ext in IMAGE_EXTENSIONS -> Kind.IMAGE
            else -> Kind.TEXT
        }
        val mimeType = type?.takeUnless { it == "*/*" || it == "application/octet-stream" } ?: when (ext) {
            "md", "markdown" -> "text/markdown"
            "yaml", "yml" -> "application/yaml"
            else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "text/plain"
        }
        val limit = if (kind == Kind.TEXT) EditorLargeFilePolicy.MAX_EDITABLE_BYTES else DocumentPreviewPolicy.MAX_FILE_BYTES
        if (!useSnapshot) {
            val size = metadata?.second?.takeIf { it >= 0 }
            val job = coroutineContext
            fun preview(input: InputStream) = Opened(name, Kind.TEXT_PREVIEW, original, false, null, mimeType,
                TextEncoding.preview(input, size) { job.ensureActive() })
            if (kind != Kind.TEXT) require(size == null || size <= limit) {
                "File exceeds the ${EditorLargeFilePolicy.formatBytes(limit)} opening limit"
            }
            val source = if (raw != null) AnchoredWorkspaceFiles(raw.root).use { it.openRead(raw.relative) }
                else resolver.openInputStream(uri) ?: error("The file manager did not provide a readable file")
            source.use { input ->
                if (kind == Kind.TEXT && size != null && size > limit) return preview(input)
                val temp = File.createTempFile("opening-", ".tmp", cache)
                try {
                    temp.outputStream().use { out ->
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE * 4)
                        var total = 0L
                        while (true) {
                            job.ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            check(count > 0) { "The file manager returned an empty read" }
                            total += count
                            if (total > limit && kind == Kind.TEXT) {
                                // The provider did not report a reliable size. Reuse the prefix already read.
                                out.flush()
                                return temp.inputStream().use { preview(it) }
                            }
                            require(total <= limit) { "File exceeds the ${EditorLargeFilePolicy.formatBytes(limit)} opening limit" }
                            out.write(buffer, 0, count)
                        }
                        check(size == null || size == 0L || total == size) {
                            "The file changed or its download was interrupted. Reopen the document."
                        }
                    }
                    job.ensureActive()
                    Files.move(temp.toPath(), original.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                } finally { temp.delete() }
            }
        }
        return Opened(name, kind, original, kind == Kind.TEXT && canWrite(context),
            if (kind == Kind.TEXT) TextEncoding.detect(original) else null, mimeType)
    }

    private class PublicFile(val root: File, val file: File) {
        val relative: String get() = root.toPath().relativize(file.toPath()).toString()
    }

    private fun publicFile(context: Context): PublicFile {
        require(uri.authority.isNullOrEmpty())
        val file = File(requireNotNull(uri.path)).canonicalFile
        val roots = buildList {
            add(Environment.getExternalStorageDirectory())
            if (Build.VERSION.SDK_INT >= 30) addAll(context.getSystemService(StorageManager::class.java).storageVolumes.mapNotNull { it.directory })
        }
        val root = roots.map { it.canonicalFile }.firstOrNull { root ->
            val path = file.toPath()
            val base = root.toPath()
            path.startsWith(base) && !path.startsWith(base.resolve("Android/data")) && !path.startsWith(base.resolve("Android/obb"))
        }
        require(root != null && Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            "Open this file through Android’s file picker to grant access"
        }
        return PublicFile(root, file)
    }

    fun canWrite(context: Context): Boolean {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT || !offeredWrite || context.checkUriPermission(uri, Process.myPid(),
                Process.myUid(), Intent.FLAG_GRANT_WRITE_URI_PERMISSION) != PackageManager.PERMISSION_GRANTED) return false
        if (!DocumentsContract.isDocumentUri(context, uri)) return true
        val flags = DocumentsContract.Document.COLUMN_FLAGS
        return try {
            context.contentResolver.query(uri, arrayOf(flags), null, null, null)?.use { cursor ->
                val index = cursor.getColumnIndex(flags)
                cursor.moveToFirst() && (index < 0 || cursor.isNull(index) ||
                    cursor.getLong(index) and DocumentsContract.Document.FLAG_SUPPORTS_WRITE.toLong() != 0L)
            } == true
        } catch (_: RuntimeException) { false }
    }

    /** Use a non-truncating descriptor. Providers that only support a write-only pipe can still use Save as. */
    fun save(context: Context, opened: Opened, draft: File) {
        check(opened.writable && canWrite(context)) { "The original is read-only. Use Save a copy." }
        check(context.contentResolver.openInputStream(uri)?.use { sameContents(opened.original, it) } == true) {
            "The original changed outside Droide. Use Save a copy."
        }
        val fd = context.contentResolver.openFileDescriptor(uri, "rw") ?: error("Cannot edit the original. Use Save a copy.")
        fd.use {
            // Both streams use the same open file description; permission and document identity
            // cannot change between checking the bytes and updating this handle.
            FileInputStream(fd.fileDescriptor).use { input ->
                FileOutputStream(fd.fileDescriptor).use { output ->
                    input.channel.position(0)
                    check(sameContents(opened.original, input)) { "The original changed outside Droide. Your edits are still here. Use Save a copy." }
                    output.channel.position(0)
                    fun replace(file: File) {
                        output.channel.position(0)
                        file.inputStream().use { it.copyTo(output) }
                        output.channel.truncate(file.length())
                        output.flush()
                        input.channel.position(0)
                        check(sameContents(file, input)) { "The file manager could not verify the saved file" }
                    }
                    try { replace(draft) } catch (failure: Exception) {
                        try { replace(opened.original) } catch (restore: Exception) {
                            failure.addSuppressed(restore)
                            throw java.io.IOException("The provider could not restore the original after a failed write", failure)
                        }
                        throw failure
                    }
                }
            }
        }
        val verified = context.contentResolver.openInputStream(uri)?.use { sameContents(draft, it) } == true
        check(verified) { "The file manager did not confirm the save. Your edits are still here." }
    }

    fun saveCopy(context: Context, destination: Uri, draft: File) {
        require(destination.scheme == ContentResolver.SCHEME_CONTENT) { "Choose a document in the Android file picker" }
        check(context.checkUriPermission(destination, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_WRITE_URI_PERMISSION) ==
            PackageManager.PERMISSION_GRANTED) { "The file picker did not grant write access to the selected copy" }
        val sameId = destination.authority == uri.authority && DocumentsContract.isDocumentUri(context, destination) &&
            DocumentsContract.isDocumentUri(context, uri) && DocumentsContract.getDocumentId(destination) == DocumentsContract.getDocumentId(uri)
        require(destination != uri && !sameId) { "Choose a different file for the copy" }
        val out = context.contentResolver.openOutputStream(destination, "wt") ?: error("Cannot write the selected copy")
        out.use { stream -> draft.inputStream().use { it.copyTo(stream) } }
        check(context.contentResolver.openInputStream(destination)?.use { sameContents(draft, it) } == true) {
            "The file manager did not confirm the saved copy"
        }
    }

    companion object {
        const val DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        private val IMAGE_TYPES = setOf("image/png", "image/jpeg", "image/webp", "image/gif", "image/bmp")
        private val IMAGE_EXTENSIONS = setOf("png", "jpg", "jpeg", "webp", "gif", "bmp")

        fun from(intent: Intent): ExternalDocument? {
            if (intent.action != Intent.ACTION_VIEW && intent.action != Intent.ACTION_EDIT) return null
            val uri = intent.data ?: return null
            when (uri.scheme) {
                ContentResolver.SCHEME_CONTENT -> if (uri.authority.isNullOrBlank()) return null
                ContentResolver.SCHEME_FILE -> if (!uri.authority.isNullOrEmpty() || uri.path?.startsWith('/') != true) return null
                else -> return null
            }
            return ExternalDocument(uri, intent.action == Intent.ACTION_EDIT, intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0)
        }

        internal fun sameContents(expected: File, input: InputStream): Boolean {
            expected.inputStream().buffered().use { baseline ->
                val buffer = ByteArray(32 * 1024)
                val other = ByteArray(buffer.size)
                while (true) {
                    val count = baseline.read(buffer)
                    if (count < 0) return input.read() == -1
                    var offset = 0
                    while (offset < count) {
                        val read = input.read(other, offset, count - offset)
                        if (read <= 0) return false
                        offset += read
                    }
                    for (i in 0 until count) if (buffer[i] != other[i]) return false
                }
            }
        }
    }
}
