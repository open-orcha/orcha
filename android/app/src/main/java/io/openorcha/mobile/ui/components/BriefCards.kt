package io.openorcha.mobile.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.openorcha.mobile.data.ContainerSnapshot
import io.openorcha.mobile.data.PhoneModel
import io.openorcha.mobile.data.PhoneModelException
import io.openorcha.mobile.domain.RunFeedRow
import io.openorcha.mobile.domain.CatchUpSeen
import io.openorcha.mobile.domain.PhoneBrief
import io.openorcha.mobile.domain.WorkspaceDigest
import io.openorcha.mobile.ui.LocalPhoneAssist
import io.openorcha.mobile.ui.PhoneAssist
import io.openorcha.mobile.ui.icons.OrchaIcons
import io.openorcha.mobile.ui.theme.Orcha
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/*
 * Summaries that the phone makes (iPhone: DecisionAssistCards.swift). A card is absent when the phone has no
 * model, and it goes away on each failure: the full text below it is always the record.
 */

private sealed interface Brief<out T> {
    data object Reading : Brief<Nothing>
    data class Done<T>(val value: T) : Brief<T>
    data object Hidden : Brief<Nothing>
}

/** Asks one time for [key], only while the app is in front: the phone refuses a question from the background. */
@Composable
private fun <T : Any> rememberBrief(assist: PhoneAssist, vararg key: Any?, ask: suspend PhoneAssist.() -> Result<T>?): Brief<T> {
    var brief by remember(assist, *key) { mutableStateOf<Brief<T>>(Brief.Reading) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(assist, *key) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (brief !is Brief.Reading) return@repeatOnLifecycle
            val answer = assist.ask()
            val value = answer?.getOrNull()
            when {
                value != null -> brief = Brief.Done(value)
                // Asked while the app went away: that ends this wait, and the next look asks again. Still here = no answer.
                (answer?.exceptionOrNull() as? PhoneModelException)?.why == PhoneModelException.Why.Background -> {
                    delay(2_000)
                    brief = Brief.Hidden
                }
                else -> brief = Brief.Hidden
            }
        }
    }
    // Paused after the phone's limit: a summary that is made already stays.
    return if (brief is Brief.Reading && !assist.ready) Brief.Hidden else brief
}

/** Above a plan that waits for a decision. It never says how to decide. */
@Composable
fun PlanBriefCard(text: String, modifier: Modifier = Modifier) {
    val assist = LocalPhoneAssist.current ?: return
    if (assist.status != PhoneModel.Status.Available || !PhoneBrief.isSubstantial(text)) return
    val brief = rememberBrief(assist, text) { plan(text) }
    if (brief is Brief.Hidden) return
    val p = Orcha.palette
    BriefCard(modifier) {
        BriefHeader("Decision assist · on this phone", reading = brief is Brief.Reading)
        val plan = (brief as? Brief.Done)?.value ?: return@BriefCard
        Text(plan.summary, style = ltype(LType.BodyEmph), color = p.text)
        plan.steps.forEachIndexed { i, step ->
            BriefLine(
                lead = {
                    Box(
                        Modifier.sizeIn(minWidth = 18.dp, minHeight = 18.dp).background(p.surface2, RoundedCornerShape(5.dp)).padding(horizontal = 4.dp),
                        contentAlignment = Alignment.Center,
                    ) { Text("${i + 1}", style = ltype(LType.Micro), color = p.text2) }
                },
                text = named(step.owner, " — ", step.what),
            )
        }
        plan.gates.forEach { BriefLine(lead = { LeadIcon(OrchaIcons.Workflow, p.info, "Needs agreement") }, text = AnnotatedString(it), color = p.info, medium = true) }
        plan.risks.forEach { BriefLine(lead = { LeadIcon(OrchaIcons.WarningAmber, p.warn, "Risk") }, text = AnnotatedString(it), color = p.warn, medium = true) }
        BriefFootnote("Made on this phone. Read the full plan before you decide.")
    }
}

