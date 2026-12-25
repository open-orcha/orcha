package io.openorcha.mobile.ui.screens

/**
 * Chat live reply (web Conversation.tsx `LiveTurn` parity): while a reply is in flight,
 * find the agent's running conversation run and stream its output over the run SSE —
 * "Working · 12s", the current step, and the reply text as it is written. When the run
 * ends the block freezes as "Worked for …" and asks for a refresh so the durable turn
 * lands. The send flow's turns poll keeps running underneath as the fallback.
 */

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.openorcha.mobile.data.ActiveRunDto
import io.openorcha.mobile.data.ChatRunDto
import io.openorcha.mobile.data.RunStreamEvent
import io.openorcha.mobile.data.getChatRuns
import io.openorcha.mobile.domain.AgentInsights
import io.openorcha.mobile.domain.RunFeed
import io.openorcha.mobile.domain.RunFeedRow
import io.openorcha.mobile.ui.AgentSliceStore
import io.openorcha.mobile.ui.components.LAvatar
import io.openorcha.mobile.ui.components.LSpace
import io.openorcha.mobile.ui.components.LType
import io.openorcha.mobile.ui.components.MarkdownText
import io.openorcha.mobile.ui.components.ltype
import io.openorcha.mobile.ui.components.pulsing
import io.openorcha.mobile.ui.icons.OrchaIcons
import io.openorcha.mobile.ui.theme.Orcha
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Max streamed characters kept on screen (the durable turn replaces it anyway). */
private const val LIVE_TEXT_CAP = 4_000

/** Steps kept on screen (iOS `ChatRunStream.maxRows`). */
private const val LIVE_STEPS = 4

@Stable
internal class ChatLiveReplyState {
    var runId by mutableStateOf<String?>(null)
    /** The run answers this chat. Another run of the agent shows its steps only: its text is no reply. */
    var answersChat by mutableStateOf(false)
    var startedAtMs by mutableLongStateOf(0L)
    var endedAtMs by mutableLongStateOf(0L)
    var text by mutableStateOf("")
    var rows by mutableStateOf<List<RunFeedRow>>(emptyList())
    var endStatus by mutableStateOf<String?>(null)
    /** The last line read: a stream that is opened again goes on after it. */
    var lastSeq = 0
        private set
    private var lastDelta = false // Gemini text arrives in chunks: join consecutive ones

    /** A live (or just-finished) run is on screen: the plain "Waking…" line hides. */
    val showing: Boolean get() = runId != null

    fun follow(run: ChatRunDto, answers: Boolean) {
        if (runId == run.runId) {
            answersChat = answers // the chat can load after its run was found
            return
        }
        reset()
        runId = run.runId
        answersChat = answers
        startedAtMs = AgentInsights.parseInstant(run.startedAt)?.toEpochMilli() ?: System.currentTimeMillis()
    }

    fun line(seq: Int, line: String) {
        if (seq <= lastSeq) return // sent twice
        lastSeq = seq
        val new = RunFeed.classifyLine(line)
        new.forEach { row ->
            if (row.type == "narrate" && row.label == "narration" && (row.delta || row.text.isNotBlank())) {
                text = (if (row.delta && lastDelta) text + row.text else row.text).takeLast(LIVE_TEXT_CAP)
            }
            lastDelta = row.delta
        }
        // A blank chunk still counts: it may carry the space between two chunks.
        val visible = new.filter { it.type != "boot" && (it.delta || it.text.isNotBlank()) }
        if (visible.isNotEmpty()) rows = rows.toMutableList().also { RunFeed.appendRows(it, visible) }.takeLast(LIVE_STEPS)
    }

    fun end(status: String?) {
        endStatus = status ?: "exited"
        endedAtMs = System.currentTimeMillis()
    }

    /**
     * The seconds in the header. Live: since the run started. Ended: since the person's message that this run
     * answers, the same span as the "Worked for" line of the reply, so the number stays when it lands (row 458).
     */
    fun seconds(now: Long, askedAtMs: Long?): Long {
        if (endStatus == null) return ((now - startedAtMs) / 1000).coerceAtLeast(0)
        val from = askedAtMs?.takeIf { answersChat && it <= endedAtMs } ?: startedAtMs
        return Math.round((endedAtMs - from) / 1000.0).coerceAtLeast(0)
    }

