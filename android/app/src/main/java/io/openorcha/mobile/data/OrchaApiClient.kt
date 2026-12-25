package io.openorcha.mobile.data

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.encodeURLParameter
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/** Exposes the OpenAPI-backed operations used by the Android application. */
class OrchaApiClient {
    // internal (not private): GitHubHubApi.kt adds inline reified GET/POST extensions
    // to this client from the same package without inflating this file.
    internal val client = createOrchaHttpClient()
    internal val transport = OrchaJsonTransport(client)

    /**
     * Where the project snapshot is read and decoded. Ktor decodes a body on the caller's
     * dispatcher, and the caller is the main thread: for a big project (about 9 MB) that froze
     * the screen for 0.18-0.28 s at open and at every 30 s refresh. A seam so tests can name it.
     */
    internal var snapshotDispatcher: CoroutineDispatcher = Dispatchers.Default

    suspend fun listContainers(baseUrl: String): ContainersResponse = withTimeout(6_000) {
        client.get("${baseUrl.endpoint()}/api/containers").body()
    }

    /**
     * Device-token auth: [listContainers] with an explicit bearer token that ISN'T
     * (yet) registered in [BearerTokens] -- the pairing probe/retry path. A
     * protected deployment answers with a clean 401 (see [isAuthRequired]),
     * distinguishing "reachable, sign-in required" from a genuine network failure.
     * `overrideToken` always wins over anything already registered for this host
     * (see [bearerOverride]). Named apart from the view-model's own
     * `probeContainers()` (the home-card health probe) -- an unrelated concept.
     */
    suspend fun listContainersWithBearer(baseUrl: String, overrideToken: String): ContainersResponse = withTimeout(6_000) {
        client.get("${baseUrl.endpoint()}/api/containers") { bearerOverride(overrideToken) }.body()
    }

    suspend fun getSnapshot(
        baseUrl: String,
        containerId: String,
        taskLimit: Int? = null,
        requestLimit: Int? = null,
        overrideToken: String? = null,
    ): ContainerSnapshot = withTimeout(10_000) {
        val window = listOfNotNull(
            taskLimit?.let { "task_limit=$it" },
            requestLimit?.let { "request_limit=$it" },
        ).joinToString("&").let { if (it.isEmpty()) "" else "?$it" }
        withContext(snapshotDispatcher) {
            client.get("${baseUrl.endpoint()}/api/containers/$containerId$window") {
                overrideToken?.let { bearerOverride(it) }
            }.body()
        }
    }

    /** [listContainersWithBearer]'s snapshot counterpart -- same override-token contract. */
    suspend fun getSnapshotWithBearer(baseUrl: String, containerId: String, overrideToken: String): ContainerSnapshot =
        getSnapshot(baseUrl, containerId, overrideToken = overrideToken)

    /** Keyset-paged thread fetch: newest page first; older pages via before/before_id. */
    suspend fun getTaskMessages(
        baseUrl: String,
        taskId: String,
        limit: Int = THREAD_PAGE,
        before: String? = null,
        beforeId: String? = null,
    ): TaskMessagesResponse = withTimeout(8_000) {
        val cursor = listOfNotNull(
            before?.let { "before=${it.encodeURLParameter()}" },
            beforeId?.let { "before_id=${it.encodeURLParameter()}" },
        ).joinToString("&").let { if (it.isEmpty()) "" else "&$it" }
        client.get("${baseUrl.endpoint()}/api/tasks/$taskId/messages?limit=$limit$cursor").body()
    }

    suspend fun postTaskMessage(baseUrl: String, taskId: String, actorId: String, body: String): GenericIdResponse =
        postJson("${baseUrl.endpoint()}/api/tasks/$taskId/messages", TaskMessageBody(actorId, body))

    suspend fun cancelTask(baseUrl: String, taskId: String, actorId: String, reason: String?): GenericIdResponse =
        postJson("${baseUrl.endpoint()}/api/tasks/$taskId/cancel", TaskCancelBody(actorId, reason.blankToNull()))

    suspend fun verifyTask(baseUrl: String, taskId: String, actorId: String, approve: Boolean, feedback: String?): GenericIdResponse =
        postJson("${baseUrl.endpoint()}/api/tasks/$taskId/verify", TaskVerifyBody(approve, feedback.blankToNull(), actorId))

    suspend fun decidePlan(
        baseUrl: String,
        taskId: String,
        actorId: String,
        approve: Boolean,
        reason: String?,
        targetAgentId: String?,
    ): GenericIdResponse =
        postJson(
            "${baseUrl.endpoint()}/api/decisions",
            DecisionBody(
                subjectType = "plan_approval",
                subjectId = taskId,
                decision = if (approve) "approve" else "reject",
                reason = reason.blankToNull(),
                actorAgentId = actorId,
                targetAgentId = targetAgentId,
            ),
        )

