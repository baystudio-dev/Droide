package com.baystudio.droide.core

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class OpenRouterFreeTest {
    private val free = ProviderRegistry.byId(OpenRouterFree.ID)
    private val regular = ProviderRegistry.byId("openrouter")
    private val entry = """{"id":"vendor/code:free","context_length":65536,
        "architecture":{"input_modalities":["text"],"output_modalities":["text"]},
        "supported_parameters":["tools","temperature"],"pricing":{"prompt":"0","completion":"0"}}"""
    private val automatic = entry.replace("vendor/code:free", OpenRouterFree.AUTO)

    @After fun cleanup() {
        ModelCapabilityRegistry.revokeRuntime(free.id)
        ProviderModelCertificationRegistry.revoke(free.id)
    }

    private fun api(response: (Request) -> Pair<Int, String>): OpenRouterApi {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("openrouter.ai", request.url.host)
            assertTrue(request.url.isHttps)
            val (status, body) = response(request)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .message("test").code(status).body(body.toResponseBody()).build()
        }.build()
        return OpenRouterApi(http::newCall)
    }

    @Test fun registryKeepsPaidAndFreeSelectionsIndependent() {
        assertEquals(OpenRouterFree.ID, free.id)
        assertEquals("openrouter/free", free.model)
        assertEquals(regular.baseUrl, free.baseUrl)
        assertNotEquals(ProviderConnectionIdentity.fingerprint(regular), ProviderConnectionIdentity.fingerprint(free))
        assertEquals("api-key", ProviderAuthMethods.forProvider(regular).single().id)
        assertEquals(ProviderAuthMethodKind.OAUTH, ProviderAuthMethods.forProvider(free).single().kind)
        assertFalse(ProviderModelRequestPolicy.isConversational(free, "vendor/paid"))
        assertTrue(ProviderModelRequestPolicy.isConversational(regular, "vendor/paid"))
        val paid = """{"model":"vendor/paid","messages":[]}"""
        assertEquals(Json.parseToJsonElement(paid), Json.parseToJsonElement(ProviderToolSchema.openAiRequest(paid, Json, regular)))
    }

    @Test fun acceptsOnlyFreeTextModelsWithToolsAndVerifiablePricing() = runBlocking {
        val counts = AtomicInteger()
        val variants = listOf(
            entry, automatic,
            entry.replace("code:free", "paid"),
            entry.replace("code:", "alias:").replace("\"id\"", "\"name\""),
            entry.replace("vendor/code:", " vendor/spaces:"),
            entry.replace("code:", "one:").replace(""""prompt":"0"""", """"prompt":"0.01""""),
            entry.replace("code:", "two:").replace(""""prompt":"0"""", """"request":"1","prompt":"0""""),
            entry.replace("code:", "three:").replace("tools", "temperature"),
            entry.replace("code:", "four:").replace(""""completion":"0"""", """"completion":null"""),
            entry.replace("code:", "five:").replace(""""output_modalities":["text"]""", """"output_modalities":["audio"]"""),
        )
        val api = api {
            counts.incrementAndGet()
            assertEquals("/api/v1/models", it.url.encodedPath)
            assertNull(it.header("Authorization"))
            200 to """{"data":[${variants.joinToString()}]}"""
        }
        val expected = listOf("openrouter/free", "vendor/code:free")
        coroutineScope { repeat(5) { launch { assertEquals(expected, api.models(free)) } } }
        assertEquals(1, counts.get())
        assertEquals(expected, api.models(free, refresh = true))
        assertEquals(2, counts.get())
        assertTrue(ModelCapabilityRegistry.resolve(free.id, expected.last())!!.toolCall == true)
    }

    @Test fun noFreeModelsNeverFallsBackToSavedOrPaidCatalog() = runBlocking {
        val api = api { 200 to """{"data":[${entry.replace(":free", "")}]}""" }
        val error = runSuspendCatching { api.models(free) }.exceptionOrNull()
        assertTrue(error is OpenRouterApi.NoFreeModels)
    }

    @Test fun zeroPriceCapsApplyToChatAndToolsWhileRoutingOverridesAreRejected() {
        val input = """{"model":"openrouter/free","tools":[{"type":"function","function":{"name":"read","parameters":{"type":"object"}}}],"messages":[]}"""
        val body = Json.parseToJsonElement(ProviderToolSchema.openAiRequest(input, Json, free)).jsonObject
        val prices = body.getValue("provider").jsonObject.getValue("max_price").jsonObject
        assertEquals(setOf("prompt", "completion", "image", "request"), prices.keys)
        assertTrue(prices.values.all { it == JsonPrimitive(0) })
        assertEquals(1, body.getValue("tools").jsonArray.size)
        for (route in listOf("models", "provider", "preset", "web_search_options", "plugins", "modalities", "audio")) {
            assertThrows(IllegalArgumentException::class.java) {
                ProviderToolSchema.openAiRequest("""{"model":"vendor/code:free","$route":[],"messages":[]}""", Json, free)
            }
        }
        for (id in listOf("openrouter/auto", "paid", "vendor/code:free:online", "vendor/code:online:free", "@preset/route:free")) {
            assertThrows(IllegalArgumentException::class.java) {
                ProviderToolSchema.openAiRequest("""{"model":"$id","messages":[]}""", Json, free)
            }
        }
    }

    @Test fun rejectsBillingEndpointsAndForeignDestinationsBeforeTransport() = runBlocking {
        val req = Request.Builder().url(OpenRouterFree.API + "/chat/completions").post(
            okhttp3.FormBody.Builder().build()).build()
        assertSame(req, ProviderRequestAuthorizer.authorize(req, free, "key"))
        for (url in listOf(OpenRouterFree.API + "/images/generations", OpenRouterFree.API + "/audio/transcriptions",
            "https://example.org/api/v1/chat/completions", OpenRouterFree.API + "/chat/completions?redirect=1")) {
            assertTrue(runSuspendCatching { ProviderRequestAuthorizer.authorize(req.newBuilder().url(url).build(), free, "key") }.isFailure)
        }
    }

    @Test fun exchangeUsesPostAndQuotaReadsAreBoundToTheUserKey() = runBlocking {
        val key = "sk-or-test-fixture"
        val api = api {
            when (it.url.encodedPath) {
                "/api/v1/auth/keys" -> {
                    assertEquals("POST", it.method)
                    assertNull(it.url.query)
                    assertNull(it.header("Authorization"))
                    val buffer = Buffer()
                    it.body!!.writeTo(buffer)
                    val payload = Json.parseToJsonElement(buffer.readUtf8()).jsonObject
                    assertEquals("challenge", payload["code_verifier"]?.jsonPrimitive?.content)
                    assertEquals("S256", payload["code_challenge_method"]?.jsonPrimitive?.content)
                    200 to """{"key":"$key"}"""
                }
                "/api/v1/key" -> {
                    assertEquals("Bearer $key", it.header("Authorization"))
                    200 to """{"data":{"free_model_daily_requests":{"used":13,"limit":50}}}"""
                }
                else -> throw AssertionError()
            }
        }
        assertEquals(key, api.exchange("code", "challenge"))
        assertEquals(OpenRouterApi.Quota(37, 50), api.quota(key))
    }

    @Test fun distinguishesUnknownDailyQuotaFromExhaustion() = runBlocking {
        suspend fun read(data: String) = api { 200 to """{"data":$data}""" }.quota("simulation")
        assertNull(read("{}"))
        assertNull(read("""{"free_model_daily_requests":{"limit":50}}"""))
        assertEquals(OpenRouterApi.Quota(0, 50), read("""{"free_model_daily_requests":{"limit":50,"used":52}}"""))
        assertEquals(OpenRouterApi.Quota(0, 50), read("""{"free_model_daily_requests":{"limit":50,"remaining":0}}"""))
    }

    @Test fun limitDenialRedirectAndMalformedPayloadDoNotRevealSecretsOrTriggerExtraCalls() = runBlocking {
        for (status in listOf(200, 302, 400, 401, 402, 403, 429, 500)) {
            val count = AtomicInteger()
            val client = api { count.incrementAndGet(); status to """{"key":"sk-or-sensitive""" }
            val error = runSuspendCatching { client.exchange("private-code", "private-verifier") }.exceptionOrNull()
            assertNotNull(error)
            assertFalse(error!!.stackTraceToString().contains("sensitive"))
            if (status != 200) assertEquals(status, (error as OpenRouterApi.Failure).status)
            assertEquals(1, count.get())
        }
    }
}
