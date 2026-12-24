package io.openorcha.mobile.ui.screens

/** Keeps the reader's place in a chat (iOS `AgentScreens` transcript): scroll rules and the "New messages" button. */

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.openorcha.mobile.domain.ChatSendFlow
import io.openorcha.mobile.ui.components.LSpace
import io.openorcha.mobile.ui.components.LType
import io.openorcha.mobile.ui.components.lPrimaryFill
import io.openorcha.mobile.ui.components.lPrimaryText
import io.openorcha.mobile.ui.components.ltype
import io.openorcha.mobile.ui.icons.OrchaIcons
import io.openorcha.mobile.ui.theme.Orcha

/** Where the reader is. [atBottom] changes only when a person scrolls, not when new text makes the list longer. */
@Stable
internal class ChatScroll(val list: LazyListState) {
    var atBottom by mutableStateOf(true)
    /** A message came while the reader was further up. */
    var hasUnseen by mutableStateOf(false)
    /** Moves by the app that are not finished; a person who drags stops one, and then the drag counts. */
    private var moves by mutableIntStateOf(0)

    suspend fun toBottom(animate: Boolean) {
        hasUnseen = false
        atBottom = true
        moves++
        try {
            withFrameNanos { } // the new row is measured first
            val last = list.layoutInfo.totalItemsCount - 1
            if (last >= 0) if (animate) list.animateScrollToItem(last) else list.scrollToItem(last)
        } finally {
            moves--
        }
    }

    /** Older messages come in above: the reader stays, and is at the end only when all of them fit on the screen. */
    suspend fun revealed() {
        atBottom = false
        repeat(2) { withFrameNanos { } } // the new rows are measured first
        if (!list.canScrollForward) atBottom = true
    }

    suspend fun watch() = snapshotFlow { (list.isScrollInProgress && moves == 0) to list.canScrollForward }.collect { (dragged, more) ->
        when {
            !more -> { atBottom = true; hasUnseen = false }
            dragged -> atBottom = false
        }
    }
}

/**
 * The scroll rules: a new message moves the list only when the reader is at the bottom or wrote it,
 * else [ChatScroll.hasUnseen] is set. A send, a failed send and the keyboard always go to the bottom.
 * [liveKey] changes with each streamed step.
 */
@Composable
internal fun rememberChatScroll(
    list: LazyListState,
    agentId: String?,
    newestSeq: Int?,
    newestIsMine: Boolean,
    phase: ChatSendFlow.Phase,
    keyboardOpen: Boolean,
    liveKey: Any?,
): ChatScroll {
    val scroll = remember(list, agentId) { ChatScroll(list) }
    var shown by remember(agentId) { mutableStateOf(false) }
    LaunchedEffect(scroll) { scroll.watch() }
    LaunchedEffect(scroll, newestSeq) {
        when {
            newestSeq == null -> Unit
            !shown -> { shown = true; scroll.toBottom(animate = false) }
            scroll.atBottom || newestIsMine -> scroll.toBottom(animate = true)
            else -> scroll.hasUnseen = true
        }
    }
    // Idle is the end of a send: the reply that ended it follows the rule above.
    LaunchedEffect(scroll, phase) { if (phase !is ChatSendFlow.Phase.Idle) scroll.toBottom(animate = true) }
    LaunchedEffect(scroll, keyboardOpen) { if (keyboardOpen) scroll.toBottom(animate = true) }
    LaunchedEffect(scroll, liveKey) { if (liveKey != null && scroll.atBottom) scroll.toBottom(animate = false) }
    return scroll
}

/** Floating button at the end of the chat, shown while a new message is below what the reader sees. */
@Composable
internal fun NewMessagesPill(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val p = Orcha.palette
    Row(
        modifier
            .shadow(6.dp, CircleShape)
            .clip(CircleShape)
            .background(p.lPrimaryFill)
            .clickable(role = Role.Button, onClickLabel = "scroll to the newest message", onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LSpace.xs),
    ) {
        Icon(OrchaIcons.ArrowBack, null, tint = p.lPrimaryText, modifier = Modifier.size(14.dp).rotate(-90f))
        Text("New messages", style = ltype(LType.Meta), color = p.lPrimaryText)
    }
}

/** A message that was not sent goes back into the box; text typed since then stays below it (iOS). */
internal fun restoredDraft(unsent: String, draft: String): String = if (draft.isEmpty()) unsent else "$unsent\n\n$draft"