/** One row on Home. A tap opens it, and the phone sums up the project as it is now. */
@Composable
fun WorkspaceBriefCard(snapshot: ContainerSnapshot, modifier: Modifier = Modifier) {
    val assist = LocalPhoneAssist.current ?: return
    if (assist.status != PhoneModel.Status.Available || (snapshot.tasks.isEmpty() && snapshot.agents.none { it.kind == "ai" })) return
    val p = Orcha.palette
    var open by rememberSaveable(snapshot.container.id) { mutableStateOf(false) }
    if (!open && !assist.ready) return
    var failed by remember(snapshot.container.id) { mutableStateOf(false) }
    if (failed) return
    // The row at the top is 48 dp high for the finger: no more space around it.
    BriefCard(modifier, top = 0.dp, bottom = if (open) 12.dp else 0.dp) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .clickable(role = Role.Button) { open = !open }
                .semantics { stateDescription = if (open) "Expanded" else "Collapsed" }
                .padding(vertical = LSpace.s),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(OrchaIcons.Sparkles, null, tint = p.accent, modifier = Modifier.size(13.dp))
            Text("Workspace brief · on this phone", style = ltype(LType.Micro), color = p.text2, modifier = Modifier.weight(1f))
            Icon(if (open) OrchaIcons.ExpandLess else OrchaIcons.ExpandMore, null, tint = p.faint, modifier = Modifier.size(16.dp))
        }
        if (!open) return@BriefCard
        // The state at the moment of the tap: a new line on a task does not start the summary again.
        val seen = remember(snapshot.container.id) { snapshot }
        val brief = rememberBrief(assist, seen) {
            workspace(seen.container.id, withContext(Dispatchers.Default) { WorkspaceDigest.make(seen) })
        }
        LaunchedEffect(brief) { if (brief is Brief.Hidden) failed = true }
        val made = (brief as? Brief.Done)?.value
        if (made == null) {
            Row(
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(LSpace.s),
            ) {
                CircularProgressIndicator(Modifier.size(14.dp), color = p.muted, strokeWidth = 2.dp)
                Text("Reading the workspace…", style = ltype(LType.Meta), color = p.muted)
            }
            return@BriefCard
        }
        Text(made.headline, style = ltype(LType.BodyEmph), color = p.text)
        made.agents.forEach { BriefLine(lead = { LAvatar(it.name, isAI = true, size = 22.dp) }, text = named(it.name, " ", it.line)) }
        NeedsYouLine(made.needsYou)
        BriefFootnote("Made on this phone from what the agents report. Nobody checked it.")
    }
}

/** Only what changed since the last look. */
@Composable
fun CatchUpCard(seen: CatchUpSeen, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    val assist = LocalPhoneAssist.current ?: return
    if (assist.status != PhoneModel.Status.Available) return
    val brief = rememberBrief(assist, seen) { catchUp(seen.before, seen.now, seen.gap) }
    if (brief is Brief.Hidden) return
    val p = Orcha.palette
    BriefCard(modifier, top = 0.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f).padding(vertical = LSpace.s)) { BriefHeader("While you were away · ${seen.gap}", reading = brief is Brief.Reading) }
            IconButton(onClick = onDismiss) { Icon(OrchaIcons.Close, "Dismiss", tint = p.muted, modifier = Modifier.size(16.dp)) }
        }
        val made = (brief as? Brief.Done)?.value ?: return@BriefCard
        Text(made.headline, style = ltype(LType.BodyEmph), color = p.text)
        made.changes.forEach { BriefLine(lead = { Dot() }, text = AnnotatedString(it)) }
        NeedsYouLine(made.needsYou)
        BriefFootnote("Made on this phone. The list below is the record.")
    }
}

/** Above the log of a finished run. */
@Composable
fun RunBriefCard(feed: List<RunFeedRow>, modifier: Modifier = Modifier) {
    val assist = LocalPhoneAssist.current ?: return
    if (assist.status != PhoneModel.Status.Available) return
    // The log arrives in parts: ask when no new line came for a moment.
    var log by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(feed.size) {
        delay(800)
        log = withContext(Dispatchers.Default) { PhoneBrief.runLog(feed.map { it.type to it.text }) }
    }
    val text = log?.takeIf(PhoneBrief::isSubstantial) ?: return
    val brief = rememberBrief(assist, text) { run(text) }
    if (brief is Brief.Hidden) return
    val p = Orcha.palette
    BriefCard(modifier) {
        BriefHeader("Decision assist · on this phone", reading = brief is Brief.Reading)
        val made = (brief as? Brief.Done)?.value ?: return@BriefCard
        // First, because the space on the run page can end before the last point.
        Text(made.outcome, style = ltype(LType.BodyEmph), color = p.text)
        made.points.forEach { BriefLine(lead = { Dot() }, text = AnnotatedString(it)) }
        BriefFootnote("Made on this phone. The log below is the record.")
    }
}

/**
 * What Google gets, told one time on Home (its terms ask for it). The phone can have the model but does not: the
 * person starts the download. The phone has it already, from another app: "OK".
 */
@Composable
fun PhoneModelOffer(modifier: Modifier = Modifier) {
    val assist = LocalPhoneAssist.current ?: return
    if (assist.offerHidden && assist.loading == null) return
    if (assist.status != PhoneModel.Status.Downloadable && assist.status != PhoneModel.Status.Available && assist.loading == null) return
    BriefCard(modifier) {
        BriefHeader("Summaries on this phone", reading = false)
        PhoneModelLoad(assist, assist::hideOffer)
    }
}

