package io.openorcha.mobile.domain

import io.openorcha.mobile.data.AgentBudgetDto
import java.util.Locale

/** Budget words for the agent list and budget sections (iPhone AgentBudgetUx). */
object AgentBudgetRoster {
    enum class Tone { Ok, Warn, Over }

    /** "$1,234.50" with two decimals (iPhone `usd`). */
    fun usd(v: Double): String = "$" + String.format(Locale.US, "%,.2f", v)

    /** 950, 1.2k, 12k, 1.5M, 12M (iPhone `tokens`). */
    fun tokens(v: Long): String {
        fun trim(s: String) = if (s.endsWith(".0")) s.dropLast(2) else s
        return when {
            v >= 1_000_000 -> trim(String.format(Locale.US, if (v >= 10_000_000) "%.0f" else "%.1f", v / 1_000_000.0)) + "M"
            v >= 1_000 -> trim(String.format(Locale.US, if (v >= 10_000) "%.0f" else "%.1f", v / 1_000.0)) + "k"
            else -> v.toString()
        }
    }

    /** No metered run yet but unmetered ones: the dollar figure is not known. */
    fun spendUnknown(b: AgentBudgetDto): Boolean = b.usage.meteredRuns == 0 && b.usage.unmeteredRuns > 0

    /** "$4.20 of $10.00", else "1.2M of 2M tokens", else null when no limit is set (iPhone `rosterLine`). */
    fun rosterLine(b: AgentBudgetDto): String? {
        val usdLimit = b.limits.usd
        if (usdLimit != null && !spendUnknown(b)) return "${usd(b.usage.spendUsd)} of ${usd(usdLimit)}"
        val cap = b.limits.tokens
        if (cap != null) return "${tokens(b.usage.tokens)} of ${tokens(cap)} tokens"
        return null
    }

    fun worstRatio(b: AgentBudgetDto): Double? = listOfNotNull(b.usdRatio, b.tokenRatio).maxOrNull()

    fun tone(ratio: Double?): Tone = when {
        ratio == null -> Tone.Ok
        ratio >= 1 -> Tone.Over
        ratio >= 0.8 -> Tone.Warn
        else -> Tone.Ok
    }
}
