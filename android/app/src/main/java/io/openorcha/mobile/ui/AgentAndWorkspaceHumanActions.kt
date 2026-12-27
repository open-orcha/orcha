package io.openorcha.mobile.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.openorcha.mobile.data.AgentDto
import io.openorcha.mobile.data.ContainerSnapshot
import io.openorcha.mobile.data.ContainerStore
import io.openorcha.mobile.data.ConversationDto
import io.openorcha.mobile.data.ModelDto
import io.openorcha.mobile.data.OrchaApiClient
import io.openorcha.mobile.data.OrchaServerAddress
import io.openorcha.mobile.data.PairedLinks
import io.openorcha.mobile.data.RequestDto
import io.openorcha.mobile.data.RunDto
import io.openorcha.mobile.data.RunStream
import io.openorcha.mobile.data.RunStreamEvent
import io.openorcha.mobile.data.StoredContainer
import io.openorcha.mobile.data.TaskDto
import io.openorcha.mobile.data.TaskMessageDto
import io.openorcha.mobile.data.TurnDto
import io.openorcha.mobile.domain.ChatSendFlow
import io.openorcha.mobile.domain.Paging
import io.openorcha.mobile.domain.RunFeed
import io.openorcha.mobile.domain.RunFeedRow
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * How long a new task may take to appear in a refresh before the person just stays on the project.
 * Short on purpose: later than this the person can have a sheet open there, and to move them would drop their text.
 */
internal const val NEW_TASK_WAIT_MS = 2_000L

