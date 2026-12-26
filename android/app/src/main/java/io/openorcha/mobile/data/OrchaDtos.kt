package io.openorcha.mobile.data

/** Defines read-side DTOs that mirror Orcha's OpenAPI response contracts. */

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

@Serializable
data class ContainersResponse(
    val containers: List<ContainerDto> = emptyList(),
)

@Serializable
data class ContainerSnapshot(
    val container: ContainerDto,
    val agents: List<AgentDto> = emptyList(),
    val tasks: List<TaskDto> = emptyList(),
    val requests: List<RequestDto> = emptyList(),
    @SerialName("task_total") val taskTotal: Int? = null,
    @SerialName("request_total") val requestTotal: Int? = null,
    /** Server-computed, non-capped OPEN counts (iOS `taskOpenTotalRaw` parity) —
     *  additive fields, null on a pre-fix server. Read via [taskOpenTotal]. */
    @SerialName("task_open_total") private val taskOpenTotalRaw: Int? = null,
    @SerialName("request_open_total") private val requestOpenTotalRaw: Int? = null,
    /** status -> count over every task in the project, root excluded, not capped by
     *  `task_limit` (a missing status means 0). Additive: null on an older server, where
     *  the Tasks tab counts the loaded rows instead. */
    @SerialName("task_status_counts") val taskStatusCounts: Map<String, Int>? = null,
) {
    /** Non-terminal (open) task count — prefers the server's true count over the
     *  capped/priority-ordered `tasks` array; falls back to counting the loaded rows
     *  on an older server (iOS `ContainerSnapshot.taskOpenTotal` parity). */
    val taskOpenTotal: Int
        get() = taskOpenTotalRaw
            ?: tasks.count { it.status != "completed" && it.status != "cancelled" }

    /** Open (status == "open") request count — same contract as [taskOpenTotal]. */
    val requestOpenTotal: Int
        get() = requestOpenTotalRaw ?: requests.count { it.status == "open" }
}

@Serializable
data class ContainerDto(
    val id: String,
    val name: String,
    val description: String? = null,
    val status: String = "unknown",
    @SerialName("root_task_id") val rootTaskId: String? = null,
    @SerialName("wakes_enabled") val wakesEnabled: Boolean? = null,
    @SerialName("autonomy_level") val autonomyLevel: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("completed_at") val completedAt: String? = null,
    /** The container's currently-bound repo ("owner/name"), or null. GitHub hub entry
     *  point parity (iOS `ContainerDto.githubRepo`). */
    @SerialName("github_repo") val githubRepo: String? = null,
    /** D14 project icon, kept raw (any shape decodes) and read via [projectIcon]. */
    val icon: kotlinx.serialization.json.JsonElement? = null,
) {
    /** The validated icon, or null (unset / malformed → the neutral default glyph). */
    val projectIcon: io.openorcha.mobile.domain.ProjectIconValue?
        get() = io.openorcha.mobile.domain.ProjectIcons.parse(icon)
}

@Serializable
data class AgentDto(
    val id: String,
    val alias: String,
    val role: String? = null,
    val kind: String = "ai",
    val status: String? = null,
    val model: String? = null,
    @SerialName("prompt_preview") val promptPreview: String? = null,
    @SerialName("wake_enabled") val wakeEnabled: Boolean? = null,
    @SerialName("auto_wake_interval_secs") val autoWakeIntervalSecs: Int? = null,
    @SerialName("current_task") val currentTask: AgentTaskRef? = null,
    @SerialName("active_run") val activeRun: ActiveRunDto? = null,
    @SerialName("last_active") val lastActive: String? = null,
    @SerialName("heartbeat_age_secs") val heartbeatAgeSecs: Double? = null,
    @SerialName("terminated_at") val terminatedAt: String? = null,
    /** The signed-in GitHub login for a human agent, or null (self-host / unmapped).
     *  Drives the GitHub hub's "Mine" filter (iOS `AgentDto.githubLogin`). */
    @SerialName("github_login") val githubLogin: String? = null,
    /** Owner / member / viewer for a human on this project (iOS `memberRole`). */
    @SerialName("member_role") val memberRole: String? = null,
)

