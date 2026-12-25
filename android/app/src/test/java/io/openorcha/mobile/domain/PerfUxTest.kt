package io.openorcha.mobile.domain

import io.openorcha.mobile.data.BudgetLimitsDto
import io.openorcha.mobile.data.BudgetStatusDto
import io.openorcha.mobile.data.BudgetUsageDto
import io.openorcha.mobile.data.PerfBucketDto
import io.openorcha.mobile.data.PerfCostDto
import io.openorcha.mobile.data.PerfMedianDto
import io.openorcha.mobile.data.PerfMetricsDto
import io.openorcha.mobile.data.PerfRateDto
import io.openorcha.mobile.data.PerfReworkDto
import io.openorcha.mobile.data.PerfRowDto
import io.openorcha.mobile.data.ProjectBudgetsResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Rows 114, 115, 116 (performance figures) and 122 (budget meters), with the iPhone's words. */
class PerfUxTest {
    private val full = PerfMetricsDto(
        tasksVerified = 5,
        firstPassRate = PerfRateDto(0.8, 4, 5, true),
        rework = PerfReworkDto(3, 2, 1),
        medianTimeToVerified = PerfMedianDto(5400.0, 5, true),
        costPerVerified = PerfCostDto(1.254, 3, 2, true),
        planApprovalRate = PerfRateDto(0.75, 3, 4, true),
    )

    @Test
    fun figuresShowTheirSample() {
        assertEquals(PerfUx.Figure("80%", true, "4 of 5 verified tasks"), PerfUx.firstPass(full))
        assertEquals(PerfUx.Figure("1.5h", true, "5 tasks"), PerfUx.median(full))
        assertEquals(PerfUx.Figure("$1.25", true, "3 metered tasks · 2 not metered"), PerfUx.costPerVerified(full))
        assertEquals(PerfUx.Figure("75%", true, "3 of 4 plans"), PerfUx.planApproval(full))
        assertEquals("2 rejections · 1 send-back", PerfUx.rework(full))
        assertEquals("5 verified · first pass 80% · 1.5h to verified", PerfUx.rowLine(full))
        assertEquals(PerfUx.Tone.Good, PerfUx.firstPassTone(full))
    }

    @Test
    fun aSmallSampleIsNeverANumber() {
        val m = PerfMetricsDto(tasksVerified = 1, firstPassRate = PerfRateDto(1.0, 1, 1, false), costPerVerified = PerfCostDto(null, 0, 1, false))
        assertEquals(PerfUx.Figure(PerfUx.NOT_ENOUGH, false, "1 of 1 verified task"), PerfUx.firstPass(m))
        assertEquals(PerfUx.Figure(PerfUx.NOT_METERED, false, "0 metered tasks · 1 not metered"), PerfUx.costPerVerified(m))
        assertEquals(PerfUx.NOT_ENOUGH, PerfUx.costPerVerified(PerfMetricsDto()).text)
        assertEquals("1 verified · first pass — · — to verified", PerfUx.rowLine(m))
        assertNull(PerfUx.firstPassTone(m))
    }

    @Test
    fun durationsAndCosts() {
        assertEquals(listOf("45s", "12m", "3.4h", "2d", "—"), listOf(45.0, 720.0, 12_240.0, 172_800.0, -1.0).map(PerfUx::span))
        assertEquals(listOf("$120", "$0.02", "$0.004"), listOf(120.4, 0.02, 0.004).map(PerfUx::cost))
    }

    @Test
    fun listAndChart() {
        val gone = PerfRowDto(alias = "Old", retired = true)
        val worked = gone.copy(metrics = PerfMetricsDto(tasksVerified = 1))
        assertEquals(listOf(worked), PerfUx.listed(listOf(gone, worked)))
        val b = PerfBucketDto(start = "2026-12-03T00:00:00Z", verified = 2, rework = 1)
        assertEquals("Dec 3", PerfUx.bucketDay(b))
        assertEquals("", PerfUx.bucketDay(PerfBucketDto()))
        assertEquals("Verified and rework per period: 4 verified, 2 rework", PerfUx.chartSummary(listOf(b, b)))
    }

    @Test
    fun budgetMeterLines() {
        val s = BudgetStatusDto(
            limits = BudgetLimitsDto(50.0, 2_000_000),
            usage = BudgetUsageDto(spendUsd = 12.4, tokens = 1_200_000, runs = 5, meteredRuns = 3, unmeteredRuns = 2, unmeteredTokens = 45_000),
            state = "ok", usdRatio = 0.248,
        )
        assertEquals("$12.40 of $50.00 · 25%", ProjectBudgetUx.usdLine(s))
        assertEquals("1.2M of 2M tokens · incl. cache", ProjectBudgetUx.tokenLine(s))
        assertEquals("+ 2 runs not metered (45k tokens incl. cache)", ProjectBudgetUx.notMeteredLine(s))
        assertEquals("Within budget", ProjectBudgetUx.healthLabel(s))
        val unknown = s.copy(usage = s.usage.copy(meteredRuns = 0))
        assertEquals("Not metered · limit $50.00", ProjectBudgetUx.usdLine(unknown))
        assertNull(ProjectBudgetUx.notMeteredLine(unknown))
        assertEquals("No dollar limit", ProjectBudgetUx.usdLine(BudgetStatusDto()))
        assertEquals("Paused", ProjectBudgetUx.healthLabel(s.copy(state = "exceeded", paused = true)))
        assertEquals("Over · override", ProjectBudgetUx.healthLabel(s.copy(state = "exceeded")))
        assertNull(ProjectBudgetUx.healthLabel(BudgetStatusDto()))
        assertEquals("1 agent has no budget.", ProjectBudgetUx.noBudgetLine(ProjectBudgetsResponse(agents = listOf(s, BudgetStatusDto()))))
        assertNull(ProjectBudgetUx.noBudgetLine(ProjectBudgetsResponse(agents = listOf(s))))
    }
}
