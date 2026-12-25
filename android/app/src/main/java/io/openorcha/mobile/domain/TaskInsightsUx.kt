package io.openorcha.mobile.domain

import io.openorcha.mobile.data.ActingIdentityDto
import io.openorcha.mobile.data.EvidenceRiskFlag
import io.openorcha.mobile.data.EvidenceSummaryDto
import io.openorcha.mobile.data.EvidenceTestInvocation
import io.openorcha.mobile.data.GoalChainDto
import io.openorcha.mobile.data.GoalNodeDto
import io.openorcha.mobile.data.ManagerReviewDto
import io.openorcha.mobile.data.ReviewRoutingDto
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Pure copy + logic for the task-detail parity features. Wording mirrors the web portal
 * (`EvidenceSummaryLine.tsx`, `EvidencePack.tsx`, `lib/reviewRoute.ts`,
 * `routines/schedule.ts`) so the three clients read the same.
 */
object TaskInsightsUx {

    /** iOS `ReassignUx.canReassign`: the server refuses to (re)assign the root, a finished, in-review or cancelled task. */
    fun canReassign(isRoot: Boolean, status: String): Boolean =
        !isRoot && status !in setOf("completed", "needs_verification", "cancelled")

    enum class Tone { Ok, Warn, Bad, Muted, Plain }

    data class Part(val key: String, val text: String, val tone: Tone)

    /** Web `summaryParts`: each part appears only when it is real — no invented counts. */
    fun summaryParts(s: EvidenceSummaryDto?, short: Boolean = true): List<Part> {
        s ?: return emptyList()
        return buildList {
            s.dod?.takeIf { it.total > 0 }?.let { d ->
                val tone = when {
                    d.notProven > 0 -> Tone.Bad
                    d.proven == d.total -> Tone.Ok
                    else -> Tone.Plain
                }
                add(Part("dod", if (short) "${d.proven}/${d.total} DoD" else "${d.proven}/${d.total} DoD items evidenced", tone))
            }
            s.tests?.let { t ->
                val bad = t.failed + t.errors
                when {
                    t.status == "none" -> add(Part("tests", "no tests ran", Tone.Muted))
                    bad > 0 -> add(Part("tests", "$bad test${plural(bad)} failing", Tone.Bad))
                    t.passed > 0 -> add(Part("tests", "${t.passed} test${plural(t.passed)} passed", Tone.Ok))
                    t.status == "exit_ok" -> add(Part("tests", "tests exited 0", Tone.Plain))
                    t.status == "failed" -> add(Part("tests", "tests failing", Tone.Bad))
                    t.status == "unverified" -> add(Part("tests", "tests ran (result unreadable)", Tone.Muted))
                }
            }
            if (s.riskFlags > 0) {
                val n = s.riskFlags
                add(Part("risk", if (short) "$n risk${plural(n)}" else "$n risk flag${plural(n)}", Tone.Warn))
            }
        }
    }

    fun dodStatusLabel(status: String): String = when (status) {
        "proven" -> "Proven"
        "not_proven" -> "Not proven"
        else -> "Needs a human"
    }

    fun dodTone(status: String): Tone = when (status) {
        "proven" -> Tone.Ok
        "not_proven" -> Tone.Bad
        else -> Tone.Muted
    }

    /** Web `invText`: one test command's result line. */
    fun invocationText(inv: EvidenceTestInvocation): Pair<String, Tone> {
        val c = inv.counts
        if (c != null) {
            val bad = c.failed + c.errors
            val unit = if (c.unit == "tests") "" else " ${c.unit}"
            val text = buildString {
                append("${c.passed} passed")
                if (bad > 0) append(" · $bad failed")
                if (c.skipped > 0) append(" · ${c.skipped} skipped")
                append(unit)
            }
            return text to when {
                bad > 0 -> Tone.Bad
                c.passed > 0 -> Tone.Ok
                else -> Tone.Muted
            }
        }
        return when (inv.outcome) {
            "exit_ok" -> "exit 0 · no summary line" to Tone.Plain
            "exit_failed" -> (inv.exitCode?.let { "exit $it" } ?: "errored") to Tone.Bad
            else -> "result not captured" to Tone.Muted
        }
    }

    /** Web `managerReviewLine`: the AI manager's advisory pre-review as one line. */
    fun managerReviewLine(mr: ManagerReviewDto?): Pair<String, Tone>? {
        if (mr == null || mr.status.isBlank()) return null
        val name = mr.managerAlias ?: "The manager"
        val who = "$name (manager)"
        val why = mr.reasons?.takeIf { it.isNotBlank() }?.let { ": $it" } ?: ""
        return when (mr.status) {
            "pending" -> "$who is pre-reviewing — you can still decide now" to Tone.Plain
            "approved" -> "$who recommends approval$why" to Tone.Ok
            "sent_back" -> "$who sent it back$why" to Tone.Bad
            "commented" -> "$who commented$why" to Tone.Muted
            "superseded" -> "$name’s pre-review was skipped — a person decided first" to Tone.Muted
            "overridden" -> "$who sent it back — accepted anyway by a person" to Tone.Muted
            else -> null
        }
    }

