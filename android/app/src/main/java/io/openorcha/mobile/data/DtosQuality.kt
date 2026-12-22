package io.openorcha.mobile.data

/* Quality (QA) read models. The live /openapi.json types only qa/setup/readiness; the other
   Quality read routes have an empty answer schema. The field names here come from the server
   code at main 10d0fd8c (portal_backend/qa_store.py, qa_routes.py, qa_runs_routes.py,
   qa_handoff.py, qa_scenarios.py, qa_triage.py).
   Decode rules: unknown keys are ignored; each field the server can leave null or absent is
   optional; one bad row never empties a list; only the fields a screen shows are declared
   (the large `measured`, `briefing`, `charter`, `report_md` and `logs` parts are skipped). */

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull

// ── Tolerant decoding ──────────────────────────────────────────────────────────

/** A list that keeps every row it can read: a row that fails to decode (or fails [keep]) is left out. */
open class QaRowsSerializer<T>(
    private val row: KSerializer<T>,
    private val keep: (T) -> Boolean = { true },
) : KSerializer<List<T>> {
    private val list = ListSerializer(row)
    override val descriptor: SerialDescriptor = list.descriptor

    override fun deserialize(decoder: Decoder): List<T> {
        val input = decoder as? JsonDecoder ?: return list.deserialize(decoder)
        val rows = input.decodeJsonElement() as? JsonArray ?: return emptyList()
        return rows.mapNotNull { el -> runCatching { input.json.decodeFromJsonElement(row, el) }.getOrNull()?.takeIf(keep) }
    }

    override fun serialize(encoder: Encoder, value: List<T>) = list.serialize(encoder, value)
}

object QaSessionRows : QaRowsSerializer<QaSessionDto>(QaSessionDto.serializer(), { it.id.isNotEmpty() })
object QaFindingRows : QaRowsSerializer<QaFindingDto>(QaFindingDto.serializer(), { it.id.isNotEmpty() })
object QaScenarioRows : QaRowsSerializer<QaScenarioDto>(QaScenarioDto.serializer(), { it.id.isNotEmpty() })
object QaRequestRows : QaRowsSerializer<QaRequestDto>(QaRequestDto.serializer(), { it.id.isNotEmpty() })
object QaVerdictRows : QaRowsSerializer<QaVerdictDto>(QaVerdictDto.serializer())
object QaStepRows : QaRowsSerializer<QaStepDto>(QaStepDto.serializer())
object QaCheckRows : QaRowsSerializer<QaScenarioCheckDto>(QaScenarioCheckDto.serializer())
object QaResultLineRows : QaRowsSerializer<QaResultLineDto>(QaResultLineDto.serializer())
object QaRoundRows : QaRowsSerializer<QaRoundDto>(QaRoundDto.serializer(), { it.id.isNotEmpty() })
object QaEvidenceRows : QaRowsSerializer<QaEvidenceDto>(QaEvidenceDto.serializer())
object QaFrameRefRows : QaRowsSerializer<QaFrameRefDto>(QaFrameRefDto.serializer(), { it.id.isNotEmpty() })
object QaTargetRows : QaRowsSerializer<QaTargetDto>(QaTargetDto.serializer())
object QaReadinessRows : QaRowsSerializer<QaReadinessPlatformDto>(QaReadinessPlatformDto.serializer())

/** A list of words: anything that is not a plain string is left out. */
object QaStringRows : KSerializer<List<String>> {
    private val list = ListSerializer(String.serializer())
    override val descriptor: SerialDescriptor = list.descriptor

    override fun deserialize(decoder: Decoder): List<String> {
        val input = decoder as? JsonDecoder ?: return list.deserialize(decoder)
        val rows = input.decodeJsonElement() as? JsonArray ?: return emptyList()
        return rows.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.contentOrNull }
    }

    override fun serialize(encoder: Encoder, value: List<String>) = list.serialize(encoder, value)
}

/**
 * The overview's platform map. A platform that fails to decode stays in the map with no
 * counts, so the answer reads as not whole (see QaOverviewDto.isWhole) and its sums are unknown.
 */
object QaOverviewPlatforms : KSerializer<Map<String, QaOverviewPlatformDto>> {
    private val map = MapSerializer(String.serializer(), QaOverviewPlatformDto.serializer())
    override val descriptor: SerialDescriptor = map.descriptor

