package com.baystudio.droide.core

import java.io.FileNotFoundException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.ProtocolException
import java.net.UnknownHostException
import java.net.UnknownServiceException
import java.nio.file.FileSystemException
import java.security.cert.CertificateException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlinx.coroutines.delay
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer

/** Thrown when an event stream closes normally without the event that ends an answer. */
internal class ProviderStreamEndedException(message: String) : IllegalStateException(message)

/** A lost network connection, and how often the same model request may be sent again for it. A provider's
 * own refusal, quota or error is never one of these. */
internal enum class ProviderConnectionLoss(val retries: Int) {
    /** The provider was never reached. A phone often regains its signal within minutes. */
    NOT_SENT(10),
    INTERRUPTED(5),
    /** Silence or an early end can also be how one server always behaves. */
    ENDED_EARLY(2);

    companion object {
        /** Address lookup happens before the request, so its failure arrives without a provider wrapper. */
        fun of(failure: Throwable): ProviderConnectionLoss? = when (failure) {
            is LlmProviderStreamException -> failure.connectionLoss
            is UnknownHostException -> NOT_SENT
            else -> null
        }

        fun classify(failure: IOException): ProviderConnectionLoss? = when {
            failure is UnknownServiceException || failure is FileNotFoundException || failure is FileSystemException ||
                failure is SSLPeerUnverifiedException ||
                generateSequence<Throwable>(failure) { it.cause }.take(8).any { it is CertificateException } -> null
            failure is UnknownHostException || failure is ConnectException || failure is NoRouteToHostException -> NOT_SENT
            failure is InterruptedIOException ->
                if (failure.message.orEmpty().contains("connect", ignoreCase = true)) INTERRUPTED else ENDED_EARLY
            failure is ProtocolException ->
                if (failure.message.orEmpty().startsWith("unexpected end of stream")) INTERRUPTED else null
            else -> INTERRUPTED
        }
    }
}

/** Waits between attempts of one model request. Each kind of loss has its own allowance. */
internal class ProviderReconnects {
    private val made = IntArray(ProviderConnectionLoss.entries.size)
    var attempt = 0
        private set

    fun nextDelayMs(failure: Throwable): Long? {
        val loss = ProviderConnectionLoss.of(failure) ?: return null
        val count = made[loss.ordinal]
        if (count >= loss.retries) return null
        made[loss.ordinal]++
        attempt++
        return (FIRST_DELAY_MS shl minOf(count, 5)).coerceAtMost(MAX_DELAY_MS)
    }

    companion object {
        private const val FIRST_DELAY_MS = 1_000L
        const val MAX_DELAY_MS = 30_000L

        /** For requests whose partial output nobody has seen. */
        suspend fun <T> retrying(wait: suspend (Long) -> Unit = { delay(it) }, request: suspend () -> T): T {
            val reconnects = ProviderReconnects()
            while (true) {
                try {
                    return request()
                } catch (failure: Exception) {
                    wait(reconnects.nextDelayMs(failure) ?: throw failure)
                }
            }
        }
    }
}

/** Tells a connection that failed under the reader apart from any other failure while an answer is processed. */
internal class ProviderConnectionWatch {
    private var failed: IOException? = null
    private var ended = false

    fun watch(response: Response): Response {
        val body = response.body ?: return response
        val source = object : ForwardingSource(body.source()) {
            override fun read(sink: Buffer, byteCount: Long): Long = try {
                super.read(sink, byteCount).also { if (it == -1L) ended = true }
            } catch (failure: IOException) {
                failed = failure
                throw failure
            }
        }
        return response.newBuilder().body(source.buffer().asResponseBody(body.contentType(), body.contentLength())).build()
    }

    fun loss(failure: Exception, responded: Boolean, loopback: Boolean): ProviderConnectionLoss? {
        val loss = when {
            failure is ProviderStreamEndedException -> ProviderConnectionLoss.ENDED_EARLY.takeIf { ended }
            failure is IOException && (!responded || failure === failed) -> ProviderConnectionLoss.classify(failure)
            else -> null
        }
        // A server on this device that refuses the connection is not running. Waiting would only hide that.
        return loss.takeUnless { loopback && it == ProviderConnectionLoss.NOT_SENT }
    }
}
