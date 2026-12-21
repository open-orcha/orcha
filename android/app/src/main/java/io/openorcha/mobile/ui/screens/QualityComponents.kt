package io.openorcha.mobile.ui.screens

import kotlinx.coroutines.cancelChildren
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import io.openorcha.mobile.domain.QaTag
import io.openorcha.mobile.domain.QaTone
import io.openorcha.mobile.ui.components.LChip
import io.openorcha.mobile.ui.components.LDivider
import io.openorcha.mobile.ui.components.LSpace
import io.openorcha.mobile.ui.components.LStatusGlyph
import io.openorcha.mobile.ui.components.LTag
import io.openorcha.mobile.ui.components.LType
import io.openorcha.mobile.ui.components.ltype
import io.openorcha.mobile.ui.icons.OrchaIcons
import io.openorcha.mobile.ui.theme.Orcha
import io.openorcha.mobile.ui.theme.OrchaPalette

/* Shared parts of the Quality screens (lists, the task page section, the detail screens).
   All drawn with the app's own components (LTag, LChip, LStatusGlyph); no new colour. */

/** From this font scale the status tag moves under the title and stacked layouts are used. */
internal const val QA_LARGE_TEXT = 1.5f

/** The colour of a QA tag dot. All are colours the app already has. */
internal fun OrchaPalette.qaTone(tone: QaTone): Color = when (tone) {
    QaTone.Ok -> ok
    QaTone.Info -> info
    QaTone.Warn -> warn
    QaTone.Danger -> danger
    QaTone.Violet -> violet
    QaTone.Muted -> muted
}

/** A QA status, severity or platform word as the app's own tag: colour dot + word. */
@Composable
internal fun QaTagView(tag: QaTag, modifier: Modifier = Modifier) {
    LTag(tag.word, modifier, tint = Orcha.palette.qaTone(tag.tone))
}

/**
 * One row of a Quality list: status glyph, title, the tags and lines under it, the status
 * tag at the end (under the title at large text) and a chevron when the row opens something.
 * TalkBack reads the row as one element: [spoken].
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun QaListRow(
    title: String,
    lines: List<String>,
    spoken: String,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    glyph: String? = null,
    leadTags: List<QaTag> = emptyList(),
    tag: QaTag? = null,
    clickLabel: String = "Open",
) {
    val p = Orcha.palette
    val largeText = LocalDensity.current.fontScale >= QA_LARGE_TEXT
    val tap = if (onClick != null) Modifier.clickable(role = Role.Button, onClickLabel = clickLabel, onClick = onClick) else Modifier
    Row(
        modifier
            .fillMaxWidth()
            .then(tap)
            .heightIn(min = 56.dp)
            .padding(horizontal = LSpace.l, vertical = LSpace.s)
            .clearAndSetSemantics {
                contentDescription = spoken
                if (onClick != null) {
                    role = Role.Button
                    onClick(label = clickLabel) { onClick(); true }
                }
            },
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(LSpace.m),
    ) {
        if (glyph != null) LStatusGlyph(glyph, Modifier.padding(top = 3.dp), size = 15.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = ltype(LType.BodyEmph), color = p.text)
            if (largeText && tag != null) QaTagView(tag)
            if (leadTags.isNotEmpty()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    leadTags.forEach { QaTagView(it, Modifier.align(Alignment.CenterVertically)) }
                    lines.firstOrNull()?.takeIf { it.isNotBlank() }?.let {
                        Text(it, style = ltype(LType.Meta), color = p.text2, modifier = Modifier.align(Alignment.CenterVertically))
                    }
                }
            }
            lines.forEachIndexed { index, line ->
                if (line.isNotBlank() && !(index == 0 && leadTags.isNotEmpty())) {
                    Text(line, style = ltype(LType.Meta), color = p.text2)
                }
            }
        }
        if (!largeText && tag != null) QaTagView(tag)
        if (onClick != null) Icon(OrchaIcons.ChevronRight, null, tint = p.muted, modifier = Modifier.padding(top = 3.dp).size(16.dp))
    }
    LDivider()
}

/** The filter chips of a section: one row that scrolls sideways at large text. */
@Composable
internal fun QaChipRow(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(
        modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = LSpace.l),
        horizontalArrangement = Arrangement.spacedBy(LSpace.s),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

/**
 * One filter: a chip "Platform: All" that opens a menu of [options] (value to word; a null
 * value is "All"). The chip is drawn as selected while a value is set.
 */
@Composable
internal fun QaFilterMenu(label: String, options: List<Pair<String?, String>>, selection: String?, onSelect: (String?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val current = options.firstOrNull { it.first == selection }?.second ?: "All"
    Box {
        LChip(
            text = "$label: $current",
            modifier = Modifier.widthIn(min = 48.dp).semantics {
                contentDescription = "$label filter"
                stateDescription = current
            },
            icon = OrchaIcons.ExpandMore,
            selected = selection != null,
            onClick = { open = true },
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { (value, word) ->
                DropdownMenuItem(
                    text = { Text(word) },
                    onClick = {
                        open = false
                        onSelect(value)
                    },
                    trailingIcon = if (value == selection) {
                        { Icon(OrchaIcons.Check, "Selected", tint = Orcha.palette.text2, modifier = Modifier.size(16.dp)) }
                    } else {
                        null
                    },
                )
            }
        }
    }
}

/**
 * The scope for a tap that starts a Quality load or a picture download (pull to refresh, Try
 * again, Share, "Loading more"). Its work stops when the app leaves the front, as the loads
 * that start by themselves do, and when the screen leaves.
 */
@Composable
internal fun rememberQaScope(): kotlinx.coroutines.CoroutineScope {
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(owner, scope) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_PAUSE) scope.coroutineContext.cancelChildren()
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    return scope
}
