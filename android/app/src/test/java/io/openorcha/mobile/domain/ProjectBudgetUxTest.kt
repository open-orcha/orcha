package io.openorcha.mobile.domain

import io.openorcha.mobile.data.BudgetOverrideDto
import io.openorcha.mobile.data.BudgetStatusDto
import io.openorcha.mobile.data.BudgetUsageDto
import io.openorcha.mobile.data.ProjectBudgetsResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Rows 135 and 137: project budget status lines and the agent-limit words (iPhone). */
class ProjectBudgetUxTest {
    @Test
    fun statusLines() {
        val s = BudgetStatusDto(usage = BudgetUsageDto(tokens = 1_200_000, runs = 1, unmeteredRuns = 2))
        assertEquals("1.2M tokens · 1 run this month", ProjectBudgetUx.runsLine(s))
        assertEquals("2 runs not metered — not counted as $0.", ProjectBudgetUx.unmeteredLine(s))
        assertNull(ProjectBudgetUx.unmeteredLine(BudgetStatusDto()))
        assertNull(ProjectBudgetUx.overrideLine(ProjectBudgetsResponse()))
        val o = ProjectBudgetsResponse(project = BudgetStatusDto(override = BudgetOverrideDto(active = true, note = "launch")))
        assertEquals(true, ProjectBudgetUx.overrideLine(o)!!.startsWith("One-time override active until "))
        assertEquals(true, ProjectBudgetUx.overrideLine(o)!!.endsWith(" · “launch”"))
    }

    @Test
    fun agentLimitWords() {
        assertEquals("Suggested agents that can be created in this project — 3 in use", ProjectBudgetUx.agentLimitDesc(3))
        assertEquals("Suggested agents that can be created in this project", ProjectBudgetUx.agentLimitDesc(null))
    }

    @Test
    fun costScopeLine() { // row 110
        assertEquals("Shop · all agents with runs · last 7 days (UTC calendar days)", UsageFormat.scopeLine("Shop", 7))
        assertEquals("This project · all agents with runs · last 30 days (UTC calendar days)", UsageFormat.scopeLine(" ", 30))
        assertEquals(true, UsageFormat.COST_EXPLAINER.endsWith("never as $0."))
    }

    @Test
    fun chartDayReadAloud() { // row 111
        val d = io.openorcha.mobile.data.MxDayDto(date = "2026-12-03", runs = 2, estCostUsd = 0.4)
        assertEquals("Dec 3: 2 runs, $0.40", UsageFormat.dayTip(d, complete = false))
        assertEquals("Dec 4: 1 run, cost not reported", UsageFormat.dayTip(io.openorcha.mobile.data.MxDayDto(date = "2026-12-04", runs = 1), complete = false))
        assertEquals("Dec 5: 0 runs", UsageFormat.dayTip(io.openorcha.mobile.data.MxDayDto(date = "2026-12-05"), complete = true))
    }

    @Test
    fun cacheHitRate() { // row 124
        assertEquals(87.5, UsageFormat.cacheHitPct(100, 700)!!, 0.0001)
        assertNull(UsageFormat.cacheHitPct(0, 0))
        assertEquals("87.5%", UsageFormat.pctText(87.5))
        assertEquals("90%", UsageFormat.pctText(90.0))
    }
}