    fun reset() {
        runId = null; answersChat = false; startedAtMs = 0L; endedAtMs = 0L; text = ""; rows = emptyList(); endStatus = null
        lastSeq = 0; lastDelta = false
    }
}

/** The run to follow: one that answers this chat first, else any run of the agent (iOS `findLiveRun`). */
internal fun pickLiveRun(runs: List<ChatRunDto>, conversationId: String?): ChatRunDto? {
    val running = runs.filter { it.status == "running" }
    return running.firstOrNull { it.answers(conversationId) } ?: running.firstOrNull()
}

/**
 * The run to follow after a look: a running run of this chat first; else the run still on screen
 * ([held]), also when it ended since its stream dropped; else any running run (iOS `pickRun`).
 */
internal fun pickRun(runs: List<ChatRunDto>, conversationId: String?, held: String?): ChatRunDto? =
    runs.firstOrNull { it.status == "running" && it.answers(conversationId) }
        ?: held?.let { id -> runs.firstOrNull { it.runId == id } }
        ?: pickLiveRun(runs, conversationId)

/** Runs in the first look, and in each look while a run is on screen: the run for this chat can have a newer one next to it. */
private const val FIRST_LOOK = 3

/** Looks 2s apart before the pace drops: a first wake can take a minute. */
private const val FAST_LOOKS = 30

/**
 * Drives [ChatLiveReplyState] while [active]: finds the running run, then streams it (seq-deduped;
 * reconnects on a drop). Only while a reply is due ([replyDue]) it asks for the agent's runs. The first
 * look, and each look while a run is on screen, asks for three; else for the newest one only: that answer
 * is large. After a drop the run on screen stays, also when a newer run of the agent started or the run
 * ended in the meantime: the stream of an ended run sends the rest and its end. Else [activeRun] of the project
 * snapshot is enough. A run that answers this chat takes the place of another one, and after its end
 * it stays until the reply is in the chat.
 */
@Composable
internal fun rememberChatLiveReply(
    baseUrl: String?,
    agentId: String?,
    conversationId: String?,
    activeRun: ActiveRunDto?,
    active: Boolean,
    replyDue: Boolean,
    onRunEnded: () -> Unit,
): ChatLiveReplyState {
    val state = remember(agentId) { ChatLiveReplyState() }
    val ended by rememberUpdatedState(onRunEnded)
    val due by rememberUpdatedState(replyDue)
    val snapshotRun by rememberUpdatedState(activeRun)
    // A run can answer more than one message: the reply that is in the chat now is not the next one.
    LaunchedEffect(state, replyDue) { if (!replyDue) state.text = "" }
    LaunchedEffect(baseUrl, agentId, conversationId, active) {
        if (!active || baseUrl == null || agentId == null) {
            state.reset()
            return@LaunchedEffect
        }
        val api = AgentSliceStore.api
        fun onScreen() = state.runId.takeIf { state.endStatus == null }
        suspend fun find(limit: Int, held: String? = null) =
            runCatching { api.getChatRuns(baseUrl, agentId, limit).runs }.getOrNull()?.let { pickRun(it, conversationId, held) }
        var looks = 0
        var endedRun: String? = null // the snapshot is up to 30s old and can still name it
        fun otherRun() = snapshotRun?.takeIf { it.runId != endedRun }
        while (currentCoroutineContext().isActive) {
            val asked = due
            if (!asked) looks = 0
            val run = if (asked) find(if (looks++ == 0 || onScreen() != null) FIRST_LOOK else 1, onScreen()) else otherRun()?.let { ChatRunDto(it.runId, "running", it.startedAt) }
            if (run == null) {
                if (asked) delay(if (looks <= FAST_LOOKS) 2_000 else 15_000) else snapshotFlow { due || otherRun() != null }.first { it }
                continue
            }
            val answers = asked && run.answers(conversationId)
            state.follow(run, answers)
            var done: RunStreamEvent.Done? = null
            coroutineScope {
                val stream = launch {
                    runCatching {
                        api.streamRun(baseUrl, agentId, run.runId, afterSeq = state.lastSeq).collect { ev ->
                            when (ev) {
                                is RunStreamEvent.Line -> state.line(ev.seq, ev.line)
                                is RunStreamEvent.Done -> done = ev
                            }
                        }
                    }
                }
                val watch = if (answers) null else launch {
                    while (true) {
                        snapshotFlow { due }.first { it }
                        if (find(1)?.answers(conversationId) == true) stream.cancel()
                        delay(3_000)
                    }
                }
                stream.join()
                watch?.cancel()
            }
            currentCoroutineContext().ensureActive()
            val d = done
            when {
                d == null -> delay(1_000) // dropped, or our own run started: find the run again
                d.status == "stream_timeout" -> Unit // server cap: reopen
                else -> {
                    state.end(d.status)
                    endedRun = run.runId
                    looks = 0
                    if (answers) {
                        ended()
                        snapshotFlow { due }.first { !it }
                    }
                    state.reset()
                    delay(2_000)
                }
            }
        }
    }
    return state
}

