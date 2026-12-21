package io.openorcha.mobile.domain

import io.openorcha.mobile.data.QaFindingDto
import io.openorcha.mobile.data.QaRequestDto
import io.openorcha.mobile.data.QaScenarioDto
import io.openorcha.mobile.data.QaTriageDto
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The rows of the Quality lists: finding groups, row words, tags and the status glyph keys (same as iOS). */
class QualityRowsTest {
    private fun finding(id: String, status: String = "open", severity: String = "major", platform: String? = "ios") =
        QaFindingDto(id = id, status = status, severity = severity, platform = platform, title = "Title $id")

    @Test
    fun `finding groups keep the order Needs a person, Untriaged, Decided and drop an empty group`() {
        val triage = QaTriageDto(
            untriaged = listOf(finding("u1"), finding("u2", platform = "android")),
            needsPerson = listOf(finding("n1", severity = "blocker")),
            decided = listOf(finding("d1", status = "filed")),
        )
        val all = QaRows.findingGroups(triage, QaFilters())
        assertEquals(listOf("Needs a person", "Untriaged", "Decided"), all.map { it.title })
        assertEquals(listOf(false, false, true), all.map { it.decided })

        val android = QaRows.findingGroups(triage, QaFilters(findingsPlatform = "android"))
        assertEquals(listOf("Untriaged"), android.map { it.title })
        assertEquals(listOf("u2"), android.single().rows.map { it.id })

        assertEquals(listOf("d1"), QaRows.findingGroups(triage, QaFilters(findingsStatus = "filed")).flatMap { it.rows }.map { it.id })
        assertEquals(listOf("n1"), QaRows.findingGroups(triage, QaFilters(findingsSeverity = "blocker")).flatMap { it.rows }.map { it.id })
        assertEquals(4, QaRows.triageTotal(triage))
    }

    @Test
    fun `triage is whole only under 100 rows in each of the two server reads`() {
        val ninetyNine = (1..99).map { finding("u$it") }
        assertTrue(QaRows.triageIsWhole(QaTriageDto(untriaged = ninetyNine)))
        assertFalse(QaRows.triageIsWhole(QaTriageDto(untriaged = ninetyNine + finding("u100"))))
        assertFalse(QaRows.triageIsWhole(QaTriageDto(needsPerson = ninetyNine.take(50), decided = ninetyNine.take(50))))
        assertTrue(QaRows.triageIsWhole(QaTriageDto(needsPerson = ninetyNine.take(50), decided = ninetyNine.take(49))))
    }

    @Test
    fun `finding row words`() {
        val now = 1_800_000_000_000L
        val threeHoursAgo = java.time.Instant.ofEpochMilli(now - 3 * 3_600_000L).toString()
        val open = finding("f1").copy(taskTitle = "QA explore: Sign-in screen", createdAt = threeHoursAgo)
        assertEquals(QaTag("Major", QaTone.Warn).word, QaRows.findingTag(open, decided = false).word)
        val line = QaRows.findingLine(open, decided = false, nowMs = now)
        assertTrue(line.startsWith("iOS · Sign-in screen · "), line)
        assertFalse(line.contains("ago"), line)
        assertEquals("iOS", QaRows.findingLine(open.copy(createdAt = null), decided = false, showSource = false, nowMs = now))

        val filed = finding("f2", status = "filed").copy(filedTaskTitle = "Fix the sign-in button")
        assertEquals("Filed as task", QaRows.findingTag(filed, decided = true).word)
        assertEquals("Task: Fix the sign-in button", QaRows.findingLine(filed, decided = true))
        assertEquals("Major", QaRows.findingLine(finding("f3", status = "dismissed"), decided = true))
        assertEquals("Finding", QaRows.findingTitle(QaFindingDto(id = "f4", title = " ")))
        assertEquals("Checkout", QaRows.shortTaskTitle("QA check: Checkout"))
        assertEquals("QA notes", QaRows.shortTaskTitle("QA notes"))
    }

    @Test
    fun `scenario row tags and line`() {
        val draft = QaScenarioDto(id = "s1", platform = "android", status = "draft", name = "Sign in", criteria = listOf("a", "b"))
        assertEquals(listOf("Android"), QaRows.scenarioTags(draft).map { it.word })
        assertEquals("2 criteria", QaRows.scenarioLine(draft))
        assertEquals("1 criterion", QaRows.scenarioLine(draft.copy(criteria = listOf("a"))))

        val paused = draft.copy(status = "paused", quarantinedAt = "2026-12-01T10:00:00Z", source = "authored")
        assertEquals(listOf("Paused", "Quarantined", "Android", "Written by a person"), QaRows.scenarioTags(paused).map { it.word })
        assertEquals("Scenario", QaRows.scenarioTitle(draft.copy(name = null)))
    }

