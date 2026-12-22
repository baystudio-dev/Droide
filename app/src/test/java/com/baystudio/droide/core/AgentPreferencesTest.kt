package com.baystudio.droide.core

import android.app.Application
import androidx.datastore.preferences.core.edit
import java.io.File
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AgentPreferencesTest {
    @get:Rule val temp = TemporaryFolder()
    private val context get() = RuntimeEnvironment.getApplication()
    private lateinit var office: ProviderRegistry.ConfiguredSnapshot
    private lateinit var plain: ProviderRegistry.ConfiguredSnapshot

    @Before fun prepare() = runBlocking<Unit> {
        context.agentPreferences.edit { it.clear() }
        fun project(providers: String?): File = temp.newFolder().also { root ->
            providers?.let { File(root, ".droide/providers.json").apply { parentFile!!.mkdirs(); writeText(it) } }
        }
        office = ProviderEndpointCatalog.prepare(project("""{"providers":[
            {"id":"custom.office","name":"Office","baseUrl":"https://office.example/v1","auth":"none","models":["m1"]},
            {"id":"custom.lab","name":"Lab","baseUrl":"https://lab.example/v1","auth":"none","models":["m2"]}]}"""))
        plain = ProviderEndpointCatalog.prepare(project(null))
        ProviderRegistry.publishConfigured(office)
    }

    @After fun reset() {
        ProviderRegistry.publishConfigured(plain)
        ProviderRegistry.installDiscovered(emptyList())
        listOf("openai", "pollinations", "custom.office", "custom.lab").forEach(ProviderModelCertificationRegistry::revoke)
    }

    private suspend fun choose(provider: String, model: String) {
        ProviderModelCertificationRegistry.certify(checkNotNull(ProviderRegistry.findById(provider)), listOf(model))
        AgentPreferences.saveProvider(context, provider, model)
    }
    private suspend fun shown() = AgentPreferences.load(context).let { it.providerId to it.model }

    @Test fun anotherProjectKeepsTheLastChoiceItCanUse() = runBlocking {
        choose("openai", "gpt-5")
        AgentPreferences.saveReasoningEffort(context, ReasoningEffort.HIGH)
        choose("custom.office", "m1")
        choose("custom.lab", "m2")
        assertEquals("custom.lab" to "m2", shown())
        ProviderRegistry.publishConfigured(plain)
        assertEquals("openai" to "gpt-5", shown())
        assertEquals(ReasoningEffort.HIGH, AgentPreferences.load(context).reasoningEffort)
        ProviderRegistry.publishConfigured(office)
        assertEquals("custom.lab" to "m2", shown())
    }

    @Test fun reasoningChangedInTheOtherProjectBelongsToTheProviderShownThere() = runBlocking {
        choose("openai", "gpt-5")
        choose("custom.office", "m1")
        val own = AgentPreferences.load(context).reasoningEffort
        ProviderRegistry.publishConfigured(plain)
        AgentPreferences.saveReasoningEffort(context, ReasoningEffort.LOW)
        assertEquals(ReasoningEffort.LOW, AgentPreferences.load(context).reasoningEffort)
        ProviderRegistry.publishConfigured(office)
        assertEquals("custom.office" to "m1", shown())
        assertEquals(own, AgentPreferences.load(context).reasoningEffort)
    }

    @Test fun aNewSharedChoiceStaysGlobalAndReplacesTheOlderOne() = runBlocking {
        choose("openai", "gpt-5")
        choose("custom.office", "m1")
        ProviderRegistry.publishConfigured(plain)
        choose("pollinations", "p1")
        assertEquals("pollinations" to "p1", shown())
        ProviderRegistry.publishConfigured(office)
        assertEquals("pollinations" to "p1", shown())
    }

    @Test fun aProjectProviderWithoutAnEarlierChoiceStillFallsBackToPollinations() = runBlocking {
        choose("custom.office", "m1")
        ProviderRegistry.publishConfigured(plain)
        assertEquals("pollinations", shown().first)
    }

    @Test fun anOpenPanelShowsTheSavedProviderOnceItsCatalogArrives() = runBlocking {
        // A fresh cache is installed without a network refresh.
        File(context.filesDir, "models-dev/api.json").apply { parentFile!!.mkdirs() }.writeText("""{"late":{"id":"late","name":"Late",
            "npm":"@ai-sdk/openai-compatible","api":"https://late.example/v1","env":["LATE_KEY"],"models":{"k1":{"id":"k1"}}}}""")
        File(context.filesDir, "models-dev/cache.meta").writeText("fetchedAtMs=${System.currentTimeMillis()}")
        ModelsDevCatalog.initialize(context)
        choose("late", "k1")
        ProviderRegistry.installDiscovered(emptyList())
        val seen = java.util.concurrent.CopyOnWriteArrayList<String>()
        suspend fun awaitShown(expected: List<String>) = withTimeout(10_000) { while (seen != expected) delay(5) }
        val panel = launch(Dispatchers.Default) { AgentPreferences.observe(context).collect { seen += it.providerId } }
        try {
            awaitShown(listOf("pollinations"))
            ModelsDevCatalog.initialize(context)
            awaitShown(listOf("pollinations", "late"))
        } finally {
            panel.cancelAndJoin()
            ProviderModelCertificationRegistry.revoke("late")
            ModelCapabilityRegistry.installCatalog(emptyList())
        }
    }
}
