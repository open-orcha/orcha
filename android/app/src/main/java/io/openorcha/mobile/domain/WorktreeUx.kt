package io.openorcha.mobile.domain

import io.openorcha.mobile.data.WorktreeItemDto

/** Settings › Agent worktrees: the list and grace period (iPhone `ProjectLimitsUx` + `AgentWorktreesScreen`). */
object WorktreeUx {
    /** The server accepts 0 to 90 days (`WorktreeSettings.grace_days`). */
    val graceRange = 0..90

    fun clampGrace(n: Int): Int = n.coerceIn(graceRange)

    fun graceLabel(days: Int): String = "Grace period: $days ${if (days == 1) "day" else "days"}"

    fun stateLabel(s: String): String = when (s) {
        "clean" -> "Clean"
        "has-output" -> "Has output"
        "unmerged" -> "Unmerged commits"
        "in-use" -> "In use"
        "not-quorate" -> "Not an agent worktree"
        else -> s.replace('-', ' ').split(' ').joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
    }

    private val ORDER = mapOf("clean" to 0, "has-output" to 1, "unmerged" to 2, "in-use" to 3, "not-quorate" to 4)

    /** Clean first (what "Clean up now" removes), then by state, biggest first. */
    fun sorted(items: List<WorktreeItemDto>): List<WorktreeItemDto> =
        items.sortedWith(compareBy<WorktreeItemDto> { ORDER[it.state] ?: 9 }.thenByDescending { it.sizeBytes ?: 0L })

    /** "Atlas · Fix login · 12 MB · 3h ago" (iPhone `subtitle`). */
    fun subtitle(item: WorktreeItemDto, nowMs: Long = System.currentTimeMillis()): String {
        val parts = mutableListOf<String>()
        parts += item.agent ?: if (item.state == "not-quorate") "Not an agent worktree" else "—"
        when {
            !item.taskTitle.isNullOrEmpty() -> parts += item.taskTitle
            item.kind == "resident" -> parts += "Conversation"
            item.kind == "live" -> parts += "Live terminal"
        }
        item.sizeBytes?.let { parts += MetricsFormat.bytes(it) }
        MobileUx.agoLabel(item.lastActivityAt, nowMs)?.let { parts += it }
        return parts.joinToString(" · ")
    }

    const val NOT_REPORTED = "The notifier hasn't reported its worktrees yet — they show up once it runs (orcha up starts it)."
    const val NONE = "No agent worktrees — nothing to clean up."
    const val INTRO = "Agents work in their own git worktrees under .orcha-worktrees. Clean ones are removed automatically; output is attached to its task (or kept in .orcha/saved-output) before a worktree with output is removed; unmerged commits are never removed automatically."
    const val AUTO_TITLE = "Clean up agent worktrees automatically"
    const val AUTO_HELP = "Removes clean worktrees after each run and in an hourly sweep. Worktrees with output are kept for the grace period after their task ends."
    const val GRACE_HELP = "Days a worktree with output is kept after its task is completed or cancelled."
}