@Serializable
data class AgentTaskRef(
    @SerialName("task_id") val taskId: String? = null,
    val title: String? = null,
)

@Serializable
data class ActiveRunDto(
    @SerialName("run_id") val runId: String,
    @SerialName("wake_event") val wakeEvent: String? = null,
    @SerialName("wake_kind") val wakeKind: String? = null,
    val runtime: String? = null,
    @SerialName("task_id") val taskId: String? = null,
    @SerialName("task_title") val taskTitle: String? = null,
    @SerialName("started_at") val startedAt: String? = null,
)

@Serializable
data class TaskDto(
    val id: String,
    val title: String,
    val description: String? = null,
    @SerialName("definition_of_done") val definitionOfDone: String? = null,
    val status: String = "unknown",
    val priority: Int? = null,
    @Serializable(with = FlexibleResultSerializer::class)
    val result: String? = null,
    @SerialName("is_root") val isRoot: Boolean = false,
    @SerialName("created_by_agent_id") val createdByAgentId: String? = null,
    @SerialName("owner_alias") val ownerAlias: String? = null,
    @SerialName("owner_id") val ownerId: String? = null,
    val assignees: List<String> = emptyList(),
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("started_at") val startedAt: String? = null,
    @SerialName("completed_at") val completedAt: String? = null,
    @SerialName("message_summary") val messageSummary: MessageSummaryDto? = null,
    @SerialName("plan_message") val planMessage: TaskMessageDto? = null,
    @SerialName("plan_decision")
    @Serializable(with = FlexiblePlanDecisionSerializer::class)
    val planDecision: String? = null,
    @SerialName("depends_on") val dependsOn: List<String> = emptyList(),
    /** Collab v1: the assigned human reviewer (null = anyone). Shapes in DtosTask.kt. */
    @SerialName("reviewer_agent_id") val reviewerAgentId: String? = null,
    /** mig 057: how the reviewer was chosen (manager chain / owner / fallback). */
    @SerialName("review_routing") val reviewRouting: ReviewRoutingDto? = null,
    /** mig 057: the AI manager's advisory pre-review (a human still verifies). */
    @SerialName("manager_review") val managerReview: ManagerReviewDto? = null,
    /** "on" = the task runs by itself; null on a server that does not send it. */
    val autonomy: String? = null,
    @SerialName("autonomy_revision") val autonomyRevision: Int? = null,
    /** "project" = Autonomy came from the project's setting for new tasks. */
    @SerialName("autonomy_source") val autonomySource: String? = null,
    /** Where the finished task is in its QA rounds; read it through TaskAttention.kt. */
    @SerialName("qa_hold")
    @Serializable(with = FlexibleQaHoldSerializer::class)
    val qaHold: QaHoldDto? = null,
    /** Set while the task is blocked on a person; null on a server that does not send it. */
    @SerialName("waits_for_person") val waitsForPerson: TaskWaitDto? = null,
    @SerialName("workflow_id") val workflowId: String? = null,
    @SerialName("helper_parent_task_id") val helperParentTaskId: String? = null,
    @SerialName("helper_level") val helperLevel: Int? = null,
    /** Only id, title and status are known: a task of "Depends on" that no list on the phone has yet. */
    @Transient val partial: Boolean = false,
)

@Serializable
data class MessageSummaryDto(
    val count: Int = 0,
    val last: TaskMessageDto? = null,
)

@Serializable
data class TaskMessageDto(
    @SerialName("message_id") val messageId: String? = null,
    @SerialName("author_id") val authorId: String? = null,
    @SerialName("author_alias") val authorAlias: String? = null,
    @SerialName("is_human") val isHuman: Boolean = false,
    val body: String = "",
    val attachments: List<JsonElement> = emptyList(),
    @SerialName("created_at") val createdAt: String? = null,
)

