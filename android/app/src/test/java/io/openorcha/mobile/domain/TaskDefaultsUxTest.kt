package io.openorcha.mobile.domain

import io.openorcha.mobile.data.QaOnDone
import io.openorcha.mobile.data.TaskDefaultsChange
import io.openorcha.mobile.data.TaskDefaultsDto
import io.openorcha.mobile.data.TaskDto
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The pair rule: Autonomy needs Send to QA, for the project and for one task. */
class TaskDefaultsUxTest {
    private val off = TaskDefaultsDto()
    private val qaOnly = TaskDefaultsDto(sendToQa = "on")
    private val both = TaskDefaultsDto(autonomy = "on", sendToQa = "on")
    private val task = TaskDto(id = "t", title = "t", status = "in_progress", autonomy = "on", autonomySource = "project")

    @Test
    fun autonomyOnTurnsOnBothInOneCall() {
        val change = TaskDefaultsUx.turnAutonomy(true)
        assertEquals(TaskDefaultsChange(autonomy = true, sendToQa = true), change)
        val shown = TaskDefaultsUx.withChange(off, change)
        assertTrue(shown.autonomyOn && shown.sendToQaOn)
        assertEquals(TaskDefaultsChange(autonomy = false), TaskDefaultsUx.turnAutonomy(false))
    }

    @Test
    fun sendToQaIsLockedOnlyWhileAutonomyIsOn() {
        assertTrue(TaskDefaultsUx.qaLocked(both))
        assertFalse(TaskDefaultsUx.qaLocked(qaOnly))
        assertFalse(TaskDefaultsUx.qaLocked(off))
    }

    @Test
    fun openTasksQuestion() {
        assertTrue(TaskDefaultsUx.asksAboutOpenTasks(both.copy(openAutonomousTasks = 2)))
        assertFalse(TaskDefaultsUx.asksAboutOpenTasks(both))
        assertFalse(TaskDefaultsUx.asksAboutOpenTasks(qaOnly.copy(openAutonomousTasks = 2)))
        assertEquals("Also 1 open task", TaskDefaultsUx.alsoOpenLabel(1))
        assertEquals("Also 4 open tasks", TaskDefaultsUx.alsoOpenLabel(4))
    }

    @Test
    fun taskQaIsLockedWhenItsAutonomyCameFromTheProject() {
        assertTrue(TaskRunRules.qaLocked(task, qaOn = true))
        assertFalse(TaskRunRules.qaLocked(task, qaOn = false)) // turning it on is always fine
        assertTrue(TaskRunRules.qaLocked(task.copy(autonomySource = "person"), qaOn = true))
        assertFalse(TaskRunRules.qaLocked(task.copy(autonomySource = null), qaOn = true))
        assertFalse(TaskRunRules.qaLocked(task.copy(autonomy = "off"), qaOn = true))
    }

    @Test
    fun whichSwitchesATaskHas() {
        val onDone = QaOnDone(supported = true)
        assertTrue(TaskRunRules.showsAutonomy(task))
        assertTrue(TaskRunRules.showsQa(task, onDone))
        assertFalse(TaskRunRules.showsAutonomy(task.copy(isRoot = true)))
        assertFalse(TaskRunRules.showsQa(task.copy(isRoot = true), onDone))
        assertTrue(TaskRunRules.showsAutonomy(task.copy(workflowId = "w")))
        assertFalse(TaskRunRules.showsQa(task.copy(workflowId = "w"), onDone))
        // older servers
        assertFalse(TaskRunRules.showsAutonomy(task.copy(autonomy = null)))
        assertFalse(TaskRunRules.showsQa(task, QaOnDone()))
        assertFalse(TaskRunRules.showsQa(task, null))
    }
}
