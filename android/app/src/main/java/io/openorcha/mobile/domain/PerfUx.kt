package io.openorcha.mobile.domain

import io.openorcha.mobile.data.PerfBucketDto
import io.openorcha.mobile.data.PerfMetricsDto
import io.openorcha.mobile.data.PerfRowDto
import java.util.Locale

/**
 * Agent performance words (iPhone `PerfUx`, web `performanceModel.ts`). A figure below the minimum
 * sample is "Not enough data" and an unmetered cost is "Not metered", never a made-up number.
 */
object PerfUx {
    const val NOT_ENOUGH = "Not enough data"
    const val NOT_METERED = "Not metered"

    val RANGES = listOf("7d" to "7 days", "30d" to "30 days", "90d" to "90 days", "all" to "All time")

    /** One figure: its value, the sample or breakdown under it, and whether the value is known. */
    data class Figure(val text: String, val known: Boolean, val sub: String)

    enum class Tone { Good, Warn, Bad }

    private fun pct(v: Double): String = "${Math.round(v * 100)}%"

    /** Compact duration: 45s · 12m · 3.4h · 2.1d. */
    fun span(secs: Double): String = when {
        secs.isNaN() || secs.isInfinite() || secs < 0 -> "—"
        secs < 60 -> "${Math.round(secs)}s"
        secs < 3_600 -> "${Math.round(secs / 60)}m"
        secs < 86_400 -> trim1(secs / 3_600) + "h"
        else -> trim1(secs / 86_400) + "d"
    }

    private fun trim1(n: Double): String = String.format(Locale.US, "%.1f", n).removeSuffix(".0")

    fun cost(v: Double): String = when {
        v >= 100 -> "$" + Math.round(v)
        v >= 0.01 -> String.format(Locale.US, "$%.2f", v)
        else -> String.format(Locale.US, "$%.3f", v)
    }

    private fun plural(n: Int, one: String): String = "$n $one" + if (n == 1) "" else "s"

    fun firstPass(m: PerfMetricsDto): Figure {
        val r = m.firstPassRate
        val sub = "${r.numerator} of ${plural(r.denominator, "verified task")}"
        return if (r.enough && r.value != null) Figure(pct(r.value), true, sub) else Figure(NOT_ENOUGH, false, sub)
    }

    fun median(m: PerfMetricsDto): Figure {
        val d = m.medianTimeToVerified
        val sub = plural(d.n, "task")
        return if (d.enough && d.value != null) Figure(span(d.value), true, sub) else Figure(NOT_ENOUGH, false, sub)
    }

    fun costPerVerified(m: PerfMetricsDto): Figure {
        val c = m.costPerVerified
        val sub = plural(c.meteredTasks, "metered task") + if (c.unmeteredTasks > 0) " · ${c.unmeteredTasks} not metered" else ""
        return when {
            c.meteredTasks == 0 && c.unmeteredTasks > 0 -> Figure(NOT_METERED, false, sub)
            c.meteredTasks == 0 || !c.enough || c.value == null -> Figure(NOT_ENOUGH, false, sub)
            else -> Figure(cost(c.value), true, sub)
        }
    }

    fun planApproval(m: PerfMetricsDto): Figure {
        val r = m.planApprovalRate
        val sub = "${r.numerator} of ${plural(r.denominator, "plan")}"
        return if (r.enough && r.value != null) Figure(pct(r.value), true, sub) else Figure(NOT_ENOUGH, false, sub)
    }

    fun rework(m: PerfMetricsDto): String =
        "${plural(m.rework.humanRejections, "rejection")} · ${plural(m.rework.managerSendBacks, "send-back")}"

    /** Only with enough data, never a default "good". */
    fun firstPassTone(m: PerfMetricsDto): Tone? {
        val v = m.firstPassRate.value?.takeIf { m.firstPassRate.enough } ?: return null
        return if (v >= 0.8) Tone.Good else if (v >= 0.5) Tone.Warn else Tone.Bad
    }

    /** "6 verified · first pass 83% · 2.1h to verified"; an unknown figure is a dash. */
    fun rowLine(m: PerfMetricsDto): String {
        fun Figure.orDash() = if (known) text else "—"
        return "${m.tasksVerified} verified · first pass ${firstPass(m).orDash()} · ${median(m).orDash()} to verified"
    }

    /** The agents in the list: a retired agent stays only while it has verified work in the range. */
    fun listed(agents: List<PerfRowDto>): List<PerfRowDto> = agents.filter { !it.retired || it.metrics.tasksVerified > 0 }

    fun chartSummary(series: List<PerfBucketDto>): String =
        "Verified and rework per period: ${series.sumOf { it.verified }} verified, ${series.sumOf { it.rework }} rework"

    /** "Dec 3", the UTC day a bucket starts; empty when it can't be read. */
    fun bucketDay(b: PerfBucketDto?): String =
        AgentInsights.parseInstant(b?.start)?.let { AgentInsights.fmtReset(b?.start) }.orEmpty()

    val DEFINITIONS = listOf(
        "Verified" to "Tasks a human verified in this range. Auto-completed (full autonomy) tasks are not verifications.",
        "First pass" to "Share of verified tasks accepted with no rejection and no manager send-back.",
        "Rework" to "Human rejections plus AI-manager pre-review send-backs in this range.",
        "Time to verified" to "Median time from the task starting to its verification.",
        "Cost / verified" to "Average dollar cost of metered verified tasks. Unmetered tasks are excluded, never $0.",
        "Plan approval" to "Approved plans out of all plan decisions in this range.",
        "Escalations" to "Asks that went to a human (escalated by the agent or after expiring).",
    )
}
