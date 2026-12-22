package io.openorcha.mobile.data

/* Autonomy and Send to QA: the project's settings for new tasks
   (`GET/PUT /api/containers/{cid}/task-defaults`), a task's hold while QA tests it (`qa_hold`)
   and its own "Send to QA when finished" (`on_done` of `GET /api/tasks/{tid}/qa`). Every field
   has a default, so an older or newer server never breaks decoding. */

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

@Serializable
data class TaskDefaultsDto(
    @SerialName("container_id") val containerId: String? = null,
    val autonomy: String = "off",
    @SerialName("send_to_qa") val sendToQa: String = "off",
    @SerialName("max_failed_qa_rounds") val maxFailedQaRounds: Int = 3,
    val revision: Int = 0,
    @SerialName("updated_at") val updatedAt: String? = null,
    @SerialName("updated_by_agent_id") val updatedByAgentId: String? = null,
    @SerialName("updated_by_alias") val updatedByAlias: String? = null,
    @SerialName("qa_agent_id") val qaAgentId: String? = null,
    @SerialName("qa_agent_alias") val qaAgentAlias: String? = null,
    @SerialName("open_autonomous_tasks") val openAutonomousTasks: Int = 0,
    @SerialName("tasks_turned_off") val tasksTurnedOff: List<String> = emptyList(),
) {
    val autonomyOn: Boolean get() = autonomy == "on"
    val sendToQaOn: Boolean get() = sendToQa == "on"
}

/** One change of the project's settings. A null field is left out: no change. */
data class TaskDefaultsChange(
    val autonomy: Boolean? = null,
    val sendToQa: Boolean? = null,
    val maxFailedQaRounds: Int? = null,
    val qaAgentId: String? = null,
    val createQaAgent: Boolean = false,
    val alsoOpenTasks: Boolean = false,
) {
    fun toJson(actorId: String?): JsonObject = buildJsonObject {
        autonomy?.let { put("autonomy", onOff(it)) }
        sendToQa?.let { put("send_to_qa", onOff(it)) }
        maxFailedQaRounds?.let { put("max_failed_qa_rounds", it) }
        qaAgentId?.let { put("qa_agent_id", it) }
        if (createQaAgent) put("create_qa_agent", true)
        if (alsoOpenTasks) put("also_open_tasks", true)
        actorId?.let { put("actor_agent_id", it) }
    }

    private fun onOff(on: Boolean) = if (on) "on" else "off"
}

/** What a person has to do before this task goes on: `plan` | `question` | `qa_stopped`. */
@Serializable
data class TaskWaitDto(val reason: String = "", val text: String? = null)

/** `tasks.qa_hold`: where a finished task is in its QA rounds. */
data class QaHoldDto(
    /** `waiting` | `retry` | `fixing` | `stopped` */
    val state: String,
    val failed: Int = 0,
    val reason: String? = null,
)

/** `qa_hold` as an object, as JSON text, or null. Any other shape reads as no hold. */
object FlexibleQaHoldSerializer : KSerializer<QaHoldDto?> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("FlexibleQaHold", PrimitiveKind.STRING)

    override fun deserialize(decoder: Decoder): QaHoldDto? =
        (decoder as? JsonDecoder)?.decodeJsonElement()?.let(::read)

    private fun read(el: JsonElement): QaHoldDto? {
        val o = when (el) {
            is JsonObject -> el
            is JsonPrimitive -> el.contentOrNull?.let { runCatching { Json.parseToJsonElement(it) }.getOrNull() } as? JsonObject
            else -> null
        } ?: return null
        return QaHoldDto(
            state = (o["state"] as? JsonPrimitive)?.contentOrNull ?: return null,
            failed = (o["failed"] as? JsonPrimitive)?.intOrNull ?: 0,
            reason = (o["reason"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() },
        )
    }

    override fun serialize(encoder: Encoder, value: QaHoldDto?) {
        if (value == null) encoder.encodeNull() else encoder.encodeString(value.state)
    }
}

/**
 * A task's own "Send to QA when finished". [supported] = the server sent `on_done` at all (an
 * older one does not); [enabled] null = the task has no choice of its own.
 */
@Serializable(with = QaOnDoneSerializer::class)
data class QaOnDone(val supported: Boolean = false, val enabled: Boolean? = null)

object QaOnDoneSerializer : KSerializer<QaOnDone> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("QaOnDone", PrimitiveKind.STRING)

    override fun deserialize(decoder: Decoder): QaOnDone {
        val o = (decoder as? JsonDecoder)?.decodeJsonElement() as? JsonObject
        return QaOnDone(supported = true, enabled = (o?.get("enabled") as? JsonPrimitive)?.booleanOrNull)
    }

    override fun serialize(encoder: Encoder, value: QaOnDone) = encoder.encodeString(value.enabled.toString())
}

/** The answer of `PUT /api/tasks/{tid}/qa/on-done`. */
@Serializable
data class QaOnDoneResultDto(
    @SerialName("task_id") val taskId: String? = null,
    @SerialName("on_done") val onDone: QaOnDone = QaOnDone(),
)