@Serializable
data class RequestDto(
    val id: String,
    val type: String = "info",
    val status: String = "open",
    val priority: Int? = null,
    val payload: String = "",
    val response: String? = null,
    @SerialName("rejection_reason") val rejectionReason: String? = null,
    @SerialName("requester_id") val requesterId: String? = null,
    @SerialName("requester_alias") val requesterAlias: String? = null,
    @SerialName("target_id") val targetId: String? = null,
    @SerialName("target_alias") val targetAlias: String? = null,
    @SerialName("parent_request_id") val parentRequestId: String? = null,
    @SerialName("chain_depth") val chainDepth: Int = 0,
    @SerialName("spawned_task_id") val spawnedTaskId: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("responded_at") val respondedAt: String? = null,
    @SerialName("closed_at") val closedAt: String? = null,
    @SerialName("expires_at") val expiresAt: String? = null,
    val detail: JsonElement? = null,
    @SerialName("task_link") val taskLink: TaskLinkDto? = null,
)

@Serializable
data class TaskLinkDto(
    @SerialName("task_id") val taskId: String? = null,
    val title: String? = null,
)

@Serializable
data class TaskMessagesResponse(
    @SerialName("task_id") val taskId: String,
    val task: TaskHeaderDto? = null,
    val messages: List<TaskMessageDto> = emptyList(),
    // keyset paging (issue 4): older pages via ?before=<next_before>&before_id=<next_before_id>
    @SerialName("has_more") val hasMore: Boolean? = null,
    @SerialName("next_before") val nextBefore: String? = null,
    @SerialName("next_before_id") val nextBeforeId: String? = null,
)

@Serializable
data class TaskHeaderDto(
    val title: String,
    val description: String? = null,
    @SerialName("definition_of_done") val definitionOfDone: String? = null,
)

@Serializable
data class RunsResponse(
    @SerialName("task_id") val taskId: String? = null,
    @SerialName("agent_id") val agentId: String? = null,
    val runs: List<RunDto> = emptyList(),
)

@Serializable
data class RunDto(
    @SerialName("run_id") val runId: String,
    @SerialName("agent_id") val agentId: String? = null,
    @SerialName("agent_alias") val agentAlias: String? = null,
    @SerialName("task_id") val taskId: String? = null,
    @SerialName("task_title") val taskTitle: String? = null,
    val status: String = "unknown",
    @SerialName("wake_kind") val wakeKind: String? = null,
    @SerialName("wake_event") val wakeEvent: String? = null,
    val runtime: String? = null,
    @SerialName("started_at") val startedAt: String? = null,
    @SerialName("ended_at") val endedAt: String? = null,
    @SerialName("exit_code") val exitCode: Int? = null,
)

@Serializable
data class ModelsResponse(
    val models: List<ModelDto> = emptyList(),
    val default: String? = null,
)

@Serializable
data class ModelDto(
    val id: String,
    val name: String? = null,
    val provider: String? = null,
    val runtime: String? = null,
)

@Serializable
data class ConversationDto(
    val id: String,
    @SerialName("agent_id") val agentId: String? = null,
    val status: String? = null,
    @SerialName("started_at") val startedAt: String? = null,
    @SerialName("last_turn_at") val lastTurnAt: String? = null,
)

@Serializable
data class ConversationResponse(
    val conversation: ConversationDto? = null,
    val turns: List<TurnDto> = emptyList(),
    val created: Boolean? = null,
)

@Serializable
data class TurnsResponse(
    @SerialName("conversation_id") val conversationId: String? = null,
    val turns: List<TurnDto> = emptyList(),
)

@Serializable
data class TurnDto(
    val id: String? = null,
    val seq: Int = 0,
    val role: String = "human",
    @SerialName("author_agent_id") val authorAgentId: String? = null,
    val content: String = "",
    @SerialName("run_id") val runId: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
)
