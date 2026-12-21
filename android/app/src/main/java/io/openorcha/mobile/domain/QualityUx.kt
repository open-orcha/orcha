package io.openorcha.mobile.domain

/* Pure Quality logic (unit-tested): the QA status words and tag tones (design README 6.2
   item 2), the "waiting on you" test, the run row's result parts, list paging until the
   server pages (50, 100, 200) and the 8-second Runs poll merge. The server constants were
   read at main 10d0fd8c (qa_store.py, qa_scenarios.py, qa_handoff.py, qa_triage.py). */

import io.openorcha.mobile.data.QaFindingDto
import io.openorcha.mobile.data.QaRequestDto
import io.openorcha.mobile.data.QaRunDto
import io.openorcha.mobile.data.QaScenarioDto
import io.openorcha.mobile.data.QaSessionDto
import io.openorcha.mobile.data.QaStepDto
import io.openorcha.mobile.data.QaTriageDto

/** Tag colour dot, by meaning. The UI maps each to an existing palette token; no new colour. */
enum class QaTone { Ok, Info, Warn, Danger, Violet, Muted }

/** A status or severity as drawn: a word next to a colour dot. */
data class QaTag(val word: String, val tone: QaTone)

object QaStatus {
    /** A value the app does not know: its own word, muted. Never a crash, never a dropped row. */
    private fun unknown(raw: String): QaTag = QaTag(humanize(raw), QaTone.Muted)

    /** A raw value as a readable word: no underscore, first letter in upper case. */
    fun humanize(raw: String?): String =
        raw.orEmpty().trim().replace('_', ' ').replaceFirstChar { it.uppercase() }.ifEmpty { "Unknown" }

    /** Run (session) status. */
    fun session(status: String): QaTag = when (status.lowercase()) {
        "running" -> QaTag("Running", QaTone.Info)
        "done" -> QaTag("Finished", QaTone.Ok)
        "failed" -> QaTag("Failed", QaTone.Danger)
        "cancelled" -> QaTag("Stopped", QaTone.Muted)
        "abandoned" -> QaTag("Stopped responding", QaTone.Muted)
        else -> unknown(status)
    }

    /** Finding status. */
    fun finding(status: String): QaTag = when (status.lowercase()) {
        "open" -> QaTag("Open", QaTone.Info)
        "filed" -> QaTag("Filed as task", QaTone.Ok)
        "dismissed" -> QaTag("Dismissed", QaTone.Muted)
        else -> unknown(status)
    }

    /** Scenario status. Quarantined is a flag beside it, see [QUARANTINED]. */
    fun scenario(status: String): QaTag = when (status.lowercase()) {
        "draft" -> QaTag("Draft", QaTone.Muted)
        "validated" -> QaTag("Approved", QaTone.Ok)
        "paused" -> QaTag("Paused", QaTone.Warn)
        "retired" -> QaTag("Retired", QaTone.Muted)
        else -> unknown(status)
    }

    val QUARANTINED = QaTag("Quarantined", QaTone.Warn)

    /** QA request status. A triage request that confirms a bug does not read as failed (as on the web). */
    fun request(status: String, kind: String? = null): QaTag = when {
        kind == "triage" && status == "failed" -> QaTag("Bug confirmed", QaTone.Danger)
        kind == "triage" && status == "passed" -> QaTag("Nothing to fix", QaTone.Ok)
        else -> requestPlain(status)
    }

    private fun requestPlain(status: String): QaTag = when (status.lowercase()) {
        "requested" -> QaTag("Waiting", QaTone.Warn)
        "running" -> QaTag("Running", QaTone.Info)
        "passed" -> QaTag("Passed", QaTone.Ok)
        "failed" -> QaTag("Failed", QaTone.Danger)
        "blocked" -> QaTag("Blocked", QaTone.Warn)
        "cancelled" -> QaTag("Cancelled", QaTone.Muted)
        else -> unknown(status)
    }

    /** Verdict of one criterion. */
    fun verdict(verdict: String): QaTag = when (verdict.lowercase()) {
        "pass" -> QaTag("Pass", QaTone.Ok)
        "fail" -> QaTag("Fail", QaTone.Danger)
        "blocked" -> QaTag("Blocked", QaTone.Warn)
        "inconclusive" -> QaTag("Inconclusive", QaTone.Muted)
        else -> unknown(verdict)
    }

