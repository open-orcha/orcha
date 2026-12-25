package io.openorcha.mobile.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.openorcha.mobile.data.StepOutcomeBody
import io.openorcha.mobile.data.StepRouteBody
import io.openorcha.mobile.data.WorkflowCreateBody
import io.openorcha.mobile.data.WorkflowDraftBody
import io.openorcha.mobile.data.WorkflowNewObjectiveBody
import io.openorcha.mobile.data.WorkflowNewTaskBody
import io.openorcha.mobile.data.WorkflowPreviewDto
import io.openorcha.mobile.data.WorkflowRepeatGroupBody
import io.openorcha.mobile.data.WorkflowStepKind
import io.openorcha.mobile.data.WorkflowsRepository
import io.openorcha.mobile.domain.WorkflowStepUx.StepType

/**
 * The W10 create draft. Kept in memory by [WorkflowsController] per container and person
 * while the app stays open (as the web keeps its dialog draft); never persisted. Outcome
 * routes and the repeat group are edited here only — after Save they are read-only (W05).
 */
class WorkflowCreateDraft(val scope: String) {
    data class Objective(val title: String = "", val criteria: String = "")

    data class Route(val outcome: String, val destination: String = "next", val destinationTask: String? = null)

    /** One line of "What happens next". */
    data class Choice(val destination: String, val task: String?, val label: String)

    data class Step(
        val clientKey: String,
        val title: String = "",
        val done: String = "",
        val description: String = "",
        val assigneeId: String? = null,
        val dependsOn: List<String> = emptyList(),
        val outcomes: List<String> = emptyList(),
        val routes: List<Route> = emptyList(),
        val type: StepType = StepType(),
    )

    data class Group(
        val name: String = "Review loop",
        val members: List<String> = emptyList(),
        val reviewTask: String? = null,
        val exitOutcome: String = "",
        val maxRounds: Int = 5,
        val escalationOwnerId: String? = null,
        val stallRule: String = "findings_and_artifact",
    )

    var page by mutableIntStateOf(0)
    var title by mutableStateOf("")
    var goal by mutableStateOf("")
    var mode by mutableStateOf("serial")
    val objectives = mutableStateListOf<Objective>()
    val steps = mutableStateListOf(Step(clientKey = "s1"))
    var group by mutableStateOf<Group?>(null)
    var preview by mutableStateOf<WorkflowPreviewDto?>(null)
    var previewedFor by mutableStateOf<WorkflowDraftBody?>(null)
    var previewError by mutableStateOf<String?>(null)
    private var nextKey = 2
    val idempotencyKey: String = WorkflowsRepository.newIdempotencyKey()

    fun newStep(): Step = Step(clientKey = "s${nextKey++}")

    /** Removing a step that others depend on is refused by the caller ("Change dependents first"). */
    fun dependents(clientKey: String): List<Step> = steps.filter { clientKey in it.dependsOn }

    /** Each kind of step has its own outcomes, and leads on in its own way. A person, a gate and a watch have no agent. */
    fun choose(index: Int, kind: WorkflowStepKind, qaWork: String = "check") {
        val step = steps[index]
        if (step.type.kind == kind && step.type.qaWork == qaWork) return
        val type = step.type.copy(kind = kind, qaWork = qaWork)
        steps[index] = step.copy(
            type = type,
            assigneeId = step.assigneeId.takeIf { !kind.hasNoAgent },
            outcomes = type.outcomes.map { it.name },
            routes = type.outcomes.map { Route(it.name, it.to) },
        )
        group?.takeIf { it.reviewTask == step.clientKey }?.let { group = it.copy(exitOutcome = type.outcomes.firstOrNull()?.name.orEmpty()) }
    }

    /**
     * What can come after an outcome of [step]. "Go to" needs a step that waits for this one. Only the review step of the repeat group can send work back, to
     * another step of the group, or leave the group: the server refuses all other routes.
     */
    fun choices(step: Step): List<Choice> {
        fun name(s: Step) = s.title.trim().ifEmpty { "Untitled step" }
        val others = steps.filter { it.clientKey != step.clientKey }
        val loop = group?.takeIf { it.reviewTask == step.clientKey }
        return buildList {
            add(Choice("next", null, "Next step"))
            others.filter { step.clientKey in it.dependsOn }.forEach { add(Choice("step", it.clientKey, "Go to: ${name(it)}")) }
            loop?.let { g -> others.filter { it.clientKey in g.members }.forEach { add(Choice("return", it.clientKey, "Send back to ${name(it)}")) } }
            add(Choice("ask_owner", null, "Ask the owner"))
            if (loop != null) add(Choice("exit_group", null, "Exit the repeat group"))
            add(Choice("stop", null, "End of route"))
        }
    }

