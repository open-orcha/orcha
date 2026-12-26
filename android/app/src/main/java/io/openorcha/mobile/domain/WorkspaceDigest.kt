package io.openorcha.mobile.domain

import io.openorcha.mobile.data.ContainerSnapshot

/** The state of a project as short lines: what the model on the phone reads (iPhone: `WorkspaceDigest`). */
object WorkspaceDigest {
    fun make(snap: ContainerSnapshot): String = buildList {
        snap.agents.filter { it.kind == "ai" }.sortedBy { it.alias }.forEach { a ->
            val doing = a.activeRun?.let { " · actively running: ${one(it.taskTitle ?: it.wakeEvent ?: "a wake", 160)}" }
                ?: a.currentTask?.title?.let { " · current task: ${one(it, 160)}" }.orEmpty()
            add("AGENT ${a.alias} (${one(a.role ?: "agent", 60)}) status=${a.status ?: "idle"}$doing")
        }
        snap.tasks.sortedBy { it.id }.forEach { t ->
            val title = one(t.title, 160)
            when (t.status) {
                "needs_verification" -> add(if (t.inQa) "IN QA, NO HUMAN ACTION NEEDED: $title" else "AWAITING HUMAN VERIFICATION: $title")
                "in_progress" ->
                    if (t.needsPlanDecision) add("PLAN AWAITING HUMAN APPROVAL: $title")
                    else add("IN PROGRESS: $title (${t.assignees.firstOrNull() ?: "unassigned"})")
                "blocked", "failed" -> add("BLOCKED: $title")
                "completed" -> add("COMPLETED: $title")
            }
            t.messageSummary?.last?.let { m ->
                add("  last update on \"${one(t.title, 40)}\" by ${m.authorAlias ?: "system"}: ${one(m.body, 160)}")
            }
        }
        snap.requests.filter { it.status == "open" }.sortedBy { it.id }.forEach { r ->
            add("OPEN REQUEST from ${r.requesterAlias ?: "agent"}: ${one(r.payload, 120)}")
        }
    }.joinToString("\n")

    /** How many tasks to verify, plans and requests a digest names. */
    fun waiting(digest: String): List<Int> = digest.lines().let { lines ->
        listOf("AWAITING HUMAN VERIFICATION: ", "PLAN AWAITING HUMAN APPROVAL: ", "OPEN REQUEST from ").map { w -> lines.count { it.startsWith(w) } }
    }

    /** One line, so that a text with line breaks cannot look like a line of the digest. */
    private fun one(text: String, longest: Int): String = text.trim().replace(Regex("""\s+"""), " ").take(longest)
}

/** What the person saw at the last look ([since]), and how long ago that was. */
data class CatchUpSeen(val before: String, val now: String, val gap: String, val since: Long = 0)

/** "While you were away" (iPhone: `AppModel.noteSeen`). */
object AwayRule {
    const val AWAY_MS = 30 * 60_000L

    /** Away = the last look is more than 30 minutes ago and the project changed since then. */
    fun catchUp(seen: String?, seenAt: Long, digest: String, now: Long): CatchUpSeen? =
        if (seen == null || seen == digest || now - seenAt <= AWAY_MS) null else CatchUpSeen(seen, digest, gap(now - seenAt), seenAt)

    /** Away again while the card of the first time is still open: one card for all that changed since the first look. Null = it is as it was. */
    fun together(open: CatchUpSeen?, away: CatchUpSeen, now: Long): CatchUpSeen? = when {
        open == null -> away
        open.before == away.now -> null
        else -> open.copy(now = away.now, gap = gap(now - open.since))
    }

    fun gap(ms: Long): String {
        val minutes = ms / 60_000
        val hours = minutes / 60
        return when {
            minutes < 90 -> "$minutes minutes"
            hours < 36 -> count(hours, "hour")
            else -> count(hours / 24, "day")
        }
    }

    private fun count(n: Long, word: String) = if (n == 1L) "1 $word" else "$n ${word}s"
}
