package io.openorcha.mobile.domain

import io.openorcha.mobile.data.QaFindingDto
import io.openorcha.mobile.data.QaRequestDto
import io.openorcha.mobile.data.QaScenarioDto
import io.openorcha.mobile.data.QaSessionDto
import io.openorcha.mobile.data.QaTaskDto
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The Quality section of the task page: what shows per load state, and the words of its rows. */
class QualityTaskTest {
    private val json = Json { ignoreUnknownKeys = true }
    private fun request(id: String, createdAt: String, status: String = "passed") =
        QaRequestDto(id = id, kind = "check", platform = "ios", status = status, round = 1, maxRounds = 2, createdAt = createdAt)

    @Test
    fun `the section follows the load state`() {
        assertEquals(QaTaskSection.Skeleton, QaTaskRules.section(QaResource()))
        assertEquals(QaTaskSection.Failed, QaTaskRules.section(QaResource<QaTaskDto>(error = QaLoadError.Failed("HTTP 500"))))
        // An older Orcha without Quality, or an ended sign-in: no section.
        assertEquals(QaTaskSection.Hidden, QaTaskRules.section(QaResource<QaTaskDto>(error = QaLoadError.NotFound)))
        assertEquals(QaTaskSection.Hidden, QaTaskRules.section(QaResource<QaTaskDto>(error = QaLoadError.SignIn)))
        // A first load that cannot reach the laptop has nothing to keep: the error card.
        assertEquals(QaTaskSection.Failed, QaTaskRules.section(QaResource<QaTaskDto>(error = QaLoadError.Offline)))
        // A task without QA has no section.
        assertEquals(QaTaskSection.Hidden, QaTaskRules.section(QaResource(value = QaTaskDto(), loadedAtMs = 1)))
    }

    @Test
    fun `the rows are the newest request, else the newest run, and the drafts that wait`() {
        val older = request("r-old", "2026-01-01T10:00:00Z")
        val newer = request("r-new", "2026-01-02T10:00:00Z", status = "failed")
        val runs = listOf(QaSessionDto(id = "s-old", startedAt = "2026-01-01T09:00:00Z"), QaSessionDto(id = "s-new", startedAt = "2026-01-03T09:00:00Z"))
        val scenarios = listOf(QaScenarioDto(id = "a", status = "draft"), QaScenarioDto(id = "b", status = "validated"), QaScenarioDto(id = "c", status = "draft"))

        val withRequest = QaTaskRules.section(QaResource(value = QaTaskDto(requests = listOf(older, newer), sessions = runs, scenarios = scenarios), loadedAtMs = 1))
        assertEquals(QaTaskSection.Rows(request = newer, run = null, draftCount = 2, offline = false), withRequest)

        val runOnly = QaTaskRules.section(QaResource(value = QaTaskDto(sessions = runs), loadedAtMs = 1))
        assertEquals("s-new", (runOnly as QaTaskSection.Rows).run?.id)
        assertEquals(0, runOnly.draftCount)

        // Offline keeps the last loaded rows; any other failure wins over them.
        val held = QaResource(value = QaTaskDto(requests = listOf(newer)), loadedAtMs = 1)
        assertTrue((QaTaskRules.section(held.failed(QaLoadError.Offline)) as QaTaskSection.Rows).offline)
        assertEquals(QaTaskSection.Failed, QaTaskRules.section(held.failed(QaLoadError.Failed("HTTP 500"))))
        assertEquals(QaTaskSection.Hidden, QaTaskRules.section(held.failed(QaLoadError.NotFound)))

        // Findings alone give no row, so no section.
        assertEquals(QaTaskSection.Hidden, QaTaskRules.section(QaResource(value = QaTaskDto(findings = listOf(QaFindingDto(id = "f"))), loadedAtMs = 1)))
    }

    @Test
    fun `request line and result line`() {
        assertEquals("Check scenarios · iOS · Round 1 of 2", QaTaskRules.requestLine(request("r", "2026-01-01T10:00:00Z")))
        assertEquals("Explore · Android", QaTaskRules.requestLine(QaRequestDto(id = "r", kind = "explore", platform = "android")))

        val withLines = json.decodeFromString(
            QaRequestDto.serializer(),
            """{"id":"r1","kind":"check","platform":"ios","status":"failed","result":{"finding_ids":["f1","f2","f3"],
               "lines":[{"verdict":"pass"},{"verdict":"pass"},{"verdict":"fail"},{"verdict":"blocked"}]}}""",
        )
        assertEquals("3 findings · 2 pass · 1 fail", QaTaskRules.resultLine(withLines, null))

        // Without a count on the request, the task's findings that are not dismissed count.
        val plain = QaRequestDto(id = "r2", kind = "explore", platform = "ios", status = "passed")
        val qa = QaTaskDto(findings = listOf(QaFindingDto(id = "a", status = "open"), QaFindingDto(id = "b", status = "dismissed")))
        assertEquals("1 finding", QaTaskRules.resultLine(plain, qa))
        assertEquals("", QaTaskRules.resultLine(plain, QaTaskDto()))

        assertEquals("1 drafted scenario", QaTaskRules.draftsTitle(1))
        assertEquals("3 drafted scenarios", QaTaskRules.draftsTitle(3))
    }
}
