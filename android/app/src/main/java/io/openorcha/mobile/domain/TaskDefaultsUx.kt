package io.openorcha.mobile.domain

/* Pure rules and words of "New tasks" in Settings and of the two switches on a task
   (unit-tested). The pair rule: Autonomy needs Send to QA. */

import io.openorcha.mobile.data.QaOnDone
import io.openorcha.mobile.data.TaskDefaultsChange
import io.openorcha.mobile.data.TaskDefaultsDto
import io.openorcha.mobile.data.TaskDto

object TaskDefaultsUx {
    const val SECTION = "New tasks"
    const val AUTONOMY = "Autonomy"
    const val AUTONOMY_LINE =
        "New tasks run by themselves, from your request to completion: no plan approval, no verification. QA tests the work."
    const val SEND_TO_QA = "Send to QA"
    const val SEND_TO_QA_LINE = "Every new task goes to QA when its agent finishes it."
    const val PAIR_LINE = "Autonomy needs Send to QA."
    const val ROUNDS = "Failed QA rounds"
    const val ROUNDS_LINE = "A task stops and asks you after this many failed rounds."
    const val READ_ONLY = "Only the project owner or someone allowed to manage autonomy can change these settings."
    const val NO_QA_AGENT = "This project has no QA agent."
    const val QA_AGENT_REQUIRED = "qa_agent_required"

    val ROUNDS_RANGE = 1..10

    /** Autonomy ON always asks for Send to QA in the same call, so the server never sees half a pair. */
    fun turnAutonomy(on: Boolean, alsoOpenTasks: Boolean = false): TaskDefaultsChange =
        if (on) TaskDefaultsChange(autonomy = true, sendToQa = true)
        else TaskDefaultsChange(autonomy = false, alsoOpenTasks = alsoOpenTasks)

    /** Send to QA cannot be turned off while Autonomy is on. */
    fun qaLocked(d: TaskDefaultsDto): Boolean = d.autonomyOn && d.sendToQaOn

    /** Autonomy OFF asks about the open tasks that still run by themselves. */
    fun asksAboutOpenTasks(d: TaskDefaultsDto): Boolean = d.autonomyOn && d.openAutonomousTasks > 0

    fun alsoOpenLabel(count: Int): String = if (count == 1) "Also 1 open task" else "Also $count open tasks"

    fun openTasksLine(count: Int): String =
        if (count == 1) "1 open task still runs by itself." else "$count open tasks still run by themselves."

    /** What the rows show while a change is on its way to the server. */
    fun withChange(d: TaskDefaultsDto, c: TaskDefaultsChange?): TaskDefaultsDto = if (c == null) d else d.copy(
        autonomy = c.autonomy?.let { if (it) "on" else "off" } ?: d.autonomy,
        sendToQa = c.sendToQa?.let { if (it) "on" else "off" } ?: d.sendToQa,
        maxFailedQaRounds = c.maxFailedQaRounds ?: d.maxFailedQaRounds,
    )
}

object TaskRunRules {
    const val QA = "Send to QA when finished"
    const val QA_PAIR_LINE = "Autonomy needs Send to QA. Turn off Autonomy first."
    const val OWNER_ONLY = "Only the project owner can change Autonomy."
    const val FINISHED = "This task is finished, so these settings no longer change."

    fun autonomyLine(on: Boolean): String =
        if (on) "This task runs by itself" else "You approve the plan and the finished work"

    fun finished(task: TaskDto): Boolean = task.status == "completed" || task.status == "cancelled"

    /** Not on the root task, and not on a server that sends no autonomy. */
    fun showsAutonomy(task: TaskDto): Boolean = !task.isRoot && task.autonomy != null

    /** Not on the root task or a workflow's task: a workflow has its own QA steps. */
    fun showsQa(task: TaskDto, onDone: QaOnDone?): Boolean =
        !task.isRoot && task.workflowId == null && onDone?.supported == true

    /** The pair rule on one task: Autonomy brought Send to QA with it (from the project, a
     *  person's switch or the task it helps), and the task still runs by itself. */
    fun qaLocked(task: TaskDto, qaOn: Boolean): Boolean =
        qaOn && task.autonomy == "on" && task.autonomySource != null && !finished(task)
}
