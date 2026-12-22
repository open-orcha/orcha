package io.openorcha.mobile.domain

/* When a task needs a person. One rule for the Home list and its badge, the project cards, the
   "Needs me" filter, the agent page and the task page (server: attention_counts.py). */

import io.openorcha.mobile.data.TaskDto

/** The status the app shows for a task that is finished but held while QA tests it. */
const val IN_QA = "in_qa"

/** Finished, and QA tests it now: nobody is asked for anything. */
val TaskDto.inQa: Boolean
    get() = status == "needs_verification" && qaHold?.state in setOf("waiting", "retry")

/** A person must verify the finished work. */
val TaskDto.needsVerify: Boolean
    get() = status == "needs_verification" && !inQa

/** A plan waits for a person. A task that runs by itself needs no plan approval. */
val TaskDto.needsPlanDecision: Boolean
    get() = status == "in_progress" && planMessage != null && planDecision == null && autonomy != "on"

val TaskDto.needsPerson: Boolean
    get() = needsVerify || needsPlanDecision

/** Why QA stopped and a person must decide; null when QA did not stop. */
val TaskDto.qaStoppedReason: String?
    get() = qaHold?.takeIf { status == "needs_verification" && it.state == "stopped" }
        ?.let { it.reason ?: "QA stopped before it passed this work." }

/** The status to draw and group by: [IN_QA] while QA holds the task, else the server's status. */
val TaskDto.shownStatus: String
    get() = if (waitsForPerson != null) "blocked" else if (inQa) IN_QA else status

/** What a blocked task waits for, in two words. */
val TaskDto.waitTag: String?
    get() = when (waitsForPerson?.reason) {
        "plan" -> "Approve plan"
        "question" -> "Answer question"
        "qa_stopped" -> "QA stopped"
        else -> null
    }