    override fun deserialize(decoder: Decoder): Map<String, QaOverviewPlatformDto> {
        val input = decoder as? JsonDecoder ?: return map.deserialize(decoder)
        val obj = input.decodeJsonElement() as? JsonObject ?: return emptyMap()
        return obj.mapValues { (_, el) ->
            runCatching { input.json.decodeFromJsonElement(QaOverviewPlatformDto.serializer(), el) }.getOrNull() ?: QaOverviewPlatformDto()
        }
    }

    override fun serialize(encoder: Encoder, value: Map<String, QaOverviewPlatformDto>) = map.serialize(encoder, value)
}

private fun JsonElement?.child(key: String): JsonElement? = (this as? JsonObject)?.get(key)
private fun JsonElement?.sizeOf(key: String): Int? = (child(key) as? JsonArray)?.size
private fun JsonElement?.number(key: String): JsonPrimitive? = (child(key) as? JsonPrimitive)?.takeIf { !it.isString }
private fun JsonElement?.text(key: String): String? =
    (child(key) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { it.isNotBlank() }

// ── Readiness and overview (Home card) ─────────────────────────────────────────

/** GET C/qa/setup/readiness (typed in the spec as QaReadiness). */
@Serializable
data class QaReadinessDto(
    val available: Boolean = false,
    val reason: String? = null,
    @Serializable(with = QaReadinessRows::class) val platforms: List<QaReadinessPlatformDto> = emptyList(),
)

@Serializable
data class QaReadinessPlatformDto(
    val platform: String = "",
    val ready: Boolean = false,
    val words: String? = null,
)

/** GET C/qa/overview: per-platform counts. The card adds the platforms. */
@Serializable
data class QaOverviewDto(
    @Serializable(with = QaOverviewPlatforms::class) val platforms: Map<String, QaOverviewPlatformDto> = emptyMap(),
) {
    /**
     * Every count the Home card adds is in the answer: at least one platform, and each platform
     * has its draft count and its open-findings count. The server sends all of them today. An
     * answer that is not whole has unknown sums; the card never shows a missing count as 0.
     */
    val isWhole: Boolean get() = platforms.isNotEmpty() && platforms.values.all { it.scenarios?.draft != null && it.openFindings != null }

    /** Drafts to review over all platforms; null when a count is missing (unknown, not zero). */
    val draftsToReview: Int? get() = if (isWhole) platforms.values.sumOf { it.scenarios?.draft ?: 0 } else null

    /** Open findings over all platforms; null when a count is missing (unknown, not zero). */
    val openFindings: Int? get() = if (isWhole) platforms.values.sumOf { it.openFindings ?: 0 } else null
}

/** An answer that decoded but lacks a value the screen needs: the load counts as failed, the last good data stays. */
class QaIncompleteAnswer(what: String) : Exception("The $what answer is incomplete")

@Serializable
data class QaOverviewPlatformDto(
    val scenarios: QaScenarioCountsDto? = null,
    @SerialName("open_findings") val openFindings: Int? = null,
    val untriaged: Int? = null,
)

@Serializable
data class QaScenarioCountsDto(
    val draft: Int? = null,
    val validated: Int? = null,
    val paused: Int? = null,
    val retired: Int? = null,
)

/** GET C/qa/targets: the apps set up for Quality (the Platform chip lists these). */
@Serializable
data class QaTargetsResponse(
    @Serializable(with = QaTargetRows::class) val targets: List<QaTargetDto> = emptyList(),
)

@Serializable
data class QaTargetDto(
    val platform: String = "",
    @SerialName("app_id") val appId: String? = null,
    @SerialName("app_name") val appName: String? = null,
    @SerialName("device_name") val deviceName: String? = null,
)

// ── Runs (sessions) ────────────────────────────────────────────────────────────

/** GET C/qa/sessions. */
@Serializable
data class QaSessionsResponse(
    @Serializable(with = QaSessionRows::class) val sessions: List<QaSessionDto> = emptyList(),
)

/**
 * One run. A list row and GET /api/qa/sessions/{sid} share the fields; the detail answer adds
 * [findings], [verdicts], [stepsCount] and [framesCount] (null on a list row).
 * `result` changes shape with the run's state, so it stays raw and is read through the
 * accessors below: a part the row does not carry is null, never zero.
 */
@Serializable
data class QaSessionDto(
    val id: String = "",
    @SerialName("container_id") val containerId: String? = null,
    val kind: String = "",
    val platform: String = "",
    val status: String = "",
    @SerialName("task_id") val taskId: String? = null,
    @SerialName("agent_id") val agentId: String? = null,
    @SerialName("device_name") val deviceName: String? = null,
    @SerialName("app_id") val appId: String? = null,
    @SerialName("budget_minutes") val budgetMinutes: Double? = null,
    val goal: String? = null,
    val result: JsonElement? = null,
    @SerialName("started_at") val startedAt: String? = null,
    @SerialName("ended_at") val endedAt: String? = null,
    @SerialName("last_seen_at") val lastSeenAt: String? = null,
    val name: String? = null,
    @SerialName("build_label") val buildLabel: String? = null,
    @SerialName("request_id") val requestId: String? = null,
    @SerialName("agent_alias") val agentAlias: String? = null,
    @SerialName("task_title") val taskTitle: String? = null,
    val queued: Boolean? = null,
    @SerialName("stop_reason") val stopReason: String? = null,
    @SerialName("run_id") val runId: String? = null,
    @Serializable(with = QaFindingRows::class) val findings: List<QaFindingDto>? = null,
    @Serializable(with = QaVerdictRows::class) val verdicts: List<QaVerdictDto>? = null,
    @SerialName("steps_count") val stepsCount: Int? = null,
    @SerialName("frames_count") val framesCount: Int? = null,
) {
    /** Number of ids in `result.findings`; null when the row does not carry the list. */
    val findingCount: Int? get() = result.sizeOf("findings")
    val draftCount: Int? get() = result.sizeOf("drafts")
    val screenCount: Int? get() = result.number("screens")?.intOrNull
    val stepCount: Int? get() = result.number("steps")?.intOrNull
    val resultReason: String? get() = result.text("reason")
    val resultError: String? get() = result.text("error")
    val usedSeconds: Double? get() = result.child("budget").number("used_s")?.doubleOrNull
    val budgetLimitMinutes: Double? get() = result.child("budget").number("minutes")?.doubleOrNull ?: budgetMinutes
    val endedEarly: Boolean? get() = result.child("budget").number("ended_early")?.booleanOrNull
}

/** One finding (qa_findings row). `platform` and the titles are joined in by the triage and detail routes. */
@Serializable
data class QaFindingDto(
    val id: String = "",
    @SerialName("session_id") val sessionId: String? = null,
    @SerialName("task_id") val taskId: String? = null,
    val severity: String = "",
    val status: String = "",
    val title: String? = null,
    val detail: String? = null,
    val expected: String? = null,
    val actual: String? = null,
    @SerialName("frame_ids") @Serializable(with = QaStringRows::class) val frameIds: List<String> = emptyList(),
    @SerialName("start_seq") val startSeq: Int? = null,
    @SerialName("end_seq") val endSeq: Int? = null,
    @SerialName("screen_key") val screenKey: String? = null,
    @SerialName("filed_task_id") val filedTaskId: String? = null,
    @SerialName("filed_task_title") val filedTaskTitle: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("scenario_id") val scenarioId: String? = null,
    @SerialName("request_id") val requestId: String? = null,
    val platform: String? = null,
    @SerialName("agent_alias") val agentAlias: String? = null,
    @SerialName("task_title") val taskTitle: String? = null,
)

/** One verdict of a check run: one criterion of one scenario. */
@Serializable
data class QaVerdictDto(
    val id: String? = null,
    @SerialName("session_id") val sessionId: String? = null,
    @SerialName("scenario_id") val scenarioId: String? = null,
    @SerialName("criterion_index") val criterionIndex: Int? = null,
    val verdict: String = "",
    val note: String? = null,
    @SerialName("frame_ids") @Serializable(with = QaStringRows::class) val frameIds: List<String> = emptyList(),
    @SerialName("created_at") val createdAt: String? = null,
)

/** One recorded step of a run (the finding's steps come from `start_seq`..`end_seq`). */
@Serializable
data class QaStepDto(
    val seq: Int? = null,
    val kind: String = "",
    val args: JsonElement? = null,
    val result: JsonElement? = null,
    @SerialName("screen_key") val screenKey: String? = null,
    @SerialName("frame_id") val frameId: String? = null,
    val at: String? = null,
) {
    /** The step's own line, when the run wrote one (the web's steps to reproduce use it first). */
    val resultText: String? get() = (result as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

    /**
     * What the step acted on: its target, else its key, address, app or direction. The server
     * sends `args.target` as an object `{spec, label, role}`; only the label reads as words
     * (a spec is a screen reference or coordinates). A plain text target is read too.
     */
    val target: String? get() =
        args.child("target").text("label") ?: args.text("target") ?: args.text("key") ?: args.text("url") ?: args.text("app") ?: args.text("direction")

    /** The text a type step entered. */
    val typedText: String? get() = args.text("text")
}

/** GET /api/qa/sessions/{sid}/run: the run's document (check run board, finding steps). */
@Serializable
data class QaRunDto(
    val session: QaSessionDto? = null,
    @Serializable(with = QaFindingRows::class) val findings: List<QaFindingDto> = emptyList(),
    @Serializable(with = QaVerdictRows::class) val verdicts: List<QaVerdictDto> = emptyList(),
    @Serializable(with = QaStepRows::class) val steps: List<QaStepDto> = emptyList(),
    @Serializable(with = QaScenarioRows::class) val scenarios: List<QaScenarioDto> = emptyList(),
    @SerialName("steps_count") val stepsCount: Int? = null,
)

/** GET C/qa/triage: Untriaged is the newest 100; Needs a person and Decided share one list of the newest 100. */
@Serializable
data class QaTriageDto(
    @Serializable(with = QaFindingRows::class) val untriaged: List<QaFindingDto> = emptyList(),
    @SerialName("needs_person") @Serializable(with = QaFindingRows::class) val needsPerson: List<QaFindingDto> = emptyList(),
    @Serializable(with = QaFindingRows::class) val decided: List<QaFindingDto> = emptyList(),
)

// ── Scenarios (drafts) ─────────────────────────────────────────────────────────

/** GET C/qa/scenarios. */
@Serializable
data class QaScenariosResponse(
    @Serializable(with = QaScenarioRows::class) val scenarios: List<QaScenarioDto> = emptyList(),
)

/** One evidence row of a scenario (table `qa_scenario_evidence`): what the drafter saw for one criterion. */
@Serializable
data class QaEvidenceDto(
    @SerialName("criterion_index") val criterionIndex: Int? = null,
    /** "verified", "unconfirmed" or "code_only". */
    val status: String = "",
    @SerialName("frame_id") val frameId: String? = null,
    val note: String? = null,
)

/** One picture a scenario shows: `{id, width, height, created_at, url}`; the app builds the frame path from the id. */
@Serializable
data class QaFrameRefDto(
    val id: String = "",
    val width: Int? = null,
    val height: Int? = null,
)

@Serializable
data class QaScenarioDto(
    val id: String = "",
    val platform: String = "",
    val status: String = "",
    val name: String? = null,
    val category: String? = null,
    val persona: String? = null,
    val description: String? = null,
    @Serializable(with = QaStringRows::class) val criteria: List<String> = emptyList(),
    @Serializable(with = QaCheckRows::class) val checks: List<QaScenarioCheckDto> = emptyList(),
    @Serializable(with = QaStringRows::class) val tags: List<String> = emptyList(),
    val source: String? = null,
    @SerialName("status_reason") val statusReason: String? = null,
    @SerialName("status_until") val statusUntil: String? = null,
    @SerialName("session_id") val sessionId: String? = null,
    @SerialName("task_id") val taskId: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
    @SerialName("validated_at") val validatedAt: String? = null,
    @SerialName("quarantined_at") val quarantinedAt: String? = null,
    @SerialName("quarantine_reason") val quarantineReason: String? = null,
    /** What the drafter saw for each criterion. Only in the answer for one scenario (`detail` in qa_scenarios.py). */
    @Serializable(with = QaEvidenceRows::class) val evidence: List<QaEvidenceDto>? = null,
    /** The pictures that evidence (and the walk) show. Only in the answer for one scenario. */
    @Serializable(with = QaFrameRefRows::class) val frames: List<QaFrameRefDto>? = null,
) {
    /** The web's Quarantined marker: a flag beside the status, never a status of its own. */
    val quarantined: Boolean get() = !quarantinedAt.isNullOrBlank()
}

@Serializable
data class QaScenarioCheckDto(
    @SerialName("criterion_index") val criterionIndex: Int? = null,
    val line: String? = null,
)

// ── QA requests ────────────────────────────────────────────────────────────────

/** GET C/qa/requests. */
@Serializable
data class QaRequestsResponse(
    @Serializable(with = QaRequestRows::class) val requests: List<QaRequestDto> = emptyList(),
)

/**
 * One QA request. A list row and GET /api/qa/requests/{rid} share the fields; the detail
 * answer adds [sessions] and [findings] (null on a list row). `result` stays raw: its shape
 * differs between a finished, a cancelled and a failed request.
 */
/** One round of a QA request chain (`rounds_of` in qa_handoff.py): `{id, round, status, summary}`. */
@Serializable
data class QaRoundDto(
    val id: String = "",
    val round: Int? = null,
    val status: String = "",
    val summary: String? = null,
)

@Serializable
data class QaRequestDto(
    val id: String = "",
    val kind: String = "",
    val platform: String = "",
    val status: String = "",
    val origin: String? = null,
    @SerialName("source_task_id") val sourceTaskId: String? = null,
    @SerialName("source_workflow_id") val sourceWorkflowId: String? = null,
    @SerialName("source_agent_id") val sourceAgentId: String? = null,
    @SerialName("requested_by_agent_id") val requestedByAgentId: String? = null,
    @SerialName("approved_by_agent_id") val approvedByAgentId: String? = null,
    @SerialName("qa_task_id") val qaTaskId: String? = null,
    val round: Int? = null,
    @SerialName("max_rounds") val maxRounds: Int? = null,
    val focus: String? = null,
    val minutes: Double? = null,
    @Serializable(with = QaStringRows::class) val acceptance: List<String> = emptyList(),
    val result: JsonElement? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("finished_at") val finishedAt: String? = null,
    @SerialName("source_task_title") val sourceTaskTitle: String? = null,
    @SerialName("source_workflow_title") val sourceWorkflowTitle: String? = null,
    @SerialName("qa_task_title") val qaTaskTitle: String? = null,
    @SerialName("source_agent_alias") val sourceAgentAlias: String? = null,
    @SerialName("requested_by_alias") val requestedByAlias: String? = null,
    @SerialName("approved_by_alias") val approvedByAlias: String? = null,
    @SerialName("session_id") val sessionId: String? = null,
    @SerialName("session_status") val sessionStatus: String? = null,
    @SerialName("agent_alias") val agentAlias: String? = null,
    @Serializable(with = QaSessionRows::class) val sessions: List<QaSessionDto>? = null,
    @Serializable(with = QaFindingRows::class) val findings: List<QaFindingDto>? = null,
    /** "report" or "reopen" (send the task back when QA fails). */
    @SerialName("on_fail") val onFail: String? = null,
    /** Every round of this request's chain, oldest first. Only in the answer for one request. */
    @Serializable(with = QaRoundRows::class) val rounds: List<QaRoundDto>? = null,
) {
    val resultSummary: String? get() = result.text("summary")
    val failingFindings: Int? get() = result.number("failing_findings")?.intOrNull
    val resultFindingCount: Int? get() = result.sizeOf("finding_ids")
    val resultDraftCount: Int? get() = result.sizeOf("draft_ids")

    /** Acceptance lines in the result: how many there are and how many passed. */
    val resultLineCount: Int get() = result.sizeOf("lines") ?: 0
    val resultLinePassCount: Int get() = (result.child("lines") as? JsonArray)?.count { it.text("verdict") == "pass" } ?: 0
    val resultLineFailCount: Int get() = (result.child("lines") as? JsonArray)?.count { it.text("verdict") == "fail" } ?: 0

    /** The acceptance lines with their verdicts; empty until QA answers. A bad line is left out. */
    fun resultLines(json: kotlinx.serialization.json.Json): List<QaResultLineDto> {
        val lines = result.child("lines") ?: return emptyList()
        return runCatching { json.decodeFromJsonElement(QaResultLineRows, lines) }.getOrDefault(emptyList())
    }
}

@Serializable
data class QaResultLineDto(
    val index: Int? = null,
    val text: String? = null,
    val verdict: String? = null,
    val note: String? = null,
    @SerialName("frame_ids") @Serializable(with = QaStringRows::class) val frameIds: List<String> = emptyList(),
    @SerialName("session_id") val sessionId: String? = null,
)

// ── Task page ──────────────────────────────────────────────────────────────────

/** GET /api/tasks/{tid}/qa: everything Quality knows about one task. */
@Serializable
data class QaTaskDto(
    @SerialName("task_id") val taskId: String? = null,
    @Serializable(with = QaSessionRows::class) val sessions: List<QaSessionDto> = emptyList(),
    @Serializable(with = QaFindingRows::class) val findings: List<QaFindingDto> = emptyList(),
    @Serializable(with = QaScenarioRows::class) val scenarios: List<QaScenarioDto> = emptyList(),
    @Serializable(with = QaVerdictRows::class) val verdicts: List<QaVerdictDto> = emptyList(),
    @Serializable(with = QaRequestRows::class) val requests: List<QaRequestDto> = emptyList(),
    /** The task's own "Send to QA when finished". */
    @SerialName("on_done") val onDone: QaOnDone = QaOnDone(),
) {
    /** A task without QA has no Quality section. */
    val hasQa: Boolean get() = sessions.isNotEmpty() || findings.isNotEmpty() || scenarios.isNotEmpty() || requests.isNotEmpty()
}
