package io.openorcha.mobile.domain

import io.openorcha.mobile.data.BudgetStatusDto
import io.openorcha.mobile.data.ProjectBudgetsResponse

/** Settings › Budgets & limits words (iPhone `ProjectBudgetLimitsScreen` + `ProjectLimitsUx`). */
object ProjectBudgetUx {
    /** "December 2026 · resets Jan 1 (UTC)" (row 135). */
    fun caption(b: ProjectBudgetsResponse): String =
        "${AgentInsights.fmtPeriod(b.period)} · resets ${AgentInsights.fmtReset(b.resetsAt)} (UTC)"

    fun runsLine(s: BudgetStatusDto): String =
        "${MetricsFormat.tokens(s.usage.tokens)} tokens · ${s.usage.runs} ${if (s.usage.runs == 1) "run" else "runs"} this month"

    fun unmeteredLine(s: BudgetStatusDto): String? = s.usage.unmeteredRuns.takeIf { it > 0 }?.let {
        "$it ${if (it == 1) "run" else "runs"} not metered — not counted as $0."
    }

    fun overrideLine(b: ProjectBudgetsResponse): String? = if (!b.project.override.active) null else
        "One-time override active until ${AgentInsights.fmtReset(b.resetsAt)}" + (b.project.override.note?.let { " · “$it”" } ?: "")

    /** Row 137: the web wording for the agent limit (iPhone `agentLimitDesc`). */
    fun agentLimitDesc(inUse: Int?): String =
        "Suggested agents that can be created in this project" + (inUse?.let { " — $it in use" } ?: "")

    // ── Metrics › Monthly budgets (row 122, iPhone `UsageBudgetsSection`) ──

    const val NO_BUDGETS = "No monthly budgets set. Set one on an agent’s page, or for the project in Settings › Budgets & limits."

    /** Runs happened but none reported a dollar figure: the spend is unknown, never $0. */
    fun spendUnknown(s: BudgetStatusDto): Boolean = s.usage.meteredRuns == 0 && s.usage.unmeteredRuns > 0

    /** The one verdict tag, from the server state. */
    fun healthLabel(s: BudgetStatusDto): String? = when (s.state) {
        "ok" -> "Within budget"
        "warning" -> "Near limit"
        "exceeded" -> if (s.paused) "Paused" else "Over · override"
        else -> null
    }

    fun usdLine(s: BudgetStatusDto): String {
        val limit = s.limits.usd ?: return "No dollar limit"
        if (spendUnknown(s)) return "Not metered · limit ${AgentInsights.fmtUsd(limit)}"
        val pct = AgentInsights.pctLabel(s.usdRatio)
        return "${AgentInsights.fmtUsd(s.usage.spendUsd)} of ${AgentInsights.fmtUsd(limit)}" + if (pct.isEmpty()) "" else " · $pct"
    }

    fun tokenLine(s: BudgetStatusDto): String? = s.limits.tokens?.let {
        "${AgentInsights.fmtTok(s.usage.tokens)} of ${AgentInsights.fmtTok(it)} tokens · incl. cache"
    }

    /** "+ 2 runs not metered (45k tokens incl. cache)" when a dollar figure is shown without them. */
    fun notMeteredLine(s: BudgetStatusDto): String? {
        val n = s.usage.unmeteredRuns
        if (n <= 0 || spendUnknown(s) || s.limits.usd == null) return null
        return "+ $n ${if (n == 1) "run" else "runs"} not metered (${AgentInsights.fmtTok(s.usage.unmeteredTokens)} tokens incl. cache)"
    }

    fun noBudgetLine(b: ProjectBudgetsResponse): String? = b.agents.count { it.state == "none" }.takeIf { it > 0 }?.let {
        "$it ${if (it == 1) "agent has" else "agents have"} no budget."
    }
}
