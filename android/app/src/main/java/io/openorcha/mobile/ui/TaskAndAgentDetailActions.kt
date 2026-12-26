package io.openorcha.mobile.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.openorcha.mobile.data.getAgentRecentRuns
import io.openorcha.mobile.data.AgentDto
import io.openorcha.mobile.data.ContainerSnapshot
import io.openorcha.mobile.data.ContainerStore
import io.openorcha.mobile.data.ConversationDto
import io.openorcha.mobile.data.ModelDto
import io.openorcha.mobile.data.OrchaApiClient
import io.openorcha.mobile.data.OrchaServerAddress
import io.openorcha.mobile.data.RequestDto
import io.openorcha.mobile.data.RunDto
import io.openorcha.mobile.data.RunStream
import io.openorcha.mobile.data.RunStreamEvent
import io.openorcha.mobile.data.StoredContainer
import io.openorcha.mobile.data.TaskDto
import io.openorcha.mobile.data.TaskMessageDto
import io.openorcha.mobile.data.TurnDto
import io.openorcha.mobile.domain.Paging
import io.openorcha.mobile.domain.RunFeed
import io.openorcha.mobile.domain.RunFeedRow
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** A task that opens from here goes Back to here (row 256): the GitHub list and its two item pages. */
internal val GITHUB_ROUTES = setOf(AppRoute.GitHubHub, AppRoute.GitHubIssueDetail, AppRoute.GitHubPullDetail)

