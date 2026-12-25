package io.openorcha.mobile.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import io.openorcha.mobile.data.DeliverableDiffDto
import io.openorcha.mobile.data.DeliverableDto
import io.openorcha.mobile.data.DeliverableLimitsDto
import io.openorcha.mobile.data.DeliverableTextDto
import io.openorcha.mobile.data.OrchaApiClient
import io.openorcha.mobile.data.StoredContainer
import io.openorcha.mobile.data.getDeliverable
import io.openorcha.mobile.data.getDeliverableDiff
import io.openorcha.mobile.data.getDeliverableRaw
import io.openorcha.mobile.data.getDeliverableText
import io.openorcha.mobile.data.listDeliverables
import io.openorcha.mobile.data.uploadDeliverable
import io.openorcha.mobile.domain.DeliverablesUx
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** One picked file: its name, MIME type and a lazy byte reader (read off the main thread). */
class PendingUpload(val name: String, val mime: String, val read: () -> ByteArray?)

data class TaskDeliverablesState(
    val taskId: String? = null,
    /** false until the first answer; a 404 (an older server) keeps the section hidden */
    val available: Boolean = false,
    val loading: Boolean = false,
    val error: String? = null,
    val items: List<DeliverableDto> = emptyList(),
    val limits: DeliverableLimitsDto = DeliverableLimitsDto(),
    val uploading: Boolean = false,
    val uploadError: String? = null,
    val notice: String? = null,
)

/**
 * Task deliverables state, kept out of the shared view model (no `MainActivity` wiring): the
 * list, a human upload, and the on-demand reads the preview sheet makes. Reuses the process-wide
 * client from [TaskInsightsController] so auth and decoding match every other call.
 */
class TaskDeliverablesController(
    private val scope: CoroutineScope,
    private val api: OrchaApiClient = TaskInsightsController.sharedApi,
    /** Where a pick of files goes up. The app passes [uploadScope] so leaving the page or turning the phone does not stop it (iPhone: an unstructured `Task` on `AppModel`). */
    private val uploads: CoroutineScope = scope,
) {
    private val _state = MutableStateFlow(TaskDeliverablesState())
    val state: StateFlow<TaskDeliverablesState> = _state
    private var loadJob: Job? = null

    fun load(container: StoredContainer, taskId: String): Job {
        loadJob?.cancel()
        if (_state.value.taskId != taskId) _state.value = TaskDeliverablesState(taskId = taskId)
        _state.update { it.copy(loading = true) }
        return scope.launch {
            runCatching { api.listDeliverables(container.baseUrl, taskId) }
                .onSuccess { list ->
                    _state.update { it.copy(available = true, loading = false, error = null, items = list.deliverables, limits = list.limits) }
                }
                .onFailure { e ->
                    val status = TaskInsightsController.statusOf(e)
                    _state.update {
                        if (status == 404 && !it.available) it.copy(loading = false)
                        else it.copy(available = true, loading = false, error = if (it.items.isEmpty()) "Deliverables unavailable — ${TaskInsightsController.errorText(e).trimEnd('.')}." else null)
                    }
                }
        }.also { loadJob = it }
    }

    fun clearNotice() = _state.update { it.copy(notice = null) }

    /**
     * Uploads a pick of one or more files (iPhone `uploadDeliverables`): one request per file, in
     * order. A file that fails leaves its error (the last one shows) and the rest still go; the
     * toast counts the new and the unchanged files; the list reloads when any file went in.
     */
    fun upload(container: StoredContainer, taskId: String, files: List<PendingUpload>) {
        if (files.isEmpty()) return
        val actor = container.humanAgentId ?: run {
            _state.update { it.copy(uploadError = "Pairing is missing the human identity. Reconnect this Embodent first.") }
            return
        }
        val limits = _state.value.limits
        uploads.launch {
            // The same page can open another task while this batch runs (a goal crumb or a task
            // link keeps the task page): only touch the state while it still shows this task.
            fun mine(s: TaskDeliverablesState) = s.taskId == null || s.taskId == taskId
            _state.update { if (mine(it)) it.copy(uploading = true, uploadError = null) else it }
            var added = 0
            var unchanged = 0
            var error: String? = null
            for (f in files) {
                if (!DeliverablesUx.extensionAllowed(f.name, limits.allowedExtensions)) {
                    error = "Embodent can't attach “${f.name}”. Allowed: " + limits.allowedExtensions.joinToString(", ") { e -> ".$e" } + "."
                    continue
                }
                runCatching {
                    val bytes = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { f.read() }
                        ?: throw Unreadable()
                    if (limits.maxBytes > 0 && bytes.size > limits.maxBytes) throw TooLarge(limits.maxBytes)
                    api.uploadDeliverable(container.baseUrl, taskId, actor, f.name, f.mime, bytes)
                }.onSuccess { r ->
                    if (r.deduplicated) unchanged += 1 else added += 1
                }.onFailure { e ->
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    error = when (e) {
                        is TooLarge -> DeliverablesUx.tooLargeCopy(e.max)
                        is Unreadable -> "Couldn't read “${f.name}” from the phone."
                        else -> "Couldn't attach ${f.name} — " + TaskInsightsController.errorText(e).replaceFirstChar { c -> c.lowercase() }
                    }
                }
            }
            val any = added + unchanged > 0
            _state.update {
                if (!mine(it)) it
                else it.copy(uploading = false, uploadError = error, notice = if (any) DeliverablesUx.uploadNotice(added, unchanged) else it.notice)
            }
            if (any && mine(_state.value)) load(container, taskId)
        }
    }

    suspend fun detail(container: StoredContainer, taskId: String, id: String): Result<DeliverableDto> =
        runCatching { api.getDeliverable(container.baseUrl, taskId, id) }

    suspend fun text(container: StoredContainer, textUrl: String): Result<DeliverableTextDto> =
        runCatching { api.getDeliverableText(container.baseUrl, textUrl) }

    suspend fun raw(container: StoredContainer, rawUrl: String): ByteArray =
        api.getDeliverableRaw(container.baseUrl, rawUrl)

    suspend fun diff(container: StoredContainer, taskId: String, id: String, from: Int, to: Int): Result<DeliverableDiffDto> =
        runCatching { api.getDeliverableDiff(container.baseUrl, taskId, id, from, to) }

    /** The server's own wording for a failed read. */
    suspend fun describe(e: Throwable): String = TaskInsightsController.errorText(e)

    private class TooLarge(val max: Long) : Exception()
    private class Unreadable : Exception()

    companion object {
        /** Lives as long as the app, so a pick of files is not cut short by the page that started it. */
        val uploadScope: CoroutineScope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) }
    }
}

@Composable
fun rememberTaskDeliverables(): TaskDeliverablesController {
    val scope = rememberCoroutineScope()
    return remember { TaskDeliverablesController(scope, uploads = TaskDeliverablesController.uploadScope) }
}