/** One line for a step: "Using Bash", "Thinking", or its own words. */
internal fun stepText(row: RunFeedRow): String = when {
    row.type == "tool" -> "Using ${row.text}"
    row.text == "(thinking)" -> "Thinking"
    else -> row.text.replace("\n", " ").trim()
}

@Composable
internal fun ChatLiveReplyBlock(state: ChatLiveReplyState, alias: String, replyDue: Boolean, askedAtMs: Long? = null) {
    val p = Orcha.palette
    if (!state.showing) return
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val live = state.endStatus == null
    LaunchedEffect(live) {
        while (live) {
            now = System.currentTimeMillis()
            delay(1_000)
        }
    }
    val secs = state.seconds(now, askedAtMs)
    val headline = when {
        live -> "Working · ${AgentInsights.elapsedLabel(secs)}"
        state.endStatus in setOf("failed", "error", "crashed", "timeout", "timed_out") ->
            "Failed after ${AgentInsights.elapsedLabel(secs)}"
        state.endStatus in setOf("stopped", "killed", "cancelled") -> "Stopped after ${AgentInsights.elapsedLabel(secs)}"
        else -> AgentInsights.workedForLabel(secs.toDouble()) ?: "Worked"
    }
    Column(
        Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(LSpace.s)) {
            LAvatar(alias, isAI = true, size = 20.dp, status = if (live) "working" else null)
            Text(alias, style = ltype(LType.BodyEmph), color = p.text)
            Icon(OrchaIcons.Schedule, null, tint = p.faint, modifier = Modifier.size(12.dp))
            Text(
                headline,
                style = ltype(LType.Meta),
                color = if (live) p.accent else p.muted,
                modifier = if (live) Modifier.pulsing() else Modifier,
            )
        }
        val reply = state.text.takeIf { state.answersChat && replyDue && it.isNotBlank() }
        // The reply shows in full below, so it is no step.
        val steps = if (reply == null) state.rows else state.rows.filterNot { it.type == "narrate" && reply.endsWith(it.text) }
        if (live && steps.isNotEmpty()) {
            Text(stepText(steps.last()), style = ltype(LType.Meta), color = p.muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
            ChatLiveSteps(steps.dropLast(1))
        }
        reply?.let { MarkdownText(it) }
    }
}

/** The steps before the newest one, small and pale (iOS `ChatLiveSteps`). */
@Composable
private fun ChatLiveSteps(rows: List<RunFeedRow>) {
    if (rows.isEmpty()) return
    val p = Orcha.palette
    Column(
        Modifier.fillMaxWidth().padding(start = 26.dp).semantics(mergeDescendants = true) {},
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        rows.forEach { row ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(stepIcon(row.type), null, tint = p.faint, modifier = Modifier.size(11.dp))
                Text(stepText(row), style = ltype(LType.Micro), color = p.faint, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

private fun stepIcon(type: String) = when (type) {
    "tool" -> OrchaIcons.Terminal
    "think" -> OrchaIcons.SmartToy
    "result" -> OrchaIcons.Check
    "error", "warning" -> OrchaIcons.WarningAmber
    else -> OrchaIcons.Forum
}
