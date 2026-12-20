package com.baystudio.droide.core

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

internal class OpenRouterApi(private val call: (Request) -> Call = ::newCall) {
    data class Quota(val remaining: Long, val limit: Long)
    class Failure(val status: Int) : IOException(when (status) {
        400 -> "OpenRouter rejected the login code. Start a new sign-in."
        401 -> "Your OpenRouter key is no longer valid. Sign in again."
        402 -> "OpenRouter account limit reached. Check your account."
        403 -> "OpenRouter declined this request. Check account access."
        429 -> "OpenRouter rate limit reached. Wait before trying again."
        else -> "OpenRouter is unavailable (HTTP $status). Try again later."
    })
    class NoFreeModels : IOException("No free OpenRouter model with Agent tools is available. Refresh later.")

    private val catalogLock = Mutex()
    private var catalog: List<ModelCapabilities> = emptyList()
    private var fetchedAt = 0L

    suspend fun exchange(code: String, verifier: String): String {
        val payload = buildJsonObject {
            put("code", code)
            put("code_verifier", verifier)
            put("code_challenge_method", "S256")
        }
        val request = request("/auth/keys").post(payload.toString().toRequestBody(JSON)).build()
        val key = (readObject(request)["key"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        return key?.takeIf { it.length in 12..1024 && it.startsWith("sk-or-") && it.all { c -> c.code in 33..126 } }
            ?: throw IOException("OpenRouter returned an invalid key.")
    }

    suspend fun quota(key: String): Quota? {
        val request = request("/key").header("Authorization", "Bearer $key").build()
        val account = readObject(request)["data"] as? JsonObject ?: throw IOException("Invalid OpenRouter account response.")
        val daily = account["free_model_daily_requests"] as? JsonObject ?: return null
        val limit = (daily["limit"] as? JsonPrimitive)?.longOrNull?.takeIf { it >= 0 } ?: return null
        val remaining = (daily["remaining"] as? JsonPrimitive)?.longOrNull
            ?: (daily["used"] as? JsonPrimitive)?.longOrNull?.takeIf { it >= 0 }?.let { limit - it }
            ?: return null
        return Quota(remaining.coerceIn(0L, limit), limit)
    }

    // Only the public, filtered capabilities are cached. Access is checked against /key separately.
    suspend fun models(provider: AiProvider, refresh: Boolean = false): List<String> = withContext(Dispatchers.IO) {
        require(provider.id == OpenRouterFree.ID && provider.baseUrl == OpenRouterFree.API)
        catalogLock.withLock {
            if (refresh || catalog.isEmpty() || System.nanoTime() - fetchedAt !in 0 until CATALOG_TTL) {
                val root = readObject(request("/models").build(), 4L * 1024 * 1024)
                val fresh = OpenRouterFree.models(provider, ProviderModelCatalog.parse(root, provider))
                currentCoroutineContext().ensureActive()
                if (fresh.isEmpty()) {
                    catalog = emptyList()
                    throw NoFreeModels()
                }
                catalog = fresh
                fetchedAt = System.nanoTime()
            }
            ModelCapabilityRegistry.installRuntime(catalog, provider.id)
            catalog.map { it.modelId }.filter { ProviderModelRequestPolicy.isConversational(provider, it) }
                .ifEmpty { throw NoFreeModels() }
        }
    }

    private fun request(path: String) = Request.Builder().url(OpenRouterFree.API + path)
        .header("Accept", "application/json").header("X-OpenRouter-Title", "Droide")

    private suspend fun readObject(request: Request, limit: Long = 64 * 1024L) = withContext(Dispatchers.IO) {
        call(request).withCancellableResponse { response ->
            if (!response.isSuccessful) throw Failure(response.code)
            val source = response.body?.source() ?: throw IOException("Empty OpenRouter response.")
            if (source.request(limit + 1)) throw IOException("OpenRouter response is too large.")
            ProviderCredentialResponsePolicy.parseObject(source.readUtf8(), "OpenRouter")
        }
    }

    companion object {
        private val JSON = "application/json".toMediaType()
        private val CATALOG_TTL = TimeUnit.HOURS.toNanos(1)
        private val client by lazy {
            OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS)
                .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build()
        }

        private fun newCall(request: Request): Call =
            NetworkSecurity.validatePublicHttpsTarget(request.url.toString()).newProviderCall(client, request)
    }
}
