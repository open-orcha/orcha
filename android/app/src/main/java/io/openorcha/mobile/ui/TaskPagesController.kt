package io.openorcha.mobile.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import io.openorcha.mobile.data.ContainerTaskPage
import io.openorcha.mobile.data.StoredContainer
import io.openorcha.mobile.data.TaskDto
import io.openorcha.mobile.data.listContainerTasks
import io.openorcha.mobile.domain.TaskPaging
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Extra task pages past the snapshot cap, for one project. */
data class TaskPagesState(
    val containerId: String? = null,
    /** Rows read with "Load more (N more)", kept across the 30-second polls. */
    val extra: List<TaskDto> = emptyList(),
    val loading: Boolean = false,
    /** The last page read failed: the row shows [TaskPaging.RETRY_LABEL]. */
    val failed: Boolean = false,
)

/**
 * Holds the pages the Tasks tab reads past the snapshot's 1000 rows. The pages stay until
 * the project changes ([bind]) or the person pulls to refresh ([reset]).
 */
class TaskPagesController(
    private val scope: CoroutineScope,
    private val fetch: suspend (StoredContainer, Int) -> ContainerTaskPage = { c, offset ->
        TaskInsightsController.sharedApi.listContainerTasks(c.baseUrl, c.id, TaskPaging.SERVER_PAGE, offset)
    },
) {
    private val _state = MutableStateFlow(TaskPagesState())
    val state: StateFlow<TaskPagesState> = _state
    private var job: Job? = null

    /** Another project drops the pages of the last one. */
    fun bind(containerId: String?) {
        if (_state.value.containerId == containerId) return
        job?.cancel()
        _state.value = TaskPagesState(containerId = containerId)
    }

    /** Pull to refresh: back to the snapshot rows only. */
    fun reset() {
        job?.cancel()
        _state.value = TaskPagesState(containerId = _state.value.containerId)
    }

    /** Reads the next page at [offset] (the count of loaded tasks). One read at a time. */
    fun loadMore(container: StoredContainer, offset: Int) {
        bind(container.id)
        if (_state.value.loading) return
        _state.update { it.copy(loading = true, failed = false) }
        job = scope.launch {
            val page = try {
                fetch(container, offset)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            _state.update {
                if (page == null) it.copy(loading = false, failed = true)
                else it.copy(extra = TaskPaging.addPage(it.extra, page.tasks), loading = false)
            }
        }
    }
}

@Composable
fun rememberTaskPages(): TaskPagesController {
    val scope = rememberCoroutineScope()
    return remember { TaskPagesController(scope) }
}
