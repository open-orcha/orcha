package io.openorcha.mobile.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.openorcha.mobile.data.AgentDto
import io.openorcha.mobile.data.ContainerSnapshot
import io.openorcha.mobile.data.StoredContainer
import io.openorcha.mobile.domain.PairedPerson
import io.openorcha.mobile.ui.components.LButton
import io.openorcha.mobile.ui.components.LCard
import io.openorcha.mobile.ui.components.LType
import io.openorcha.mobile.ui.components.ltype
import io.openorcha.mobile.ui.theme.Orcha

/**
 * "Is that you?" when the phone uses two names on one server and both are people of this project,
 * or when an older app may have guessed the person ([PairedPerson.toConfirm]).
 * It stays until the person answers; one answer ends it for this project.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PersonCheckCard(
    selected: StoredContainer,
    snapshot: ContainerSnapshot,
    paired: List<StoredContainer>,
    onConfirm: (AgentDto) -> Unit,
) {
    val others = PairedPerson.toConfirm(selected, snapshot, paired)
    val now = snapshot.agents.firstOrNull { it.id == selected.humanAgentId }
    if (others.isEmpty() || now == null) return
    LCard(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
        Text(
            "You act as ${now.alias} in this project. Is that you? Your answers and approvals show this name.",
            style = ltype(LType.Body),
            color = Orcha.palette.text,
        )
        FlowRow(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            others.forEach { LButton("No, I am ${it.alias}", { onConfirm(it) }) }
            LButton("Yes, I am ${now.alias}", { onConfirm(now) })
        }
    }
}