    suspend fun getTaskRuns(baseUrl: String, taskId: String): RunsResponse = withTimeout(8_000) {
        client.get("${baseUrl.endpoint()}/api/tasks/$taskId/runs?limit=$RUNS_PAGE").body()
    }

    // flow 09 lazy sections
    suspend fun getPersona(baseUrl: String, agentId: String): PersonaResponse = withTimeout(8_000) {
        client.get("${baseUrl.endpoint()}/api/agents/$agentId/persona").body()
    }

    suspend fun getDigest(baseUrl: String, agentId: String): DigestResponse = withTimeout(8_000) {
        client.get("${baseUrl.endpoint()}/api/agents/$agentId/digest").body()
    }

    suspend fun getInbox(baseUrl: String, agentId: String): InboxResponse = withTimeout(8_000) {
        client.get("${baseUrl.endpoint()}/api/agents/$agentId/inbox").body()
    }

    suspend fun getOutbox(baseUrl: String, agentId: String): OutboxResponse = withTimeout(8_000) {
        client.get("${baseUrl.endpoint()}/api/agents/$agentId/outbox").body()
    }

    suspend fun getResidentRuns(baseUrl: String, agentId: String): RunsResponse = withTimeout(8_000) {
        client.get("${baseUrl.endpoint()}/api/agents/$agentId/resident-runs").body()
    }

    suspend fun updateAgent(baseUrl: String, agentId: String, actorId: String, alias: String?, role: String?): GenericIdResponse =
        patchJson("${baseUrl.endpoint()}/api/agents/$agentId", AgentUpdateBody(actorId, alias.blankToNull(), role.blankToNull()))

    // flow 05: implications preview before the destructive close confirm
    suspend fun getCloseImplications(baseUrl: String, taskId: String): CloseImplicationsResponse = withTimeout(5_000) {
        client.get("${baseUrl.endpoint()}/api/tasks/$taskId/close-implications").body()
    }

    suspend fun getAgentRuns(baseUrl: String, agentId: String): RunsResponse = withTimeout(8_000) {
        client.get("${baseUrl.endpoint()}/api/agents/$agentId/runs?limit=$RUNS_PAGE").body()
    }

    /**
     * FINISHED runs only: the server closes the stream immediately, so a buffered read is
     * safe. A RUNNING run must go through [streamRun] — this call's timeouts would kill it.
     */
    suspend fun getRunStreamText(baseUrl: String, agentId: String, runId: String): String = withTimeout(20_000) {
        client.get("${baseUrl.endpoint()}/api/agents/$agentId/runs/$runId/stream").bodyAsText()
    }

    /**
     * Live run-log stream (issue 3): same endpoint the web's EventSource consumes, read
     * incrementally. The per-request infinite timeout is load-bearing — the client's
     * global 10s request cap would otherwise kill a stream that never ends; no coroutine
     * withTimeout may wrap this call (that was the old getRunStreamText bug).
     */
    fun streamRun(baseUrl: String, agentId: String, runId: String, afterSeq: Int = 0): Flow<RunStreamEvent> =
        streamRun(client, baseUrl.endpoint(), agentId, runId, afterSeq)

    suspend fun stopRun(baseUrl: String, runId: String, actorId: String): GenericIdResponse =
        postJson("${baseUrl.endpoint()}/api/runs/$runId/stop", WorkerRunStopBody(actorId))

    suspend fun respondRequest(baseUrl: String, requestId: String, actorId: String, response: String): GenericIdResponse =
        postJson("${baseUrl.endpoint()}/api/requests/$requestId/respond", RequestRespondBody(actorId, response))

    suspend fun closeRequest(baseUrl: String, requestId: String, actorId: String, reason: String?): GenericIdResponse =
        postJson("${baseUrl.endpoint()}/api/requests/$requestId/close", RequestActorBody(actorId, reason.blankToNull()))

    suspend fun nudgeRequest(baseUrl: String, requestId: String, actorId: String, note: String?): GenericIdResponse =
        postJson("${baseUrl.endpoint()}/api/requests/$requestId/nudge", NudgeBody(actorId, note.blankToNull()))

    suspend fun escalateRequest(baseUrl: String, requestId: String, actorId: String, reason: String?): GenericIdResponse =
        postJson("${baseUrl.endpoint()}/api/requests/$requestId/escalate", RequestActorBody(actorId, reason.blankToNull()))

    suspend fun acceptTaskRequest(baseUrl: String, requestId: String, actorId: String, note: String?): GenericIdResponse =
        postJson("${baseUrl.endpoint()}/api/requests/$requestId/accept-task", TaskRequestAcceptBody(actorId, note.blankToNull()))

