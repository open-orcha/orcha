package io.openorcha.mobile.ui.screens

/**
 * iOS parity (`TasksTabView` swipe actions). Swipe a task row from the leading edge to reassign
 * it; swipe it from the trailing edge to Verify the work or Review the plan (parity row 142).
 * The row snaps back and the sheet opens; TalkBack users get the same actions as custom
 * accessibility actions.
 */

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import io.openorcha.mobile.ui.components.LSpace
import io.openorcha.mobile.ui.components.LType
import io.openorcha.mobile.ui.components.ltype
import io.openorcha.mobile.ui.icons.OrchaIcons
import io.openorcha.mobile.ui.theme.Orcha

/** One swipe action of a task row: its words, icon, colour and what it opens. */
internal data class TaskSwipeAction(
    val label: String,
    val icon: ImageVector,
    val tint: Color,
    val onAction: () -> Unit,
)

/**
 * The trailing-edge action of a task row, iOS order: Verify when a person must verify the work,
 * else Review plan when a plan waits for a person. Null when the person cannot write or nothing
 * waits.
 */
internal fun trailingTaskAction(
    needsVerify: Boolean,
    planWaiting: Boolean,
    canWrite: Boolean,
): String? = when {
    !canWrite -> null
    needsVerify -> "Verify"
    planWaiting -> "Review plan"
    else -> null
}

@Composable
internal fun ReassignSwipeRow(onReassign: () -> Unit, content: @Composable () -> Unit) {
    val p = Orcha.palette
    TaskSwipeRow(start = TaskSwipeAction("Reassign", OrchaIcons.SmartToy, p.violet, onReassign), end = null, content = content)
}

@Composable
internal fun TaskSwipeRow(start: TaskSwipeAction?, end: TaskSwipeAction?, content: @Composable () -> Unit) {
    val p = Orcha.palette
    // The state keeps its first callback; read the newest actions so a changed task opens the right sheet.
    val startNow by rememberUpdatedState(start)
    val endNow by rememberUpdatedState(end)
    val state = rememberSwipeToDismissBoxState(
        confirmValueChange = { value ->
            when (value) {
                SwipeToDismissBoxValue.StartToEnd -> startNow?.onAction?.invoke()
                SwipeToDismissBoxValue.EndToStart -> endNow?.onAction?.invoke()
                SwipeToDismissBoxValue.Settled -> Unit
            }
            false // never dismiss: the row stays, the sheet opens
        },
    )
    SwipeToDismissBox(
        state = state,
        enableDismissFromStartToEnd = start != null,
        enableDismissFromEndToStart = end != null,
        modifier = Modifier.semantics {
            customActions = listOfNotNull(start, end).map { a ->
                CustomAccessibilityAction(a.label) { a.onAction(); true }
            }
        },
        backgroundContent = {
            val shown = if (state.dismissDirection == SwipeToDismissBoxValue.EndToStart) end else start
            if (shown != null) {
                val trailing = shown === end
                Row(
                    Modifier.fillMaxSize().background(shown.tint).padding(horizontal = LSpace.l),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(LSpace.s, if (trailing) Alignment.End else Alignment.Start),
                ) {
                    Icon(shown.icon, null, tint = p.bg, modifier = Modifier.size(18.dp))
                    Text(shown.label, style = ltype(LType.BodyEmph), color = p.bg)
                }
            }
        },
    ) {
        content()
    }
}
