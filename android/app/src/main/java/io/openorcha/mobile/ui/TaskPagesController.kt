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
import kotlinx.coroutines.TimeoutCancellationException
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
 * the project changes ([bind]) or the person pulls to refresh ([reset]). The view model owns
 * one ([OrchaViewModelAccess.taskPages]), so the pages stay while a task or another screen is open.
 */
class TaskPagesController(
    private val scope: CoroutineScope,
    private val fetch: suspend (StoredContainer, Int) -> ContainerTaskPage = { c, offset ->
        TaskInsightsController.sharedApi.listContainerTasks(c.baseUrl, c.id, TaskPaging.SERVER_PAGE, offset)
    },
) {
    private val _state = MutableStateFlow(TaskPagesState())
    val state: StateFlow<TaskPagesState> = _state

    /** The last read (a "Load more" or a [reread]). Each read waits for the one before it. */
    private var job: Job? = null

    /** [bind] and [reset] add one: a read that started before them changes nothing when it ends. */
    private var generation = 0

    /** Another project drops the pages of the last one. */
    fun bind(containerId: String?) {
        if (_state.value.containerId != containerId) clear(containerId)
    }

    /** Pull to refresh: back to the snapshot rows only. */
    fun reset() = clear(_state.value.containerId)

    private fun clear(containerId: String?) {
        generation++
        job?.cancel()
        job = null
        _state.value = TaskPagesState(containerId = containerId)
    }

    /** Runs [block] after the read before it. `live()` is false from the moment [bind] or [reset] ran. */
    private fun startRead(block: suspend (live: () -> Boolean) -> Unit): Job {
        val mine = generation
        val before = job
        val next = scope.launch {
            before?.join()
            if (generation == mine) block { generation == mine }
        }
        job = next
        return next
    }

    /**
     * Reads the next page after the loaded rows ([snapshot] first, then the kept pages). One read at a time.
     *
     * A task can move from the snapshot rows into a page already read (it left in progress, and the server
     * sorts it later). The 30-second poll reads only the snapshot rows, so that task is in neither list, and
     * the next page would read the same rows again. So when a page brings no new task, the kept pages go and
     * the read starts again right after the snapshot rows.
     */
    fun loadMore(container: StoredContainer, snapshot: List<TaskDto>) {
        bind(container.id)
        if (_state.value.loading) return
        _state.update { it.copy(loading = true, failed = false) }
        startRead { live ->
            var kept = _state.value.extra
            var page = read(container, TaskPaging.merge(snapshot, kept).size)
            if (page != null && kept.isNotEmpty() && !bringsNewTask(page.tasks, snapshot, kept)) {
                kept = emptyList()
                page = read(container, snapshot.size)
            }
            if (!live()) return@startRead
            _state.update {
                if (page == null) it.copy(loading = false, failed = true)
                else it.copy(extra = TaskPaging.addPage(kept, page.tasks), loading = false)
            }
        }
    }

    /**
     * Reads the kept pages again, after the person changed something (iPhone `TaskPages.reread`).
     *
     * The 30-second poll reads only the snapshot rows, so a kept row is the copy from the moment its page
     * was read. This reads the same number of rows again, right after the snapshot rows, and replaces the
     * kept pages. When a page fails, the read stops: the rows it already has are used, the others keep
     * their old copy.
     *
     * Rows can move down (a new task in progress sorts in front), so the same number of rows can end before
     * the last kept task. The read then goes on, page by page, until each kept task is found again, at most
     * as many more pages as the kept range has. A kept task still not found keeps its old copy.
     *
     * [openTaskId] is looked for too, to the last page: finished tasks sort last, so a task that the person
     * just accepted on its page can be near the end of the list. This costs one request per 100 rows past the
     * snapshot, only after a write or a refresh, and only when the snapshot rows do not have the open task.
     * With no page read before, that search adds no rows to the Tasks tab.
     *
     * Returns the rows the server sent now, never an old copy. After [bind] or [reset] it writes nothing and
     * returns nothing, also when the read in flight failed. [container] must be the open project.
     */
    suspend fun reread(container: StoredContainer, snapshot: List<TaskDto>, openTaskId: String? = null): List<TaskDto> {
        bind(container.id)
        var answer = emptyList<TaskDto>()
        startRead { live ->
            val old = _state.value.extra
            val known = snapshot.mapTo(HashSet()) { it.id }
            val lost = (old.map { it.id } + listOfNotNull(openTaskId)).filterTo(HashSet()) { it !in known }
            val keptRows = TaskPaging.merge(snapshot, old).size - snapshot.size
            var pagesLeft = ((keptRows + TaskPaging.SERVER_PAGE - 1) / TaskPaging.SERVER_PAGE).coerceAtLeast(1)
            var rows = emptyList<TaskDto>()
            var offset = snapshot.size
            var more = true
            while (more) {
                val inKeptRange = offset < snapshot.size + keptRows
                if (!inKeptRange && (lost.isEmpty() || (pagesLeft-- <= 0 && openTaskId !in lost))) break
                val page = read(container, offset)
                if (!live()) return@startRead
                if (page == null) break
                rows = TaskPaging.addPage(rows, page.tasks)
                page.tasks.forEach { lost -= it.id }
                offset += page.tasks.size
                more = page.tasks.isNotEmpty() && page.hasMore != false
            }
            answer = rows
            if (old.isNotEmpty()) _state.update { it.copy(extra = rows + old.filter { t -> t.id in lost }) }
        }.join()
        return answer
    }

    private fun bringsNewTask(page: List<TaskDto>, snapshot: List<TaskDto>, kept: List<TaskDto>): Boolean {
        val known = HashSet<String>(snapshot.size + kept.size).apply {
            snapshot.forEach { add(it.id) }
            kept.forEach { add(it.id) }
        }
        return page.any { it.id !in known }
    }

    /** One page, or null when the read fails. A read that runs out of time is a failure too (the row shows Retry). */
    private suspend fun read(container: StoredContainer, offset: Int): ContainerTaskPage? = try {
        fetch(container, offset)
    } catch (_: TimeoutCancellationException) {
        null
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
}

@Composable
fun rememberTaskPages(): TaskPagesController {
    val scope = rememberCoroutineScope()
    return remember { TaskPagesController(scope) }
}
