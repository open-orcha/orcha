package io.openorcha.mobile.data

/* Reads and writes of DtosTaskDefaults.kt. They use the shared client through the workflow
   transport, so a refusal arrives as [WorkflowApiException] with the server's own message and
   code (`detail` may be a text or `{code, message}`). */

import io.ktor.http.encodeURLPathPart
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private fun taskDefaultsPath(cid: String) = "/api/containers/${cid.encodeURLPathPart()}/task-defaults"

suspend fun OrchaApiClient.getTaskDefaults(baseUrl: String, cid: String): TaskDefaultsDto =
    workflowGet(baseUrl, taskDefaultsPath(cid), null)

suspend fun OrchaApiClient.putTaskDefaults(baseUrl: String, cid: String, actorId: String?, change: TaskDefaultsChange): TaskDefaultsDto =
    workflowSend("PUT", baseUrl, taskDefaultsPath(cid), null, change.toJson(actorId))

/** "Send to QA when finished" for one task; platform and device are the project's defaults. */
suspend fun OrchaApiClient.setTaskQaOnDone(baseUrl: String, tid: String, actorId: String, enabled: Boolean): QaOnDoneResultDto =
    workflowSend(
        "PUT", baseUrl, "/api/tasks/${tid.encodeURLPathPart()}/qa/on-done", null,
        buildJsonObject { put("actor_agent_id", actorId); put("enabled", JsonPrimitive(enabled)) },
    )
