package io.openorcha.mobile.domain

import io.openorcha.mobile.data.QaRequestDto
import io.openorcha.mobile.data.QaRunDto
import io.openorcha.mobile.data.QaStepDto
import io.openorcha.mobile.data.QaSessionDto
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** QA status mapping (design README 6.2 item 2), the waiting test, counts, paging and the poll merge. */
class QualityUxTest {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true; explicitNulls = false }

    private fun session(id: String, status: String, startedAt: String, result: String? = null): QaSessionDto =
        json.decodeFromString("""{"id":"$id","kind":"explore","platform":"ios","status":"$status","started_at":"$startedAt"${result?.let { ""","result":$it""" } ?: ""}}""")

    @Test
    fun `session status words`() {
        assertEquals(QaTag("Running", QaTone.Info), QaStatus.session("running"))
        assertEquals(QaTag("Finished", QaTone.Ok), QaStatus.session("done"))
        assertEquals(QaTag("Failed", QaTone.Danger), QaStatus.session("failed"))
        assertEquals(QaTag("Stopped", QaTone.Muted), QaStatus.session("cancelled"))
        assertEquals(QaTag("Stopped responding", QaTone.Muted), QaStatus.session("abandoned"))
    }

    @Test
    fun `kind, platform, evidence, source and round words are the iOS words`() {
        assertEquals(listOf("Map", "Explore", "Draft", "Check"), listOf("map", "explore", "draft", "check").map(QaStatus::sessionKind))
        assertEquals(
            listOf("Map the app", "Explore", "Draft scenarios", "Check scenarios", "Triage"),
            listOf("map", "explore", "draft", "check", "triage").map(QaStatus::requestKind),
        )
        assertEquals(listOf("iOS", "Android", "Web", "—", "Tv os"), listOf("ios", "android", "web", null, "tv_os").map(QaStatus::platform))
        assertEquals(QaTag("verified on screen", QaTone.Ok), QaStatus.evidence("verified"))
        assertEquals(QaTag("unconfirmed", QaTone.Warn), QaStatus.evidence("unconfirmed"))
        assertEquals(QaTag("code only", QaTone.Muted), QaStatus.evidence("code_only"))
        assertEquals(QaTag("Written by a person", QaTone.Muted), QaStatus.scenarioSource("authored"))
        assertEquals(QaTag("Drafted from the code", QaTone.Violet), QaStatus.scenarioSource("generated"))
        assertEquals(QaTag("Drafted from a walk through the app", QaTone.Violet), QaStatus.scenarioSource("walk"))
        assertNull(QaStatus.scenarioSource("other"))
        assertEquals("Round 1 of 2", QaStatus.round(1, 2))
        assertEquals("Round 3", QaStatus.round(3, null))
        assertNull(QaStatus.round(null, 2))
    }

    @Test
    fun `a triage request that confirms a bug does not read as failed`() {
        assertEquals(QaTag("Bug confirmed", QaTone.Danger), QaStatus.request("failed", "triage"))
        assertEquals(QaTag("Nothing to fix", QaTone.Ok), QaStatus.request("passed", "triage"))
        assertEquals(QaTag("Failed", QaTone.Danger), QaStatus.request("failed", "check"))
        assertEquals(QaTag("Waiting", QaTone.Warn), QaStatus.request("requested", "triage"))
    }

    private fun request(id: String, status: String, createdAt: String = "2026-12-10T10:00:00+00:00", extra: String = ""): QaRequestDto =
        json.decodeFromString("""{"id":"$id","kind":"check","platform":"ios","status":"$status","minutes":60,"created_at":"$createdAt"$extra}""")

    @Test
    fun `request chips filter on the phone as the web does`() {
        val rows = listOf("requested", "running", "passed", "failed", "blocked", "cancelled").mapIndexed { i, st -> request("r$i", st) }
        fun ids(chip: QaRequestChip) = rows.filter(chip::matches).map { it.status }
        assertEquals(6, ids(QaRequestChip.All).size)
        assertEquals(listOf("requested", "running"), ids(QaRequestChip.Open))
        assertEquals(listOf("passed"), ids(QaRequestChip.Passed))
        assertEquals(listOf("failed", "blocked"), ids(QaRequestChip.Failed))
        assertEquals(listOf("All", "Open", "Passed", "Failed"), QaRequestChip.entries.map { it.label })
    }

    @Test
    fun `waiting on you counts one row per time limit and one row for all drafts`() {
        val newer = request("r-new", "requested", "2026-12-10T11:00:00+00:00")
        val older = request("r-old", "requested", "2026-12-10T09:00:00+00:00")
        val approved = request("r-ok", "requested", extra = ""","approved_by_agent_id":"h1"""")
        val waiting = QaRules.waitingRequests(listOf(newer, approved, older, request("r-run", "running")))
        assertEquals(listOf("r-old", "r-new"), waiting.map { it.id })
        assertEquals(3, QaRules.waitingCount(waiting, draftCount = 6))
        assertEquals(2, QaRules.waitingCount(listOf(older), draftCount = 6))
        assertEquals(0, QaRules.waitingCount(emptyList(), draftCount = 0))
        assertEquals("Check scenarios on iOS asks for 60 minutes", QaRules.timeLimitLine(older))
        assertEquals("Check scenarios on iOS asks for 20 minutes", QaRules.timeLimitLine(older.copy(minutes = null)))
        assertEquals("Check scenarios on iOS asks for no time limit", QaRules.timeLimitLine(older.copy(minutes = 0.0)))
        assertEquals("Check scenarios on iOS asks for 1 minute", QaRules.timeLimitLine(older.copy(minutes = 1.0)))
        assertEquals(listOf("20 minutes", "No limit", "45 minutes"), listOf(null, 0.0, 45.0).map { QaRules.timeLimitWords(older.copy(minutes = it)) })
    }

    @Test
    fun `drafts row words and the pill number guard`() {
        assertEquals("Review 1 draft scenario", QaRules.draftsRowTitle(1))
        assertEquals("Review 6 draft scenarios", QaRules.draftsRowTitle(6))
        assertEquals("iOS · Web", QaRules.draftsRowPlatforms(listOf("web", "ios")))
        assertEquals("iOS · Android · Web", QaRules.draftsRowPlatforms(setOf("android", "web", "ios", "tv")))
        // A number only when the held list is whole: fewer rows than the limit sent.
        assertEquals(5, QaRules.pillCount(shown = 5, held = 12, limit = 50))
        assertNull(QaRules.pillCount(shown = 5, held = 50, limit = 50))
        assertEquals(0, QaRules.pillCount(shown = 0, held = 0, limit = 50))
    }

    @Test
    fun `a tap on waiting on you opens the one request, else Requests, else Drafts`() {
        val one = listOf(request("r1", "requested"))
        val two = one + request("r2", "requested")
        assertEquals(QaWaitingTarget.Request("r1"), QaRules.waitingTarget(one, draftCount = 0))
        assertEquals(QaWaitingTarget.OpenRequests, QaRules.waitingTarget(one, draftCount = 4))
        assertEquals(QaWaitingTarget.OpenRequests, QaRules.waitingTarget(two, draftCount = 0))
        assertEquals(QaWaitingTarget.Drafts, QaRules.waitingTarget(emptyList(), draftCount = 1))
        assertEquals(QaWaitingTarget.Quality, QaRules.waitingTarget(emptyList(), draftCount = 0))
    }

    @Test
    fun `request title is the task, else the focus, else what was asked`() {
        assertEquals("Add paging to QA lists", QaRules.requestTitle(request("r", "passed", extra = ""","source_task_title":"Add paging to QA lists","focus":"f"""")))
        assertEquals("Sign-in", QaRules.requestTitle(request("r", "passed", extra = ""","source_task_title":" ","focus":"Sign-in"""")))
        assertEquals("Check scenarios on iOS", QaRules.requestTitle(request("r", "passed")))
    }

    @Test
    fun `steps to reproduce use the step text first and leave out screen, wait and note steps`() {
        val run: QaRunDto = json.decodeFromString(
            """{"session":{"id":"s1","kind":"check","platform":"android","status":"failed"},
                "findings":[{"id":"f1","severity":"major","status":"open","title":"Pair stays off","frame_ids":["fr1","fr2"],"start_seq":3,"end_seq":5},
                            {"id":"f2","severity":"minor","status":"open","title":"No range"},
                            {"id":"f3","severity":"minor","status":"open","title":"One step","start_seq":6}],
                "steps":[{"seq":2,"kind":"tap","args":{"target":"Before"}},
                         {"seq":3,"kind":"tap","args":{"target":{"spec":"e3","label":"Add","role":"Button"}}},{"seq":4,"kind":"screen"},{"seq":4,"kind":"wait","args":{"ms":500}},
                         {"seq":4,"kind":"note","result":"a note"},{"seq":5,"kind":"type","args":{"text":"hi"},"result":"Typed the code"},
                         {"seq":6,"kind":"type","args":{"text":"hi","target":{"spec":"e9","label":"Code"}}},{"seq":7,"kind":"launch"}]}""",
        )
        assertEquals(listOf("Tap \"Add\"", "Typed the code"), QaRules.reproSteps(run.findings[0], run.steps))
        assertEquals(emptyList(), QaRules.reproSteps(run.findings[1], run.steps))
        assertEquals(listOf("Type \"hi\" in \"Code\""), QaRules.reproSteps(run.findings[2], run.steps))
        assertEquals("Open the app", QaRules.stepLine(run.steps.last()))
        assertEquals("Tap \"Before\"", QaRules.stepLine(run.steps.first()))
    }

    @Test
    fun `a step names its target by the label of the target object`() {
        fun step(args: String): QaStepDto = json.decodeFromString("""{"seq":1,"kind":"tap","args":$args}""")
        // The server's shape: an object. Only the label reads as words.
        assertEquals("Tap \"Pair\"", QaRules.stepLine(step("""{"target":{"id":"pair","spec":"e12","label":"Pair","role":"Button"}}""")))
        // A screen reference or coordinates alone are not words.
        assertEquals("Tap", QaRules.stepLine(step("""{"target":{"spec":"e12"}}""")))
        assertEquals("Tap", QaRules.stepLine(step("""{"target":{"spec":"120,480","label":" "}}""")))
        // A plain text target is read too.
        assertEquals("Tap \"Save\"", QaRules.stepLine(step("""{"target":"Save"}""")))
    }

    @Test
    fun `finding, scenario, request and verdict words`() {
        assertEquals(listOf("Open", "Filed as task", "Dismissed"), listOf("open", "filed", "dismissed").map { QaStatus.finding(it).word })
        assertEquals(listOf("Draft", "Approved", "Paused", "Retired"), listOf("draft", "validated", "paused", "retired").map { QaStatus.scenario(it).word })
        assertEquals(
            listOf("Waiting", "Running", "Passed", "Failed", "Blocked", "Cancelled"),
            listOf("requested", "running", "passed", "failed", "blocked", "cancelled").map { QaStatus.request(it).word },
        )
        assertEquals(listOf("Pass", "Fail", "Blocked", "Inconclusive"), listOf("pass", "fail", "blocked", "inconclusive").map { QaStatus.verdict(it).word })
        assertEquals(QaTag("Quarantined", QaTone.Warn), QaStatus.QUARANTINED)
    }

    @Test
    fun `severity tags`() {
        assertEquals(QaTag("Blocker", QaTone.Danger), QaStatus.severity("blocker"))
        assertEquals(QaTag("Major", QaTone.Warn), QaStatus.severity("major"))
        assertEquals(QaTag("Minor", QaTone.Info), QaStatus.severity("minor"))
        assertEquals(QaTag("Trivial", QaTone.Muted), QaStatus.severity("trivial"))
        assertEquals(listOf(0, 1, 2, 3, 4), listOf("blocker", "major", "minor", "trivial", "cosmetic").map { QaStatus.severityRank(it) })
    }

    @Test
    fun `a value the app does not know keeps its own word, muted`() {
        assertEquals(QaTag("Cosmetic", QaTone.Muted), QaStatus.severity("cosmetic"))
        assertEquals(QaTag("Needs review", QaTone.Muted), QaStatus.request("needs_review"))
        assertEquals(QaTag("Unknown", QaTone.Muted), QaStatus.session(""))
    }

    @Test
    fun `a request waits on the person only when requested, not approved and not from a workflow`() {
        fun request(status: String, approvedBy: String? = null, workflow: String? = null) =
            QaRequestDto(id = "r", status = status, approvedByAgentId = approvedBy, sourceWorkflowId = workflow)
        assertTrue(QaRules.waitsOnPerson(request("requested")))
        assertFalse(QaRules.waitsOnPerson(request("requested", approvedBy = "person-1")))
        assertFalse(QaRules.waitsOnPerson(request("requested", workflow = "workflow-1")))
        assertFalse(QaRules.waitsOnPerson(request("running")))
        assertFalse(QaRules.waitsOnPerson(request("passed")))
    }

    @Test
    fun `finding words - unknown is not zero`() {
        assertEquals("No findings", QaRules.findingWords(0))
        assertEquals("1 finding", QaRules.findingWords(1))
        assertEquals("3 findings", QaRules.findingWords(3))
        assertNull(QaRules.findingWords(null))
    }

    @Test
    fun `a run row shows a part only when the row carries its number`() {
        fun row(kind: String, status: String, rest: String): QaSessionDto =
            json.decodeFromString("""{"id":"s","kind":"$kind","platform":"ios","status":"$status"$rest}""")
        assertEquals("2 findings", QaRules.sessionResultLine(row("explore", "running", ""","result":{"findings":["f1","f2"],"drafts":[]}""")))
        assertEquals("Stopped at the 20-minute time limit · 4 findings", QaRules.sessionResultLine(row("explore", "done", ""","stop_reason":"Stopped at the 20-minute time limit.","result":{"findings":["a","b","c","d"]}""")))
        assertEquals("No findings", QaRules.sessionResultLine(row("explore", "done", ""","result":{"findings":[]}""")))
        // A check run row never says "No findings": an empty list shows no count part.
        assertNull(QaRules.sessionResultLine(row("check", "done", ""","result":{"findings":[]}""")))
        assertEquals("3 findings", QaRules.sessionResultLine(row("check", "done", ""","result":{"findings":["a","b","c"]}""")))
        assertEquals("6 drafts", QaRules.sessionResultLine(row("draft", "done", ""","result":{"drafts":["x","y","z","w","v","u"]}""")))
        assertEquals("42 screens", QaRules.sessionResultLine(row("map", "done", ""","result":{"screens":42}""")))
        // No list in the answer: no count, never "No findings".
        assertNull(QaRules.sessionResultLine(row("check", "failed", ""","result":"not an object"""")))
        assertNull(QaRules.sessionResultLine(row("explore", "abandoned", ""","result":{"error":"stopped"}""")))
        // No "Running" word: the row's Running tag says it. No finding yet: no result line.
        assertNull(QaRules.sessionResultLine(row("explore", "running", "")))
        assertNull(QaRules.sessionResultLine(row("explore", "running", ""","result":{"findings":[],"drafts":[]}""")))
    }

    @Test
    fun `run row words follow the board`() {
        val now = java.time.Instant.parse("2026-12-10T10:12:00Z").toEpochMilli()
        val running: QaSessionDto = json.decodeFromString(
            """{"id":"s-run","kind":"explore","platform":"ios","status":"running","name":null,"goal":"Sign-in and pairing",
                "task_title":"QA explore: Sign-in and pairing","budget_minutes":20,"started_at":"2026-12-10T10:00:00+00:00","ended_at":null,
                "result":{"steps":12,"screens":3,"findings":["f1","f2"],"drafts":[],"budget":{"minutes":20.0,"used_s":720.0,"ended_early":false}}}""",
        )
        val stopped: QaSessionDto = json.decodeFromString("""{"id":"s-stop","kind":"explore","platform":"web","status":"done","started_at":"2026-12-10T07:00:00+00:00"}""")
        assertEquals("Explore · iOS · started 12m ago", QaRules.sessionMeta(running, now))
        assertEquals("Explore · Web · 3h ago", QaRules.sessionMeta(stopped, now))
        assertEquals("Sign-in and pairing", QaRules.sessionTitle(running))
        assertEquals("Explore on Web", QaRules.sessionTitle(stopped))
        assertEquals("12 of 20 min", QaRules.timeUsed(running, now))
        assertNull(QaRules.timeUsed(stopped.copy(startedAt = null), now))
    }

    @Test
    fun `request row line shows the result, else the round`() {
        val passed: QaRequestDto = json.decodeFromString(
            """{"id":"r1","kind":"check","platform":"ios","status":"passed","round":2,"max_rounds":2,
                "result":{"summary":"14 of 14 scenarios pass.","lines":[{"text":"a","verdict":"pass"},{"text":"b","verdict":"pass"}],"finding_ids":["f1"]}}""",
        )
        assertEquals("Check scenarios · iOS · 2 of 2 pass", QaRules.requestMeta(passed))
        assertEquals("Check scenarios · iOS · Round 1 of 2", QaRules.requestMeta(request("r", "requested", extra = ""","round":1,"max_rounds":2""")))
        assertEquals("Check scenarios · iOS · 3 findings", QaRules.requestMeta(request("r", "failed", extra = ""","result":{"finding_ids":["a","b","c"]}""")))
        assertEquals("Check scenarios · iOS", QaRules.requestMeta(request("r", "cancelled")))
    }

    @Test
    fun `tally and severity groups`() {
        assertEquals(QaTally(pass = 2, fail = 1, blocked = 0, inconclusive = 1), QaRules.tally(listOf("pass", "fail", "pass", "odd")))
        val findings = listOf("minor", "blocker", "odd", "major", "minor").mapIndexed { i, sev ->
            json.decodeFromString<io.openorcha.mobile.data.QaFindingDto>("""{"id":"f$i","severity":"$sev","status":"open"}""")
        }
        assertEquals(listOf("blocker", "major", "minor", "odd"), QaRules.bySeverity(findings).map { it.first })
        assertEquals(listOf("f0", "f4"), QaRules.bySeverity(findings)[2].second.map { it.id })
    }

    @Test
    fun `paging asks for 50 then 100 then 200`() {
        assertEquals(100, QaPaging.nextLimit(50, 50))
        assertEquals(200, QaPaging.nextLimit(100, 100))
        assertNull(QaPaging.nextLimit(200, 200))
        assertNull(QaPaging.nextLimit(50, 27))
        assertNull(QaPaging.nextLimit(100, 99))
        assertTrue(QaPaging.atMaximum(200, 200))
        assertFalse(QaPaging.atMaximum(200, 180))
        assertFalse(QaPaging.atMaximum(100, 100))
    }

    @Test
    fun `the poll runs only while a row is Running`() {
        assertTrue(QaRunsPoll.needed(listOf(session("a", "done", "2026-01-02T00:00:00Z"), session("b", "running", "2026-01-01T00:00:00Z"))))
        assertFalse(QaRunsPoll.needed(listOf(session("a", "done", "2026-01-02T00:00:00Z"))))
        assertFalse(QaRunsPoll.needed(emptyList()))
    }

    @Test
    fun `the poll answer replaces a known run by id`() {
        val current = listOf(session("b", "running", "2026-01-02T00:00:00Z"), session("a", "done", "2026-01-01T00:00:00Z"))
        val merged = QaRunsPoll.merge(current, listOf(session("b", "running", "2026-01-02T00:00:00Z", """{"findings":["f1"]}""")))
        assertEquals(listOf("b", "a"), merged.rows.map { it.id })
        assertEquals(1, merged.rows[0].findingCount)
        assertFalse(merged.reload)
    }

    @Test
    fun `a new run goes to its place by start time`() {
        val current = listOf(session("c", "running", "2026-01-03T00:00:00Z"), session("a", "done", "2026-01-01T00:00:00Z"))
        val merged = QaRunsPoll.merge(
            current,
            listOf(session("c", "running", "2026-01-03T00:00:00Z"), session("d", "running", "2026-01-04T00:00:00Z"), session("b", "running", "2026-01-02T00:00:00Z")),
        )
        assertEquals(listOf("d", "c", "b", "a"), merged.rows.map { it.id })
        assertFalse(merged.reload)
    }

    @Test
    fun `a run that left the answer asks for one list re-load`() {
        val current = listOf(session("b", "running", "2026-01-02T00:00:00Z"), session("a", "done", "2026-01-01T00:00:00Z"))
        val merged = QaRunsPoll.merge(current, emptyList())
        assertTrue(merged.reload)
        assertEquals(listOf("b", "a"), merged.rows.map { it.id })
    }
}
