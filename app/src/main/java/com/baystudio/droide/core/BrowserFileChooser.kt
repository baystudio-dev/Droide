package com.baystudio.droide.core

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.webkit.ValueCallback
import android.webkit.WebChromeClient.FileChooserParams
import android.webkit.WebView
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Routes a page's file picker. An approved Agent upload answers it with reviewed files, a picker opened by
 * other Agent input is cancelled, and a picker opened by the person goes to Android's system picker.
 * Every WebView callback is answered exactly once; WebView opens no further picker until then.
 */
internal class BrowserFileChooser {
    class Request internal constructor(
        internal val view: WebView,
        val multiple: Boolean,
        val acceptTypes: List<String>,
        private val callback: ValueCallback<Array<Uri>>,
    ) {
        private val answered = AtomicBoolean(false)
        val isAnswered: Boolean get() = answered.get()

        internal fun answer(uris: Array<Uri>?): Boolean {
            if (!answered.compareAndSet(false, true)) return false
            callback.onReceiveValue(uris)
            return true
        }
    }

    data class Outcome(val code: String?, val multiple: Boolean, val acceptTypes: List<String>, val delivered: Int)

    internal class Armed(val view: WebView, val files: List<Uri>) {
        val outcome = CompletableDeferred<Outcome>()
    }

    internal class AgentWindow(val view: WebView) {
        @Volatile var cancelledChooser = false
    }

    private val lock = Any()
    private var armed: Armed? = null
    private var window: AgentWindow? = null
    private val userRequests = MutableStateFlow<Request?>(null)
    val pending: StateFlow<Request?> = userRequests.asStateFlow()

    fun arm(view: WebView, files: List<Uri>): Armed {
        require(files.size in 1..BrowserUploadRequest.MAX_FILES) { "Choose between 1 and ${BrowserUploadRequest.MAX_FILES} files" }
        return Armed(view, files).also { next ->
            synchronized(lock) { armed?.outcome?.cancel(); armed = next }
        }
    }

    fun disarm(value: Armed) = synchronized(lock) {
        if (armed === value) armed = null
        value.outcome.cancel()
    }

    fun openWindow(view: WebView): AgentWindow = AgentWindow(view).also { synchronized(lock) { window = it } }

    fun closeWindow(value: AgentWindow) = synchronized(lock) { if (window === value) window = null }

    /** Main thread, from WebChromeClient.onShowFileChooser. Returns true: the callback is always answered. */
    fun show(view: WebView, callback: ValueCallback<Array<Uri>>, mode: Int, acceptTypes: Array<String>?,
             userAllowed: Boolean): Boolean {
        val request = Request(view, mode == FileChooserParams.MODE_OPEN_MULTIPLE, normalizeAcceptTypes(acceptTypes), callback)
        val agent = synchronized(lock) {
            armed?.takeIf { it.view === view && !it.outcome.isCompleted }?.also { armed = null } ?: run {
                val agentInput = window?.takeIf { it.view === view }
                if (agentInput != null) agentInput.cancelledChooser = true
                else if (userAllowed && mode in USER_MODES) {
                    userRequests.value?.answer(null)
                    userRequests.value = request
                    return true
                }
                null
            }
        }
        if (agent == null) {
            request.answer(null)
            return true
        }
        val outcome = when {
            mode !in USER_MODES -> Outcome("unsupported_file_picker", request.multiple, request.acceptTypes, 0)
            !request.multiple && agent.files.size > 1 -> Outcome("input_accepts_one_file", false, request.acceptTypes, 0)
            else -> null
        }
        if (outcome != null) {
            request.answer(null)
            agent.outcome.complete(outcome)
        } else {
            request.answer(agent.files.toTypedArray())
            agent.outcome.complete(Outcome(null, request.multiple, request.acceptTypes, agent.files.size))
        }
        return true
    }

    /** The person's selection, or null for cancel. A single-file input receives at most one file. */
    fun complete(request: Request, uris: List<Uri>?): Boolean {
        synchronized(lock) { userRequests.compareAndSet(request, null) }
        val chosen = uris.orEmpty().distinct().let { if (request.multiple) it else it.take(1) }
        return request.answer(chosen.takeIf { it.isNotEmpty() }?.toTypedArray())
    }

    /** A replaced or hidden renderer cannot leave its picker waiting for a stale pane. */
    fun cancel(view: WebView? = null) {
        val stale = synchronized(lock) {
            userRequests.value?.takeIf { view == null || it.view === view }?.also { userRequests.value = null }
        }
        stale?.answer(null)
    }

    companion object {
        private val USER_MODES = setOf(FileChooserParams.MODE_OPEN, FileChooserParams.MODE_OPEN_MULTIPLE)
        private val MIME = Regex("[a-z0-9][a-z0-9!#$&^_.+-]{0,126}/(\\*|[a-z0-9][a-z0-9!#$&^_.+-]{0,126})")
        private val EXTENSION = Regex("\\.[a-z0-9][a-z0-9+_-]{0,15}")

        fun normalizeAcceptTypes(values: Array<String>?): List<String> = values.orEmpty().asSequence()
            .flatMap { it.split(',').asSequence() }
            .map { it.trim().lowercase(Locale.ROOT) }
            .filter { it.isNotEmpty() && (MIME.matches(it) || EXTENSION.matches(it)) }
            .distinct().take(32).toList()

        /** MIME filters for the system picker. Any unknown entry keeps every file selectable instead of hiding valid ones. */
        fun pickerMimeTypes(acceptTypes: List<String>, extensionMime: (String) -> String?): List<String> {
            if (acceptTypes.isEmpty()) return emptyList()
            val types = acceptTypes.map { accept ->
                if (accept.startsWith('.')) extensionMime(accept.drop(1))?.lowercase(Locale.ROOT) ?: return emptyList()
                else accept
            }
            if (types.any { it == "*/*" }) return emptyList()
            return types.distinct()
        }

        fun pickerIntent(request: Request, extensionMime: (String) -> String?): Intent {
            val types = pickerMimeTypes(request.acceptTypes, extensionMime)
            return Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).apply {
                type = types.singleOrNull() ?: "*/*"
                if (types.size > 1) putExtra(Intent.EXTRA_MIME_TYPES, types.toTypedArray())
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, request.multiple)
            }
        }

        fun selectedUris(resultCode: Int, data: Intent?): List<Uri>? {
            if (resultCode != Activity.RESULT_OK || data == null) return null
            val clip = data.clipData
            val uris = if (clip != null && clip.itemCount > 0) (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri }
                else listOfNotNull(data.data)
            // A picker app must hand over shared content, never a file:// path into Droide's private storage.
            return uris.filter { it.scheme == "content" && !it.authority.isNullOrBlank() }.takeIf { it.isNotEmpty() }
        }
    }
}