/** What the model is for, what Google gets, and the button or the progress. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PhoneModelLoad(assist: PhoneAssist, onLater: (() -> Unit)?) {
    val p = Orcha.palette
    Text(if (assist.status == PhoneModel.Status.Available) PHONE_MODEL_NOTICE else "$PHONE_MODEL_NOTICE $PHONE_MODEL_SIZE", style = ltype(LType.Meta), color = p.text2)
    when (val l = assist.loading) {
        is PhoneAssist.Loading.Running -> Column(verticalArrangement = Arrangement.spacedBy(LSpace.xs)) {
            val part = l.part
            if (part == null) LinearProgressIndicator(Modifier.fillMaxWidth(), color = p.accent, trackColor = p.surface2)
            else LinearProgressIndicator({ part }, Modifier.fillMaxWidth(), color = p.accent, trackColor = p.surface2)
            Text(if (part == null) "Downloading the model…" else "Downloading the model… ${(part * 100).toInt()}%", style = ltype(LType.Meta), color = p.muted)
        }
        else -> {
            when (assist.status) {
                PhoneModel.Status.Available -> Text("The model is on this phone.", style = ltype(LType.Meta), color = p.muted)
                PhoneModel.Status.Downloading -> Text("The phone is downloading the model now.", style = ltype(LType.Meta), color = p.muted)
                else -> Unit
            }
            if (l is PhoneAssist.Loading.Failed) Banner(BannerKind.Warn, l.text)
            if (assist.status == PhoneModel.Status.Available && onLater != null) LButton("OK", onLater, kind = LButtonKind.Secondary)
            if (assist.status == PhoneModel.Status.Downloadable) FlowRow(
                horizontalArrangement = Arrangement.spacedBy(LSpace.s), verticalArrangement = Arrangement.spacedBy(LSpace.s),
            ) {
                LButton(if (l == null) "Download the model" else "Try again", assist::load)
                if (onLater != null) LButton("Not now", onLater, kind = LButtonKind.Ghost)
            }
        }
    }
}

internal const val PHONE_MODEL_NOTICE =
    "Google's Gemini Nano makes short summaries of plans, runs and your project on this phone. Your texts and the summaries stay on the phone. " +
        "Google gets usage data: speed, errors, phone and app details, and identifiers. For people aged 18 or over."
private const val PHONE_MODEL_SIZE = "The model is a large download: use Wi-Fi."

@Composable
private fun BriefCard(modifier: Modifier, top: Dp = 12.dp, bottom: Dp = 12.dp, content: @Composable () -> Unit) =
    LCard(modifier, padding = 0.dp) {
        Column(Modifier.padding(start = 12.dp, end = 12.dp, top = top, bottom = bottom), verticalArrangement = Arrangement.spacedBy(LSpace.s)) { content() }
    }

@Composable
private fun BriefHeader(title: String, reading: Boolean) {
    val p = Orcha.palette
    Row(
        Modifier.semantics(mergeDescendants = true) { heading(); liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (reading) CircularProgressIndicator(Modifier.size(13.dp), color = p.accent, strokeWidth = 2.dp)
        else Icon(OrchaIcons.Sparkles, null, tint = p.accent, modifier = Modifier.size(13.dp))
        Text(if (reading) "Reading…" else title, style = ltype(LType.Micro), color = p.text2)
    }
}

@Composable
private fun BriefFootnote(text: String) = Text(text, style = ltype(LType.Micro), color = Orcha.palette.muted)

@Composable
private fun BriefLine(lead: @Composable () -> Unit, text: AnnotatedString, color: Color = Orcha.palette.text2, medium: Boolean = false) {
    Row(Modifier.semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(LSpace.s)) {
        val style = ltype(LType.Meta)
        // The middle of the first line at each text size.
        val line = with(LocalDensity.current) { style.lineHeight.toDp() }
        Box(Modifier.sizeIn(minWidth = 22.dp, minHeight = line), contentAlignment = Alignment.Center) { lead() }
        Text(text, style = if (medium) style.copy(fontWeight = FontWeight.Medium) else style, color = color, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun NeedsYouLine(text: String) {
    val p = Orcha.palette
    if (text.isNotBlank()) BriefLine(lead = { LeadIcon(OrchaIcons.Bell, p.warn, "Needs you") }, text = AnnotatedString(text), color = p.warn, medium = true)
}

@Composable
private fun LeadIcon(icon: ImageVector, tint: Color, says: String) = Icon(icon, says, tint = tint, modifier = Modifier.size(13.dp))

@Composable
private fun Dot() = Box(Modifier.size(4.dp).background(Orcha.palette.muted, CircleShape))

private fun named(name: String, between: String, text: String): AnnotatedString = buildAnnotatedString {
    if (name.isNotEmpty()) withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(name + between) }
    append(text)
}
