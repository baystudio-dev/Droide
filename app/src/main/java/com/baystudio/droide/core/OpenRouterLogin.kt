package com.baystudio.droide.core

import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** One encrypted, expiring PKCE attempt shared by both entry points. No account password enters Droide. */
internal class OpenRouterLogin(
    private val lock: Mutex,
    private val read: () -> String,
    private val write: (String) -> Boolean,
    private val exchange: suspend (String, String) -> String,
    private val commit: suspend (String, () -> Boolean) -> ProviderConnectionBackend.Connected,
) {
    enum class Mode { RESUME, BROWSER, CODE }
    class Expired : IOException("OpenRouter sign-in expired.")
    class Denied : IOException("OpenRouter sign-in declined.")
    class InvalidCode : IOException("Invalid OpenRouter authorization code.")

    class Prompt(val id: String, val manual: Boolean, val url: String?) {
        internal val input = CompletableDeferred<String>()
        fun submit(value: String) = manual && input.complete(value.trim())
    }

    internal class Attempt(
        val state: String,
        private val verifier: String,
        val port: Int,
        private val created: Long,
    ) {
        val manual get() = port == 0
        val path get() = "/oauth/openrouter/$state"
        private val callback get() = "http://localhost:$port$path"

        fun remaining(now: Long): Long {
            val elapsed = now - created
            if (elapsed !in 0 until TIMEOUT_MS) throw Expired()
            return TIMEOUT_MS - elapsed
        }

        fun url(): String = "https://openrouter.ai/auth".toHttpUrl().newBuilder().apply {
            if (!manual) {
                addQueryParameter("callback_url", callback)
                addQueryParameter("state", state)
            }
            val challenge = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
            addQueryParameter("code_challenge", encode(challenge))
            addQueryParameter("code_challenge_method", "S256")
            addQueryParameter("key_label", "Droide Free")
        }.build().toString()

        // A denied request may omit the state query parameter. Its random path must still match.
        fun callbackCode(target: String): String? {
            if (manual || target.length > 8192 || target.substringBefore('?') != path || '#' in target) return null
            val url = ("http://localhost:$port" + target).toHttpUrlOrNull() ?: return null
            val states = url.queryParameterValues("state")
            val errors = url.queryParameterValues("error")
            val codes = url.queryParameterValues("code")
            if (errors.isNotEmpty()) {
                if (errors.size == 1 && codes.isEmpty() && (states.isEmpty() || states == listOf(state))) throw Denied()
                return null
            }
            if (states != listOf(state)) return null
            return codes.singleOrNull()?.takeIf(::validCode)
        }

        fun serialize() = buildJsonObject {
            put("state", state)
            put("verifier", verifier)
            put("port", port)
            put("created", created)
        }.toString()

        suspend fun redeem(code: String, exchange: suspend (String, String) -> String): String {
            if (!validCode(code)) throw InvalidCode()
            return exchange(code, verifier)
        }

        companion object {
            private const val TIMEOUT_MS = 600_000L
            private val random = SecureRandom()
            private val ticket = Regex("[A-Za-z0-9_-]{43}")
            private fun encode(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
            private fun nonce() = encode(ByteArray(32).also(random::nextBytes))
            private fun validCode(code: String) = code.length in 1..4096 && code.all { it.code in 33..126 } &&
                !code.startsWith("sk-") && !code.contains("://")

            fun create(port: Int) = Attempt(nonce(), nonce(), port, System.currentTimeMillis())

            fun restore(raw: String): Attempt? {
                if (raw.isEmpty()) return null
                return runCatching {
                    val record = Json.parseToJsonElement(raw).jsonObject
                    val state = record.getValue("state").jsonPrimitive.content
                    val verifier = record.getValue("verifier").jsonPrimitive.content
                    val port = record.getValue("port").jsonPrimitive.int
                    require(ticket.matches(state) && ticket.matches(verifier) && port in 0..65535)
                    Attempt(state, verifier, port, record.getValue("created").jsonPrimitive.long)
                }.getOrNull()
            }
        }
    }

    // Called with the provider lock held. Compare IDs before removal so a stale screen cannot cancel a newer login.
    private fun clearCurrent(id: String) {
        if (Attempt.restore(read())?.state == id) check(write(""))
    }

    suspend fun cancel(id: String) = withContext(Dispatchers.IO) { lock.withLock { clearCurrent(id) } }

    suspend fun signIn(
        mode: Mode,
        onReceived: suspend () -> Unit = {},
        show: suspend (Prompt) -> Unit,
    ): ProviderConnectionBackend.Connected? = withContext(Dispatchers.IO) {
        val prior = if (mode == Mode.RESUME) lock.withLock {
            val saved = Attempt.restore(read()) ?: return@withContext null
            try {
                saved.remaining(System.currentTimeMillis())
            } catch (expired: Expired) {
                clearCurrent(saved.state)
                throw expired
            }
            saved
        } else null
        val manual = prior?.manual ?: (mode == Mode.CODE)
        val server = if (manual) null else OpenRouterLoopback(prior?.port ?: 0)
        val attempt = prior ?: Attempt.create(server?.port ?: 0)
        val code = server.use {
            try {
                val timeout = attempt.remaining(System.currentTimeMillis())
                lock.withLock {
                    if (prior == null) check(write(attempt.serialize()))
                    else if (Attempt.restore(read())?.state != attempt.state) throw Expired()
                }
                val prompt = Prompt(attempt.state, manual, if (prior == null) attempt.url() else null)
                withTimeoutOrNull(timeout) {
                    show(prompt)
                    server?.receive(attempt) ?: prompt.input.await()
                } ?: throw Expired()
            } catch (error: Exception) {
                // Activity recreation closes the listener. Rebinding the saved port resumes the same challenge.
                currentCoroutineContext().ensureActive()
                lock.withLock { clearCurrent(attempt.state) }
                throw error
            }
        }
        onReceived()
        lock.withLock {
            currentCoroutineContext().ensureActive()
            if (Attempt.restore(read())?.state != attempt.state) throw Expired()
            check(write("")) // Consume once, before the first network operation.
            attempt.remaining(System.currentTimeMillis())
            val key = attempt.redeem(code, exchange)
            val caller = currentCoroutineContext()
            caller.ensureActive()
            commit(key) { caller.ensureActive(); true }
        }
    }

    companion object {
        // Mixed case keeps the slot outside the normalized provider ID namespace.
        const val SLOT = "OpenRouterFree.pending.v1"
    }
}