    suspend fun rejectTaskRequest(baseUrl: String, requestId: String, actorId: String, reason: String): GenericIdResponse =
        postJson("${baseUrl.endpoint()}/api/requests/$requestId/reject-task", TaskRequestRejectBody(actorId, reason))

    suspend fun convertRequest(
        baseUrl: String,
        requestId: String,
        actorId: String,
        title: String,
        definitionOfDone: String,
        assigneeAlias: String?,
        priority: Int = 100,
    ): GenericIdResponse =
        postJson(
            "${baseUrl.endpoint()}/api/requests/$requestId/convert-to-task",
            RequestConvertBody(actorId, title, definitionOfDone, priority, assigneeAlias.blankToNull()),
        )

    suspend fun listModels(baseUrl: String): ModelsResponse = withTimeout(8_000) {
        client.get("${baseUrl.endpoint()}/api/models").body()
    }

    suspend fun updateAgentModel(baseUrl: String, agentId: String, model: String): GenericIdResponse =
        postJson("${baseUrl.endpoint()}/api/agents/$agentId/model", AgentModelBody(model))

    suspend fun updateAutoWake(baseUrl: String, agentId: String, actorId: String, intervalSecs: Int?): GenericIdResponse =
        patchJson("${baseUrl.endpoint()}/api/agents/$agentId/auto-wake", AutoWakeBody(actorId, intervalSecs))

    suspend fun retireAgent(baseUrl: String, agentId: String, actorId: String): GenericIdResponse =
        postJson("${baseUrl.endpoint()}/api/agents/$agentId/retire", AgentRetireBody(actorId))

    suspend fun getConversation(baseUrl: String, agentId: String): ConversationResponse = withTimeout(8_000) {
        client.get("${baseUrl.endpoint()}/api/agents/$agentId/conversation?limit=80").body()
    }

    /** Delta refresh (web conversation.js:586): only turns after the last seen seq. */
    suspend fun getConversationTurns(baseUrl: String, conversationId: String, afterSeq: Int, limit: Int = 50): TurnsResponse =
        withTimeout(8_000) {
            client.get("${baseUrl.endpoint()}/api/conversations/$conversationId/turns?after_seq=$afterSeq&limit=$limit").body()
        }

    suspend fun startConversation(baseUrl: String, agentId: String, actorId: String): ConversationResponse =
        postJson("${baseUrl.endpoint()}/api/agents/$agentId/conversations", ConversationStartBody(actorId))

    suspend fun sendConversationTurn(baseUrl: String, conversationId: String, actorId: String, content: String): GenericIdResponse =
        postJson("${baseUrl.endpoint()}/api/conversations/$conversationId/turns", TurnAppendBody("human", actorId, content))

    suspend fun endConversation(baseUrl: String, conversationId: String, actorId: String): GenericIdResponse =
        postJson("${baseUrl.endpoint()}/api/conversations/$conversationId/end", ConversationActorBody(actorId))

    suspend fun createTask(
        baseUrl: String,
        containerId: String,
        title: String,
        description: String?,
        definitionOfDone: String,
        actorId: String,
        assigneeAlias: String?,
        priority: Int,
        dependsOn: List<String>,
        notReady: Boolean,
    ): GenericIdResponse =
        postJson(
            "${baseUrl.endpoint()}/api/containers/$containerId/tasks",
            TaskCreateBody(
                title = title,
                description = description.blankToNull(),
                definitionOfDone = definitionOfDone,
                priority = priority,
                createdByAgentId = actorId,
                assigneeAlias = assigneeAlias.blankToNull(),
                dependsOn = dependsOn,
                notReady = notReady,
            ),
        )

    suspend fun assignTask(baseUrl: String, taskId: String, actorId: String, agentId: String, reassign: Boolean): GenericIdResponse =
        postJson("${baseUrl.endpoint()}/api/tasks/$taskId/assign", AssignTaskBody(actorId, agentId, reassign))

    /** GH #148: notifier — flip the container-wide wake kill-switch. */
    suspend fun setWakes(baseUrl: String, containerId: String, enabled: Boolean, actorId: String?): WakesResponse =
        postJson("${baseUrl.endpoint()}/api/containers/$containerId/wakes", WakesToggleBody(enabled, actorId))

    private suspend inline fun <reified T : Any, reified R> postJson(url: String, payload: T): R =
        transport.post(url, payload)

    private suspend inline fun <reified T : Any, reified R> patchJson(url: String, payload: T): R =
        transport.patch(url, payload)

    companion object {
        /** Task-thread keyset page size (issue 4; the thread fetch was the one unbounded call). */
        const val THREAD_PAGE = 20

        /** Explicit runs-list window (documents the server default). */
        const val RUNS_PAGE = 20
    }
}
