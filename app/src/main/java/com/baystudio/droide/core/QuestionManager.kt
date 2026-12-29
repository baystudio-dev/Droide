package com.baystudio.droide.core

import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

 
data class PendingQuestion(
    val id: Long,
    val header: String,
    val question: String,
    val options: List<String>,
    val provenance: AgentRequestProvenance = AgentRequestProvenance.primary(),
    val fields: List<AgentQuestionField> = emptyList(),
)

class QuestionManager {
    private var nextId = 1L
    private val _pending = MutableStateFlow<PendingQuestion?>(null)
    val pending: StateFlow<PendingQuestion?> = _pending.asStateFlow()
    private val conts = mutableMapOf<Long, CancellableContinuation<JsonObject>>()
    private val askMutex = Mutex()
    private val stateLock = Any()

     
    suspend fun ask(
        header: String,
        question: String,
        options: List<String>,
        provenance: AgentRequestProvenance = AgentRequestProvenance.primary(),
    ): String {
        val field = AgentQuestionField("1", question,
            type = if (options.isEmpty()) AgentQuestionField.Type.TEXT else AgentQuestionField.Type.CHOICE,
            options = options.map(::AgentQuestionOption), ownKey = "1.own".takeIf { options.isNotEmpty() })
        return AgentQuestionTool.answer(field, askAll(header, listOf(field), provenance))
    }

    /** Shows the questions together; keys missing from the answer were skipped by the user. */
    suspend fun askAll(
        header: String,
        fields: List<AgentQuestionField>,
        provenance: AgentRequestProvenance = AgentRequestProvenance.primary(),
    ): JsonObject = askMutex.withLock {
        val q = PendingQuestion(
            id = nextId++,
            header = provenance.decorateHeader(header),
            question = fields.first().title,
            options = fields.first().options.map { it.label },
            provenance = provenance,
            fields = fields,
        )
        kotlinx.coroutines.suspendCancellableCoroutine<JsonObject> { cont ->
            cont.invokeOnCancellation {
                synchronized(stateLock) {
                    conts.remove(q.id)
                    if (_pending.value?.id == q.id) _pending.value = null
                }
            }
            synchronized(stateLock) {
                if (cont.isActive) {
                    // A visible question must already own its answer continuation.
                    conts[q.id] = cont
                    _pending.value = q
                }
            }
        }
    }

    fun answer(questionId: Long, text: String): Boolean {
        val field = _pending.value?.takeIf { it.id == questionId }?.fields?.firstOrNull() ?: return false
        return reply(questionId, buildJsonObject { put(field.key, text) })
    }

    /** Stale, cancelled, and already answered question callbacks have no effect. */
    @OptIn(InternalCoroutinesApi::class)
    fun reply(questionId: Long, content: JsonObject): Boolean {
        val resumed = synchronized(stateLock) {
            if (_pending.value?.id != questionId) return false
            val cont = conts[questionId] ?: return false
            val token = cont.tryResume(content) ?: return false
            conts.remove(questionId)
            _pending.value = null
            cont to token
        }
        resumed.first.completeResume(resumed.second)
        return true
    }
}