    /** Severity tag: Blocker danger, Major warn, Minor info, Trivial muted. */
    fun severity(severity: String): QaTag = when (severity.lowercase()) {
        "blocker" -> QaTag("Blocker", QaTone.Danger)
        "major" -> QaTag("Major", QaTone.Warn)
        "minor" -> QaTag("Minor", QaTone.Info)
        "trivial" -> QaTag("Trivial", QaTone.Muted)
        else -> unknown(severity)
    }

    /** Severity groups of a run's findings, worst first; an unknown severity sorts last. */
    val SEVERITY_ORDER = listOf("blocker", "major", "minor", "trivial")
    fun severityRank(severity: String): Int = SEVERITY_ORDER.indexOf(severity.lowercase()).let { if (it < 0) SEVERITY_ORDER.size else it }

    /** Short run kind, on the Runs rows and the run header tag. */
    fun sessionKind(kind: String): String = when (kind.lowercase()) {
        "map" -> "Map"
        "explore" -> "Explore"
        "draft" -> "Draft"
        "check" -> "Check"
        else -> humanize(kind)
    }

    /** What a QA request asks for. */
    fun requestKind(kind: String): String = when (kind.lowercase()) {
        "map" -> "Map the app"
        "explore" -> "Explore"
        "draft" -> "Draft scenarios"
        "check" -> "Check scenarios"
        "triage" -> "Triage"
        else -> humanize(kind)
    }

    fun platform(platform: String?): String = when (platform?.lowercase()) {
        "ios" -> "iOS"
        "android" -> "Android"
        "web" -> "Web"
        null, "" -> "—"
        else -> humanize(platform)
    }

    /** Evidence word of one acceptance criterion, as on the draft board. */
    fun evidence(status: String): QaTag = when (status.lowercase()) {
        "verified" -> QaTag("verified on screen", QaTone.Ok)
        "unconfirmed" -> QaTag("unconfirmed", QaTone.Warn)
        "code_only" -> QaTag("code only", QaTone.Muted)
        else -> unknown(status)
    }

    /** Where a scenario came from; null for a source the boards do not draw. */
    fun scenarioSource(source: String?): QaTag? = when (source) {
        "authored" -> QaTag("Written by a person", QaTone.Muted)
        "generated" -> QaTag("Drafted from the code", QaTone.Violet)
        "walk" -> QaTag("Drafted from a walk through the app", QaTone.Violet)
        else -> null
    }

    /** "Round 1 of 2" / "Round 1"; null without a round. */
    fun round(round: Int?, max: Int?): String? = when {
        round == null -> null
        max != null -> "Round $round of $max"
        else -> "Round $round"
    }

    /** "1 finding" / "3 findings". */
    fun count(n: Int, one: String, many: String): String = "$n ${if (n == 1) one else many}"
}

/** Where a tap on "Waiting on you" goes. */
sealed interface QaWaitingTarget {
    data class Request(val id: String) : QaWaitingTarget
    data object OpenRequests : QaWaitingTarget
    data object Drafts : QaWaitingTarget
    data object Quality : QaWaitingTarget
}

/** Chips of the Requests section. The server matches one status exactly, so the phone filters, as the web does. */
enum class QaRequestChip(val label: String) {
    All("All"), Open("Open"), Passed("Passed"), Failed("Failed");

    fun matches(r: QaRequestDto): Boolean = when (this) {
        All -> true
        Open -> QaRules.isOpenRequest(r)
        Passed -> r.status == "passed"
        Failed -> r.status == "failed" || r.status == "blocked"
    }
}

object QaRules {
    /**
     * A QA request waits on the person only when its time limit is not approved yet and a
     * person can approve it: status requested, no approver, not from a workflow. This one test
     * decides the "Waiting on you" count, the Needs you row "Approve time limit" and the line
     * "Time limit waiting for you" on the Requests row.
     */
    fun waitsOnPerson(r: QaRequestDto): Boolean =
        r.status == "requested" && r.approvedByAgentId.isNullOrBlank() && r.sourceWorkflowId.isNullOrBlank()

