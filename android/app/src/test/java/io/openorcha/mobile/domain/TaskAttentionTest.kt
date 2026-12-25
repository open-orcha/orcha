package io.openorcha.mobile.domain

import io.openorcha.mobile.data.ContainerDto
import io.openorcha.mobile.data.ContainerSnapshot
import io.openorcha.mobile.data.QaHoldDto
import io.openorcha.mobile.data.TaskDto
import io.openorcha.mobile.data.TaskMessageDto
import io.openorcha.mobile.ui.screens.homeTally
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The needs-you rule: a finished task that QA still tests asks nobody for anything. */
class TaskAttentionTest {
    private fun finished(id: String, hold: String? = null, reason: String? = null) =
        TaskDto(id = id, title = id, status = "needs_verification", qaHold = hold?.let { QaHoldDto(it, reason = reason) })

    private val plain = finished("plain")
    private val waiting = finished("waiting", "waiting")
    private val retry = finished("retry", "retry")
    private val stopped = finished("stopped", "stopped", "3 rounds failed")
    private val tasks = listOf(plain, waiting, retry, stopped)

    @Test
    fun onlyPlainAndStoppedTasksNeedThePerson() {
        val needs = OrchaSelectors.needsYou(ContainerSnapshot(ContainerDto(id = "c", name = "c"), tasks = tasks), humanId = null)
        assertEquals(listOf("plain", "stopped"), needs.verifications.map { it.id })
        assertEquals(2, needs.total)
        assertEquals(2, NeedsYouRows.build(needs, null).size)
        assertEquals(listOf("plain", "stopped"), MobileUx.needsMe(tasks).map { it.id })
        assertEquals("0 in progress · 2 to verify · 2 in QA · 0 blocked · 0 done", homeTally(tasks))
    }

    @Test
    fun heldTasksShowInQa() {
        assertEquals(listOf("needs_verification", IN_QA, IN_QA, "needs_verification"), tasks.map { it.shownStatus })
        assertEquals("in QA", MobileUx.statusCopy(waiting.shownStatus))
        assertTrue(MobileUx.taskGroupRank(IN_QA) in (MobileUx.taskGroupRank("needs_verification") + 1) until MobileUx.taskGroupRank("ready"))
        // The hold counts only on a finished task: after a failed round the work goes on.
        val fixing = TaskDto(id = "f", title = "f", status = "in_progress", qaHold = QaHoldDto("fixing", 1))
        assertEquals("in_progress", fixing.shownStatus)
        assertFalse(finished("x", "waiting").copy(status = "completed").inQa)
    }

    @Test
    fun stoppedShowsItsReason() {
        assertEquals("3 rounds failed", stopped.qaStoppedReason)
        assertEquals("QA stopped before it passed this work.", finished("s", "stopped").qaStoppedReason)
        assertNull(waiting.qaStoppedReason)
        assertNull(plain.qaStoppedReason)
    }

    @Test
    fun aTaskThatRunsByItselfNeedsNoPlanApproval() {
        val plan = TaskDto(id = "p", title = "p", status = "in_progress", planMessage = TaskMessageDto(body = "plan"))
        assertTrue(plan.needsPlanDecision)
        assertTrue(plan.copy(autonomy = "off").needsPlanDecision)
        assertFalse(plan.copy(autonomy = "on").needsPlanDecision)
    }

    @Test
    fun aTaskThatWaitsForAPersonIsBlocked() {
        val asks = TaskDto(id = "q", title = "x", status = "in_progress", waitsForPerson = io.openorcha.mobile.data.TaskWaitDto("question"))
        assertEquals("blocked", asks.shownStatus)
        assertEquals("Answer question", asks.waitTag)
        val free = asks.copy(waitsForPerson = null)
        assertEquals("in_progress", free.shownStatus)
        assertNull(free.waitTag)
        // A QA stop is one entry in the header's tally: blocked, not also "to verify".
        val stop = finished("s", "stopped").copy(waitsForPerson = io.openorcha.mobile.data.TaskWaitDto("qa_stopped"))
        assertEquals("1 in progress · 0 to verify · 2 blocked · 0 done", homeTally(listOf(asks, free, stop)))
    }

    // Row 156: the In QA card says what QA does now and how many rounds failed (iOS QaHoldUx).
    @Test
    fun qaHoldLineSaysWhatQaDoesNow() {
        assertEquals("QA tests this work. You have nothing to do now.", QaHoldUx.line(QaHoldDto("waiting")))
        assertEquals("QA tests this work. You have nothing to do now.", QaHoldUx.line(null))
        assertEquals("QA gave no result, so it tests this work again. You have nothing to do now.", QaHoldUx.line(QaHoldDto("retry")))
    }

    @Test
    fun qaFailedRoundsCountsOnlyFailedRounds() {
        assertNull(QaHoldUx.failedRounds(QaHoldDto("waiting", 0)))
        assertNull(QaHoldUx.failedRounds(null))
        assertEquals("1 failed round so far", QaHoldUx.failedRounds(QaHoldDto("waiting", 1)))
        assertEquals("3 failed rounds so far", QaHoldUx.failedRounds(QaHoldDto("retry", 3)))
    }
}
