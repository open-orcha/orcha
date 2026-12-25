package io.openorcha.mobile.data

/**
 * Task-detail parity endpoints (see DtosTask.kt). Extension functions on [OrchaApiClient]
 * so they ride the shared Ktor client: bearer auth, the auth-perimeter HTML check, and
 * the tolerant JSON reader.
 */

import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.encodeURLParameter
import kotlinx.coroutines.withTimeout

suspend fun OrchaApiClient.getTaskEvidence(baseUrl: String, taskId: String): EvidencePackDto = withTimeout(12_000) {
    client.get("${baseUrl.endpoint()}/api/tasks/$taskId/evidence").body()
}

suspend fun OrchaApiClient.getGoalChain(baseUrl: String, taskId: String): GoalChainDto = withTimeout(8_000) {
    client.get("${baseUrl.endpoint()}/api/tasks/$taskId/goal-chain").body()
}

/** Reassign: the agent must be a live AI agent in the project; `reassign` releases the prior assignee. */
suspend fun OrchaApiClient.reassignTask(baseUrl: String, taskId: String, actorId: String, agentId: String): GenericIdResponse =
    transport.post("${baseUrl.endpoint()}/api/tasks/$taskId/assign", AssignTaskBody(actorId, agentId, reassign = true))

/** Reviewer picker: `null` = anyone can verify. */
suspend fun OrchaApiClient.setTaskReviewer(baseUrl: String, taskId: String, actorId: String, reviewerAgentId: String?) {
    withTimeout(10_000) {
        client.put("${baseUrl.endpoint()}/api/tasks/$taskId/reviewer") {
            contentType(ContentType.Application.Json)
            setBody(TaskReviewerBody(reviewerAgentId, actorId))
        }
    }
}

suspend fun OrchaApiClient.listRoutinesFromTask(baseUrl: String, containerId: String, taskId: String): RoutineListResponse =
    withTimeout(8_000) {
        client.get(
            "${baseUrl.endpoint()}/api/containers/$containerId/routines?origin_task_id=${taskId.encodeURLParameter()}",
        ).body()
    }

suspend fun OrchaApiClient.previewSchedule(baseUrl: String, containerId: String, cron: String, timezone: String): SchedulePreviewDto =
    transport.post("${baseUrl.endpoint()}/api/containers/$containerId/routines/preview", SchedulePreviewBody(cron, timezone))

suspend fun OrchaApiClient.createRoutine(baseUrl: String, containerId: String, body: RoutineCreateBody): RoutineDto =
    transport.post("${baseUrl.endpoint()}/api/containers/$containerId/routines", body)

/** One page of `GET /api/containers/{cid}/tasks` (same row shape and order as the snapshot rows). */
@kotlinx.serialization.Serializable
data class ContainerTaskPage(
    val tasks: List<TaskDto> = emptyList(),
    /** Every task in the project, root included (same number as the snapshot's `task_total`). */
    val total: Int? = null,
    @kotlinx.serialization.SerialName("has_more") val hasMore: Boolean? = null,
)

/** Tasks past the snapshot's 1000-row cap: the server keeps the snapshot's order; `limit` is at most 100. */
suspend fun OrchaApiClient.listContainerTasks(baseUrl: String, containerId: String, limit: Int, offset: Int): ContainerTaskPage =
    withTimeout(15_000) {
        client.get("${baseUrl.endpoint()}/api/containers/$containerId/tasks?limit=$limit&offset=$offset").body()
    }