    fun isOpenRequest(r: QaRequestDto): Boolean = r.status == "requested" || r.status == "running"

    const val WAITING_FOR_YOU_LINE = "Time limit waiting for you"

    /** The time limits that wait on the person, oldest first (Needs you order and the Home card). */
    fun waitingRequests(rows: List<QaRequestDto>): List<QaRequestDto> =
        rows.filter(::waitsOnPerson).sortedBy { it.createdAt ?: "" }

    /**
     * "Waiting on you" on the Home card = the QA rows in Needs you: one per waiting time limit,
     * plus one "Review N draft scenarios" row while drafts wait (interim until gap G1).
     */
    fun waitingCount(waiting: List<QaRequestDto>, draftCount: Int): Int = waiting.size + if (draftCount > 0) 1 else 0

    /** One waiting time limit opens that request; any time limit opens Requests with Open; only drafts open Drafts. */
    fun waitingTarget(waiting: List<QaRequestDto>, draftCount: Int): QaWaitingTarget = when {
        waitingCount(waiting, draftCount) == 1 && waiting.size == 1 -> QaWaitingTarget.Request(waiting[0].id)
        waiting.isNotEmpty() -> QaWaitingTarget.OpenRequests
        draftCount > 0 -> QaWaitingTarget.Drafts
        else -> QaWaitingTarget.Quality
    }

    /** Needs you row line: "Check scenarios on iOS asks for 60 minutes". */
    fun timeLimitLine(r: QaRequestDto): String {
        val what = "${QaStatus.requestKind(r.kind)} on ${QaStatus.platform(r.platform)}"
        return when (val minutes = timeLimitMinutes(r)) {
            0 -> "$what asks for no time limit"
            else -> "$what asks for ${QaStatus.count(minutes, "minute", "minutes")}"
        }
    }

    /** A request without minutes runs with the server's 20 minute default; 0 means no limit. */
    const val DEFAULT_MINUTES = 20
    fun timeLimitMinutes(r: QaRequestDto): Int = r.minutes?.let { maxOf(0, Math.round(it).toInt()) } ?: DEFAULT_MINUTES

    /** The "Time limit" row on the request detail: "20 minutes", "1 minute", "No limit". */
    fun timeLimitWords(r: QaRequestDto): String = when (val minutes = timeLimitMinutes(r)) {
        0 -> "No limit"
        else -> QaStatus.count(minutes, "minute", "minutes")
    }

    /** Needs you drafts row: "Review 1 draft scenario" / "Review N draft scenarios". */
    fun draftsRowTitle(count: Int): String = "Review ${QaStatus.count(count, "draft scenario", "draft scenarios")}"

    /** Needs you drafts row meta: the platforms that have drafts, in the order iOS, Android, Web. */
    fun draftsRowPlatforms(platforms: Collection<String>): String {
        val known = listOf("ios" to "iOS", "android" to "Android", "web" to "Web")
        val have = platforms.map { it.lowercase() }.toSet()
        return known.filter { it.first in have }.joinToString(" · ") { it.second }
    }

    /**
     * The number on a section pill. It shows only when the held list is whole, so it is a true
     * count: [held] rows came back for a [limit] that they did not fill. Null = the name only.
     */
    fun pillCount(shown: Int, held: Int, limit: Int): Int? = if (held < limit) shown else null

    /** Request row title: the task it came from, else its focus, else what it asked for. */
    fun requestTitle(r: QaRequestDto): String =
        r.sourceTaskTitle?.trim()?.takeIf { it.isNotEmpty() }
            ?: r.focus?.trim()?.takeIf { it.isNotEmpty() }
            ?: "${QaStatus.requestKind(r.kind)} on ${QaStatus.platform(r.platform)}"

    /**
     * Steps to reproduce a finding: the run's steps from `start_seq` to `end_seq` as plain
     * lines, without screen, wait and note steps. No `start_seq` = no steps.
     */
    fun reproSteps(finding: QaFindingDto, steps: List<QaStepDto>): List<String> {
        val start = finding.startSeq ?: return emptyList()
        val end = finding.endSeq ?: start
        return steps
            .filter { s -> s.seq != null && s.seq in start..end && s.kind !in setOf("screen", "wait", "note") }
            .map(::stepLine)
    }