    /** Web `reviewVia`: why this reviewer ("via Atlas’s manager"). Null when nothing was routed. */
    fun reviewVia(routing: ReviewRoutingDto?): String? {
        routing ?: return null
        val who = routing.assigneeAlias ?: "the assignee"
        return when (routing.routedVia) {
            "reports_to" -> "via $who’s " + if ((routing.managerDepth ?: 1) > 1) "manager chain" else "manager"
            "owner" -> "project owner"
            "fallback" -> "no manager in $who’s chain can verify — anyone may"
            "manual" -> routing.setByAlias?.let { "set by $it" } ?: "set by a person"
            else -> null
        }
    }

    /* ---------- goal ancestry ---------- */

    /** Parents shown in full before the far ones fold into one "…" crumb (iOS `GoalChainUx`, web parity). */
    const val GOAL_MAX_SHOWN_PARENTS = 2

    /** One crumb of the goal chain bar (iOS `GoalCrumb`). */
    sealed interface GoalCrumb {
        /** The project's objective node; its text is blank when none is set. */
        data class Objective(val node: GoalNodeDto) : GoalCrumb
        /** Folded parents or a note: [label] is drawn, [hint] is read by TalkBack. */
        data class Gap(val label: String, val hint: String) : GoalCrumb
        data class Parent(val id: String, val title: String, val status: String?) : GoalCrumb
        data object This : GoalCrumb
    }

    /**
     * iOS parity (row 173): objective, then at most [GOAL_MAX_SHOWN_PARENTS] parents with their
     * status. Farther parents fold into "…"; a loop or missing ancestors get a note; "This task" ends it.
     */
    fun goalChainCrumbs(chain: GoalChainDto?): List<GoalCrumb> {
        chain ?: return emptyList()
        val nodes = chain.goalChain
        val parents = nodes.filter { it.kind == "parent" && it.id != null }
        val folded = if (parents.size > GOAL_MAX_SHOWN_PARENTS) parents.dropLast(GOAL_MAX_SHOWN_PARENTS) else emptyList()
        val shown = parents.takeLast(GOAL_MAX_SHOWN_PARENTS)
        val out = mutableListOf<GoalCrumb>()
        nodes.firstOrNull { it.kind == "objective" }?.let { out += GoalCrumb.Objective(it) }
        val note = when {
            chain.cycle -> "The parent links loop — showing each task once"
            chain.truncated -> "More ancestors exist above these"
            else -> ""
        }
        if (folded.isNotEmpty()) {
            val names = folded.joinToString(" › ") { oneLine(it.title) }
            val count = folded.size
            var hint = "$count more parent task${if (count == 1) "" else "s"}: $names"
            if (note.isNotEmpty()) hint += " — $note"
            out += GoalCrumb.Gap("…", hint)
        } else if (note.isNotEmpty()) {
            out += GoalCrumb.Gap(if (chain.cycle) "(loop)" else "(more above)", note)
        }
        shown.forEach { out += GoalCrumb.Parent(it.id.orEmpty(), oneLine(it.title), it.status) }
        if (nodes.any { it.kind == "task" }) out += GoalCrumb.This
        return out
    }

    /** One plain sentence for TalkBack: "Goal chain: Ship v1, then Parent, then This task". */
    fun goalChainSpoken(crumbs: List<GoalCrumb>): String = "Goal chain: " + crumbs.joinToString(", then ") { c ->
        when (c) {
            is GoalCrumb.Objective -> c.node.text?.takeIf { it.isNotBlank() }?.let(::oneLine)
                ?: if (c.node.title.isBlank()) "no objective set" else "${c.node.title}, no objective set"
            is GoalCrumb.Gap -> c.hint
            is GoalCrumb.Parent -> c.title
            GoalCrumb.This -> "This task"
        }
    }

    /** Line breaks and runs of spaces fold to one space: crumbs are single lines (GH #378). */
    fun oneLine(text: String): String = text.replace(Regex("\\s+"), " ").trim()

    /** Parent crumbs show this many characters (iOS). */
    const val GOAL_PARENT_MAX_CHARS = 40

    fun goalCrumbLabel(node: GoalNodeDto): String = when (node.kind) {
        "objective" -> node.text?.takeIf { it.isNotBlank() }?.let { clip(it, 60) }
            ?: if (node.title.isBlank()) "No objective set" else "${node.title} · No objective set"
        else -> clip(node.title, GOAL_PARENT_MAX_CHARS)
    }

    /** GH #378: the objective in full when the 60-character crumb label shortened it (null otherwise; the
     *  breadcrumb also opens it when the label fits 60 characters but not the screen). */
    fun goalCrumbFull(node: GoalNodeDto): String? {
        if (node.kind != "objective") return null
        val full = node.text?.takeIf { it.isNotBlank() }?.replace(Regex("\\s+"), " ")?.trim() ?: return null
        return full.takeIf { it != goalCrumbLabel(node) }
    }

