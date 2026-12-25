package io.openorcha.mobile.ui.screens

/** Owns grouped model selection and confirmation for an agent. */

import io.openorcha.mobile.ui.components.KeepInList
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.openorcha.mobile.data.ModelDto
import io.openorcha.mobile.data.RunDto
import io.openorcha.mobile.data.TaskDto
import io.openorcha.mobile.data.TurnDto
import io.openorcha.mobile.domain.MobileUx
import io.openorcha.mobile.domain.OrchaSelectors
import io.openorcha.mobile.ui.OrchaUiState
import io.openorcha.mobile.ui.components.Avatar
import io.openorcha.mobile.ui.components.AvatarSize
import io.openorcha.mobile.ui.components.Banner
import io.openorcha.mobile.ui.components.BannerKind
import io.openorcha.mobile.ui.components.Bubble
import io.openorcha.mobile.ui.components.BubbleKind
import io.openorcha.mobile.ui.components.KVRow
import io.openorcha.mobile.ui.components.MetaTag
import io.openorcha.mobile.ui.components.OrchaCard
import io.openorcha.mobile.ui.components.OrchaField
import io.openorcha.mobile.ui.components.PrimaryButton
import io.openorcha.mobile.ui.components.SectionH
import io.openorcha.mobile.ui.components.SegControl
import io.openorcha.mobile.ui.components.StatusDomain
import io.openorcha.mobile.ui.components.StatusPill
import io.openorcha.mobile.ui.components.pulseAlpha
import androidx.compose.ui.unit.sp
import io.openorcha.mobile.ui.theme.MonoSmStyle
import io.openorcha.mobile.ui.theme.MonoStyle
import io.openorcha.mobile.ui.theme.Orcha
import io.openorcha.mobile.ui.components.LButton
import io.openorcha.mobile.ui.components.LButtonKind
import io.openorcha.mobile.ui.components.LCard
import io.openorcha.mobile.ui.components.LDivider
import io.openorcha.mobile.ui.components.LSegmented
import io.openorcha.mobile.ui.components.LSpace
import io.openorcha.mobile.ui.components.LTag
import io.openorcha.mobile.ui.components.LType
import io.openorcha.mobile.ui.components.ltype
import io.openorcha.mobile.ui.icons.OrchaIcons
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.ui.semantics.Role

/* =============================================================================
   Flow 09 — Agent detail (header, Now, Controls, persona, runs) + pickers.
   Flow 10 — Converse (honest presence, bubbles, composer, end confirm).
   ============================================================================= */

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelPickerSheet(
    models: List<ModelDto>,
    current: String?,
    busy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    val p = Orcha.palette
    var picked by remember { mutableStateOf(current) }
    KeepInList()
    ModalBottomSheet(onDismissRequest = onDismiss, modifier = Modifier.statusBarsPadding(), sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = p.surface) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 18.dp).padding(bottom = 30.dp),
            verticalArrangement = Arrangement.spacedBy(LSpace.m),
        ) {
            Text("Model", style = ltype(LType.Headline), color = p.text, modifier = Modifier.semantics { heading() })
            Text("Applies at the next wake.", style = ltype(LType.Meta), color = p.muted)
            models.groupBy { modelGroup(it) }.entries.sortedBy { it.key.first?.ordinal ?: Int.MAX_VALUE }.forEach { (group, rows) ->
                val (provider, key) = group
                Row(
                    Modifier.semantics(mergeDescendants = true) { heading() },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    provider?.let { io.openorcha.mobile.ui.components.ProviderMark(it, decorative = true) }
                    Text(
                        provider?.label ?: key.replaceFirstChar { it.uppercase() },
                        style = ltype(LType.Meta), color = p.muted,
                    )
                }
                LCard(padding = 0.dp) {
                    rows.forEachIndexed { idx, m ->
                        val selected = picked == m.id
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp)
                                .selectable(selected = selected, role = Role.RadioButton) { picked = m.id }
                                .padding(horizontal = LSpace.m, vertical = LSpace.s),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(LSpace.s),
                        ) {
                            io.openorcha.mobile.ui.components.ModelProviderMark(m.runtime ?: m.provider ?: m.id)
                            Column(Modifier.weight(1f)) {
                                Text(m.name ?: m.id, style = ltype(LType.BodyEmph), color = p.text)
                                Text(m.id, style = ltype(LType.Mono), color = p.muted)
                            }
                            if (m.id == current) LTag("Current")
                            Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
                                if (selected) Icon(OrchaIcons.Check, null, tint = p.accent, modifier = Modifier.size(18.dp))
                            }
                        }
                        if (idx != rows.lastIndex) LDivider(inset = LSpace.m)
                    }
                }
            }
            val name = models.firstOrNull { it.id == picked }?.let { it.name ?: it.id }
            LButton(
                if (picked != null && picked != current) "Change to $name" else "Pick a different model",
                { picked?.let(onConfirm) },
                Modifier.fillMaxWidth(),
                kind = LButtonKind.Primary,
                enabled = picked != null && picked != current && !busy,
            )
        }
    }
}

/** Groups picker rows by provider (Claude, OpenAI, Google — shown in that order) when known,
 *  else by runtime/provider (after the known ones, in server order). */
private fun modelGroup(m: ModelDto): Pair<io.openorcha.mobile.domain.ModelProvider?, String> {
    val provider = io.openorcha.mobile.domain.providerFor(m.runtime ?: m.provider) ?: io.openorcha.mobile.domain.providerFor(m.id)
    return provider to (provider?.label ?: m.runtime ?: m.provider ?: "models")
}

/* Flow 09 — auto-wake cadence picker: Off / 5m / 15m / 1h presets. */
