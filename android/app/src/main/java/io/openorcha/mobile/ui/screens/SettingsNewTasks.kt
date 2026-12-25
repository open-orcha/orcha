package io.openorcha.mobile.ui.screens

/* Settings, "New tasks": Autonomy, Send to QA and Failed QA rounds, with the two questions a
   change can ask. State and rules: TaskDefaultsController.kt and TaskDefaultsUx.kt. */

import io.openorcha.mobile.ui.components.KeepInList
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.openorcha.mobile.data.AgentDto
import io.openorcha.mobile.data.ProjectApi
import io.openorcha.mobile.data.StoredContainer
import io.openorcha.mobile.data.WorkflowApiException
import io.openorcha.mobile.data.getTaskDefaults
import io.openorcha.mobile.data.putTaskDefaults
import io.openorcha.mobile.domain.TaskDefaultsUx
import io.openorcha.mobile.ui.LocalAccess
import io.openorcha.mobile.ui.TaskDefaultsController
import io.openorcha.mobile.ui.TaskDefaultsQuestion
import io.openorcha.mobile.ui.TaskDefaultsState
import io.openorcha.mobile.ui.TaskInsightsController
import io.openorcha.mobile.ui.components.Banner
import io.openorcha.mobile.ui.components.BannerKind
import io.openorcha.mobile.ui.components.LAvatar
import io.openorcha.mobile.ui.components.LButton
import io.openorcha.mobile.ui.components.LButtonKind
import io.openorcha.mobile.ui.components.LCard
import io.openorcha.mobile.ui.components.LDivider
import io.openorcha.mobile.ui.components.LSection
import io.openorcha.mobile.ui.components.LSpace
import io.openorcha.mobile.ui.components.LType
import io.openorcha.mobile.ui.components.ltype
import io.openorcha.mobile.ui.icons.OrchaIcons
import io.openorcha.mobile.ui.theme.Orcha

@Composable
internal fun rememberTaskDefaults(container: StoredContainer?, onSaved: () -> Unit): TaskDefaultsController {
    val scope = rememberCoroutineScope()
    val saved by rememberUpdatedState(onSaved)
    val api = TaskInsightsController.sharedApi
    val controller = remember(container?.id, container?.baseUrl, container?.humanAgentId) {
        val base = container?.baseUrl.orEmpty()
        val cid = container?.id.orEmpty()
        TaskDefaultsController(
            scope, container?.humanAgentId,
            // No project selected reads as "not there": nothing is shown.
            read = { if (container == null) throw WorkflowApiException("", 404) else api.getTaskDefaults(base, cid) },
            members = { container?.let { ProjectApi.members(base, cid) } },
            write = { api.putTaskDefaults(base, cid, container?.humanAgentId, it) },
            onSaved = { saved() },
        )
    }
    val access = LocalAccess.current
    LaunchedEffect(controller, access) { controller.actingAs(access) }
    LaunchedEffect(controller) { controller.load() }
    return controller
}

