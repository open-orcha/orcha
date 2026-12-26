package io.openorcha.mobile.ui.screens

import io.openorcha.mobile.data.AgentBudgetDto
import io.openorcha.mobile.data.AgentDto
import io.openorcha.mobile.data.BudgetLimits
import io.openorcha.mobile.data.BudgetUsage
import io.openorcha.mobile.data.RunChangesDto
import io.openorcha.mobile.domain.AgentBudgetRoster
import io.openorcha.mobile.domain.AgentInsights
import io.openorcha.mobile.domain.AgentOrgUx
import io.openorcha.mobile.domain.GitHubAvatarUrl
import io.openorcha.mobile.domain.GitHubHubFilter
import io.openorcha.mobile.domain.GitHubHubUx
import io.openorcha.mobile.domain.githubStartFailedText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Android parity, all remaining work: GitHub hub and Agents rows (iPhone words and rules). */
class AgentsParityTest {

    @Test
    fun mineAsksServerForPullsByMe() { // row 243
        assertEquals("octo", GitHubHubUx.pullsAuthor(GitHubHubFilter.Mine, "", " Octo "))
        assertEquals("ann", GitHubHubUx.pullsAuthor(GitHubHubFilter.Open, " ann ", "octo"))
        assertNull(GitHubHubUx.pullsAuthor(GitHubHubFilter.Open, "  ", "octo"))
        // Mine with no linked login falls back to the typed author.
        assertEquals("ann", GitHubHubUx.pullsAuthor(GitHubHubFilter.Mine, "ann", null))
    }

    @Test
    fun startFailureText() { // row 251
        assertEquals("Couldn't start the task — Agent is busy.", githubStartFailedText(" Agent is busy. "))
    }

    @Test
    fun rosterSpendLine() { // row 262
        val usd = AgentBudgetDto(limits = BudgetLimits(usd = 10.0), usage = BudgetUsage(spendUsd = 4.2, meteredRuns = 3))
        assertEquals("$4.20 of $10.00", AgentBudgetRoster.rosterLine(usd))
        val tok = AgentBudgetDto(limits = BudgetLimits(tokens = 2_000_000), usage = BudgetUsage(tokens = 1_200_000))
        assertEquals("1.2M of 2M tokens", AgentBudgetRoster.rosterLine(tok))
        assertNull(AgentBudgetRoster.rosterLine(AgentBudgetDto()))
        // Spend unknown (only unmetered runs): no dollar line.
        val unknown = AgentBudgetDto(limits = BudgetLimits(usd = 10.0), usage = BudgetUsage(unmeteredRuns = 2))
        assertNull(AgentBudgetRoster.rosterLine(unknown))
        assertEquals(AgentBudgetRoster.Tone.Warn, AgentBudgetRoster.tone(0.85))
        assertEquals(AgentBudgetRoster.Tone.Over, AgentBudgetRoster.tone(1.0))
    }

    @Test
    fun anAgentWithoutALimitUnderAProjectBudget() { // row 493
        assertEquals("Ada has no separate limit. The project budget applies.", AgentInsights.noLimitLine(AgentBudgetDto(blockedBy = "project"), "Ada"))
        assertEquals("Ada can start runs without a spending limit.", AgentInsights.noLimitLine(AgentBudgetDto(), "Ada"))
    }

    @Test
    fun githubPictureUrl() { // row 264
        assertEquals("https://github.com/octo-cat.png?size=96", GitHubAvatarUrl.of(" octo-cat "))
        assertNull(GitHubAvatarUrl.of(""))
        assertNull(GitHubAvatarUrl.of("../evil"))
    }

    @Test
    fun managerRetiredWarning() { // row 266
        val gone = AgentOrgUx.managerGone(setOf("a", "b"), mapOf("a" to "old", "b" to "a", "old" to "h"))
        assertEquals(setOf("a"), gone)
    }

    @Test
    fun reportsToConfirmButton() { // row 282
        val opts = listOf(AgentDto(id = "m", alias = "Atlas"), AgentDto(id = "h", alias = "kedar-h", kind = "human", githubLogin = "kedar"))
        assertEquals("Pick a manager", reportsToConfirmTitle("m", "m", opts))
        assertEquals("Clear — top of the org", reportsToConfirmTitle(null, "m", opts))
        assertEquals("Report to Atlas", reportsToConfirmTitle("m", null, opts))
        assertEquals("Report to kedar", reportsToConfirmTitle("h", "m", opts))
    }

    @Test
    fun whyNoChanges() { // row 307
        assertEquals("Couldn't read this run's changes.", runChangesEmptyText(null, failed = true, running = false))
        assertNull(runChangesEmptyText(null, failed = false, running = true))
        assertEquals("This run has no checkout to read changes from.", runChangesEmptyText(RunChangesDto(available = false, reason = "no_checkout"), false, false))
        assertEquals("The run's checkout is no longer on disk.", runChangesEmptyText(RunChangesDto(available = false, reason = "missing"), false, false))
        assertEquals("No file changes yet — they appear here as the agent edits.", runChangesEmptyText(RunChangesDto(running = true), false, running = true))
        assertEquals("This run changed no files.", runChangesEmptyText(RunChangesDto(), false, running = false))
    }

    @Test
    fun projectBudgetHint() { // row 288
        assertEquals("The project budget is managed in Settings › Budgets & limits.", io.openorcha.mobile.domain.AgentInsights.PROJECT_BUDGET_HINT)
        assertEquals(false, io.openorcha.mobile.domain.AgentInsights.budgetUnsupported(RuntimeException("offline")))
    }

    @Test
    fun runBackGoesToOpener() { // row 304
        val r = io.openorcha.mobile.ui.AppRoute.TaskDetail
        assertEquals(r, io.openorcha.mobile.ui.runReturnFrom(r, null))
        assertEquals(io.openorcha.mobile.ui.AppRoute.Conversation, io.openorcha.mobile.ui.runReturnFrom(io.openorcha.mobile.ui.AppRoute.Conversation, r))
        // A run opened from a run page keeps the first opener.
        assertEquals(r, io.openorcha.mobile.ui.runReturnFrom(io.openorcha.mobile.ui.AppRoute.RunDetail, r))
    }
}
