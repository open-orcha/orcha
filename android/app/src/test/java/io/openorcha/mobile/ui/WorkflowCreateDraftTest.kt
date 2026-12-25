package io.openorcha.mobile.ui

import io.openorcha.mobile.data.WorkflowCreateBody
import io.openorcha.mobile.data.WorkflowPreviewDto
import io.openorcha.mobile.data.WorkflowWrites
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The W10 draft builds the live `/openapi.json` WorkflowCreate body (semantics v2, routes by list). */
class WorkflowCreateDraftTest {
    private val wire = Json { ignoreUnknownKeys = true; isLenient = true; explicitNulls = false }

    private fun draft() = WorkflowCreateDraft("c1:h1").apply {
        title = " Ship it "
        goal = "Android workflows"
        steps[0] = steps[0].copy(title = "Build", done = "Compiles", assigneeId = "a1")
        val review = newStep().copy(
            title = "Review", dependsOn = listOf("s1"),
            outcomes = listOf("Pass", "Changes requested"),
            routes = listOf(
                WorkflowCreateDraft.Route("Pass", "exit_group"),
                WorkflowCreateDraft.Route("Changes requested", "return", "s1"),
                WorkflowCreateDraft.Route("Dropped outcome", "stop"),
            ),
        )
        steps.add(review)
        group = WorkflowCreateDraft.Group(name = "Loop", members = listOf("s1", review.clientKey), reviewTask = review.clientKey, exitOutcome = "Pass")
    }

    private fun encode(body: WorkflowCreateBody): JsonObject =
        wire.parseToJsonElement(wire.encodeToString(WorkflowCreateBody.serializer(), body)).jsonObject

    @Test fun createBodyUsesSnakeCaseAndSemanticsTwo() {
        val d = draft()
        val json = encode(d.createBody("digest-1"))
        assertEquals("Ship it", json["title"]!!.jsonPrimitive.content)
        assertEquals("2", json["semantics_version"]!!.jsonPrimitive.content)
        assertEquals("digest-1", json["preview_digest"]!!.jsonPrimitive.content)
        assertEquals(d.idempotencyKey, json["idempotency_key"]!!.jsonPrimitive.content)
        assertEquals("serial", json["execution_mode"]!!.jsonPrimitive.content)
        assertFalse("objectives" in json, "empty objectives are omitted")
    }