    /** One step as a line: the step's own text first, else a short line from its kind. */
    fun stepLine(s: QaStepDto): String {
        s.resultText?.let { return it }
        val quoted = s.target?.let { "\"$it\"" }
        fun join(vararg parts: String?) = parts.filterNotNull().joinToString(" ")
        return when (s.kind) {
            "tap" -> join("Tap", quoted)
            "type" -> s.typedText?.let { "Type \"$it\"" + (quoted?.let { q -> " in $q" } ?: "") } ?: "Type"
            "swipe" -> join("Swipe", s.target)
            "press" -> join("Press", s.target)
            "open_url" -> join("Open", s.target)
            "launch" -> "Open the app"
            "terminate" -> "Close the app"
            else -> join(QaStatus.humanize(s.kind), quoted)
        }
    }

    /** "1 finding" / "N findings" / "No findings"; null when the count is unknown (unknown is not zero). */
    fun findingWords(count: Int?): String? = when {
        count == null || count < 0 -> null
        count == 0 -> "No findings"
        count == 1 -> "1 finding"
        else -> "$count findings"
    }

    /** "14 of 14 pass" from the result lines; null without lines. */
    fun linesTally(r: QaRequestDto): String? =
        r.resultLineCount.takeIf { it > 0 }?.let { "${r.resultLinePassCount} of $it pass" }

    /** The request row's result: how many lines passed, else the finding count; null while open. */
    fun requestResultWord(r: QaRequestDto): String? = when {
        isOpenRequest(r) -> null
        else -> linesTally(r) ?: r.resultFindingCount?.takeIf { it > 0 }?.let { QaStatus.count(it, "finding", "findings") }
    }

    /** Requests row line: kind · platform · (result, else round). */
    fun requestMeta(r: QaRequestDto): String = listOfNotNull(
        QaStatus.requestKind(r.kind),
        QaStatus.platform(r.platform),
        requestResultWord(r) ?: QaStatus.round(r.round, r.maxRounds),
    ).joinToString(" · ")

    /** Runs row first line: "Explore · iOS · started 12m ago" / "Check · Android · 1h ago". */
    fun sessionMeta(s: QaSessionDto, nowMs: Long = System.currentTimeMillis()): String = listOfNotNull(
        QaStatus.sessionKind(s.kind),
        QaStatus.platform(s.platform),
        MobileUx.agoLabel(s.startedAt, nowMs)?.let { if (s.status == "running") "started $it" else it },
    ).joinToString(" · ")

    /**
     * Runs row result line: the stop reason of a run that ended, then the count the row carries
     * (drafts for a draft run, screens for a map run, else findings). A count shows only when
     * the row carries its number; null when there is nothing to say. The pass / fail tally of a
     * check run is on the run detail only: the list answer holds no verdicts.
     * No "Running" word here: the row's Running tag says it (the designer's check, both apps). A
     * running run with no finding yet shows no result line.
     */
    fun sessionResultLine(s: QaSessionDto): String? {
        val running = s.status == "running"
        val first = if (running) null else s.stopReason?.trim()?.removeSuffix(".")?.takeIf { it.isNotEmpty() }
        val count = when (s.kind) {
            "draft" -> s.draftCount?.let { QaStatus.count(it, "draft", "drafts") }
            "map" -> s.screenCount?.let { QaStatus.count(it, "screen", "screens") }
            // A check run can end with no finding and verdicts that did not pass, so its row never says "No findings".
            "check" -> s.findingCount?.takeIf { it > 0 }?.let(::findingWords)
            else -> findingWords(s.findingCount?.takeIf { it > 0 || !running })
        }
        return listOfNotNull(first, count).joinToString(" · ").takeIf { it.isNotEmpty() }
    }

    private val TASK_TITLE_PREFIX = Regex("^QA (explore|check|map|draft): ")

    /** Run title: its name, else its task, else its goal, else "<Kind> on <platform>". */
    fun sessionTitle(s: QaSessionDto): String =
        listOf(s.name, s.taskTitle, s.goal).firstNotNullOfOrNull { it?.trim()?.takeIf(String::isNotEmpty) }
            ?.replace(TASK_TITLE_PREFIX, "")
            ?: "${QaStatus.sessionKind(s.kind)} on ${QaStatus.platform(s.platform)}"

