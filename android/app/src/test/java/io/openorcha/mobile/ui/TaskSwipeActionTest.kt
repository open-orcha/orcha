package io.openorcha.mobile.ui

import io.openorcha.mobile.ui.screens.trailingTaskAction
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Parity row 142 (iOS TasksTabView trailing swipe): Verify first, else Review plan, only for writers. */
class TaskSwipeActionTest {
    @Test
    fun verifyComesBeforeReviewPlan() {
        assertEquals("Verify", trailingTaskAction(needsVerify = true, planWaiting = false, canWrite = true))
        assertEquals("Verify", trailingTaskAction(needsVerify = true, planWaiting = true, canWrite = true))
        assertEquals("Review plan", trailingTaskAction(needsVerify = false, planWaiting = true, canWrite = true))
    }

    @Test
    fun noActionWithoutWriteAccessOrWhenNothingWaits() {
        assertNull(trailingTaskAction(needsVerify = true, planWaiting = true, canWrite = false))
        assertNull(trailingTaskAction(needsVerify = false, planWaiting = false, canWrite = true))
    }
}
