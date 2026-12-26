package io.openorcha.mobile.ui.components

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.openorcha.mobile.data.AgentDto
import io.openorcha.mobile.data.ContainerDto
import io.openorcha.mobile.data.ContainerSnapshot
import io.openorcha.mobile.data.PhoneModel
import io.openorcha.mobile.data.PhoneModelException
import io.openorcha.mobile.data.RunDto
import io.openorcha.mobile.domain.CatchUpSeen
import io.openorcha.mobile.domain.RunFeedRow
import io.openorcha.mobile.ui.FakePhoneModel
import io.openorcha.mobile.ui.LocalPhoneAssist
import io.openorcha.mobile.ui.OrchaUiState
import io.openorcha.mobile.ui.PhoneAssist
import io.openorcha.mobile.ui.screens.RunDetailScreen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BriefCardsTest {
    @get:Rule val rule = createComposeRule()

    private val plan = "Ada proposes a price list. ".repeat(12)
    private val shop = ContainerSnapshot(ContainerDto("p", "Shop"), agents = listOf(AgentDto("1", "Ada", role = "Dev", status = "working")))
    private val feed = List(5) { RunFeedRow(type = "narrate", label = "", text = "Ada painted wall $it.") }

    private fun show(model: FakePhoneModel, content: @androidx.compose.runtime.Composable () -> Unit): PhoneAssist {
        val assist = PhoneAssist(model, CoroutineScope(Dispatchers.Unconfined))
        runBlocking { assist.refresh() }
        rule.setContent { CompositionLocalProvider(LocalPhoneAssist provides assist) { androidx.compose.foundation.layout.Column { content() } } }
        rule.waitForIdle()
        return assist
    }

    private fun gone(vararg texts: String) = texts.forEach { assertEquals(it, 0, rule.onAllNodesWithText(it, substring = true).fetchSemanticsNodes().size) }

    @Test fun theProjectIsReadOnlyAfterATap() {
        val model = FakePhoneModel(reply = { "HEADLINE: Ada paints the wall.\nAGENT: Ada | works on the first coat today\nNEEDS YOU: One plan waits for you." })
        show(model) { WorkspaceBriefCard(shop) }
        assertEquals(0, model.prompts.size)
        rule.onNodeWithText("Workspace brief · on this phone").performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithText("Ada paints the wall.").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("Ada works on the first coat today").assertExists()
        rule.onNodeWithText("One plan waits for you.").assertExists()
        rule.onNodeWithText("Made on this phone", substring = true).assertExists()
        rule.onNodeWithText("Workspace brief · on this phone").performClick()
        gone("Ada paints the wall.")
        assertEquals(1, model.prompts.size)
    }

    @Test fun aPlanGetsItsBriefAndAShortPlanGetsNone() {
        val model = FakePhoneModel(reply = { "SUMMARY: Ada proposes a price list.\nSTEP: Ada | reads all of the old prices\nRISK: The export is deleted" })
        show(model) { PlanBriefCard(plan); PlanBriefCard("Paint the wall blue.") }
        rule.onNodeWithText("Ada — reads all of the old prices").assertExists()
        rule.onNodeWithText("The export is deleted").assertExists()
        assertEquals(1, model.prompts.size)
    }

    @Test fun aFinishedRunGetsItsPoints() {
        val model = FakePhoneModel(reply = { "DID: painted five walls\nDID: cleaned the brushes\nOUTCOME: The run finished." })
        show(model) { RunBriefCard(feed) }
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitUntil(5_000) { rule.onAllNodesWithText("The run finished.").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("painted five walls").assertExists()
    }

    /** The log of a run that still works changes all the time: the model gets it only after the end. */
    @Test fun aRunGetsItsSummaryOnlyAfterTheEnd() {
        val model = FakePhoneModel(reply = { "DID: painted five walls\nOUTCOME: The run finished." })
        var run by androidx.compose.runtime.mutableStateOf(RunDto("r1", agentAlias = "Ada", status = "running"))
        show(model) { RunDetailScreen(OrchaUiState(selectedRun = run, runFeed = feed), onBack = {}, onRefresh = {}, onStop = {}) }
        // The log is made ready on another thread, so a question can come a little later.
        repeat(10) { rule.mainClock.advanceTimeBy(200); Thread.sleep(50); rule.waitForIdle() }
        assertEquals(0, model.prompts.size)
        run = run.copy(status = "exited")
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitUntil(5_000) { rule.onAllNodesWithText("painted five walls").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(1, model.prompts.size)
    }

    /** Row 502: a log with nothing but "exited" gives no card, no error and no question to the model. */
    @Test fun aRunThatOnlyExitedGetsNoSummary() {
        val model = FakePhoneModel()
        show(model) { RunBriefCard(List(5) { RunFeedRow(type = "done", label = "", text = "exited") }) }
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
        gone("on this phone", "Reading")
        assertEquals(0, model.prompts.size)
    }

    @Test fun dismissCallsBack() {
        var dismissed = 0
        val model = FakePhoneModel(reply = { "HEADLINE: Ada finished the wall.\nCHANGE: Milo posted a plan for the door" })
        show(model) { CatchUpCard(CatchUpSeen("A", "B", "3 hours"), { dismissed++ }) }
        rule.onNodeWithText("While you were away · 3 hours").assertExists()
        rule.onNodeWithText("Milo posted a plan for the door").assertExists()
        rule.onNodeWithContentDescription("Dismiss").performClick()
        assertEquals(1, dismissed)
    }

    /** No model, or no answer: nothing at all is on the screen. */
    @Test fun aPhoneWithoutTheModelShowsNothing() = nothing(FakePhoneModel(PhoneModel.Status.Unavailable))
    @Test fun aFailureShowsNothing() = nothing(FakePhoneModel(reply = { throw PhoneModelException(PhoneModelException.Why.Busy) }))

    private fun nothing(model: FakePhoneModel) {
        show(model) { PlanBriefCard(plan); CatchUpCard(CatchUpSeen("A", "B", "3 hours"), {}); RunBriefCard(feed); if (model.status == PhoneModel.Status.Unavailable) PhoneModelOffer() }
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
        gone("on this phone", "away", "Reading")
    }

    /** Another question used up the phone's limit: what the person reads now does not go away. */
    @Test fun aMadeSummaryStaysInAPause() {
        val model = FakePhoneModel(reply = { "SUMMARY: Ada proposes a price list." })
        val assist = show(model) { PlanBriefCard(plan) }
        model.reply = { throw PhoneModelException(PhoneModelException.Why.Quota) }
        runBlocking { assist.run("a log") }
        rule.waitForIdle()
        assertEquals(false, assist.ready)
        rule.onNodeWithText("Ada proposes a price list.").assertExists()
    }

    /** The phone says "background" while the app is in front: the card does not wait without an end. */
    @Test fun aBackgroundErrorInFrontEndsTheWait() {
        val model = FakePhoneModel(reply = { throw PhoneModelException(PhoneModelException.Why.Background) })
        show(model) { CatchUpCard(CatchUpSeen("A", "B", "3 hours"), {}) }
        rule.mainClock.advanceTimeBy(3_000)
        rule.waitForIdle()
        gone("away", "Reading")
        assertEquals(1, model.prompts.size)
    }

    /** Without a model a finished run has the same space above its log as a run that goes on. */
    @Test fun noGapOnTheRunPageWithoutTheModel() {
        var status by androidx.compose.runtime.mutableStateOf("exited")
        show(FakePhoneModel(PhoneModel.Status.Unavailable)) {
            io.openorcha.mobile.ui.screens.RunDetailScreen(
                io.openorcha.mobile.ui.OrchaUiState(selectedRun = io.openorcha.mobile.data.RunDto("run123", status = status), runStreamNote = "Note above", loading = true),
                onBack = {}, onRefresh = {}, onStop = {},
            )
        }
        fun space() = rule.onNodeWithText("Loading stream…").getBoundsInRoot().top - rule.onNodeWithText("Note above").getBoundsInRoot().bottom
        val finished = space()
        status = "running"
        rule.waitForIdle()
        assertEquals(space(), finished)
    }

    /** The model came with another app: the person still reads one time what Google gets. */
    @Test fun aPhoneThatHasTheModelShowsTheNoticeOneTime() {
        val model = FakePhoneModel()
        val assist = show(model) { PhoneModelOffer() }
        rule.onNodeWithText("Google gets usage data", substring = true).assertExists()
        gone("Download the model", "large download")
        rule.onNodeWithText("OK").performClick()
        gone("Google gets usage data")
        assertEquals(true, assist.offerHidden)
        assertEquals(0, model.downloads)
    }

    @Test fun theOfferStartsTheDownloadOnATapAndCanGoAway() {
        val model = FakePhoneModel(PhoneModel.Status.Downloadable)
        val assist = show(model) { PhoneModelOffer(); WorkspaceBriefCard(shop) }
        rule.onNodeWithText("Google gets usage data", substring = true).assertExists()
        gone("Workspace brief")
        assertEquals(0, model.downloads)
        rule.onNodeWithText("Download the model").performClick()
        assertEquals(1, model.downloads)
        rule.runOnIdle { assist.hideOffer() }
        rule.waitForIdle()
        gone("Download the model")
    }
}