    /** "12 of 20 min" from the run's time limit; "12 min" without a limit; null when the time is unknown. */
    fun timeUsed(s: QaSessionDto, nowMs: Long = System.currentTimeMillis()): String? {
        val usedSeconds = s.usedSeconds ?: run {
            val start = qaEpochMs(s.startedAt) ?: return null
            val end = qaEpochMs(s.endedAt) ?: nowMs
            maxOf(0L, end - start) / 1000.0
        }
        val used = Math.round(usedSeconds / 60.0)
        val limit = s.budgetLimitMinutes?.let { Math.round(it) }?.takeIf { it > 0 }
        return if (limit != null) "$used of $limit min" else "$used min"
    }

    /**
     * The "Result" row of an exploration run: its stop reason, else the finding count
     * ("No findings yet" / "2 findings so far" while Running; "No findings" / "2 findings" after).
     */
    fun runResultWords(s: QaSessionDto, findingCount: Int): String {
        s.stopReason?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        val n = QaStatus.count(findingCount, "finding", "findings")
        return if (s.status == "running") {
            if (findingCount == 0) "No findings yet" else "$n so far"
        } else {
            if (findingCount == 0) "No findings" else n
        }
    }

    /**
     * The run part a link names: the scenario list for a check-run link (the web's `sub=run`),
     * else a known `part`; an unknown part opens the top (design README section 3).
     */
    fun runScrollTarget(part: String?, checkRun: Boolean): String? = when {
        checkRun -> "scenarios"
        part == "findings" || part == "scenarios" -> part
        else -> null
    }

    /**
     * The open Orcha request of the run's agent that waits on a person ("<agent> is waiting
     * for an answer"), from the requests the app already holds; null when there is none.
     */
    fun waitingAsk(requests: List<io.openorcha.mobile.data.RequestDto>, agentId: String?, humanId: String?): io.openorcha.mobile.data.RequestDto? =
        if (agentId.isNullOrBlank()) {
            null
        } else {
            requests.firstOrNull { it.status == "open" && it.requesterId == agentId && (it.targetId == null || it.targetId == humanId) }
        }

    /** The header line of a run: "Tester One · started 12m ago · 14 scenarios". */
    fun runHeaderLine(s: QaSessionDto, scenarioCount: Int?, nowMs: Long = System.currentTimeMillis()): String = listOfNotNull(
        s.agentAlias?.takeIf { it.isNotBlank() },
        MobileUx.agoLabel(s.startedAt, nowMs)?.let { if (s.status == "running") "started $it" else it },
        scenarioCount?.takeIf { s.kind == "check" && it > 0 }?.let { QaStatus.count(it, "scenario", "scenarios") },
    ).joinToString(" · ")

    /** A check run's tally over its verdicts; a verdict the app does not know counts as inconclusive. */
    fun tally(verdicts: List<String>): QaTally = QaTally(
        pass = verdicts.count { it == "pass" },
        fail = verdicts.count { it == "fail" },
        blocked = verdicts.count { it == "blocked" },
        inconclusive = verdicts.count { it != "pass" && it != "fail" && it != "blocked" },
    )

    /** Findings grouped by severity, worst first; an unknown severity goes last. */
    fun bySeverity(findings: List<QaFindingDto>): List<Pair<String, List<QaFindingDto>>> =
        findings.groupBy { it.severity }.toList().sortedBy { QaStatus.severityRank(it.first) }
}

/** One scenario of a check run with the verdict of each criterion (null where no verdict came back). */
data class QaScenarioResult(val scenario: QaScenarioDto, val criteria: List<Pair<String, String?>>) {
    val passCount: Int get() = criteria.count { it.second == "pass" }

    /**
     * The worst verdict of the scenario: fail, then blocked, then inconclusive, then pass. Only an
     * explicit "pass" on every criterion is a pass: a missing verdict or a verdict word the app
     * does not know counts as inconclusive, as it does in the run's tally.
     */
    val worst: String
        get() = listOf("fail", "blocked", "inconclusive").firstOrNull { v -> criteria.any { it.second == v } }
            ?: if (criteria.all { it.second == "pass" }) "pass" else "inconclusive"
}