    @Test fun routesKeepOnlyDeclaredOutcomesAndStepTargets() {
        val tasks = encode(draft().createBody(null))["tasks"]!!.jsonArray
        val review = tasks[1].jsonObject
        val routes = review["routes"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("Pass", "Changes requested"), routes.map { it["outcome"]!!.jsonPrimitive.content })
        assertFalse("destination_task" in routes[0], "exit_group carries no destination task")
        assertEquals("return", routes[1]["destination"]!!.jsonPrimitive.content)
        assertEquals("s1", routes[1]["destination_task"]!!.jsonPrimitive.content)
        assertEquals(listOf("s1"), review["depends_on"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertFalse("routes" in tasks[0].jsonObject)
    }

    @Test fun repeatGroupTravelsInTheCreateBody() {
        val groups = encode(draft().createBody(null))["repeat_groups"]!!.jsonArray
        val g = groups.single().jsonObject
        assertEquals("s2", g["review_task"]!!.jsonPrimitive.content)
        assertEquals("Pass", g["exit_outcome"]!!.jsonPrimitive.content)
        assertEquals("5", g["max_rounds"]!!.jsonPrimitive.content)
        assertEquals(2, g["member_tasks"]!!.jsonArray.size)
    }

    @Test fun groupWithoutReviewStepIsNotReady() {
        val d = draft()
        assertTrue(d.stepsReady)
        assertEquals("s2", d.draftBody().repeatGroups?.single()?.reviewTask)
        d.group = d.group!!.copy(reviewTask = null)
        assertEquals(mapOf(WorkflowCreateDraft.GroupPart.Review to "Choose the review step."), d.missingInGroup)
        assertFalse(d.stepsReady, "a group without its review step would be saved without its loop")
        d.preview = WorkflowPreviewDto(previewDigest = "x")
        d.previewedFor = d.draftBody()
        assertFalse(d.reviewedClean)
        fun missing(change: WorkflowCreateDraft.Group.() -> WorkflowCreateDraft.Group) = draft().apply { group = group!!.change() }
            .also { assertFalse(it.stepsReady) }.missingInGroup.values.toList()
        assertEquals(listOf("Name the repeat group."), missing { copy(name = " ") })
        assertEquals(listOf("Tick at least 2 steps."), missing { copy(members = listOf("s2")) })
        assertEquals(listOf("Tick the steps in the group first."), missing { copy(members = emptyList(), reviewTask = null) })
        d.group = null
        d.steps[1] = d.steps[1].copy(outcomes = emptyList(), routes = emptyList())
        assertTrue(d.stepsReady, "no group at all is fine")
        assertNull(d.draftBody().repeatGroups)
    }

    @Test fun onlyTheReviewStepOfTheGroupSendsWorkBackOrLeavesIt() {
        val d = draft()
        d.steps.add(d.newStep().copy(title = "Ship"))
        fun labels(i: Int) = d.choices(d.steps[i]).map { it.label }
        assertEquals(
            listOf("Next step", "Send back to Build", "Ask the owner", "Exit the repeat group", "End of route"),
            labels(1), "one send-back for each other step of the group, none for the review step or a step outside",
        )
        assertEquals(listOf("Next step", "Go to: Review", "Ask the owner", "End of route"), labels(0), "Go to: only a step that waits for this one")
        assertEquals(listOf("Next step", "Ask the owner", "End of route"), labels(2))
        d.group = null
        assertTrue(d.choices(d.steps[1]).none { it.destination == "return" || it.destination == "exit_group" })
    }

    /** A send-back that lost its step stays a send-back without a step; it never turns into "go on". */
    @Test fun aRouteThatLostItsPlaceBlocksNextUntilThePersonChooses() {
        fun check(what: String, change: WorkflowCreateDraft.() -> Unit) {
            val d = draft()
            assertTrue(d.stepsReady, what)
            d.change()
            val review = d.steps.first { it.clientKey == "s2" }
            assertFalse(d.stepsReady, what)
            assertNull(d.choice(review, review.routes[1]), what)
            assertEquals("return", review.routes[1].destination, what)
        }
        check("the group is removed") { group = null }
        check("another review step") { group = group!!.copy(reviewTask = "s1") }
        check("the target leaves the group") { group = group!!.copy(members = listOf("s2")) }
        check("the target is removed") { steps.removeAt(0); group = group!!.copy(members = listOf("s2")) }

        val d = draft()
        d.group = null
        val review = d.steps[1]
        d.steps[1] = review.copy(routes = listOf(WorkflowCreateDraft.Route("Pass"), WorkflowCreateDraft.Route("Changes requested", "ask_owner")))
        assertTrue(d.stepsReady, "ready again after the person chose")
    }

    @Test fun aBranchToARemovedStepOrOneThatDoesNotWaitAnyMoreBlocksNext() {
        val d = draft()
        val ship = d.newStep().copy(title = "Ship", dependsOn = listOf("s1"))
        d.steps.add(ship)
        d.steps[0] = d.steps[0].copy(outcomes = listOf("Done"), routes = listOf(WorkflowCreateDraft.Route("Done", "step", ship.clientKey)))
        assertTrue(d.stepsReady)
        d.steps[2] = ship.copy(dependsOn = emptyList())
        assertFalse(d.stepsReady, "the wait is removed")
        assertEquals("step", d.steps[0].routes[0].destination, "never changed to Next step")
        d.steps[2] = ship
        assertTrue(d.stepsReady)
        d.steps.remove(ship)
        assertFalse(d.stepsReady)
    }

    @Test fun anObjectiveNeedsItsTitleAndItsDoneWhen() {
        val d = draft()
        d.objectives.clear()
        d.objectives.add(WorkflowCreateDraft.Objective())
        assertTrue(d.goalReady, "an empty objective is left out")
        d.objectives[0] = WorkflowCreateDraft.Objective(criteria = "The door is blue")
        assertFalse(d.goalReady)
        assertEquals("Give this objective a title.", d.missing(d.objectives[0]))
        d.objectives[0] = d.objectives[0].copy(title = "Door")
        assertTrue(d.goalReady)
        d.objectives[0] = d.objectives[0].copy(criteria = " ")
        assertFalse(d.goalReady, "the server refuses an objective without Done when")
        assertEquals("Say when this objective is done.", d.missing(d.objectives[0]))
    }

    @Test fun theOutcomeThatEndsTheGroupMustBeOneOfTheReviewStep() {
        val d = draft()
        assertTrue(d.missingInGroup.isEmpty())
        val exit = d.group!!.exitOutcome
        d.steps[1] = d.steps[1].let { s -> s.copy(outcomes = s.outcomes - exit, routes = s.routes.filterNot { it.outcome == exit }) }
        assertEquals("Choose the outcome that ends the group.", d.missingInGroup[WorkflowCreateDraft.GroupPart.Exit])
        assertTrue(d.lostExit)
        assertFalse(d.stepsReady)
        d.group = d.group!!.copy(exitOutcome = d.steps[1].outcomes.first())
        assertTrue(d.missingInGroup.isEmpty())
    }

    @Test fun saveNeedsACleanReviewOfThisExactDraft() {
        val d = draft()
        assertFalse(d.reviewedClean)
        d.preview = WorkflowPreviewDto(previewDigest = "x")
        d.previewedFor = d.draftBody()
        assertTrue(d.reviewedClean)
        d.goal = "changed"
        assertFalse(d.reviewedClean, "editing after review needs a new review")
    }

    @Test fun dependentsBlockRemoval() {
        val d = draft()
        assertEquals(listOf("s2"), d.dependents("s1").map { it.clientKey })
        assertTrue(d.dependents("s2").isEmpty())
    }

    @Test fun createWriteTargetsTheCollectionWithCreateReceipt() {
        val d = draft()
        val w = WorkflowWrites.create("c1", d.createBody(null))
        assertEquals("/api/containers/c1/workflows", w.path)
        assertEquals("create", w.operation)
        assertEquals(d.idempotencyKey, w.idempotencyKey)
    }
}