@Composable
internal fun NewTasksSection(state: TaskDefaultsState, controller: TaskDefaultsController) {
    val p = Orcha.palette
    LSection(TaskDefaultsUx.SECTION) {
        val d = state.shown
        if (d == null) {
            state.loadError?.let { Banner(BannerKind.Warn, it, action = "Try again", onAction = controller::load) }
            return@LSection
        }
        LCard {
            SwitchRow(TaskDefaultsUx.AUTONOMY, d.autonomyOn, state.enabled, controller::setAutonomy, subtitle = TaskDefaultsUx.AUTONOMY_LINE)
            LDivider(Modifier.padding(vertical = LSpace.s))
            val locked = TaskDefaultsUx.qaLocked(d)
            SwitchRow(
                TaskDefaultsUx.SEND_TO_QA, d.sendToQaOn, state.enabled && !locked, controller::setSendToQa,
                subtitle = TaskDefaultsUx.SEND_TO_QA_LINE + if (locked) " " + TaskDefaultsUx.PAIR_LINE else "",
            )
            if (d.autonomyOn) {
                LDivider(Modifier.padding(vertical = LSpace.s))
                RoundsStepper(d.maxFailedQaRounds, state.enabled, controller::setRounds)
            }
        }
        state.error?.let { Banner(BannerKind.Danger, it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
        state.denial?.let {
            Text(it, style = ltype(LType.Meta), color = p.muted, modifier = Modifier.padding(horizontal = 4.dp))
        }
    }
}

/** The words, then minus, value, plus under them: it fits at the largest text size. */
@Composable
private fun RoundsStepper(value: Int, enabled: Boolean, onChange: (Int) -> Unit) {
    val p = Orcha.palette
    Column(Modifier.fillMaxWidth()) {
        Text(TaskDefaultsUx.ROUNDS, style = ltype(LType.BodyEmph), color = p.text)
        Text(TaskDefaultsUx.ROUNDS_LINE, style = ltype(LType.Meta), color = p.muted)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(LSpace.s)) {
            val fewer = enabled && value > TaskDefaultsUx.ROUNDS_RANGE.first
            val more = enabled && value < TaskDefaultsUx.ROUNDS_RANGE.last
            IconButton(onClick = { onChange(value - 1) }, enabled = fewer) {
                Icon(OrchaIcons.Remove, "Fewer failed QA rounds", tint = if (fewer) p.text2 else p.faint)
            }
            Text(
                "$value", style = ltype(LType.Headline), color = p.text, textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(min = 28.dp).semantics {
                    contentDescription = "${TaskDefaultsUx.ROUNDS}: $value"
                    liveRegion = LiveRegionMode.Polite
                },
            )
            IconButton(onClick = { onChange(value + 1) }, enabled = more) {
                Icon(OrchaIcons.Add, "More failed QA rounds", tint = if (more) p.text2 else p.faint)
            }
        }
    }
}

@Composable
internal fun TaskDefaultsQuestions(state: TaskDefaultsState, controller: TaskDefaultsController, agents: List<AgentDto>) {
    when (val q = state.question) {
        is TaskDefaultsQuestion.QaAgent -> QaAgentSheet(agents, controller::dismissQuestion, controller::answerQaAgent)
        is TaskDefaultsQuestion.OpenTasks -> OpenTasksDialog(q.count, controller::dismissQuestion, controller::answerOpenTasks)
        null -> Unit
    }
}

@Composable
private fun QaAgentSheet(agents: List<AgentDto>, onDismiss: () -> Unit, onAnswer: (String?) -> Unit) {
    val p = Orcha.palette
    val candidates = reassignCandidates(agents)
    var picked by remember { mutableStateOf<String?>(null) }
    InsightSheet(TaskDefaultsUx.NO_QA_AGENT, onDismiss) {
        Text("Choose the agent that tests the work, or create one.", style = ltype(LType.Body), color = p.text2)
        LButton("Create a QA agent", { onAnswer(null) }, icon = OrchaIcons.Add, modifier = Modifier.fillMaxWidth())
        if (candidates.isNotEmpty()) {
            LSection("Agents", count = candidates.size) {
                LCard(padding = 0.dp) {
                    candidates.forEachIndexed { i, a ->
                        if (i > 0) LDivider()
                        PickRow(a.alias, a.role, selected = picked == a.id, onClick = { picked = a.id }) {
                            LAvatar(a.alias, isAI = true, size = 28.dp)
                        }
                    }
                }
            }
            val target = candidates.firstOrNull { it.id == picked }
            LButton(
                target?.let { "Use ${it.alias} for QA" } ?: "Use this agent for QA",
                { target?.let { onAnswer(it.id) } },
                kind = LButtonKind.Primary, enabled = target != null, modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun OpenTasksDialog(count: Int, onDismiss: () -> Unit, onAnswer: (Boolean) -> Unit) {
    val p = Orcha.palette
    KeepInList()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Turn off Autonomy for…", style = ltype(LType.Headline)) },
        text = { Text(TaskDefaultsUx.openTasksLine(count), style = ltype(LType.Body)) },
        confirmButton = {
            // One under the other, so the longer label never gets cut at large text.
            Column(Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                LButton("New tasks only", { onAnswer(false) }, modifier = Modifier.fillMaxWidth())
                LButton(TaskDefaultsUx.alsoOpenLabel(count), { onAnswer(true) }, modifier = Modifier.fillMaxWidth())
                LButton("Cancel", onDismiss, kind = LButtonKind.Ghost, modifier = Modifier.fillMaxWidth())
            }
        },
        containerColor = p.surface,
        titleContentColor = p.text,
        textContentColor = p.text2,
        shape = RoundedCornerShape(12.dp),
    )
}