    @Test
    fun `evidence header, criterion words, pictures and captions`() {
        val base = QaScenarioDto(id = "s1", platform = "ios", status = "draft", name = "Sign in", criteria = listOf("a", "b", "c"))
        assertEquals(null, QaRows.evidenceSummary(base))
        fun ev(i: Int?, status: String, frame: String? = null) = io.openorcha.mobile.data.QaEvidenceDto(criterionIndex = i, status = status, frameId = frame)
        val codeOnly = base.copy(evidence = listOf(ev(0, "code_only"), ev(1, "code_only")))
        assertEquals("code only", QaRows.evidenceSummary(codeOnly))
        val mixed = base.copy(
            evidence = listOf(ev(0, "verified", "fr-1"), ev(0, "verified", "fr-2"), ev(1, "unconfirmed", "fr-3"), ev(2, "code_only")),
            frames = listOf(io.openorcha.mobile.data.QaFrameRefDto(id = "fr-2"), io.openorcha.mobile.data.QaFrameRefDto(id = "fr-9")),
        )
        // Two verified rows of the same criterion count one time.
        assertEquals("1 of 3 verified on screen", QaRows.evidenceSummary(mixed))
        assertEquals("0 of 3 verified on screen", QaRows.evidenceSummary(base.copy(evidence = listOf(ev(0, "unconfirmed")))))
        assertEquals("verified on screen", QaRows.criterionEvidence(mixed, 0)?.word)
        assertEquals("unconfirmed", QaRows.criterionEvidence(mixed, 1)?.word)
        assertEquals("code only", QaRows.criterionEvidence(mixed, 2)?.word)
        assertEquals(null, QaRows.criterionEvidence(base, 0))
        assertEquals(listOf("fr-1", "fr-2", "fr-3", "fr-9"), QaRows.evidenceFrames(mixed))
        assertEquals("Criterion 2 · unconfirmed", QaRows.evidenceCaption(mixed, "fr-3"))
        assertEquals(null, QaRows.evidenceCaption(mixed, "fr-9"))
        assertEquals(listOf("Draft", "iOS"), QaRows.scenarioHeaderTags(base).map { it.word })
    }

    @Test
    fun `a retired or paused scenario says its state and when it was last updated`() {
        val now = 1_800_000_000_000L
        val twoDaysAgo = java.time.Instant.ofEpochMilli(now - 2 * 86_400_000L).toString()
        val retired = QaScenarioDto(id = "s1", platform = "ios", status = "retired", updatedAt = twoDaysAgo)
        val line = QaRows.scenarioStateLine(retired, now)
        assertTrue(line != null && line.startsWith("Retired · updated "), line.orEmpty())
        assertEquals("Paused", QaRows.scenarioStateLine(retired.copy(status = "paused", updatedAt = null), now))
        assertEquals(null, QaRows.scenarioStateLine(retired.copy(status = "draft"), now))
    }

    @Test
    fun `the draft screen title counts the draft in the loaded Drafts list`() {
        val a = QaScenarioDto(id = "a", platform = "ios", status = "draft")
        val b = QaScenarioDto(id = "b", platform = "ios", status = "draft")
        assertEquals("Draft 2 of 2", QaRows.draftScreenTitle(b, listOf(a, b)))
        assertEquals("Scenario", QaRows.draftScreenTitle(b, listOf(a)))
        assertEquals("Scenario", QaRows.draftScreenTitle(b, null))
        assertEquals("Scenario", QaRows.draftScreenTitle(b.copy(status = "validated"), listOf(a, b)))
        assertEquals("Scenario", QaRows.draftScreenTitle(null, listOf(a, b)))
        // Opened from a link: "Scenario", also while the Drafts list holds the draft (the designer's ruling).
        assertEquals("Scenario", QaRows.draftScreenTitle(b, listOf(a, b), fromList = false))
    }