/** Owns remaining request, agent, container-control, conversation, and creation actions. */
internal interface AgentAndWorkspaceHumanActions : OrchaViewModelAccess, ChatSendActions {
fun escalateSelectedRequest(reason: String?) = runHumanAction("Request escalated") { selected, actor ->
    val request = _uiState.value.selectedRequest ?: error("No request selected")
    api.escalateRequest(selected.baseUrl, request.id, actor, reason)
    refreshSelected()
    showWorkspace()
}

fun acceptSelectedTaskRequest(note: String?) = runHumanAction("Task request accepted") { selected, actor ->
    val request = _uiState.value.selectedRequest ?: error("No request selected")
    api.acceptTaskRequest(selected.baseUrl, request.id, actor, note)
    refreshSelected()
    showWorkspace()
}

fun rejectSelectedTaskRequest(reason: String, onResult: (String?) -> Unit = {}) = runReportedHumanAction("Task request rejected", onResult) { selected, actor ->
    val request = _uiState.value.selectedRequest ?: error("No request selected")
    api.rejectTaskRequest(selected.baseUrl, request.id, actor, reason)
    refreshSelected()
    showWorkspace()
}

fun convertSelectedRequest(
    title: String,
    definitionOfDone: String,
    assigneeAlias: String?,
    priority: Int,
    onResult: (String?) -> Unit = {},
) =
    runReportedHumanAction("Request became a task", onResult) { selected, actor ->
        val request = _uiState.value.selectedRequest ?: error("No request selected")
        api.convertRequest(selected.baseUrl, request.id, actor, title, definitionOfDone, assigneeAlias, priority)
        refreshSelected()
        showWorkspace()
    }

fun changeSelectedAgentModel(model: String) = runHumanAction("Model changed") { selected, _ ->
    val agent = _uiState.value.selectedAgent ?: error("No agent selected")
    api.updateAgentModel(selected.baseUrl, agent.id, model)
    refreshSelected()
    refreshAgentDetail()
}

fun changeSelectedAgentAutoWake(intervalSecs: Int?) = runHumanAction("Auto-wake updated") { selected, actor ->
    val agent = _uiState.value.selectedAgent ?: error("No agent selected")
    api.updateAutoWake(selected.baseUrl, agent.id, actor, intervalSecs)
    refreshSelected()
}

fun retireSelectedAgent() = runHumanAction("Agent retired") { selected, actor ->
    val agent = _uiState.value.selectedAgent ?: error("No agent selected")
    api.retireAgent(selected.baseUrl, agent.id, actor)
    refreshSelected()
    showWorkspace()
}

/** Project-wide notifier switch. Task autonomy is managed on each task. */
fun setWakes(enabled: Boolean) = runHumanAction(if (enabled) "Wakes resumed" else "Wakes paused") { selected, actor ->
    api.setWakes(selected.baseUrl, selected.id, enabled, actor)
    refreshSelected()
}

fun endConversation() = runHumanAction("Conversation ended") { selected, actor ->
    val conversation = _uiState.value.conversation ?: return@runHumanAction
    cancelReplyWatch()
    _uiState.update { it.copy(sendFlow = ChatSendFlow()) }
    api.endConversation(selected.baseUrl, conversation.id, actor)
    refreshConversation()
}

/** Sends the new task; a test replaces it. */
suspend fun sendNewTask(
    container: StoredContainer,
    actor: String,
    title: String,
    description: String?,
    definitionOfDone: String,
    assigneeAlias: String?,
    priority: Int,
    dependsOn: List<String>,
    notReady: Boolean,
): String? = api.createTask(
    container.baseUrl,
    container.id,
    title,
    description,
    definitionOfDone,
    actor,
    assigneeAlias,
    priority,
    dependsOn,
    notReady,
).taskId

fun createTask(
    title: String,
    description: String?,
    definitionOfDone: String,
    assigneeAlias: String?,
    priority: Int,
    dependsOn: List<String>,
    notReady: Boolean,
) {
    // One tap, one task: a second tap can land before the form shows that it is busy.
    if (_uiState.value.actionInFlight) return
    runHumanAction("Task created") { selected, actor ->
        val taskId = sendNewTask(selected, actor, title, description, definitionOfDone, assigneeAlias, priority, dependsOn, notReady)
        // The server has the task, so the filled form closes now. A slow or failed refresh must not
        // leave it open: that reads as a failed create, and a second Create makes a second task.
        val onForm = _uiState.value.route == AppRoute.CreateTask
        if (onForm) showWorkspace()
        refreshSelected()
        if (onForm && taskId != null) openWhenLoaded(selected.id, taskId)
    }
}

/** Opens a new task when a refresh brings it quickly, unless the person went somewhere else first. */
private fun openWhenLoaded(containerId: String, taskId: String) {
    val tab = _uiState.value.selectedTab
    fun stillWaiting(st: OrchaUiState) =
        st.selectedContainer?.id == containerId && st.route == AppRoute.Workspace && st.selectedTab == tab
    scope.launch {
        withTimeoutOrNull(NEW_TASK_WAIT_MS) {
            _uiState.first { st -> !stillWaiting(st) || st.snapshot?.tasks.orEmpty().any { it.id == taskId } }
        } ?: return@launch
        if (stillWaiting(_uiState.value)) openTask(taskId)
    }
}

fun stopSelectedRun() = runHumanAction("Stop requested") { selected, actor ->
    val run = _uiState.value.selectedRun ?: error("No run selected")
    api.stopRun(selected.baseUrl, run.runId, actor)
    refreshRunLog()
}

/** Seam for removing a server connection so unit tests do not require SharedPreferences. */
fun removeContainerConnection(id: String): List<StoredContainer> = store.removeConnection(id)

fun forgetContainer(id: String) {
    val current = _uiState.value
    val paired = PairedLinks.of(id)
    val containers = removeContainerConnection(id)
    PairedLinks.refresh()
    if (paired != null) scope.launch {
        // The project is gone from this phone in any case. The computer can be off now.
        if (!paired.forget()) _uiState.update {
            it.copy(toast = "Removed from this phone. The computer did not answer: remove the phone there too, in Settings → Devices and pairing.")
        }
    }
    val removedSelected = current.selectedContainer?.let { sel -> containers.none { it.id == sel.id } } ?: false
    io.openorcha.mobile.data.BearerTokens.seed(containers)
    if (removedSelected) {
        pollingJob?.cancel()
        cancelRunStream()
    }
    _uiState.update { st ->
        if (removedSelected || st.selectedContainer == null) {
            st.copy(
                containers = containers,
                selectedContainer = null,
                snapshot = null,
                selectedTask = null,
                selectedRequest = null,
                selectedAgent = null,
                route = if (st.route == AppRoute.Settings) AppRoute.Settings else AppRoute.Containers,
            )
        } else {
            st.copy(containers = containers)
        }
    }
}

fun forgetSelectedContainer() {
    _uiState.value.selectedContainer?.id?.let(::forgetContainer)
}

fun clearToast() {
    _uiState.update { it.copy(toast = null) }
}

}
