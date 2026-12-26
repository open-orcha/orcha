package io.openorcha.mobile.domain

import io.openorcha.mobile.data.WorkflowDetailDto
import io.openorcha.mobile.data.WorkflowProofDto
import io.openorcha.mobile.data.WorkflowStepKind
import io.openorcha.mobile.data.WorkflowWrites
import io.openorcha.mobile.data.WorkflowPrepareBody
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Workflow rows 414 to 434, 466 and 467, and the step types of PR #486. */
class WorkflowRulesTest {
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false; coerceInputValues = true }

    private fun wf(tasks: String, more: String = ""): WorkflowDetailDto = json.decodeFromString(
        """{"id":"w","owner_human_id":"me","semantics_version":2,"capability":{"workflow_human_write":true}$more,"tasks":[$tasks]}""",
    )

    private fun prepared(id: String, more: String = "") = """{"id":"$id","title":"$id","status":"not_ready","preparation_state":"prepared","start_hold":true$more}"""
    private fun row(id: String, status: String, codes: List<String>, more: String = "") =
        """{"task_id":"$id","title":"$id","selected":true,"resulting_status":"$status","blockers":[${codes.joinToString { """{"code":"$it","message":"m-$it"}""" }}]$more}"""
    private fun rows(w: WorkflowDetailDto, vararg r: String) = json.decodeFromString<List<io.openorcha.mobile.data.ImpactTaskDto>>("[${r.joinToString()}]")

    // ---- Review start ----

    @Test fun everyPreparedTaskIsTickedAtFirstButOneOnAHumanHold() {
        val w = wf(listOf(
            prepared("first"), prepared("second", ""","depends_on":["first"]"""), prepared("person", ""","step":{"kind":"person"}"""),
            prepared("held", ""","human_hold_by":"me""""),
            """{"id":"draft","preparation_state":"draft","start_hold":true}""",
            """{"id":"started","preparation_state":"prepared","start_hold":false}""",
            """{"id":"gone","preparation_state":"prepared","start_hold":true,"withdrawn_at":"2026-12-25T10:00:00Z"}""",
            """{"id":"done","status":"completed","preparation_state":"prepared","start_hold":true}""",
        ).joinToString())
        assertEquals(setOf("first", "second", "person"), WorkflowStart.firstTicks(w))
        assertEquals(listOf("first", "second", "person", "held"), w.tasks.filter(WorkflowStart::canTick).map { it.id })
    }

    @Test fun aRefusalBlocksTheTickAndCanStartDoesNot() {
        val w = wf(listOf(prepared("a"), prepared("b"), """{"id":"draft","preparation_state":"draft","start_hold":true}""").joinToString())
        val (a, b, draft) = rows(
            w, row("a", "blocked", listOf("no_worker_step"), ""","can_start":false"""),
            row("b", "refused", emptyList(), ""","refusal":{"code":"reservation_live","message":"Wait for the turn."}"""),
            row("draft", "blocked", listOf("workflow_not_started", "task_draft")),
        )
        assertTrue(WorkflowStart.canTick(w, a))
        assertFalse(WorkflowStart.canTick(w, b))
        assertEquals("Wait for the turn.", WorkflowStart.note(w, b))
        assertFalse(WorkflowStart.canTick(w, draft))
        assertEquals("m-task_draft", WorkflowStart.note(w, draft))
    }

    @Test fun aTaskThatWaitsSaysThatItStartsAfterItsPrerequisites() {
        val w = wf(listOf(prepared("a"), prepared("b"), prepared("c"), prepared("d", ""","human_hold_by":"me"""")).joinToString())
        val (waits, open, later, held) = rows(
            w, row("a", "waiting_for_prerequisites", listOf("prerequisites")), row("b", "blocked", listOf("no_worker_step")),
            row("c", "blocked", listOf("prerequisites", "no_worker_step")), row("d", "blocked", listOf("human_hold")),
        )
        assertEquals("Starts after its prerequisites.", WorkflowStart.note(w, waits))
        assertEquals("ready", WorkflowStart.status(open)) // a step of a person is open: the server says blocked
        assertNull(WorkflowStart.note(w, open))
        assertEquals("waiting_for_prerequisites", WorkflowStart.status(later))
        assertEquals("Starts after its prerequisites.", WorkflowStart.note(w, later))
        assertEquals("blocked", WorkflowStart.status(held))
        assertEquals("m-human_hold", WorkflowStart.note(w, held))
    }

    // ---- outcomes, findings, prepare ----

    private fun finished(more: String = "", action: String = "reject") =
        """{"id":"r","title":"Review","status":"needs_verification","outcomes":[{"name":"Passed"}],"available_actions":[{"action":"$action","enabled":true}]$more}"""

    @Test fun aPersonReportsTheOutcomeWhenTheServerLetsThemSendTheResultBack() {
        val open = wf(finished())
        assertTrue(WorkflowLogic.canReport(open, open.tasks[0]))
        assertTrue(WorkflowLogic.acceptNeedsOutcome(open, open.tasks[0]))
        val reported = wf(finished(""","reported_outcome":{"outcome":"Passed","reporter_kind":"human"}"""))
        assertTrue(WorkflowLogic.canReport(reported, reported.tasks[0]))
        assertFalse(WorkflowLogic.acceptNeedsOutcome(reported, reported.tasks[0]))
        assertEquals("A person reported “Passed”. Change it here if the result says otherwise.", WorkflowLogic.reportedLine(reported.tasks[0].reportedOutcome!!, true))
        val applied = wf(finished(""","reported_outcome":{"outcome":"Passed","reporter_kind":"ai","applied":true}"""))
        assertFalse(WorkflowLogic.canReport(applied, applied.tasks[0]))
        assertEquals("The step reported “Passed”.", WorkflowLogic.reportedLine(applied.tasks[0].reportedOutcome!!, false))
        val reader = wf(finished(action = "hold"))
        assertFalse(WorkflowLogic.canReport(reader, reader.tasks[0]))
        assertFalse(WorkflowLogic.acceptNeedsOutcome(reader, reader.tasks[0]))
        val old = open.copy(semanticsVersion = 1)
        assertFalse(WorkflowLogic.canReport(old, old.tasks[0]))
    }

    @Test fun resolveFindingsIsReadFromTheReviewTask() {
        val round = io.openorcha.mobile.data.ReviewHistoryDto(id = "h", reviewTaskId = "r", outcome = "changes_requested")
        val on = wf(finished(action = "resolve_loop"))
        assertEquals("", WorkflowLogic.resolveFindings(on, round, hasHuman = true))
        assertNull(WorkflowLogic.resolveFindings(on, round.copy(resolvedByOwner = "me"), hasHuman = true))
        assertNull(WorkflowLogic.resolveFindings(wf(finished()), round, hasHuman = true))
        val off = wf("""{"id":"r","available_actions":[{"action":"resolve_loop","enabled":false,"reason":"workflow_owner_required"}]}""")
        assertEquals("Only this workflow’s owner can make this change.", WorkflowLogic.resolveFindings(off, round, hasHuman = true))
    }

    @Test fun prepareSendsOnlyWhatThePersonChanged() {
        val w = wf("""{"id":"a","definition_of_done":"New text","assignee_ids":["x"]}""")
        val body = WorkflowWrites.prepare(w, w.tasks[0], "k", "New text", "x").body as WorkflowPrepareBody
        assertNull(body.definitionOfDone)
        assertNull(body.assigneeId)
    }

    // ---- decisions ----

    private val group = """,\n"repeat_groups":[{"id":"g","name":"Loop","review_task":"r","member_tasks":["b","r"],"current_round":20,"max_rounds":20}]""".replace("\\n", "")

    @Test fun aLoopThatUsedAllRoundsTakesNoOtherRound() {
        val w = wf("""{"id":"r","awaiting_loop_decision":"limit_reached"}""", group)
        val g = w.repeatGroups[0]
        val all = "This loop used all 20 rounds that a loop can have."
        listOf("raise_limit", "reassign_continue", "resume_stalled").forEach { assertEquals(all, WorkflowLogic.decisionInvalid(it, g, 1, "a", null, "n"), it) }
        listOf("accept_override", "stop").forEach { assertNull(WorkflowLogic.decisionInvalid(it, g, 1, null, null, ""), it) }
        assertEquals("Allow between 1 and 2 more rounds (at most 20 in all).", WorkflowLogic.decisionInvalid("raise_limit", g.copy(currentRound = 18), 3, null, null, ""))
    }

    /** The server's codes read as words: "no_go" is "No-go". */
    @Test fun anOutcomeReadsAsWords() {
        val w = wf("""{"id":"g","routes":[{"outcome":"no_go","destination":"stop"},{"outcome":"go","destination":"next"}]}""")
        assertEquals(listOf("No-go → end of route", "Go → next step"), w.tasks[0].routes.map { WorkflowLogic.routeSentence(it) { null } })
    }

    @Test fun aFinishedGateShowsTheAnswerAndItsNote() {
        fun gate(status: String, extra: String = "") = wf(
            """{"id":"g","status":"$status","step":{"kind":"gate"},"history":[{"outcome":"no_go","note":"The sign is not dry"}]$extra}""",
        ).tasks[0]
        assertEquals(listOf("Answer: No-go", "The sign is not dry"), WorkflowStepUx.answerLines(gate("completed")))
        assertEquals(emptyList<String>(), WorkflowStepUx.answerLines(gate("ready")))
        // Not selected now: the answer is under "Rounds", not here.
        assertEquals(emptyList<String>(), WorkflowStepUx.answerLines(gate("completed", ""","route_state":"not_selected"""")))
    }

    @Test fun anEndedWorkflowAsksForNoDecision() {
        val w = wf("""{"id":"r","title":"Review","awaiting_loop_decision":"missing_outcome"}""")
        assertTrue(WorkflowLogic.needsDecision(w))
        listOf("completed", "cancelled").map { w.copy(status = it) }.forEach {
            assertFalse(WorkflowLogic.needsDecision(it))
            assertNull(WorkflowLogic.ownerBar(it))
            assertNull(WorkflowLogic.decisionChip(it))
            assertNull(NeedsYouRows.workflowLine(it, "me"))
        }
    }

    // ---- finish ----

    @Test fun theChecklistFollowsTheServer() {
        val base = wf(
            """{"id":"a","work_revision":2},{"id":"b","route_state":"not_selected"},{"id":"c","withdrawn_at":"2026-12-25T10:00:00Z"}""",
            ""","goal_revision":3,"goal_accepted_revision":3,"objectives":[
                {"id":"o1","revision":1,"accepted_revision":1,"evidence":{"narrative":"n","task_revisions":{"a":1}}},
                {"id":"o2","revision":1,"accepted_revision":1,"evidence":{"narrative":"n","task_revisions":{"a":2}}}]""",
        )
        assertEquals(listOf("a"), WorkflowFinish.requiredTasks(base).map { it.id })
        assertTrue(WorkflowFinish.goalAccepted(base))
        assertTrue(WorkflowFinish.openObjectives(base).isEmpty())
        fun asks(code: String) = base.copy(completion = io.openorcha.mobile.data.WorkflowCompletionDto(false, listOf(io.openorcha.mobile.data.WorkflowBlockerDto(code))))
        assertFalse(WorkflowFinish.goalAccepted(asks("goal_unaccepted")))
        assertEquals(setOf("o1"), WorkflowFinish.openObjectives(asks("objectives_unaccepted")))
        val none = asks("objectives_unaccepted").let { it.copy(objectives = it.objectives.drop(1) + it.objectives.drop(1).map { o -> o.copy(id = "o3") }) }
        assertEquals(setOf("o2", "o3"), WorkflowFinish.openObjectives(none)) // which one is not known: all of them
    }

    // ---- step types ----

    private val release = wf(
        """{"id":"build","title":"Build","status":"completed","step":{"kind":"agent"}},
           {"id":"gate","title":"Go or no-go","status":"ready","depends_on":["build"],"step":{"kind":"gate","gate":{"choices":["go","no_go","send_back"],"require_reason":["no_go","send_back"]}}},
           {"id":"ship","title":"Release","status":"pending","depends_on":["gate"],"step":{"kind":"agent","irreversible":true,"outward":"App Store"}},
           {"id":"watch","title":"Store review","status":"ready","depends_on":["ship"],"step":{"kind":"watch","person_id":"sam","watch":{"state_map":{"live":"live","ready":"live","rejected":"rejected"}}},
            "watch":{"observations":[{"state":"waiting","observed_at":"2026-12-25T10:00:00+00:00"},{"state":"waiting","observed_at":"2026-12-25T10:05:00+00:00"},{"state":"in_review","observed_at":"2026-12-25T10:10:00+00:00"}],"needs_owner":"Is it live?","outcomes":["live","rejected","halted"]}},
           {"id":"gate2","title":"Second gate","depends_on":["watch"],"step":{"kind":"gate"}},
           {"id":"after","title":"After","depends_on":["gate2"]},
           {"id":"odd","step":{"kind":"new_kind"}},{"id":"qa","qa":{"kind":"check","platform":"ios","focus":"Login"}}""",
        ""","repeat_groups":[{"id":"g","review_task":"gate","member_tasks":["build","gate"]}]""",
    )
    private fun task(id: String) = release.tasks.first { it.id == id }

    @Test fun aGateOffersItsChoicesAndSaysWhereGoLeads() {
        val gate = task("gate")
        assertEquals(WorkflowStepKind.Gate, gate.kind)
        assertEquals(listOf("go", "no_go", "send_back"), WorkflowStepUx.choices(gate, release).map { it.id })
        assertEquals(listOf("go", "no_go"), WorkflowStepUx.choices(gate, release.copy(repeatGroups = emptyList())).map { it.id })
        assertEquals("App Store", WorkflowStepUx.destination(gate, release))
        assertEquals(listOf("ship", "watch"), WorkflowStepUx.released(gate, release.tasks).map { it.id }) // the next gate asks again
        assertEquals("Go. Release runs now.", WorkflowStepUx.answerNotice(gate, release, "go", null))
        assertEquals("Go or no-go: the proof is ready for your decision.", NeedsYouRows.workflowLine(release, "me"))
    }

    @Test fun aGateNeedsTheProofBeforeGoAndAReasonBeforeNoGo() {
        fun problem(choice: String?, reason: String = "", proof: WorkflowProofDto? = null, failed: Boolean = false, person: String = "me") =
            WorkflowStepUx.answerProblem(task("gate"), release, person, choice, reason, proof, failed)
        assertEquals("Choose an answer.", problem(null))
        assertEquals("Assembling the proof…", problem("go"))
        assertEquals("Read the proof before you say Go.", problem("go", failed = true))
        assertNull(problem("go", proof = WorkflowProofDto("d1")))
        assertEquals("Say why, so the team knows what to change.", problem("no_go"))
        assertNull(problem("no_go", "Crash"))
        assertEquals("This step belongs to someone else.", problem("go", person = "sam"))
    }

    @Test fun aWatchIsAnsweredByItsPersonWithAStateThatLeadsThere() {
        val watch = task("watch")
        assertTrue(WorkflowStepUx.asks(watch))
        assertTrue(WorkflowStepUx.mayAnswer(watch, release, "sam"))
        assertEquals(listOf("It's live", "It was rejected"), WorkflowStepUx.choices(watch, release).map { it.title })
        assertEquals("live", WorkflowStepUx.stateFor(watch, "live"))
        assertEquals("Waiting 10:00 → In review 10:10", WorkflowStepUx.readings(watch.watch!!, true, ZoneId.of("UTC")))
        assertEquals("Waiting 10:00 AM → In review 10:10 AM", WorkflowStepUx.readings(watch.watch!!, false, ZoneId.of("UTC")))
        assertEquals("Store review needs you.", NeedsYouRows.workflowLine(release, "sam"))
        assertNull(NeedsYouRows.workflowLine(release, "lee"))
        assertFalse(WorkflowStepUx.asks(watch.copy(watch = watch.watch!!.copy(needsOwner = null))))
    }

    @Test fun anUnknownKindIsAnAgentStep() {
        assertEquals(WorkflowStepKind.Agent, task("odd").kind)
        assertEquals(WorkflowStepKind.Qa, task("qa").kind)
        assertEquals("QA check · iOS · Login", WorkflowStepUx.qaLine(task("qa").qa!!))
        assertEquals("Leaves Embodent: App Store", WorkflowStepUx.outwardLine(task("ship")))
    }

    @Test fun aNewStepSendsTheFieldsOfItsKind() {
        val type = WorkflowStepUx.StepType()
        assertNull(type.spec())
        assertEquals("""{"kind":"gate","gate":{"choices":["go","no_go"],"require_reason":["no_go"]}}""", json.encodeToString(type.copy(kind = WorkflowStepKind.Gate).spec()))
        val watch = type.copy(kind = WorkflowStepKind.Watch, doneStates = "live, done, live ,")
        assertFalse(watch.isComplete)
        assertEquals("""{"kind":"watch","watch":{"adapter":{"http":"https://x.y/s"},"state_map":{"live":"done","done":"done"}}}""", json.encodeToString(watch.copy(source = " https://x.y/s ").spec()))
        assertEquals("""{"kind":"watch","watch":{"adapter":{"command":"./s.sh"},"state_map":{"live":"done","done":"done"}}}""", json.encodeToString(watch.copy(source = "./s.sh").spec()))
        val qa = type.copy(kind = WorkflowStepKind.Qa, qaWork = "triage", platform = "web")
        assertEquals("""{"kind":"triage","platform":"web","focus":"Look"}""", json.encodeToString(qa.qa("Look")))
        assertEquals(listOf("fix", "clear", "needs_person"), qa.outcomes.map { it.name })
    }

    @Test fun theProofReadsTheServersShape() {
        val proof: WorkflowProofDto = json.decodeFromString(
            """{"digest":"abc","platforms":[{"word":"iOS","headline":"Passed","totals":{"passed":3,"failed":1,"blocked":0,"skipped":0},"checked":true,
               "steps":[{"failures":[{"title":"Login","reason":null}]}]}],"findings":{"items":[{"title":"Crash","severity":"high","state":"open"}],"tally":{"open":1}},
               "unit_only":[{"task_id":"t","title":"API"}],"warnings":["Web has no QA step in this release."]}""",
        )
        assertEquals("Login", proof.platforms[0].steps[0].failures[0].title)
        assertEquals("Crash", proof.findings.items[0].title)
        assertEquals("API", proof.unitOnly[0].title)
    }

    @Test fun theProofSaysHowEachPlatformEndedAndWhatWasTested() {
        fun platform(more: String): WorkflowProofDto.Platform = json.decodeFromString("""{"platform":"ios","word":"iOS","checked":true$more}""")
        fun verdict(more: String) = WorkflowStepUx.verdict(platform(more)).word
        val done = """{"scope":"full","status":"completed","outcome":"pass"}"""
        assertEquals("Passed", verdict(""","steps":[$done]"""))
        assertEquals("Blocked", verdict(""","steps":[$done],"totals":{"blocked":1}"""))
        assertEquals("Failed", verdict(""","steps":[$done],"totals":{"failed":1,"blocked":1}"""))
        assertEquals("Failed", verdict(""","steps":[{"status":"completed","outcome":"fix"}]"""))
        assertEquals("Waiting", verdict(""","steps":[$done,{"status":"in_progress"}]"""))
        assertEquals("Waiting", WorkflowStepUx.verdict(platform("").copy(checked = false)).word)

        fun build(tested: Boolean) = platform(""","steps":[{"scope":"subset","build":{"version":"1"}},{"scope":"full","build":{"type":"testflight","version":"2.8","build":"3","commit":"a1b2c3d4e5f6"},"build_tested":$tested}]""")
        assertEquals("Build QA tested: testflight · v2.8 (3) · a1b2c3d4", WorkflowStepUx.buildLine(build(true)))
        assertEquals("Planned build (QA has not named the one it tested): testflight · v2.8 (3) · a1b2c3d4", WorkflowStepUx.buildLine(build(false)))
        assertNull(WorkflowStepUx.buildLine(platform("")))

        assertNull(WorkflowStepUx.coverageLine(platform("")))
        assertEquals("Coverage: 4 validated of 10 wanted (1 shared) · 2 drafts", WorkflowStepUx.coverageLine(platform(""","coverage":{"validated":4,"shared":1,"draft":2,"threshold":10,"warn":true}""")))
        assertEquals("Coverage: 4 validated", WorkflowStepUx.coverageLine(platform(""","coverage":{"validated":4,"threshold":0}""")))

        val frames = (1..20).joinToString { """{"id":"f$it","caption":"c$it"}""" }
        val proof: WorkflowProofDto = json.decodeFromString("""{"platforms":[{"platform":"api","word":"API"},{"platform":"ios","word":"iOS","steps":[{"frames":[$frames]}]}]}""")
        assertEquals((1..16).map { "f$it" }, WorkflowStepUx.frames(proof).map { it.id })
        assertEquals(listOf("iOS"), WorkflowStepUx.platforms(proof).map { it.word })
    }

    @Test fun thePageAsksForEachStepOfThisPersonGatesFirst() {
        val w = wf("""{"id":"p","title":"Call","status":"ready","step":{"kind":"person"}},{"id":"s","title":"Sam's","status":"ready","step":{"kind":"person","person_id":"sam"}},{"id":"g","title":"Gate","status":"ready","step":{"kind":"gate"}}""")
        assertEquals(listOf("g", "p", "s"), WorkflowStepUx.asking(w, "me").map { it.id }) // the owner may answer all
        assertEquals(listOf("s"), WorkflowStepUx.asking(w, "sam").map { it.id })
        assertEquals(listOf("p"), WorkflowStepUx.asking(w, "lee").map { it.id }) // it waits for somebody else
        assertEquals(WorkflowStepKind.Agent, WorkflowStepUx.kindTag(task("build"), release))
        assertNull(WorkflowStepUx.kindTag(task("build"), wf("""{"id":"build"},{"id":"b"}""")), "only agents: the tag would say nothing")
    }

    @Test fun theErrorOfAWatchStaysInItsSentence() {
        val watch = task("watch").watch!!.copy(latest = io.openorcha.mobile.data.WorkflowWatchDto.Reading(state = "error"), error = "No such file.\n")
        assertEquals("Couldn't read the status: No such file. This is the status command failing, not the store; it tries again.", WorkflowStepUx.watchProblem(watch))
    }

    // ---- rows 471 and 472: edits while other people also save ----

    private fun settings(title: String, goal: String, limit: Int, deps: String = "") = wf(
        """{"id":"t","title":"Ship","depends_on":[$deps]}""",
        ""","revision":7,"title":"$title","goal":"$goal","execution_mode":"serial","task_limit":$limit,"round_limit":3,"turn_allowance":200""",
    )

    @Test fun settingsSendOnlyWhatThisPersonChanged() {
        val edit = SettingsEdit().with(settings("Spring", "Paint", 10), SettingsEdit.Field.Title, "Summer")
        val now = settings("Spring", "Paint and dry", 25) // another person saved a goal and a limit meanwhile
        fun v(f: SettingsEdit.Field) = edit.value(now, f)
        val body = json.encodeToString(
            WorkflowWrites.patch(
                now, "k", v(SettingsEdit.Field.Title), v(SettingsEdit.Field.Goal), v(SettingsEdit.Field.Mode),
                v(SettingsEdit.Field.TaskLimit).toInt(), v(SettingsEdit.Field.RoundLimit).toInt(), v(SettingsEdit.Field.Turns).toInt(), "why",
            ).body as io.openorcha.mobile.data.WorkflowPatchBody,
        )
        assertTrue(""""title":"Summer"""" in body, body)
        listOf("goal", "task_limit", "round_limit", "turn_allowance", "execution_mode").forEach { assertFalse("\"$it\"" in body, "$it in $body") }
        assertEquals(SettingsEdit(), edit.with(now, SettingsEdit.Field.Title, "Spring"), "back at the saved value is no change")
    }

    @Test fun prerequisitesKeepWhatAnotherPersonAddedOrRemoved() {
        val edit = PrerequisiteEdit().toggle(listOf("a", "b"), "b").toggle(listOf("a", "b"), "c") // unticks b, ticks c
        assertEquals(listOf("a", "c"), edit.on(listOf("a", "b")))
        assertEquals(listOf("a", "x", "c"), edit.on(listOf("a", "b", "x")), "x of another person stays")
        assertEquals(listOf("c"), edit.on(listOf("b")), "a that another person removed does not come back")
        assertEquals(listOf("a", "b"), edit.toggle(listOf("a", "b"), "b").toggle(listOf("a", "b"), "c").on(listOf("a", "b")))
        assertEquals(listOf("c"), edit.on(listOf("c")), "never twice")
    }

    @Test fun aMoveNeedsADestinationThatStillTakesTasks() {
        fun to(status: String, actions: String = """{"action":"import","enabled":true}""") = wf("", ""","status":"$status","available_actions":[$actions]""")
        assertNull(WorkflowLogic.destinationReason(to("active"), "w", true))
        listOf(to("paused"), to("active", ""), null).forEach {
            assertEquals("The destination is no longer available for these tasks. Choose another active workflow.", WorkflowLogic.destinationReason(it, "w", true))
        }
        assertTrue(WorkflowLogic.destinationReason(to("active"), "other", true) != null)
    }

    @Test fun aLimitCountsCharactersAsTheServerDoes() {
        assertEquals("🎨".repeat(200), "🎨".repeat(200).cutTo(200))
        assertEquals("🎨".repeat(200), "🎨".repeat(201).cutTo(200))
        assertEquals("ab", "abc".cutTo(2))
    }

    @Test fun aTaskRowSaysAWaitOnlyOnce() {
        fun line(status: String, vararg blockers: Pair<String, String>) = WorkflowLogic.rowBlocker(
            wf("""{"id":"t","status":"$status","display_state":{"label":"Waiting for Build"},"blockers":[${blockers.joinToString { """{"code":"${it.first}","message":"${it.second}"}""" }}]}""").tasks.single(),
        )
        assertNull(line("not_ready", "prerequisites" to "waiting for build."))
        assertEquals("This task is on hold", line("not_ready", "prerequisites" to "Waiting for Build.", "human_hold" to "This task is on hold."))
        assertNull(line("not_ready", "task_not_waiting" to "The task runs.", "reservation_live" to "Wait for the turn."))
        assertNull(line("completed", "human_hold" to "This task is on hold."))
    }

    /** Row 498: the task sheet and the task page list only what holds the task. */
    @Test fun aNoteThatDoesNotHoldTheTaskIsNotListed() {
        fun held(status: String, vararg codes: String) = WorkflowLogic.heldBy(
            wf("""{"id":"t","status":"$status","blockers":[${codes.joinToString { """{"code":"$it","message":"$it"}""" }}]}""").tasks.single(),
        ).map { it.code }
        assertEquals(emptyList(), held("in_progress", "task_not_waiting", "reservation_live"))
        assertEquals(listOf("human_hold"), held("in_progress", "task_not_waiting", "human_hold", "reservation_live"))
        assertEquals(emptyList(), held("completed", "human_hold"))
        assertEquals(emptyList(), held("cancelled", "human_hold"))
    }

    @Test fun oneStepNeedsAndMoreStepsNeed() {
        assertEquals("1 needs your input", WorkflowLogic.inputTitle(1))
        assertEquals("2 need your input", WorkflowLogic.inputTitle(2))
    }
}
