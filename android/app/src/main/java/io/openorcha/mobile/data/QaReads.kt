package io.openorcha.mobile.data

/**
 * The Quality read calls as one seam, so the state holder is unit-tested with a fake and the
 * app sends each call through [OrchaApiClient] (ApiQuality.kt). Read only: no write lives here.
 */
interface QaReads {
    suspend fun readiness(cid: String): QaReadinessDto
    suspend fun overview(cid: String): QaOverviewDto
    suspend fun targets(cid: String): List<QaTargetDto>
    suspend fun triage(cid: String): QaTriageDto
    suspend fun sessions(cid: String, kind: String? = null, status: String? = null, platform: String? = null, limit: Int? = null): List<QaSessionDto>
    suspend fun scenarios(cid: String, status: String? = null, platform: String? = null): List<QaScenarioDto>
    suspend fun requests(cid: String, status: String? = null, limit: Int? = null): List<QaRequestDto>
    suspend fun session(sid: String): QaSessionDto
    suspend fun run(sid: String): QaRunDto
    suspend fun scenario(scid: String): QaScenarioDto
    suspend fun request(rid: String): QaRequestDto
    suspend fun taskQa(tid: String): QaTaskDto
    suspend fun frame(fid: String): ByteArray
}

/** [QaReads] over the signed-in client. [baseUrl] is read per call, so a failover address is used at once. */
class QaApiReads(private val api: OrchaApiClient, private val baseUrl: () -> String) : QaReads {
    override suspend fun readiness(cid: String) = api.qaReadiness(baseUrl(), cid)
    override suspend fun overview(cid: String) = api.qaOverview(baseUrl(), cid)
    override suspend fun targets(cid: String) = api.qaTargets(baseUrl(), cid)
    override suspend fun triage(cid: String) = api.qaTriage(baseUrl(), cid)
    override suspend fun sessions(cid: String, kind: String?, status: String?, platform: String?, limit: Int?) =
        api.qaSessions(baseUrl(), cid, kind, status, platform, limit)
    override suspend fun scenarios(cid: String, status: String?, platform: String?) = api.qaScenarios(baseUrl(), cid, status, platform)
    override suspend fun requests(cid: String, status: String?, limit: Int?) = api.qaRequests(baseUrl(), cid, status, limit)
    override suspend fun session(sid: String) = api.qaSession(baseUrl(), sid)
    override suspend fun run(sid: String) = api.qaRun(baseUrl(), sid)
    override suspend fun scenario(scid: String) = api.qaScenario(baseUrl(), scid)
    override suspend fun request(rid: String) = api.qaRequest(baseUrl(), rid)
    override suspend fun taskQa(tid: String) = api.qaTaskQa(baseUrl(), tid)
    override suspend fun frame(fid: String) = api.qaFrame(baseUrl(), fid)
}
