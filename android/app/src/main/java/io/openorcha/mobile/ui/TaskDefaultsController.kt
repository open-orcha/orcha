package io.openorcha.mobile.ui

/* State of the project's settings for new tasks (Settings, "New tasks") and of the two switches
   on one task. Kept by the screen, not by a list row, so a save goes on when the row scrolls away. */

import io.openorcha.mobile.data.ProjectMembersResponse
import io.openorcha.mobile.data.TaskDefaultsChange
import io.openorcha.mobile.data.TaskDefaultsDto
import io.openorcha.mobile.data.WorkflowApiException
import io.openorcha.mobile.domain.ConnectionErrorCopy
import io.openorcha.mobile.domain.Access
import io.openorcha.mobile.domain.Grant
import io.openorcha.mobile.domain.ProjectAuthority
import io.openorcha.mobile.domain.TaskDefaultsUx
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** A question the person answers before a change is sent. */
sealed interface TaskDefaultsQuestion {
    /** The project has no QA agent: [change] goes again with the agent the person picks. */
    data class QaAgent(val change: TaskDefaultsChange) : TaskDefaultsQuestion

    /** Autonomy goes off: only for new tasks, or for the [count] open ones too? */
    data class OpenTasks(val count: Int) : TaskDefaultsQuestion
}

data class TaskDefaultsState(
    /** The server's values; null before the first answer. */
    val saved: TaskDefaultsDto? = null,
    val canEdit: Boolean = false,
    /** Why the rows are locked; null when they are open or the settings have not loaded. */
    val denial: String? = null,
    /** The first read failed (not a 404: an older server shows nothing). */
    val loadError: String? = null,
    /** The change on its way to the server; the rows show it at once. */
    val sending: TaskDefaultsChange? = null,
    val error: String? = null,
    val question: TaskDefaultsQuestion? = null,
) {
    val visible: Boolean get() = saved != null || loadError != null
    val shown: TaskDefaultsDto? get() = saved?.let { TaskDefaultsUx.withChange(it, sending) }
    val enabled: Boolean get() = canEdit && sending == null
}

class TaskDefaultsController(
    private val scope: CoroutineScope,
    private val actorId: String?,
    private val read: suspend () -> TaskDefaultsDto,
    private val members: suspend () -> ProjectMembersResponse?,
    private val write: suspend (TaskDefaultsChange) -> TaskDefaultsDto,
    private val onSaved: () -> Unit = {},
) {
    private val _state = MutableStateFlow(TaskDefaultsState())
    val state: StateFlow<TaskDefaultsState> = _state
    private var access = Access()
    private var roster: ProjectMembersResponse? = null

    /** The role can arrive or change after the settings loaded: the rows follow it. */
    fun actingAs(now: Access) {
        access = now
        _state.update { if (it.saved == null) it else it.withRole() }
    }

    private fun TaskDefaultsState.withRole(): TaskDefaultsState {
        val can = ProjectAuthority.can(access, roster, actorId, Grant.MANAGE_AUTONOMY)
        val why = ProjectAuthority.denial(access, Grant.MANAGE_AUTONOMY, "Changing these settings", TaskDefaultsUx.READ_ONLY)
        return copy(canEdit = can, denial = if (can) null else why ?: NO_PERSON)
    }

    fun load() {
        scope.launch {
            val people = async { runCatching { members() }.getOrNull() }
            attempt { read() }
                .onSuccess { d ->
                    roster = people.await()
                    _state.update { it.copy(saved = d, loadError = null).withRole() }
                }
                .onFailure { e ->
                    val older = (e as? WorkflowApiException)?.status == 404
                    _state.update { it.copy(loadError = if (older || it.saved != null) null else messageOf(e)) }
                }
        }
    }

    fun setAutonomy(on: Boolean) {
        val now = _state.value.saved ?: return
        if (!on && TaskDefaultsUx.asksAboutOpenTasks(now)) {
            _state.update { it.copy(question = TaskDefaultsQuestion.OpenTasks(now.openAutonomousTasks), error = null) }
        } else {
            send(TaskDefaultsUx.turnAutonomy(on))
        }
    }

    fun setSendToQa(on: Boolean) {
        val now = _state.value.saved ?: return
        if (!on && TaskDefaultsUx.qaLocked(now)) return
        send(TaskDefaultsChange(sendToQa = on))
    }

    fun setRounds(rounds: Int) {
        if (rounds in TaskDefaultsUx.ROUNDS_RANGE) send(TaskDefaultsChange(maxFailedQaRounds = rounds))
    }

    fun answerOpenTasks(alsoOpenTasks: Boolean) = send(TaskDefaultsUx.turnAutonomy(false, alsoOpenTasks))

    /** [agentId] null = create a QA agent. */
    fun answerQaAgent(agentId: String?) {
        val asked = _state.value.question as? TaskDefaultsQuestion.QaAgent ?: return
        send(asked.change.copy(qaAgentId = agentId, createQaAgent = agentId == null))
    }

    fun dismissQuestion() = _state.update { it.copy(question = null) }

    private fun send(change: TaskDefaultsChange) {
        if (!_state.value.enabled) return
        _state.update { it.copy(sending = change, error = null, question = null) }
        scope.launch {
            attempt { write(change) }
                .onSuccess { d ->
                    _state.update { it.copy(saved = d, sending = null) }
                    onSaved()
                }
                .onFailure { e ->
                    // The rows go back to the saved values: `sending` is what they showed.
                    val needsAgent = (e as? WorkflowApiException)?.code == TaskDefaultsUx.QA_AGENT_REQUIRED
                    _state.update {
                        if (needsAgent) it.copy(sending = null, question = TaskDefaultsQuestion.QaAgent(change))
                        else it.copy(sending = null, error = messageOf(e))
                    }
                }
        }
    }
}

