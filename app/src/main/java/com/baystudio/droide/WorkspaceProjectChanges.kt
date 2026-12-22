package com.baystudio.droide

import android.net.Uri
import androidx.annotation.StringRes
import com.baystudio.droide.core.ApplicationWorkAdmission
import com.baystudio.droide.core.DroideProject
import com.baystudio.droide.core.GitClonePolicy
import com.baystudio.droide.core.ProjectNotOpenedException
import com.baystudio.droide.core.SafMirrorPhase
import com.baystudio.droide.core.SafMirrorProgress
import com.baystudio.droide.core.WorkspaceCoordinator
import com.baystudio.droide.core.runSuspendCatching
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch

/** Opening another project outlives the screen that asked for it; rotation or a closed panel must not stop it. */
internal class WorkspaceProjectChanges(owner: CoroutineScope, private val coordinator: WorkspaceCoordinator) {
    /** One result nobody waited for. The current Activity shows it once. */
    class Notice(@StringRes val message: Int, val detail: String)

    class FolderSyncQuestion(val project: String, val detail: String, val opening: Boolean = false) {
        internal val decision = CompletableDeferred<Boolean>()
        fun answer(proceed: Boolean) { decision.complete(proceed) }
    }

    private val job = SupervisorJob(owner.coroutineContext.job)
    private val scope = CoroutineScope(owner.coroutineContext + job)
    private var folderJob: Job? = null

    private val _notice = MutableStateFlow<Notice?>(null)
    val notice: StateFlow<Notice?> = _notice.asStateFlow()
    private val _folderSyncQuestion = MutableStateFlow<FolderSyncQuestion?>(null)
    val folderSyncQuestion: StateFlow<FolderSyncQuestion?> = _folderSyncQuestion.asStateFlow()
    private val _folderImport = MutableStateFlow<SafMirrorProgress?>(null)
    val folderImport: StateFlow<SafMirrorProgress?> = _folderImport.asStateFlow()

    fun consume(shown: Notice) { _notice.compareAndSet(shown, null) }

    fun switch(id: String) {
        scope.launch {
            runSuspendCatching { coordinator.switchProject(id, ::confirmOpening, ::confirmLeaving) }
                .onFailure { report(R.string.project_switch_failed, it) }
        }
    }

    /** Returns to the caller while it still waits; otherwise only a failure is reported, as a [Notice]. */
    suspend fun create(name: String, templateId: String): Pair<DroideProject, String?> {
        val creation = scope.async {
            var registered: DroideProject? = null
            runSuspendCatching {
                coordinator.createProjectFromTemplateAndSwitch(name, templateId, ::confirmLeaving) { registered = it }
            }.getOrElse { failure ->
                val project = registered ?: throw failure
                runSuspendCatching { coordinator.projects.restoreToRecent(project.id) }
                throw ProjectNotOpenedException(project, failure)
            }
        }
        try {
            return creation.await()
        } catch (left: CancellationException) {
            creation.invokeOnCompletion { failure ->
                if (failure != null && failure !is CancellationException) report(R.string.project_create_result, failure)
            }
            throw left
        }
    }

    /** The caller opens the project while it still waits; otherwise it is only listed and announced. */
    suspend fun clone(name: String, url: String, token: String?): DroideProject {
        val shown = name.trim().ifBlank { GitClonePolicy.suggestProjectName(url) }
        var waiting = true
        val cloning = scope.async {
            coordinator.projects.cloneFromGit(name, url, token = token).also { project ->
                if (!waiting) runSuspendCatching { coordinator.projects.restoreToRecent(project.id) }
            }
        }
        try {
            return cloning.await()
        } catch (left: CancellationException) {
            waiting = false
            if (cloning.isActive) _notice.value = Notice(R.string.project_clone_continues, shown)
            cloning.invokeOnCompletion { failure ->
                if (failure == null) _notice.value = Notice(R.string.project_clone_ready, shown)
                else if (failure !is CancellationException) report(R.string.project_clone_result, failure)
            }
            throw left
        }
    }

    fun openFolder(uri: Uri) {
        if (!ApplicationWorkAdmission.isOpen || folderJob?.isActive == true) return
        _folderImport.value = SafMirrorProgress(SafMirrorPhase.PREPARING)
        folderJob = scope.launch {
            try {
                runSuspendCatching {
                    coordinator.addSafProject(uri, openUnsynced = ::confirmOpening, deferUnavailable = ::confirmLeaving, onProgress = { _folderImport.value = it })
                }.onFailure { report(R.string.project_open_failed, it) }
            } finally { _folderImport.value = null }
        }
    }

    fun cancelFolder() {
        val progress = _folderImport.value?.takeIf { it.cancellable } ?: return
        _folderImport.value = progress.copy(phase = SafMirrorPhase.CANCELLING)
        folderJob?.cancel()
    }

    fun cancelForExit() = job.cancel()
    suspend fun joinForExit() = job.join()

    private fun report(@StringRes message: Int, failure: Throwable) {
        _notice.value = Notice(message, failure.message.orEmpty())
    }

    private suspend fun confirmLeaving(project: String, failure: Exception) = confirm(project, failure, opening = false)
    private suspend fun confirmOpening(project: String, failure: Exception) = confirm(project, failure, opening = true)

    private suspend fun confirm(project: String, failure: Exception, opening: Boolean): Boolean {
        val question = FolderSyncQuestion(project, failure.message.orEmpty().take(300), opening)
        _folderSyncQuestion.value = question
        try { return question.decision.await() } finally { _folderSyncQuestion.compareAndSet(question, null) }
    }
}
