package io.openorcha.mobile.ui.screens

/* The task page's Autonomy and "Send to QA when finished" switches, inside "Task authority".
   Rules and words: TaskRunRules. State: TaskRunController, kept by the screen. */

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import io.openorcha.mobile.data.QaOnDone
import io.openorcha.mobile.data.StoredContainer
import io.openorcha.mobile.data.TaskDto
import io.openorcha.mobile.data.setTaskAutonomy
import io.openorcha.mobile.data.setTaskQaOnDone
import io.openorcha.mobile.domain.TaskDefaultsUx
import io.openorcha.mobile.domain.TaskRunRules
import io.openorcha.mobile.ui.TaskInsightsController
import io.openorcha.mobile.ui.TaskRunController
import io.openorcha.mobile.ui.components.Banner
import io.openorcha.mobile.ui.components.BannerKind
import io.openorcha.mobile.ui.components.LCard
import io.openorcha.mobile.ui.components.LDivider
import io.openorcha.mobile.ui.components.LSpace
import io.openorcha.mobile.ui.components.LType
import io.openorcha.mobile.ui.components.ltype
import io.openorcha.mobile.ui.theme.Orcha

/** One controller per task page; [task] and [onDone] are the values the server sent last. */
@Composable
internal fun rememberTaskRun(container: StoredContainer?, task: TaskDto?, onDone: QaOnDone?): TaskRunController {
    val scope = rememberCoroutineScope()
    val api = TaskInsightsController.sharedApi
    val controller = remember(container?.baseUrl, container?.humanAgentId, task?.id) {
        val base = container?.baseUrl.orEmpty()
        val actor = container?.humanAgentId.orEmpty()
        val tid = task?.id.orEmpty()
        TaskRunController(
            scope,
            writeAutonomy = { on -> api.setTaskAutonomy(base, tid, actor, if (on) "on" else "off") },
            writeSendToQa = { on -> api.setTaskQaOnDone(base, tid, actor, on) },
        )
    }
    LaunchedEffect(controller, task?.autonomy, task?.autonomyRevision) { controller.settleAutonomy() }
    LaunchedEffect(controller, onDone) { controller.settleSendToQa() }
    return controller
}

@Composable
internal fun TaskRunSwitches(
    task: TaskDto,
    onDone: QaOnDone?,
    controller: TaskRunController,
    /** The phone is paired with a person of this project. */
    hasHuman: Boolean,
    /** The person's role; null when the server does not say (it still refuses). */
    memberRole: String?,
    onAutonomySaved: () -> Unit,
    onQaSaved: () -> Unit,
    showAutonomy: Boolean = true,
) {
    val autonomyRow = showAutonomy && TaskRunRules.showsAutonomy(task)
    val qaRow = TaskRunRules.showsQa(task, onDone)
    if (!autonomyRow && !qaRow) return
    val p = Orcha.palette
    val s by controller.state.collectAsState()
    val finished = TaskRunRules.finished(task)
    val open = hasHuman && !finished && !s.saving
    val owner = memberRole == null || memberRole == "owner"
    val autonomyOn = s.autonomy ?: (task.autonomy == "on")
    LCard {
        if (autonomyRow) {
            SwitchRow(
                TaskDefaultsUx.AUTONOMY, autonomyOn, open && owner, { controller.setAutonomy(it, onAutonomySaved) },
                subtitle = TaskRunRules.autonomyLine(autonomyOn),
            )
        }
        if (autonomyRow && qaRow) LDivider(Modifier.padding(vertical = LSpace.s))
        if (qaRow) {
            val qaOn = s.sendToQa ?: (onDone?.enabled == true)
            // The value on its way counts too: Autonomy just turned off frees this switch.
            val locked = TaskRunRules.qaLocked(task.copy(autonomy = if (autonomyOn) "on" else "off"), qaOn)
            SwitchRow(
                TaskRunRules.QA, qaOn, open && memberRole != "viewer" && !locked, { controller.setSendToQa(it, onQaSaved) },
                subtitle = if (locked) TaskRunRules.QA_PAIR_LINE else null,
            )
        }
    }
    s.error?.let { Banner(BannerKind.Danger, it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
    val why = when {
        finished -> TaskRunRules.FINISHED
        autonomyRow && !owner -> TaskRunRules.OWNER_ONLY
        else -> null
    }
    why?.let { Text(it, style = ltype(LType.Meta), color = p.muted) }
}