    /** Worth showing only when there's more than the bare project name above the task (iOS `isWorthShowing`). */
    fun hasAncestry(chain: GoalChainDto?): Boolean = goalChainCrumbs(chain).any { c ->
        when (c) {
            is GoalCrumb.Objective -> !c.node.text.isNullOrBlank()
            is GoalCrumb.Gap, is GoalCrumb.Parent -> true
            GoalCrumb.This -> false
        }
    }

    /**
     * Who a review belongs to, when it is not you (iOS MobileUx.reviewTag): the card shows "Review: name"
     * and the Verify sheet "Assigned to name for review". Nothing when there is no reviewer, when you are
     * the reviewer, for an owner, or when the app does not know who you are.
     */
    fun reviewTag(reviewerAgentId: String?, reviewerName: String?, identity: ActingIdentityDto?): String? {
        if (reviewerAgentId == null || identity == null) return null
        if (identity.agentId == reviewerAgentId || identity.memberRole == "owner") return null
        return reviewerName?.takeIf { it.isNotBlank() } ?: "someone"
    }

    /** The Verify sheet note for [reviewTag] (iOS wording). */
    fun reviewAssignedNote(tag: String): String = "Assigned to $tag for review — you can still verify if needed."

    /** "db/001.sql, db/002.sql +2 more" under a risk flag, or null when it names no files (iOS RiskFlagUx). */
    fun riskFlagFiles(flag: EvidenceRiskFlag): String? {
        if (flag.files.isEmpty()) return null
        val more = flag.count - flag.files.size
        return flag.files.joinToString(", ") + if (more > 0) " +$more more" else ""
    }

    /** What a screen reader says for a risk flag (iOS: "Risk flag, label: detail"). */
    fun riskFlagSpoken(flag: EvidenceRiskFlag): String = "Risk flag, ${flag.label}: ${flag.detail}"

    fun clip(text: String, n: Int): String {
        val s = text.replace(Regex("\\s+"), " ").trim()
        return if (s.length <= n) s else s.take(n - 1).trimEnd() + "…"
    }

    /* ---------- routine schedule presets (web routines/schedule.ts) ---------- */

    enum class Preset(val label: String) { Hourly("Hourly"), Daily("Daily"), Weekdays("Weekdays"), Weekly("Weekly"), Monthly("Monthly") }

    val DAY_NAMES = listOf("Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday")

    /** Text size from which the 24-hour time dial opens in typing mode (its two rings of numbers collide). */
    const val TYPED_TIME_FONT_SCALE = 1.5f

    /** The time dialog opens in typing mode for the 24-hour clock at large text; the 12-hour dial still fits. */
    fun timeStartsTyping(is24Hour: Boolean, fontScale: Float): Boolean = is24Hour && fontScale >= TYPED_TIME_FONT_SCALE

    /** The picked time on the "At" row, in the phone's 24-hour or 12-hour style: "09:00" or "9:00 AM". */
    fun timeLabel(hour: Int, minute: Int, is24Hour: Boolean): String {
        val h = hour.coerceIn(0, 23)
        val m = minute.coerceIn(0, 59).toString().padStart(2, '0')
        if (is24Hour) return "${h.toString().padStart(2, '0')}:$m"
        val h12 = if (h % 12 == 0) 12 else h % 12
        return "$h12:$m ${if (h < 12) "AM" else "PM"}"
    }

    fun toCron(preset: Preset, hour: Int, minute: Int, weekday: Int = 1, monthDay: Int = 1): String {
        val h = hour.coerceIn(0, 23)
        val m = minute.coerceIn(0, 59)
        return when (preset) {
            Preset.Hourly -> "$m * * * *"
            Preset.Daily -> "$m $h * * *"
            Preset.Weekdays -> "$m $h * * 1-5"
            Preset.Weekly -> "$m $h * * ${((weekday % 7) + 7) % 7}"
            Preset.Monthly -> "$m $h ${monthDay.coerceIn(1, 28)} * *"
        }
    }

    /** "Mon 2 Oct, 09:00" in [zone]; the raw string when it isn't an instant. */
    fun formatRun(iso: String, zone: String): String = runCatching {
        val z = runCatching { ZoneId.of(zone) }.getOrDefault(ZoneId.systemDefault())
        DateTimeFormatter.ofPattern("EEE d MMM, HH:mm", Locale.getDefault()).format(Instant.parse(iso).atZone(z))
    }.getOrElse { runCatching {
        val z = runCatching { ZoneId.of(zone) }.getOrDefault(ZoneId.systemDefault())
        DateTimeFormatter.ofPattern("EEE d MMM, HH:mm", Locale.getDefault())
            .format(java.time.OffsetDateTime.parse(iso).atZoneSameInstant(z))
    }.getOrDefault(iso) }

    private fun plural(n: Int) = if (n == 1) "" else "s"
}
