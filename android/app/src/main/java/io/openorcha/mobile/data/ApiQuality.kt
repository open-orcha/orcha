package io.openorcha.mobile.data

/* Quality (QA) read routes, each one present in the live /openapi.json. Read only: this file
   holds no write. Extension functions on [OrchaApiClient], so they use the shared Ktor client
   (bearer auth, the perimeter HTML check, tolerant JSON). [QaPaths] builds each address as a
   pure function, so tests pin the exact call that goes to the server. */

import io.ktor.client.call.body
import io.ktor.client.plugins.timeout
import io.ktor.client.request.get
import io.ktor.http.encodeURLParameter
import io.ktor.http.encodeURLPathPart
import kotlinx.coroutines.withTimeout

private const val QA_TIMEOUT_MS = 20_000L

object QaPaths {
    private fun c(cid: String) = "/api/containers/${cid.encodeURLPathPart()}"

    private fun query(vararg pairs: Pair<String, Any?>): String {
        val parts = pairs.filter { it.second != null }.map { "${it.first}=${it.second.toString().encodeURLParameter()}" }
        return if (parts.isEmpty()) "" else "?" + parts.joinToString("&")
    }

    fun readiness(cid: String) = "${c(cid)}/qa/setup/readiness"
    fun overview(cid: String) = "${c(cid)}/qa/overview"
    fun targets(cid: String) = "${c(cid)}/qa/targets"
    fun triage(cid: String) = "${c(cid)}/qa/triage"

    /** Runs list. A null [limit] sends no limit parameter (the server default applies). */
    fun sessions(cid: String, kind: String? = null, status: String? = null, platform: String? = null, taskId: String? = null, limit: Int? = null) =
        "${c(cid)}/qa/sessions" + query("kind" to kind, "status" to status, "platform" to platform, "task_id" to taskId, "limit" to limit)

    /** The Home card's "Runs going" call. */
    fun runningForHome(cid: String) = sessions(cid, status = "running", limit = 10)

    /** The 8-second Runs poll: running runs under the same Platform and Kind chips, no limit parameter. */
    fun runningPoll(cid: String, platform: String?, kind: String?) = sessions(cid, kind = kind, status = "running", platform = platform)

    fun scenarios(cid: String, status: String? = null, platform: String? = null) =
        "${c(cid)}/qa/scenarios" + query("platform" to platform, "status" to status)

    fun requests(cid: String, status: String? = null, limit: Int? = null) =
        "${c(cid)}/qa/requests" + query("status" to status, "limit" to limit)

    fun session(sid: String) = "/api/qa/sessions/${sid.encodeURLPathPart()}"
    fun run(sid: String) = "${session(sid)}/run"
    fun scenario(scid: String) = "/api/qa/scenarios/${scid.encodeURLPathPart()}"
    fun request(rid: String) = "/api/qa/requests/${rid.encodeURLPathPart()}"
    fun frame(fid: String) = "/api/qa/frames/${fid.encodeURLPathPart()}"
    fun taskQa(tid: String) = "/api/tasks/${tid.encodeURLPathPart()}/qa"
}

private suspend inline fun <reified R> OrchaApiClient.qaGet(baseUrl: String, path: String): R = withTimeout(QA_TIMEOUT_MS) {
    client.get(baseUrl.endpoint() + path) {
        timeout {
            requestTimeoutMillis = QA_TIMEOUT_MS
            socketTimeoutMillis = QA_TIMEOUT_MS
        }
    }.body()
}

suspend fun OrchaApiClient.qaReadiness(baseUrl: String, cid: String): QaReadinessDto = qaGet(baseUrl, QaPaths.readiness(cid))

suspend fun OrchaApiClient.qaOverview(baseUrl: String, cid: String): QaOverviewDto = qaGet(baseUrl, QaPaths.overview(cid))

suspend fun OrchaApiClient.qaTargets(baseUrl: String, cid: String): List<QaTargetDto> =
    qaGet<QaTargetsResponse>(baseUrl, QaPaths.targets(cid)).targets

suspend fun OrchaApiClient.qaTriage(baseUrl: String, cid: String): QaTriageDto = qaGet(baseUrl, QaPaths.triage(cid))

suspend fun OrchaApiClient.qaSessions(
    baseUrl: String,
    cid: String,
    kind: String? = null,
    status: String? = null,
    platform: String? = null,
    limit: Int? = null,
): List<QaSessionDto> = qaGet<QaSessionsResponse>(baseUrl, QaPaths.sessions(cid, kind, status, platform, limit = limit)).sessions

suspend fun OrchaApiClient.qaRunningForHome(baseUrl: String, cid: String): List<QaSessionDto> =
    qaGet<QaSessionsResponse>(baseUrl, QaPaths.runningForHome(cid)).sessions

suspend fun OrchaApiClient.qaRunningPoll(baseUrl: String, cid: String, platform: String?, kind: String?): List<QaSessionDto> =
    qaGet<QaSessionsResponse>(baseUrl, QaPaths.runningPoll(cid, platform, kind)).sessions

suspend fun OrchaApiClient.qaScenarios(baseUrl: String, cid: String, status: String? = null, platform: String? = null): List<QaScenarioDto> =
    qaGet<QaScenariosResponse>(baseUrl, QaPaths.scenarios(cid, status, platform)).scenarios

suspend fun OrchaApiClient.qaRequests(baseUrl: String, cid: String, status: String? = null, limit: Int? = null): List<QaRequestDto> =
    qaGet<QaRequestsResponse>(baseUrl, QaPaths.requests(cid, status, limit)).requests

suspend fun OrchaApiClient.qaSession(baseUrl: String, sid: String): QaSessionDto = qaGet(baseUrl, QaPaths.session(sid))

suspend fun OrchaApiClient.qaRun(baseUrl: String, sid: String): QaRunDto = qaGet(baseUrl, QaPaths.run(sid))

suspend fun OrchaApiClient.qaScenario(baseUrl: String, scid: String): QaScenarioDto = qaGet(baseUrl, QaPaths.scenario(scid))

suspend fun OrchaApiClient.qaRequest(baseUrl: String, rid: String): QaRequestDto = qaGet(baseUrl, QaPaths.request(rid))

suspend fun OrchaApiClient.qaTaskQa(baseUrl: String, tid: String): QaTaskDto = qaGet(baseUrl, QaPaths.taskQa(tid))

/** A screenshot's bytes (JPEG) through the signed-in client; the caller decodes off the main thread. */
suspend fun OrchaApiClient.qaFrame(baseUrl: String, fid: String): ByteArray = qaGet(baseUrl, QaPaths.frame(fid))