/** Owns task threads, agent detail loading, and close implications. */
internal interface TaskAndAgentDetailActions : OrchaViewModelAccess {
override fun openTask(taskId: String) {
    val now = _uiState.value
    // A task past the snapshot's 1000 rows is in the pages the Tasks tab read with "Load more".
    val task = now.snapshot?.tasks?.firstOrNull { it.id == taskId }
        ?: taskPages?.state?.value?.takeIf { it.containerId == now.selectedContainer?.id }
            ?.extra?.firstOrNull { it.id == taskId }
    // A task of "Depends on" can be in neither list: its page opens with what the server said about it.
    val need = if (task == null) now.taskNeeds?.tasks?.firstOrNull { it.taskId == taskId } else null
    val open = task ?: need?.let { TaskDto(id = it.taskId, title = it.title, status = it.status, partial = true) } ?: return
    cancelRunStream()
    _uiState.update {
        it.copy(
            route = AppRoute.TaskDetail, selectedTask = open, taskMessages = emptyList(),
            threadHasMore = false, threadNextBefore = null, threadNextBeforeId = null,
            taskRuns = emptyList(), error = null,
            taskReturnRoute = now.route.takeIf { r -> r in GITHUB_ROUTES },
            // Back on that item cannot show the task page it came from any more: it has this task now.
            githubReturnRoute = it.githubReturnRoute.takeIf { r -> r != AppRoute.TaskDetail && r != AppRoute.TaskThread },
        )
    }
    refreshSelectedTask()
    // Reads the project and looks for the whole task on the pages after the first 1000.
    if (need != null) refreshSelected()
}

override fun refreshSelectedTask() { loadSelectedTask() }

/** [refreshSelectedTask] that hands back its load, so a pull can wait for it (iPhone `.refreshable`). */
fun loadSelectedTask(): Job? {
    val selected = _uiState.value.selectedContainer ?: return null
    val task = _uiState.value.selectedTask ?: return null
    loadTaskNeeds(selected, task.id)
    return scope.launch {
        _uiState.update { it.copy(loading = true, error = null) }
        runCatching {
            // newest thread page only (issue 4) — older pages load on demand
            val messages = api.getTaskMessages(selected.baseUrl, task.id)
            val runs = api.getTaskRuns(selected.baseUrl, task.id).runs
            messages to runs
        }.onSuccess { (resp, runs) ->
            _uiState.update {
                it.copy(
                    taskMessages = resp.messages,
                    threadHasMore = resp.hasMore == true,
                    threadNextBefore = resp.nextBefore,
                    threadNextBeforeId = resp.nextBeforeId,
                    taskRuns = runs,
                    loading = false,
                )
            }
        }.onFailure { err ->
            _uiState.update { it.copy(loading = false, error = friendlyConnectionError(err)) }
        }
    }
}

/**
 * "Depends on" (row 499): the task list has no dependencies, this route has. The page does not wait for it.
 * A failed read changes nothing, so the last list stays; an answer for another task is dropped.
 */
private fun loadTaskNeeds(selected: StoredContainer, taskId: String) {
    scope.launch {
        val answer = runCatching { api.getCloseImplications(selected.baseUrl, taskId) }.getOrNull() ?: return@launch
        _uiState.update {
            if (it.selectedTask?.id == taskId && it.selectedContainer?.id == selected.id) it.copy(taskNeeds = TaskNeeds(taskId, answer.upstreamTasks)) else it
        }
    }
}

/** Issue 4: "Load earlier" — fetch the page before the oldest loaded message and prepend. */
fun loadEarlierMessages() {
    val selected = _uiState.value.selectedContainer ?: return
    val task = _uiState.value.selectedTask ?: return
    val before = _uiState.value.threadNextBefore ?: return
    val beforeId = _uiState.value.threadNextBeforeId
    if (_uiState.value.threadLoadingEarlier) return
    scope.launch {
        _uiState.update { it.copy(threadLoadingEarlier = true) }
        runCatching { api.getTaskMessages(selected.baseUrl, task.id, before = before, beforeId = beforeId) }
            .onSuccess { resp ->
                _uiState.update { st ->
                    st.copy(
                        taskMessages = Paging.prependOlder(st.taskMessages, resp.messages, ::messageKey),
                        threadHasMore = resp.hasMore == true,
                        threadNextBefore = resp.nextBefore,
                        threadNextBeforeId = resp.nextBeforeId,
                        threadLoadingEarlier = false,
                    )
                }
            }
            .onFailure { err ->
                _uiState.update { it.copy(threadLoadingEarlier = false, error = friendlyConnectionError(err)) }
            }
    }
}

fun openRequest(requestId: String) {
    val request = _uiState.value.snapshot?.requests?.firstOrNull { it.id == requestId } ?: return
    _uiState.update { it.copy(route = AppRoute.RequestDetail, selectedRequest = request, error = null) }
}

fun openAgent(agentId: String) {
    val agent = _uiState.value.snapshot?.agents?.firstOrNull { it.id == agentId } ?: return
    cancelRunStream()
    _uiState.update { it.copy(route = AppRoute.AgentDetail, selectedAgent = agent, agentRuns = emptyList(), models = emptyList(), error = null) }
    refreshAgentDetail()
}

override fun refreshAgentDetail() {
    val selected = _uiState.value.selectedContainer ?: return
    val agent = _uiState.value.selectedAgent ?: return
    scope.launch {
        _uiState.update { it.copy(loading = true, error = null, agentExtras = AgentExtras()) }
        // flow 09 §9: headless + resident runs merged, newest first. Runs land on their own
        // (iOS parity): a slow/failed models read, or a stale reply for another agent, must
        // never blank "Recent runs". Headless rows carry their full output, so the read
        // gets a longer timeout than the 8s default (it timed out on a slow device → 0 runs).
        runCatching {
            val headless = api.getAgentRecentRuns(selected.baseUrl, agent.id).runs
            val resident = runCatching { api.getResidentRuns(selected.baseUrl, agent.id).runs }.getOrDefault(emptyList())
            io.openorcha.mobile.domain.AgentControlsUx.mergeRuns(headless, resident)
        }.onSuccess { runs ->
            _uiState.update { if (it.selectedAgent?.id == agent.id) it.copy(agentRuns = runs, loading = false) else it }
        }.onFailure { err ->
            _uiState.update { if (it.selectedAgent?.id == agent.id) it.copy(loading = false, error = friendlyConnectionError(err)) else it }
        }
        runCatching { api.listModels(selected.baseUrl).models }.onSuccess { models -> _uiState.update { it.copy(models = models) } }
        // lazy sections — each best-effort, independent of the core fetch (flow 09 §states)
        val persona = runCatching { api.getPersona(selected.baseUrl, agent.id) }.getOrNull()
        val digest = runCatching { api.getDigest(selected.baseUrl, agent.id).digest }.getOrNull()
        val inbox = runCatching { api.getInbox(selected.baseUrl, agent.id).openRequests }.getOrNull()
        val outbox = runCatching { api.getOutbox(selected.baseUrl, agent.id).outgoingRequests }.getOrNull()
        _uiState.update {
            it.copy(
                agentExtras = AgentExtras(
                    persona = persona,
                    digest = digest,
                    inboxCount = inbox?.size,
                    inboxPreview = inbox?.firstOrNull()?.payload,
                    outboxOpen = outbox?.count { r -> r.status == "open" },
                    outboxAnswered = outbox?.count { r -> r.status == "answered" },
                ),
            )
        }
    }
}

/** Flow 05: fetch the close-implications preview before showing the destructive confirm. */
fun fetchCloseImplications() {
    val selected = _uiState.value.selectedContainer ?: return
    val task = _uiState.value.selectedTask ?: return
    scope.launch {
        val imp = runCatching { api.getCloseImplications(selected.baseUrl, task.id) }.getOrNull()
        val lines = io.openorcha.mobile.domain.CloseImplicationsUx.lines(imp)
        _uiState.update { it.copy(closeImplications = lines.ifEmpty { null }) }
    }
}

/** Flow 09: rename an agent (overflow → Details). PARTIAL update, human-gated. */
fun renameSelectedAgent(alias: String) = runHumanAction("Agent renamed") { selected, actor ->
    val agent = _uiState.value.selectedAgent ?: error("No agent selected")
    api.updateAgent(selected.baseUrl, agent.id, actor, alias, null)
    refreshSelected()
}

}
