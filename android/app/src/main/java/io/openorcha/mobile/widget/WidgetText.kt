package io.openorcha.mobile.widget

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** The words of the Home Screen widgets (iPhone `OrchaWidgets.swift`; design: docs/design/mobile/android-widgets). */
internal object WidgetText {
    const val SIGNED_OUT = "Signed out"
    private const val NBSP = ' '

    enum class Dot { None, Red, Amber, Green }

    fun dot(r: WidgetRecord?): Dot = when {
        r == null || r.signedOut -> Dot.None
        r.requests > 0 -> Dot.Red
        r.needsYou > 0 -> Dot.Amber
        else -> Dot.Green
    }

    /** "2 verify · 1 plan · 1 req". Each number stays with its word: [loose] gives them normal spaces. */
    fun breakdown(r: WidgetRecord?): String {
        if (r == null) return "Open the app to pair"
        if (r.signedOut) return SIGNED_OUT
        if (r.needsYou == 0) return "All clear"
        return listOfNotNull(
            "${r.verify}${NBSP}verify".takeIf { r.verify > 0 },
            "${r.plans}${NBSP}plan${if (r.plans == 1) "" else "s"}".takeIf { r.plans > 0 },
            "${r.requests}${NBSP}req".takeIf { r.requests > 0 },
        ).joinToString(" · ")
    }

    fun loose(text: String): String = text.replace(NBSP, ' ')

    /** What TalkBack says for the small widget. */
    fun smallSpoken(s: WidgetState): String {
        val r = s.record ?: return "Embodent. Open the app to pair a workspace."
        return buildString {
            append(s.name).append(", ").append(if (r.needsYou == 0) "all clear" else "${r.needsYou} need you")
            if (r.needsYou > 0) append(": ").append(loose(breakdown(r.copy(signedOut = false))))
            if (s.others > 0) append(". ${s.others} more in other workspaces")
            if (r.signedOut) append(". ").append(SIGNED_OUT)
        }
    }

    fun headerSpoken(s: WidgetState, signedOutInHeader: Boolean): String {
        val n = s.record?.needsYou ?: 0
        return "${s.name}, " + (if (n == 0) "all clear" else "$n need you") + if (signedOutInHeader) ". $SIGNED_OUT" else ""
    }

    /** One of the three "needs you" lines. [count] 0 = the dim "No … waiting" line. */
    data class Need(val kind: Kind, val count: Int) {
        enum class Kind(val tag: String, val one: String, val many: String) {
            Verify("Verify", "1 task to verify", "tasks to verify"),
            Plan("Plan", "1 plan to approve", "plans to approve"),
            Request("Request", "1 open request", "open requests"),
        }

        val title: String
            get() = when (count) {
                0 -> "No ${kind.tag.lowercase()}s waiting"
                1 -> kind.one
                else -> "$count ${kind.many}"
            }
    }

    fun needs(r: WidgetRecord): List<Need> =
        listOf(Need(Need.Kind.Verify, r.verify), Need(Need.Kind.Plan, r.plans), Need(Need.Kind.Request, r.requests))

    // ── agents ──

    fun agentRank(status: String): Int = when (status) {
        "blocked", "failed", "terminated" -> 0
        "awaiting_human", "needs_verification" -> 1
        "working", "in_progress" -> 2
        else -> 3
    }

    fun agentLabel(status: String): String = when (status) {
        "working", "in_progress" -> "Working"
        "awaiting_human" -> "Waiting on you"
        "needs_verification" -> "In review"
        "blocked" -> "Blocked"
        "failed", "terminated" -> "Stopped"
        else -> "Idle"
    }

    fun activeCount(agents: List<WidgetAgent>): Int = agents.count { agentRank(it.status) in 1..2 }

    // ── footer ──

    /** "Updated 14:05"; from another day "Updated 22 Dec, 14:05". [clock] = the phone's 12 or 24 hour form. */
    fun updated(readAt: Long, now: Long, locale: Locale, clock: (Date) -> String): String = "Updated " + time(readAt, now, locale, clock)

    fun time(time: Long, now: Long, locale: Locale, clock: (Date) -> String): String {
        val at = Date(time)
        val sameDay = Calendar.getInstance().run {
            timeInMillis = time
            val then = get(Calendar.YEAR) to get(Calendar.DAY_OF_YEAR)
            timeInMillis = now
            then == (get(Calendar.YEAR) to get(Calendar.DAY_OF_YEAR))
        }
        return (if (sameDay) "" else SimpleDateFormat("d MMM", locale).format(at) + ", ") + clock(at)
    }

    /** The widest footer that fits: "+N elsewhere" leaves first, then the time. "Signed out" never leaves. */
    fun footer(others: Int, signedOut: Boolean, updated: String, fits: (String) -> Boolean): String {
        val out = SIGNED_OUT.takeIf { signedOut }
        val all = listOfNotNull("+$others elsewhere".takeIf { others > 0 }, out, updated)
        return listOf(all, listOfNotNull(out, updated)).map { it.joinToString(" · ") }.firstOrNull(fits) ?: out ?: updated
    }
}
