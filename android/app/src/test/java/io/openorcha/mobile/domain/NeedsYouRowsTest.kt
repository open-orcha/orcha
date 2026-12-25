package io.openorcha.mobile.domain

import io.openorcha.mobile.data.QaRequestDto
import io.openorcha.mobile.data.RequestDto
import io.openorcha.mobile.data.TaskDto
import io.openorcha.mobile.data.WorkflowDetailDto
import kotlinx.serialization.json.Json
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The one Needs you list: its size is the Home tab badge and the section count. */
class NeedsYouRowsTest {
    private val json = Json { ignoreUnknownKeys = true }

    private val needs = NeedsYou(
        planApprovals = listOf(TaskDto(id = "t-plan", title = "Plan the release")),
        verifications = listOf(TaskDto(id = "t-verify", title = "Check the build")),
        requests = listOf(RequestDto(id = "rq-1")),
    )

    private val waiting = listOf(
        QaRequestDto(id = "qa-old", kind = "check", platform = "ios", status = "requested", createdAt = "2026-12-10T08:00:00+00:00"),
        QaRequestDto(id = "qa-new", kind = "explore", platform = "web", status = "requested", createdAt = "2026-12-10T11:00:00+00:00"),
    )

    @Test
    fun qaRowsComeFirstThenPlansVerifiesRequestsAndWorkflowRowsLast() {
        val waitingWorkflow: WorkflowDetailDto = json.decodeFromString(
            """{"id":"wf-1","title":"Release","owner_human_id":"me","tasks":[{"id":"t-9","title":"Review the notes","awaiting_loop_decision":"missing_outcome"}]}""",
        )
        val quietWorkflow: WorkflowDetailDto = json.decodeFromString("""{"id":"wf-2","title":"Quiet","tasks":[{"id":"t-8","title":"Build"}]}""")
        val qa = QaHomeData(available = true, draftCount = 4, draftPlatforms = listOf("ios", "web"), waitingRequests = waiting)

        val rows = NeedsYouRows.build(needs, qa, listOf(waitingWorkflow, quietWorkflow), "me")

        assertEquals(
            listOf("qa-request:qa-old", "qa-request:qa-new", "qa-drafts", "plan:t-plan", "verify:t-verify", "request:rq-1", "workflow:wf-1"),
            rows.map { it.key },
        )
        // The Home card's "Waiting on you" number is the number of QA rows in this list.
        assertEquals(qa.waitingCount, rows.count { it is NeedsYouRow.QaTimeLimit || it is NeedsYouRow.QaDrafts })
        val decision = rows.last() as NeedsYouRow.WorkflowDecision
        assertTrue(decision.title.startsWith("Review the notes was accepted without an outcome"))
        assertEquals(NeedsYouRow.QaDrafts(4, listOf("ios", "web")), rows[2])
    }

    @Test
    fun draftsCountAsOneRowAndNoDraftsAddNoRow() {
        val many = NeedsYouRows.build(NeedsYou(emptyList(), emptyList(), emptyList()), QaHomeData(available = true, draftCount = 12))
        assertEquals(listOf("qa-drafts"), many.map { it.key })
        val none = NeedsYouRows.build(NeedsYou(emptyList(), emptyList(), emptyList()), QaHomeData(available = true, draftCount = 0))
        assertTrue(none.isEmpty())
    }

    @Test
    fun withoutQualityDataTheListHasNoQaRow() {
        assertEquals(listOf("plan:t-plan", "verify:t-verify", "request:rq-1"), NeedsYouRows.build(needs, null).map { it.key })
        // Quality not set up on the laptop: its numbers are not shown, so they add no row.
        val notSetUp = QaHomeData(available = false, draftCount = 3, waitingRequests = waiting)
        assertEquals(3, NeedsYouRows.build(needs, notSetUp).size)
    }

    @Test
    fun needsYouWordsForQaRows() {
        assertEquals("Check scenarios on iOS asks for 20 minutes", QaRules.timeLimitLine(waiting[0]))
        assertEquals("Review 4 draft scenarios", QaRules.draftsRowTitle(4))
        assertEquals("iOS · Web", QaRules.draftsRowPlatforms(listOf("web", "ios")))
    }
}
