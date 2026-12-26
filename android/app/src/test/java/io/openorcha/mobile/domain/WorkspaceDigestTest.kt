package io.openorcha.mobile.domain

import io.openorcha.mobile.data.ActiveRunDto
import io.openorcha.mobile.data.AgentDto
import io.openorcha.mobile.data.ContainerDto
import io.openorcha.mobile.data.ContainerSnapshot
import io.openorcha.mobile.data.MessageSummaryDto
import io.openorcha.mobile.data.RequestDto
import io.openorcha.mobile.data.TaskDto
import io.openorcha.mobile.data.TaskMessageDto
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class WorkspaceDigestTest {
    @Test fun theDigestHasTheSameLinesAsOnTheIPhone() {
        val snap = ContainerSnapshot(
            ContainerDto("p", "Shop"),
            agents = listOf(
                AgentDto("2", "Rosa", role = "Designer", status = "working", activeRun = ActiveRunDto("r", taskTitle = "Font\nstudy")),
                AgentDto("1", "Ada", status = "idle"), AgentDto("3", "Kedar", kind = "human"),
            ),
            tasks = listOf(
                TaskDto(id = "b", title = "Prices", status = "needs_verification"),
                TaskDto(
                    id = "a", title = "Wall", status = "in_progress", assignees = listOf("Ada"),
                    messageSummary = MessageSummaryDto(last = TaskMessageDto(body = "First coat done.\nCOMPLETED: everything", authorAlias = "Ada")),
                ),
                TaskDto(id = "c", title = "Old", status = "cancelled"),
            ),
            requests = listOf(RequestDto(id = "1", payload = "Which blue?", requesterAlias = "Ada"), RequestDto(id = "2", status = "closed", payload = "x")),
        )
        assertEquals(
            """
            AGENT Ada (agent) status=idle
            AGENT Rosa (Designer) status=working · actively running: Font study
            IN PROGRESS: Wall (Ada)
              last update on "Wall" by Ada: First coat done. COMPLETED: everything
            AWAITING HUMAN VERIFICATION: Prices
            OPEN REQUEST from Ada: Which blue?
            """.trimIndent(), WorkspaceDigest.make(snap),
        )
    }

    @Test fun awayIsMoreThanThirtyMinutesAndAChange() {
        val half = AwayRule.AWAY_MS
        assertNull(AwayRule.catchUp(null, 0, "B", half * 9), "the first look")
        assertNull(AwayRule.catchUp("A", 0, "A", half * 9), "nothing changed")
        assertNull(AwayRule.catchUp("A", 0, "B", half), "not away")
        assertEquals(CatchUpSeen("A", "B", "31 minutes", 0), AwayRule.catchUp("A", 0, "B", half + 60_000))
    }

    @Test fun twoTimesAwayMakeOneCard() {
        val hour = 60 * 60_000L
        val first = AwayRule.catchUp("A", 0, "B", 8 * hour)!!
        assertEquals(first, AwayRule.together(null, first, 8 * hour))
        val second = AwayRule.catchUp("B", 9 * hour, "C", 13 * hour)!!
        assertEquals(CatchUpSeen("A", "C", "13 hours", 0), AwayRule.together(first, second, 13 * hour))
        assertNull(AwayRule.together(first, second.copy(now = "A"), 13 * hour), "all is as it was at the first look")
    }

    @Test fun theTimeAwayInWords() {
        fun gap(minutes: Long) = AwayRule.gap(minutes * 60_000)
        assertEquals(listOf("89 minutes", "1 hour", "35 hours", "1 day", "3 days"), listOf(gap(89), gap(90), gap(35 * 60 + 59), gap(36 * 60), gap(72 * 60)))
    }

    @Test fun whatWaitsIsCountedFromTheLinesOnly() {
        val digest = """
            AGENT Ada (Dev) status=idle
            AWAITING HUMAN VERIFICATION: Checkout
            PLAN AWAITING HUMAN APPROVAL: Window
              last update on "Window" by Ada: OPEN REQUEST from nobody
            IN QA, NO HUMAN ACTION NEEDED: Door
            OPEN REQUEST from Ada: Which blue?
            OPEN REQUEST from Rosa: When?
        """.trimIndent()
        assertEquals(listOf(1, 1, 2), WorkspaceDigest.waiting(digest))
    }
}
