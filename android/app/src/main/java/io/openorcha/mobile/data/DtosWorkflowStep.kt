package io.openorcha.mobile.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/* The step types of Workflows 2.0 (PR #486). `step` and `qa` are `StepSpec` and `QaStepSpec` in
   /openapi.json. `watch`, `history` and the proof have no field list there: their names follow
   `workflow_steps.py` and `workflow_proof.py`. Only what the phone shows or sends back. */

/** Who or what does a step. A person, a gate and a watch never have a worker. */
enum class WorkflowStepKind(val key: String) {
    Agent("agent"), Qa("qa"), Watch("watch"), Person("person"), Gate("gate");

    val hasNoAgent: Boolean get() = this == Person || this == Gate || this == Watch

    companion object {
        fun of(key: String): WorkflowStepKind = entries.firstOrNull { it.key == key } ?: Agent
    }
}

@Serializable
data class WorkflowStepDto(
    val kind: String = "agent",
    /** The person of a person step or a gate; null: the owner of the workflow. */
    @SerialName("person_id") val personId: String? = null,
    /** It cannot be undone, for example a release to a store; [outward] says where it goes. */
    val irreversible: Boolean = false,
    val outward: String? = null,
    val gate: WorkflowGateDto? = null,
    val watch: WorkflowWatchSpecDto? = null,
)

@Serializable
data class WorkflowGateDto(
    val choices: List<String> = listOf("go", "no_go", "send_back"),
    @SerialName("require_reason") val requireReason: List<String> = listOf("no_go", "send_back"),
)

/** Which outcome each outside state leads to. */
@Serializable
data class WorkflowWatchSpecDto(@SerialName("state_map") val stateMap: Map<String, String> = emptyMap())

@Serializable
data class WorkflowQaStepDto(
    val kind: String = "check",
    val platform: String? = null,
    val device: String? = null,
    val focus: String? = null,
)

/** The readings of a watch step. */
@Serializable
data class WorkflowWatchDto(
    val observations: List<Reading> = emptyList(),
    val latest: Reading? = null,
    @SerialName("next_check_at") val nextCheckAt: String? = null,
    /** The status command or address failed; it tries again. */
    val error: String? = null,
    /** The readings stopped: only a person can say what happened. */
    @SerialName("needs_owner") val needsOwner: String? = null,
    val outcomes: List<String> = emptyList(),
) {
    @Serializable
    data class Reading(
        val state: String = "",
        val summary: String? = null,
        @SerialName("observed_at") val observedAt: String? = null,
        @SerialName("created_at") val createdAt: String? = null,
    ) {
        val at: String? get() = observedAt ?: createdAt
    }
}

/** One outcome that a step reported, with the round of its loop. */
@Serializable
data class WorkflowStepReportDto(
    val round: Int? = null,
    val outcome: String = "",
    val note: String? = null,
    val findings: List<String> = emptyList(),
)

/** `GET /api/workflows/{wid}/proof?step=…`: what a person reads before Go. */
@Serializable
data class WorkflowProofDto(
    val digest: String = "",
    /** The counts of a dry run are not from a real QA run. */
    @SerialName("dry_run") val dryRun: Boolean = false,
    val platforms: List<Platform> = emptyList(),
    val findings: Findings = Findings(),
    @SerialName("unit_only") val unitOnly: List<Titled> = emptyList(),
    val warnings: List<String> = emptyList(),
) {
    @Serializable
    data class Counts(val passed: Int = 0, val failed: Int = 0, val blocked: Int = 0, val skipped: Int = 0)

    @Serializable
    data class Failure(val title: String = "", val reason: String? = null)

    @Serializable
    data class Build(val type: String? = null, val version: String? = null, val build: String? = null, val commit: String? = null, val env: String? = null)

    /** One screenshot of a check, for `GET /api/qa/frames/{id}`. */
    @Serializable
    data class Frame(val id: String = "", val caption: String = "")

    /** One QA step of a platform. */
    @Serializable
    data class Step(
        val scope: String? = null,
        val status: String = "",
        val outcome: String? = null,
        /** The build that QA tested, or the planned one while [buildTested] is false. */
        val build: Build? = null,
        @SerialName("build_tested") val buildTested: Boolean = false,
        val failures: List<Failure> = emptyList(),
        val frames: List<Frame> = emptyList(),
    )

    /** How many approved scenarios Quality has for the platform; [warn]: fewer than the release wants. */
    @Serializable
    data class Coverage(val validated: Int = 0, val shared: Int = 0, val draft: Int = 0, val threshold: Int = 0, val warn: Boolean = false)

    @Serializable
    data class Platform(
        val platform: String = "",
        val word: String = "",
        val totals: Counts = Counts(),
        val checked: Boolean = false,
        val steps: List<Step> = emptyList(),
        val coverage: Coverage? = null,
    )

    @Serializable
    data class Finding(val title: String = "", val severity: String? = null, val state: String? = null)

    @Serializable
    data class Findings(val items: List<Finding> = emptyList())

    @Serializable
    data class Titled(val title: String? = null)
}