data class TaskRunState(
    /** The value the person chose, until the task's own data shows it; null = show the task's value. */
    val autonomy: Boolean? = null,
    val sendToQa: Boolean? = null,
    val saving: Boolean = false,
    val error: String? = null,
)

/** The Autonomy and "Send to QA when finished" switches of one task. */
class TaskRunController(
    private val scope: CoroutineScope,
    private val writeAutonomy: suspend (Boolean) -> Unit,
    private val writeSendToQa: suspend (Boolean) -> Unit,
) {
    private val _state = MutableStateFlow(TaskRunState())
    val state: StateFlow<TaskRunState> = _state

    fun setAutonomy(on: Boolean, onSaved: () -> Unit) =
        save({ it.copy(autonomy = on) }, { it.copy(autonomy = null) }, onSaved) { writeAutonomy(on) }

    fun setSendToQa(on: Boolean, onSaved: () -> Unit) =
        save({ it.copy(sendToQa = on) }, { it.copy(sendToQa = null) }, onSaved) { writeSendToQa(on) }

    /** The task's own data arrived: show it again. */
    fun settleAutonomy() = _state.update { if (it.saving) it else it.copy(autonomy = null) }
    fun settleSendToQa() = _state.update { if (it.saving) it else it.copy(sendToQa = null) }

    private fun save(
        show: (TaskRunState) -> TaskRunState,
        revert: (TaskRunState) -> TaskRunState,
        onSaved: () -> Unit,
        write: suspend () -> Unit,
    ) {
        if (_state.value.saving) return
        _state.update { show(it).copy(saving = true, error = null) }
        scope.launch {
            attempt { write() }
                .onSuccess {
                    _state.update { it.copy(saving = false) }
                    onSaved()
                }
                .onFailure { e -> _state.update { revert(it).copy(saving = false, error = messageOf(e)) } }
        }
    }
}

private suspend fun <R> attempt(block: suspend () -> R): Result<R> = try {
    Result.success(block())
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Result.failure(e)
}

/** The server's own words when it answered, else why it could not be reached. */
private fun messageOf(e: Throwable): String =
    ((e as? WorkflowApiException)?.message?.takeIf { it.isNotBlank() } ?: ConnectionErrorCopy.friendly(e))
        .replaceFirstChar { it.uppercase() }
