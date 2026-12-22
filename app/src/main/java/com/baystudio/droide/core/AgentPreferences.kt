package com.baystudio.droide.core

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first

 
val Context.agentPreferences by preferencesDataStore(name = "agent_cfg")

object AgentPreferences {
    private val PROVIDER = stringPreferencesKey("provider_id")
    private val BASE_URL = stringPreferencesKey("base_url") 
    private val MODEL = stringPreferencesKey("model")
    private val REASONING = stringPreferencesKey("reasoning_effort")
    // The last choice every project can use. Other projects keep it while the saved one belongs to a single project.
    private val SHARED_PROVIDER = stringPreferencesKey("shared_provider_id")
    private val SHARED_MODEL = stringPreferencesKey("shared_model")
    private val SHARED_REASONING = stringPreferencesKey("shared_reasoning_effort")

    private class Choice(val provider: Preferences.Key<String>, val model: Preferences.Key<String>,
                         val reasoning: Preferences.Key<String>)
    private val saved = Choice(PROVIDER, MODEL, REASONING)
    private val shared = Choice(SHARED_PROVIDER, SHARED_MODEL, SHARED_REASONING)

    private fun effective(p: Preferences): Choice {
        fun available(choice: Choice) = p[choice.provider]?.let { ProviderRegistry.findById(it) } != null
        return if (!available(saved) && available(shared)) shared else saved
    }

    data class Snapshot(val providerId: String, val baseUrl: String, val model: String, val reasoningEffort: ReasoningEffort?)

    /** Also follows the provider catalogs: a saved provider may only become known after the first read. */
    fun observe(context: Context): Flow<Snapshot> = combine(context.agentPreferences.data,
        ModelsDevCatalog.revision, ProviderRegistry.userRevision) { p, _, _ -> snapshot(p) }.distinctUntilChanged()

    suspend fun load(context: Context): Snapshot = observe(context).first()

    suspend fun saveProvider(context: Context, providerId: String, model: String) {
        val preset = ProviderRegistry.findById(providerId) ?: error("Unknown provider: $providerId")
        val selectedModel = ProviderModelIdentity.normalize(model)
        ProviderModelCertificationRegistry.requireCertified(preset, selectedModel)
        context.agentPreferences.edit { p ->
            val previous = p[PROVIDER]
            if (!ProviderEndpointCatalog.isProjectProvider(preset.id)) {
                listOf(SHARED_PROVIDER, SHARED_MODEL, SHARED_REASONING).forEach { p.remove(it) }
            } else if (previous != null && !ProviderEndpointCatalog.isProjectProvider(previous)) {
                for ((from, to) in listOf(PROVIDER to SHARED_PROVIDER, MODEL to SHARED_MODEL, REASONING to SHARED_REASONING)) {
                    val value = p[from]
                    if (value != null) p[to] = value else p.remove(to)
                }
            }
            p[PROVIDER] = preset.id
            // Endpoint is always derived from the curated registry, never persisted from UI/input.
            p.remove(BASE_URL)
            p[MODEL] = selectedModel
            val stored = p[REASONING]?.let { runCatching { ReasoningEffort.valueOf(it) }.getOrNull() }
            if (stored != null && ReasoningSupport.wire(preset.id, selectedModel, stored) == null) p.remove(REASONING)
        }
    }

    suspend fun saveModel(context: Context, model: String) {
        val selectedModel = ProviderModelIdentity.normalize(model)
        context.agentPreferences.edit { p ->
            val provider = ProviderRegistry.findById(p[PROVIDER] ?: "pollinations")
                ?: error("Stored provider is no longer available")
            ProviderModelCertificationRegistry.requireCertified(provider, selectedModel)
            p[MODEL] = selectedModel
            val stored = p[REASONING]?.let { runCatching { ReasoningEffort.valueOf(it) }.getOrNull() }
            if (stored != null && ReasoningSupport.wire(provider.id, selectedModel, stored) == null) p.remove(REASONING)
        }
    }

    suspend fun saveReasoningEffort(context: Context, effort: ReasoningEffort?) {
        context.agentPreferences.edit { p ->
            val choice = effective(p)
            if (effort == null) {
                p.remove(choice.reasoning)
            } else {
                val provider = ProviderRegistry.byId(p[choice.provider] ?: "pollinations")
                val selectedModel = p[choice.model]?.takeIf { it.isNotBlank() } ?: provider.model
                require(ReasoningSupport.wire(provider.id, selectedModel, effort) != null) {
                    "${effort.label} reasoning is not supported by ${provider.name} / $selectedModel"
                }
                p[choice.reasoning] = effort.name
            }
        }
    }

    private fun snapshot(p: Preferences): Snapshot {
        val choice = effective(p)
        val requested = p[choice.provider] ?: "pollinations"
        val preset = ProviderRegistry.findById(requested) ?: ProviderRegistry.byId("pollinations")
        val useStored = preset.id == requested
        val selectedModel = if (useStored) ProviderModelIdentity.normalizeOrNull(p[choice.model]) ?: ProviderModelIdentity.normalizeOrNull(preset.model).orEmpty() else ProviderModelIdentity.normalizeOrNull(preset.model).orEmpty()
        val storedReasoning = p[choice.reasoning]?.let { runCatching { ReasoningEffort.valueOf(it) }.getOrNull() }
        val reasoning = storedReasoning ?: ReasoningSupport.defaultFor(preset.id, selectedModel)
        return Snapshot(
            providerId = preset.id,
            baseUrl = preset.baseUrl,
            model = selectedModel,
            reasoningEffort = reasoning,
        )
    }
}