object QaCheckRun {
    private val ORDER = listOf("fail", "blocked", "inconclusive", "pass")

    /** The run's scenarios with their verdicts, failed first; scenarios of one verdict keep the server order. */
    fun scenarioResults(run: QaRunDto): List<QaScenarioResult> =
        run.scenarios.map { sc ->
            val mine = run.verdicts.filter { it.scenarioId == sc.id }
            QaScenarioResult(sc, sc.criteria.mapIndexed { i, text -> text to mine.lastOrNull { it.criterionIndex == i }?.verdict })
        }.sortedBy { ORDER.indexOf(it.worst).let { at -> if (at < 0) ORDER.size else at } }
}

/** An ISO time of the server as epoch milliseconds; null when it does not parse. */
private fun qaEpochMs(iso: String?): Long? {
    if (iso.isNullOrBlank()) return null
    val text = if (iso.endsWith("Z") || iso.contains("+")) iso else iso + "Z"
    return runCatching { java.time.OffsetDateTime.parse(text).toInstant().toEpochMilli() }.getOrNull()
}

data class QaTally(val pass: Int = 0, val fail: Int = 0, val blocked: Int = 0, val inconclusive: Int = 0)

/** List paging until the server has cursors (gap G3): ask for the newest 50, then 100, then 200. */
object QaPaging {
    const val FIRST = 50
    const val MAX = 200

    /** The next limit to ask for when the last row shows; null when the list has ended or is at the maximum. */
    fun nextLimit(limit: Int, rows: Int): Int? = when {
        rows < limit -> null
        limit < 100 -> 100
        limit < MAX -> MAX
        else -> null
    }

    /** "Showing the newest 200." shows when the maximum answer came back full. */
    fun atMaximum(limit: Int, rows: Int): Boolean = limit >= MAX && rows >= MAX
}

/** Result of merging one poll answer into the Runs list. */
data class QaPollMerge(val rows: List<QaSessionDto>, val reload: Boolean)

object QaRunsPoll {
    const val INTERVAL_MS = 8_000L

    /** The poll runs only while a row of the filtered Runs list is Running. */
    fun needed(rows: List<QaSessionDto>): Boolean = rows.any { it.status == "running" }

    /**
     * Merges the answer of GET C/qa/sessions?status=running (same Platform and Kind chips) into
     * [current]: a known run is replaced by id, a new run goes to its place by start time
     * (newest first), and [QaPollMerge.reload] is true when a run that was Running has left
     * the answer, so the caller re-loads the list once. A new run joins only when the Status
     * chip ([statusFilter]) is All or Running: a list of finished runs takes no running row.
     */
    fun merge(current: List<QaSessionDto>, running: List<QaSessionDto>, statusFilter: String? = null): QaPollMerge {
        val byId = running.associateBy { it.id }
        val left = current.any { it.status == "running" && it.id !in byId }
        val known = current.map { it.id }.toSet()
        var rows = current.map { byId[it.id] ?: it }
        val takesNew = statusFilter == null || statusFilter == "running"
        running.filter { takesNew && it.id !in known }.forEach { fresh ->
            val at = rows.indexOfFirst { (it.startedAt ?: "") < (fresh.startedAt ?: "") }
            rows = if (at < 0) rows + fresh else rows.subList(0, at) + fresh + rows.subList(at, rows.size)
        }
        return QaPollMerge(rows, left)
    }
}

/**
 * The status glyph of a QA status: a key of the app's own status glyph set (`lStatusStyle`),
 * the same keys as on iOS. An unknown value gets the "unknown" glyph.
 */
object QaGlyph {
    fun session(status: String): String = when (status.lowercase()) {
        "running" -> "running"
        "done" -> "completed"
        "failed" -> "failed"
        "cancelled" -> "cancelled"
        "abandoned" -> "orphaned"
        else -> "unknown"
    }

    fun request(status: String): String = when (status.lowercase()) {
        "requested" -> "waiting"
        "running" -> "running"
        "passed" -> "passed"
        "failed" -> "failed"
        "blocked" -> "blocked"
        "cancelled" -> "cancelled"
        else -> "unknown"
    }

