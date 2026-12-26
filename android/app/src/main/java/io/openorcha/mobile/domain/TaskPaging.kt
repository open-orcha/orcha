package io.openorcha.mobile.domain

import io.openorcha.mobile.data.TaskDto

/**
 * Tasks past the snapshot's 1000-row cap (same rules on iPhone): the snapshot holds the
 * first rows, "Load more (N more)" reads the next [SERVER_PAGE] rows from
 * `GET /api/containers/{cid}/tasks`, and the two lists merge by task id.
 */
object TaskPaging {
    /** The paged route's largest page. */
    const val SERVER_PAGE = 100

    const val RETRY_LABEL = "Couldn't load more. Tap to retry."
    const val LOADING_LABEL = "Loading more tasks"

    /**
     * Snapshot rows first, then the extra page rows the snapshot does not hold. The snapshot
     * row wins for a task in both, because the 30-second poll is newer than an older page.
     */
    fun merge(snapshot: List<TaskDto>, extra: List<TaskDto>): List<TaskDto> {
        if (extra.isEmpty()) return snapshot
        val seen = HashSet<String>(snapshot.size + extra.size)
        snapshot.forEach { seen += it.id }
        val tail = extra.filter { seen.add(it.id) }
        return if (tail.isEmpty()) snapshot else snapshot + tail
    }

    /** A new page replaces the older copy of the same task in the kept pages. */
    fun addPage(kept: List<TaskDto>, page: List<TaskDto>): List<TaskDto> {
        val fresh = page.associateBy { it.id }
        return kept.filter { it.id !in fresh } + page.distinctBy { it.id }
    }

    /** Tasks the phone has not loaded yet; 0 on an older server without `task_total`. */
    fun remaining(taskTotal: Int?, loaded: Int): Int = taskTotal?.let { (it - loaded).coerceAtLeast(0) } ?: 0

    /** [named]: the row can stand above rows of another kind (Search), so it says what it loads. */
    fun loadMoreLabel(remaining: Int, named: Boolean = false): String = "Load more ${if (named) "tasks " else ""}($remaining more)"
}