    /** Null: the group or a step changed, so this route is not allowed any more and the person must choose again. */
    fun choice(step: Step, route: Route): Choice? =
        choices(step).firstOrNull { it.destination == route.destination && it.task == route.destinationTask }

    /** A route that lost its step is never changed to "Next step": a send-back would become "go on" without a word. */
    fun routesReady(step: Step): Boolean = step.routes.all { it.outcome !in step.outcomes || choice(step, it) != null }

    fun draftBody(): WorkflowDraftBody = WorkflowDraftBody(
        title = title.trim(),
        goal = goal.trim(),
        executionMode = mode,
        objectives = objectives.filter { it.title.isNotBlank() }
            .map { WorkflowNewObjectiveBody(it.title.trim(), it.criteria.trim()) }.takeIf { it.isNotEmpty() },
        tasks = steps.map { s ->
            WorkflowNewTaskBody(
                clientKey = s.clientKey,
                title = s.title.trim(),
                description = s.description.trim().takeIf { it.isNotEmpty() },
                definitionOfDone = s.done.trim().ifEmpty { s.type.doneWhen },
                assigneeId = s.assigneeId,
                dependsOn = s.dependsOn.takeIf { it.isNotEmpty() },
                outcomes = s.outcomes.map { o -> StepOutcomeBody(o, s.type.outcomes.firstOrNull { it.name == o }?.kind) }.takeIf { it.isNotEmpty() },
                routes = s.routes.filter { it.outcome in s.outcomes }
                    .map { StepRouteBody(it.outcome, it.destination, it.destinationTask.takeIf { _ -> it.destination in NAMES_A_STEP }) }
                    .takeIf { it.isNotEmpty() },
                step = s.type.spec(),
                qa = s.type.qa(s.title.trim()),
            )
        },
        semanticsVersion = 2,
        repeatGroups = group?.let { g ->
            g.reviewTask?.let { review ->
                listOf(
                    WorkflowRepeatGroupBody(
                        name = g.name.trim(), memberTasks = g.members, reviewTask = review, exitOutcome = g.exitOutcome,
                        maxRounds = g.maxRounds, escalationOwnerId = g.escalationOwnerId, stallRule = g.stallRule,
                    ),
                )
            }
        },
    )

    fun createBody(previewDigest: String?): WorkflowCreateBody = draftBody().let { d ->
        WorkflowCreateBody(
            title = d.title, goal = d.goal, idempotencyKey = idempotencyKey, executionMode = d.executionMode,
            objectives = d.objectives, tasks = d.tasks, semanticsVersion = d.semanticsVersion,
            repeatGroups = d.repeatGroups, previewDigest = previewDigest,
        )
    }

    /** Step 1 and 2 are complete enough to review. */
    val goalReady: Boolean get() = title.isNotBlank() && goal.isNotBlank() && objectives.all { missing(it) == null }

    /** What an objective still needs. The server takes one only with both texts; one with neither is not sent. */
    fun missing(o: Objective): String? = when {
        o.title.isBlank() && o.criteria.isNotBlank() -> "Give this objective a title."
        o.title.isNotBlank() && o.criteria.isBlank() -> "Say when this objective is done."
        else -> null
    }

    val stepsReady: Boolean get() = steps.isNotEmpty() && steps.all { it.title.isNotBlank() && it.type.isComplete && routesReady(it) } && missingInGroup.isEmpty()

    /** The parts of the repeat group that the server needs. */
    enum class GroupPart { Name, Members, Review, Exit }

    /** What the repeat group still needs, at its place on the card: the server refuses a group without it. */
    val missingInGroup: Map<GroupPart, String>
        get() = group?.let { g ->
            val review = steps.firstOrNull { it.clientKey == g.reviewTask }
            buildMap {
                if (g.name.isBlank()) put(GroupPart.Name, "Name the repeat group.")
                if (g.members.size == 1) put(GroupPart.Members, "Tick at least 2 steps.")
                when {
                    review == null -> put(GroupPart.Review, if (g.members.isEmpty()) "Tick the steps in the group first." else "Choose the review step.")
                    review.outcomes.isEmpty() -> put(GroupPart.Exit, "Give the review step an outcome first.")
                    g.exitOutcome !in review.outcomes -> put(GroupPart.Exit, "Choose the outcome that ends the group.")
                }
            }
        }.orEmpty()

    /** The outcome that ended the group is gone from its review step. */
    val lostExit: Boolean get() = !group?.exitOutcome.isNullOrEmpty() && GroupPart.Exit in missingInGroup

    /** Save is enabled only after a clean review of exactly this draft. */
    val reviewedClean: Boolean
        get() = stepsReady && preview != null && previewedFor == draftBody() && preview?.blockers.isNullOrEmpty()

    private companion object {
        /** The routes that carry `destination_task`. */
        val NAMES_A_STEP = setOf("step", "return")
    }
}