    fun scenario(status: String): String = when (status.lowercase()) {
        "draft" -> "draft"
        "validated" -> "completed"
        "paused" -> "paused"
        "retired" -> "cancelled"
        else -> "unknown"
    }

    fun verdict(verdict: String): String = when (verdict.lowercase()) {
        "pass" -> "passed"
        "fail" -> "failed"
        "blocked" -> "blocked"
        "inconclusive" -> "pending"
        else -> "unknown"
    }
}

/** One group of the Findings list: "Needs a person", "Untriaged" or "Decided". */
data class QaFindingGroup(val title: String, val rows: List<QaFindingDto>, val decided: Boolean)

/** The rows of the Quality lists as plain values, so the words are tested without a screen. */
object QaRows {
    /** Triage is two reads of 100 on the server: Untriaged, and Needs a person plus Decided. */
    const val TRIAGE_LIMIT = 100

    /** True when the held findings are the whole list, so a pill may show their number. */
    fun triageIsWhole(t: QaTriageDto): Boolean =
        t.untriaged.size < TRIAGE_LIMIT && t.needsPerson.size + t.decided.size < TRIAGE_LIMIT

    fun triageTotal(t: QaTriageDto): Int = t.untriaged.size + t.needsPerson.size + t.decided.size

    /** The Findings groups under the chips, in the order Needs a person, Untriaged, Decided; no empty group. */
    fun findingGroups(t: QaTriageDto, f: QaFilters): List<QaFindingGroup> {
        fun keep(x: QaFindingDto) = (f.findingsStatus == null || x.status == f.findingsStatus) &&
            (f.findingsPlatform == null || x.platform == f.findingsPlatform) &&
            (f.findingsSeverity == null || x.severity == f.findingsSeverity)
        return listOf(
            QaFindingGroup("Needs a person", t.needsPerson.filter(::keep), decided = false),
            QaFindingGroup("Untriaged", t.untriaged.filter(::keep), decided = false),
            QaFindingGroup("Decided", t.decided.filter(::keep), decided = true),
        ).filter { it.rows.isNotEmpty() }
    }

    /** A QA task title without its "QA explore: " start. */
    fun shortTaskTitle(title: String): String = title.replace(Regex("^QA (explore|check|map|draft): "), "")

    /** A finding with no title still gets a row. */
    fun findingTitle(x: QaFindingDto): String = x.title?.trim()?.takeIf { it.isNotEmpty() } ?: "Finding"

    /** The tag at the start of a finding row: its status when decided, else its severity. */
    fun findingTag(x: QaFindingDto, decided: Boolean): QaTag = if (decided) QaStatus.finding(x.status) else QaStatus.severity(x.severity)

    /**
     * The line of a finding row. Decided: "Task: <title>" or the severity word. Else:
     * "iOS · <task> · 3h" ([showSource] false on a run or a task page, where the task is known).
     */
    fun findingLine(x: QaFindingDto, decided: Boolean, showSource: Boolean = true, nowMs: Long = System.currentTimeMillis()): String =
        if (decided) {
            x.filedTaskTitle?.takeIf { it.isNotBlank() }?.let { "Task: $it" } ?: QaStatus.severity(x.severity).word
        } else {
            listOfNotNull(
                x.platform?.let(QaStatus::platform),
                if (showSource) x.taskTitle?.takeIf { it.isNotBlank() }?.let(::shortTaskTitle) else null,
                MobileUx.agoLabel(x.createdAt, nowMs)?.replace(" ago", ""),
            ).joinToString(" · ")
        }

    /** The line of a finding inside its run: "Open · 3h ago". */
    fun runFindingLine(x: QaFindingDto, nowMs: Long = System.currentTimeMillis()): String =
        listOfNotNull(QaStatus.finding(x.status).word, MobileUx.agoLabel(x.createdAt, nowMs)).joinToString(" · ")

    /** The tags of a scenario row: status (not for a draft), Quarantined, platform, source. */
    fun scenarioTags(sc: QaScenarioDto): List<QaTag> = buildList {
        if (sc.status != "draft") add(QaStatus.scenario(sc.status))
        if (sc.quarantined) add(QaStatus.QUARANTINED)
        add(QaTag(QaStatus.platform(sc.platform), QaTone.Muted))
        QaStatus.scenarioSource(sc.source)?.let(::add)
    }