    @Test
    fun `a request row says the time limit waits only when it waits on the person`() {
        val waiting = QaRequestDto(id = "r1", kind = "explore", platform = "ios", status = "requested")
        assertEquals(QaRules.WAITING_FOR_YOU_LINE, QaRows.requestLines(waiting).last())
        val planned = waiting.copy(approvedByAgentId = "a1")
        assertEquals(1, QaRows.requestLines(planned).size)
    }

    @Test
    fun `status glyph keys are the keys of the app's own glyph set`() {
        assertEquals(
            listOf("running", "completed", "failed", "cancelled", "orphaned", "unknown"),
            listOf("running", "done", "failed", "cancelled", "abandoned", "new_value").map(QaGlyph::session),
        )
        assertEquals(
            listOf("waiting", "running", "passed", "failed", "blocked", "cancelled", "unknown"),
            listOf("requested", "running", "passed", "failed", "blocked", "cancelled", "other").map(QaGlyph::request),
        )
        assertEquals(listOf("draft", "completed", "paused", "cancelled"), listOf("draft", "validated", "paused", "retired").map(QaGlyph::scenario))
        assertEquals(listOf("passed", "failed", "blocked", "pending"), listOf("pass", "fail", "blocked", "inconclusive").map(QaGlyph::verdict))
    }

    @Test
    fun `the Result row of an exploration run says the stop reason, else the finding count`() {
        fun run(status: String, stop: String? = null) = io.openorcha.mobile.data.QaSessionDto(id = "s1", kind = "explore", platform = "ios", status = status, stopReason = stop)
        assertEquals("No findings yet", QaRules.runResultWords(run("running"), 0))
        assertEquals("1 finding so far", QaRules.runResultWords(run("running"), 1))
        assertEquals("No findings", QaRules.runResultWords(run("done"), 0))
        assertEquals("3 findings", QaRules.runResultWords(run("done"), 3))
        assertEquals("Time limit reached", QaRules.runResultWords(run("done", stop = "Time limit reached"), 3))
    }

    @Test
    fun `a run link scrolls to a known part only`() {
        assertEquals("scenarios", QaRules.runScrollTarget(part = null, checkRun = true))
        assertEquals("findings", QaRules.runScrollTarget(part = "findings", checkRun = false))
        assertEquals("scenarios", QaRules.runScrollTarget(part = "scenarios", checkRun = false))
        assertEquals(null, QaRules.runScrollTarget(part = "steps", checkRun = false))
        assertEquals(null, QaRules.runScrollTarget(part = null, checkRun = false))
    }

    @Test
    fun `the waiting banner takes the open request of the run's agent to a person`() {
        fun ask(id: String, from: String?, to: String?, status: String = "open") =
            io.openorcha.mobile.data.RequestDto(id = id, status = status, payload = "Which account?", requesterId = from, targetId = to)
        val rows = listOf(
            ask("to-agent", from = "qa-1", to = "agent-2"),
            ask("answered", from = "qa-1", to = "human-1", status = "answered"),
            ask("other-agent", from = "dev-1", to = "human-1"),
            ask("mine", from = "qa-1", to = "human-1"),
            ask("any-person", from = "qa-1", to = null),
        )
        assertEquals("mine", QaRules.waitingAsk(rows, "qa-1", "human-1")?.id)
        assertEquals("any-person", QaRules.waitingAsk(rows.filter { it.id != "mine" }, "qa-1", "human-1")?.id)
        assertEquals(null, QaRules.waitingAsk(rows, "qa-9", "human-1"))
        assertEquals(null, QaRules.waitingAsk(rows, null, "human-1"))
    }

    @Test
    fun `run header line and the line of a finding inside its run`() {
        val now = java.time.Instant.parse("2026-01-10T12:00:00Z").toEpochMilli()
        val check = io.openorcha.mobile.data.QaSessionDto(id = "s1", kind = "check", platform = "android", status = "running", agentAlias = "Tester", startedAt = "2026-01-10T11:48:00Z")
        assertEquals("Tester · started 12m ago · 14 scenarios", QaRules.runHeaderLine(check, 14, now))
        assertEquals("Tester · started 12m ago", QaRules.runHeaderLine(check, 0, now))
        val explore = check.copy(kind = "explore", status = "done", agentAlias = null)
        assertEquals("12m ago", QaRules.runHeaderLine(explore, 14, now))
        assertEquals("Open · 2h ago", QaRows.runFindingLine(finding("f1").copy(createdAt = "2026-01-10T10:00:00Z"), now))
        assertEquals("Filed as task", QaRows.runFindingLine(finding("f2", status = "filed"), now))
    }
}
