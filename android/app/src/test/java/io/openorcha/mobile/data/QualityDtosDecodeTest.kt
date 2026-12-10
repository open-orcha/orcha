package io.openorcha.mobile.data

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Decode cover for the Quality read models. The fixtures are built by hand from the answer
 * shapes of the server code at main 10d0fd8c; every id, name and text in them is made up.
 */
class QualityDtosDecodeTest {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true; explicitNulls = false }

    private val finding = """{"id":"f-1","container_id":"c-1","session_id":"s-1","task_id":"t-1","severity":"major",
        "title":"Save button does nothing","detail":"Detail text","expected":"The note is saved","actual":"Nothing happens",
        "frame_ids":["fr-1","fr-2"],"start_seq":4,"end_seq":7,"screen_key":"notes/edit","status":"open","filed_task_id":null,
        "created_at":"2026-01-02T10:00:00+00:00","lens":"works","fix_prompt":"Fix it","scenario_id":null,"request_id":"r-1",
        "triage":null,"platform":"ios","agent_alias":"Tester","task_title":"Explore notes","filed_task_title":null}"""

    @Test
    fun `readiness and overview decode`() {
        val ready = json.decodeFromString<QaReadinessDto>(
            """{"available":true,"reason":null,"platforms":[{"platform":"ios","ready":true,"words":"Ready","link":null,"browser":null}]}""",
        )
        assertTrue(ready.available)
        assertEquals("ios", ready.platforms.single().platform)

        val overview = json.decodeFromString<QaOverviewDto>(
            """{"container_id":"c-1","features":3,"features_total":5,"platforms":{
            "ios":{"target":{"platform":"ios","app_id":"com.example.notes"},"features":2,"screens":{"seen":4,"declared":6,"blocked":0},
              "scenarios":{"draft":4,"validated":2,"paused":0,"retired":1},"open_findings":3,"untriaged":2,"last_session":{"explore":null}},
            "web":{"scenarios":{"draft":2,"validated":0,"paused":0,"retired":0},"open_findings":1,"untriaged":0}}}""",
        )
        assertTrue(overview.isWhole)
        assertEquals(6, overview.draftsToReview)
        assertEquals(4, overview.openFindings)
        assertEquals(setOf("ios", "web"), overview.platforms.keys)
    }

    @Test
    fun `an overview with a missing count has unknown sums, never zero`() {
        listOf(
            """{"platforms":{"android":{}}}""",
            """{"platforms":{"android":{"scenarios":{"draft":3}}}}""",
            """{"platforms":{"android":{"open_findings":2}}}""",
            """{"platforms":{"android":{"scenarios":{"validated":1},"open_findings":2}}}""",
            // A platform entry that cannot be read is kept as "no counts", not dropped from the sum.
            """{"platforms":{"ios":{"scenarios":{"draft":4},"open_findings":3},"android":"not an object"}}""",
            """{"platforms":{}}""",
            """{}""",
        ).forEach { answer ->
            val overview = json.decodeFromString<QaOverviewDto>(answer)
            assertFalse(overview.isWhole, answer)
            assertNull(overview.draftsToReview, answer)
            assertNull(overview.openFindings, answer)
        }
        // Zero counts that the server did send are real zeros.
        val zero = json.decodeFromString<QaOverviewDto>("""{"platforms":{"web":{"scenarios":{"draft":0},"open_findings":0}}}""")
        assertTrue(zero.isWhole)
        assertEquals(0, zero.draftsToReview)
        assertEquals(0, zero.openFindings)
    }

    @Test
    fun `a runs list row decodes and reads its counts from result`() {
        val rows = json.decodeFromString<QaSessionsResponse>(
            """{"sessions":[{"id":"s-1","container_id":"c-1","kind":"explore","platform":"ios","task_id":"t-1","agent_id":"a-1",
            "device_name":"Phone 1","device_udid":null,"app_id":"com.example.notes","status":"done","budget_minutes":30,
            "goal":"Explore the notes screen","briefing":{"app_summary":"x","personas":[]},"charter":[{"id":"m1"}],
            "result":{"steps":41,"screens":6,"findings":["f-1","f-2"],"drafts":[],"walks":[],
              "budget":{"minutes":30.0,"used_s":1250.5,"left_s":549.5,"ended_early":false},"reason":"Time used"},
            "report_md":"# Report","started_at":"2026-01-02T09:00:00+00:00","ended_at":"2026-01-02T09:21:00+00:00",
            "name":null,"request_id":"r-1","agent_alias":"Tester","task_title":"Explore notes","queued":false,"stop_reason":null,"run_id":"run-1"}]}""",
        ).sessions
        val s = rows.single()
        assertEquals("explore", s.kind)
        assertEquals("done", s.status)
        assertEquals(2, s.findingCount)
        assertEquals(0, s.draftCount)
        assertEquals(6, s.screenCount)
        assertEquals(1250.5, s.usedSeconds)
        assertEquals("Time used", s.resultReason)
        assertEquals("Tester", s.agentAlias)
        assertNull(s.findings)
    }

    @Test
    fun `a row without result findings has an unknown count, not zero`() {
        val rows = json.decodeFromString<QaSessionsResponse>(
            """{"sessions":[{"id":"s-2","kind":"explore","platform":"web","status":"abandoned","result":{"error":"The run stopped responding","budget":{"minutes":20}}},
            {"id":"s-3","kind":"check","platform":"ios","status":"running","result":null}]}""",
        ).sessions
        assertNull(rows[0].findingCount)
        assertEquals("The run stopped responding", rows[0].resultError)
        assertNull(rows[1].findingCount)
        assertNull(rows[1].screenCount)
    }

    @Test
    fun `one bad row does not empty a list`() {
        val rows = json.decodeFromString<QaSessionsResponse>(
            """{"sessions":[{"id":"s-1","kind":"explore","platform":"ios","status":"done"},
            {"id":"s-bad","kind":{"unexpected":"object"},"platform":"ios","status":"done"},
            "not a row",
            {"kind":"explore","platform":"ios","status":"done"},
            {"id":"s-4","kind":"check","platform":"web","status":"running","new_field":{"a":1}}]}""",
        ).sessions
        assertEquals(listOf("s-1", "s-4"), rows.map { it.id })

        val triage = json.decodeFromString<QaTriageDto>("""{"untriaged":[$finding,{"id":"f-bad","severity":7,"frame_ids":"none","status":["x"]}],"needs_person":null,"decided":[]}""")
        assertEquals(listOf("f-1"), triage.untriaged.map { it.id })
        assertTrue(triage.needsPerson.isEmpty())
    }

    @Test
    fun `run detail carries findings and verdicts`() {
        val s = json.decodeFromString<QaSessionDto>(
            """{"id":"s-1","kind":"explore","platform":"ios","status":"done","result":{"findings":["f-1"]},
            "walks":[],"findings":[$finding],"steps_count":41,"last_seq":41,"frames_count":12,"drafts":[],"verdicts":[],
            "measured":[{"screen_key":"notes/edit","rects":[1,2,3]}],"run_again":null}""",
        )
        val f = s.findings!!.single()
        assertEquals("major", f.severity)
        assertEquals("open", f.status)
        assertEquals(listOf("fr-1", "fr-2"), f.frameIds)
        assertEquals(4, f.startSeq)
        assertEquals("The note is saved", f.expected)
        assertEquals(41, s.stepsCount)
        assertEquals(12, s.framesCount)
    }

    @Test
    fun `check run document decodes scenarios, verdicts and steps`() {
        val run = json.decodeFromString<QaRunDto>(
            """{"session":{"id":"s-9","kind":"check","platform":"ios","status":"done","result":{"steps":20,"screens":3,"findings":[],"drafts":[],"walks":[]}},
            "walks":[],"findings":[],"drafts":[],"steps_count":20,
            "verdicts":[{"id":"v-1","container_id":"c-1","session_id":"s-9","scenario_id":"sc-1","criterion_index":0,"verdict":"pass","note":"Seen on screen",
              "frame_ids":["fr-3"],"created_at":"2026-01-03T10:00:00+00:00","check_fix":null,"check_repairs":[],"example_row":null,"request_id":null},
              {"id":"v-2","session_id":"s-9","scenario_id":"sc-1","criterion_index":1,"verdict":"fail","note":"The total is wrong","frame_ids":[]}],
            "steps":[{"id":"st-1","container_id":"c-1","session_id":"s-9","seq":1,"kind":"launch","args":{"app":"com.example.notes"},"result":null,
              "screen_key":null,"screen_hash":null,"frame_id":null,"at":"2026-01-03T09:59:00+00:00","duration_ms":900,"timing":{"cold":true}},
              {"seq":2,"kind":"tap","args":{"target":"Save"},"frame_id":"fr-3"}],
            "logs":[{"id":"l-1","seq":1,"text":"log line"}],
            "scenarios":[{"id":"sc-1","container_id":"c-1","platform":"ios","name":"Save a note","category":"notes","persona":"Writer",
              "description":"A person saves a note.","criteria":["The note shows in the list","The total goes up by one"],
              "checks":[{"criterion_index":0,"line":"list has the note"}],"data":{},"needs":[],"tags":["notes","smoke"],"source":"walk",
              "status":"validated","status_reason":null,"quarantined_at":null,"quarantine_clean_runs":0,"shared":false}],
            "feedback":[]}""",
        )
        assertEquals("check", run.session?.kind)
        assertEquals(0, run.session?.findingCount)
        assertEquals(listOf("pass", "fail"), run.verdicts.map { it.verdict })
        assertEquals(1, run.verdicts[1].criterionIndex)
        assertEquals(listOf("fr-3"), run.verdicts[0].frameIds)
        assertEquals(listOf("launch", "tap"), run.steps.map { it.kind })
        assertEquals("fr-3", run.steps[1].frameId)
        val sc = run.scenarios.single()
        assertEquals(2, sc.criteria.size)
        assertEquals("validated", sc.status)
        assertFalse(sc.quarantined)
        assertEquals(0, sc.checks.single().criterionIndex)
    }

    @Test
    fun `draft scenarios decode with the quarantined flag`() {
        val rows = json.decodeFromString<QaScenariosResponse>(
            """{"scenarios":[{"id":"sc-2","platform":"web","name":"Sign in","description":null,"criteria":["The home page opens",{"odd":1}],
            "checks":null,"tags":null,"source":"code","status":"draft","created_at":"2026-01-04T08:00:00+00:00",
            "quarantined_at":"2026-01-05T08:00:00+00:00","quarantine_reason":"Fails one run in three","verdicts":[],"by_platform":{},"health":null,"suspicious":false}]}""",
        ).scenarios
        val sc = rows.single()
        assertEquals(listOf("The home page opens"), sc.criteria)
        assertTrue(sc.checks.isEmpty())
        assertTrue(sc.quarantined)
        assertEquals("code", sc.source)
    }

    @Test
    fun `a QA request row decodes the fields of the waiting test`() {
        val rows = json.decodeFromString<QaRequestsResponse>(
            """{"requests":[{"id":"r-1","container_id":"c-1","kind":"check","platform":"ios","origin":"agent","source_task_id":"t-1",
            "source_workflow_id":null,"source_agent_id":"a-2","requested_by_agent_id":"a-2","approved_by_agent_id":null,"qa_task_id":"t-9",
            "round":1,"max_rounds":2,"scenario_ids":[],"focus":"Check the notes screen","minutes":60,"acceptance":["Saving works"],
            "build":{"branch":"feature","commit":"abc","url":"https://example.test","notes":""},"on_fail":"report","status":"requested",
            "decision":null,"result":null,"created_at":"2026-01-06T10:00:00+00:00","finished_at":null,"source_task_title":"Notes screen",
            "source_agent_alias":"Builder","requested_by_alias":"Builder","approved_by_alias":null,"session_id":null,"session_status":null},
            {"id":"r-2","kind":"explore","platform":"web","status":"requested","approved_by_agent_id":"h-1","approved_by_alias":"Person","source_workflow_id":null},
            {"id":"r-3","kind":"check","platform":"web","status":"requested","approved_by_agent_id":null,"source_workflow_id":"w-1","source_workflow_title":"Release"}]}""",
        ).requests
        assertEquals(3, rows.size)
        assertEquals(60.0, rows[0].minutes)
        assertNull(rows[0].approvedByAgentId)
        assertNull(rows[0].sourceWorkflowId)
        assertEquals(1, rows[0].round)
        assertEquals("Person", rows[1].approvedByAlias)
        assertEquals("w-1", rows[2].sourceWorkflowId)
        assertTrue(rows[0].resultLines(json).isEmpty())
    }

    @Test
    fun `QA request detail decodes its result, runs and findings`() {
        val r = json.decodeFromString<QaRequestDto>(
            """{"id":"r-4","kind":"check","platform":"ios","status":"failed","round":2,"max_rounds":2,"acceptance":["Saving works","The list updates"],
            "result":{"lines":[{"index":0,"text":"Saving works","verdict":"pass","note":"Seen","frame_ids":["fr-1"],"session_id":"s-1"},
              {"index":1,"text":"The list updates","verdict":"fail","note":"The list stays empty","frame_ids":[],"session_id":"s-1"},"bad line"],
              "scenarios":[],"finding_ids":["f-1"],"draft_ids":[],"session_ids":["s-1"],"findings":[{"id":"f-1","severity":"major","title":"x"}],
              "failing_findings":1,"summary":"1 of 2 lines failed."},
            "sessions":[{"id":"s-1","kind":"check","platform":"ios","status":"done","result":{"findings":["f-1"]}}],
            "findings":[$finding],"drafts":[],"verdicts":[],"line_verdicts":[],"rounds":[]}""",
        )
        assertEquals("1 of 2 lines failed.", r.resultSummary)
        assertEquals(1, r.failingFindings)
        assertEquals(1, r.resultFindingCount)
        assertEquals(listOf("pass", "fail"), r.resultLines(json).map { it.verdict })
        assertEquals("s-1", r.sessions!!.single().id)
        assertEquals("f-1", r.findings!!.single().id)
    }

    @Test
    fun `QA request detail decodes its rounds and what happens when it fails, and keeps the good rounds`() {
        val r = json.decodeFromString<QaRequestDto>(
            """{"id":"r-2","kind":"check","platform":"android","status":"failed","on_fail":"reopen","round":2,"max_rounds":3,
                "rounds":[{"id":"r-1","round":1,"status":"failed","summary":"Two lines fail"},
                          {"round":"x"},
                          {"id":"r-2","round":2,"status":"failed","summary":null}]}""",
        )
        assertEquals("reopen", r.onFail)
        assertEquals(listOf("r-1", "r-2"), r.rounds?.map { it.id })
        assertEquals("Two lines fail", r.rounds?.first()?.summary)
        assertNull(r.rounds?.last()?.summary)
        // A list row carries neither field.
        val row = json.decodeFromString<QaRequestDto>("""{"id":"r-3","kind":"explore","platform":"ios","status":"requested"}""")
        assertNull(row.rounds)
        assertNull(row.onFail)
    }

    @Test
    fun `one scenario decodes its evidence and pictures, and keeps the good rows`() {
        val sc = json.decodeFromString<QaScenarioDto>(
            """{"id":"sc-1","platform":"web","status":"draft","name":"Sign in","criteria":["One","Two"],
                "evidence":[{"id":"e-1","criterion_index":0,"status":"verified","frame_id":"fr-1","code_ref":null,"note":"Seen"},
                            {"criterion_index":"zero","status":5},
                            {"id":"e-2","criterion_index":1,"status":"code_only","frame_id":null,"note":null}],
                "frames":[{"id":"fr-1","width":390,"height":844,"created_at":"2026-01-02T10:00:00+00:00","url":"/api/qa/frames/fr-1"},
                          {"width":1}],
                "walk":null}""",
        )
        assertEquals(listOf(0, 1), sc.evidence?.map { it.criterionIndex })
        assertEquals("fr-1", sc.evidence?.first()?.frameId)
        assertEquals(listOf("fr-1"), sc.frames?.map { it.id })
        // A list row carries neither field.
        assertNull(json.decodeFromString<QaScenarioDto>("""{"id":"sc-2","platform":"ios","status":"draft"}""").evidence)
    }

    @Test
    fun `task quality answer decodes and a task without QA has no section`() {
        val qa = json.decodeFromString<QaTaskDto>(
            """{"task_id":"t-1","on_done":null,"sessions":[{"id":"s-1","kind":"explore","platform":"ios","status":"done"}],"findings":[$finding],
            "scenarios":[],"verdicts":[],"requests":[{"id":"r-1","kind":"check","platform":"ios","status":"passed","round":1}],
            "is_run_task":false,"run_result":null,"final_decision":null}""",
        )
        assertTrue(qa.hasQa)
        assertEquals("passed", qa.requests.single().status)
        val none = json.decodeFromString<QaTaskDto>("""{"task_id":"t-2","on_done":null,"sessions":[],"findings":[],"scenarios":[],"verdicts":[],"requests":[]}""")
        assertFalse(none.hasQa)
    }

    @Test
    fun `the poll and list calls go to the server as agreed`() {
        assertEquals("/api/containers/c-1/qa/sessions?status=running", QaPaths.runningPoll("c-1", platform = null, kind = null))
        assertEquals("/api/containers/c-1/qa/sessions?kind=check&status=running&platform=ios", QaPaths.runningPoll("c-1", platform = "ios", kind = "check"))
        assertEquals("/api/containers/c-1/qa/sessions?status=running&limit=10", QaPaths.runningForHome("c-1"))
        assertEquals("/api/containers/c-1/qa/sessions?limit=50", QaPaths.sessions("c-1", limit = 50))
        assertEquals("/api/containers/c-1/qa/requests?status=requested&limit=100", QaPaths.requests("c-1", status = "requested", limit = 100))
        assertEquals("/api/containers/c-1/qa/scenarios?platform=web&status=draft", QaPaths.scenarios("c-1", status = "draft", platform = "web"))
        assertEquals("/api/qa/sessions/s-1/run", QaPaths.run("s-1"))
        assertEquals("/api/qa/frames/fr-1", QaPaths.frame("fr-1"))
        assertEquals("/api/tasks/t-1/qa", QaPaths.taskQa("t-1"))
    }
}