    /** The tags over a scenario's name on its own screen: status first (also for a draft), then as on the row. */
    fun scenarioHeaderTags(sc: QaScenarioDto): List<QaTag> = buildList {
        add(QaStatus.scenario(sc.status))
        if (sc.quarantined) add(QaStatus.QUARANTINED)
        add(QaTag(QaStatus.platform(sc.platform), QaTone.Muted))
        QaStatus.scenarioSource(sc.source)?.let(::add)
    }

    /**
     * The words after "Evidence · " (as the web's `evidenceSummary`): "N of M verified on
     * screen"; "code only" when no criterion is verified and every evidence row is code only;
     * null without evidence rows (then there is no header).
     */
    fun evidenceSummary(sc: QaScenarioDto): String? {
        val evidence = sc.evidence.orEmpty()
        if (evidence.isEmpty()) return null
        val verified = evidence.filter { it.status == "verified" }.mapNotNull { it.criterionIndex }.toSet().size
        if (verified == 0 && evidence.all { it.status == "code_only" }) return "code only"
        return "$verified of ${sc.criteria.size} verified on screen"
    }

    /** The evidence word under criterion [index] (0-based): the last evidence row of that criterion; null without one. */
    fun criterionEvidence(sc: QaScenarioDto, index: Int): QaTag? =
        sc.evidence.orEmpty().lastOrNull { it.criterionIndex == index }?.let { QaStatus.evidence(it.status) }

    /** The pictures of a scenario: evidence pictures in criterion order, then its other frames; each one time. */
    fun evidenceFrames(sc: QaScenarioDto): List<String> =
        (sc.evidence.orEmpty().mapNotNull { it.frameId } + sc.frames.orEmpty().map { it.id }).filter { it.isNotEmpty() }.distinct()

    /** The viewer caption of picture [frameId]: "Criterion 2 · verified on screen"; null when no criterion names it. */
    fun evidenceCaption(sc: QaScenarioDto, frameId: String): String? {
        val ev = sc.evidence.orEmpty().firstOrNull { it.frameId == frameId } ?: return null
        val index = ev.criterionIndex ?: return null
        return "Criterion ${index + 1} · ${QaStatus.evidence(ev.status).word}"
    }

    /** The card over a retired or paused scenario: "Retired · updated 2d ago"; null for the other statuses. */
    fun scenarioStateLine(sc: QaScenarioDto, nowMs: Long = System.currentTimeMillis()): String? =
        if (sc.status == "retired" || sc.status == "paused") {
            listOfNotNull(QaStatus.scenario(sc.status).word, MobileUx.agoLabel(sc.updatedAt, nowMs)?.let { "updated $it" }).joinToString(" · ")
        } else {
            null
        }

    /**
     * The title of the draft screen: "Draft 1 of 6" while [sc] is a draft and the loaded
     * Drafts list [drafts] holds it; else "Scenario".
     */
    fun draftScreenTitle(sc: QaScenarioDto?, drafts: List<QaScenarioDto>?, fromList: Boolean = true): String {
        // The designer's ruling (both apps): a draft opened from a link is titled "Scenario".
        if (!fromList || sc == null || sc.status != "draft" || drafts == null) return "Scenario"
        val at = drafts.indexOfFirst { it.id == sc.id }
        return if (at < 0) "Scenario" else "Draft ${at + 1} of ${drafts.size}"
    }

    fun scenarioTitle(sc: QaScenarioDto): String = sc.name?.trim()?.takeIf { it.isNotEmpty() } ?: "Scenario"

    fun scenarioLine(sc: QaScenarioDto): String = QaStatus.count(sc.criteria.size, "criterion", "criteria")

    /** The lines of a request row; the second one only when the time limit waits for the person. */
    fun requestLines(r: QaRequestDto): List<String> =
        listOfNotNull(QaRules.requestMeta(r), if (QaRules.waitsOnPerson(r)) QaRules.WAITING_FOR_YOU_LINE else null)
}
