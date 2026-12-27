package io.openorcha.mobile.ui.screens

import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.openorcha.mobile.data.ContainerDto
import io.openorcha.mobile.data.ContainerSnapshot
import io.openorcha.mobile.data.QaOverviewDto
import io.openorcha.mobile.data.QaOverviewPlatformDto
import io.openorcha.mobile.data.QaScenarioCountsDto
import io.openorcha.mobile.data.StoredContainer
import io.openorcha.mobile.data.QaReadinessDto
import io.openorcha.mobile.data.QaReads
import io.openorcha.mobile.data.QaRequestDto
import io.openorcha.mobile.data.QaRunDto
import io.openorcha.mobile.data.QaScenarioDto
import io.openorcha.mobile.data.QaSessionDto
import io.openorcha.mobile.data.QaTargetDto
import io.openorcha.mobile.data.QaTaskDto
import io.openorcha.mobile.data.QaTriageDto
import io.openorcha.mobile.domain.QaFreshness
import io.openorcha.mobile.domain.QaSection
import io.openorcha.mobile.ui.OrchaUiState
import io.openorcha.mobile.ui.QualityController
import io.openorcha.mobile.ui.WorkspaceTab
import io.openorcha.mobile.ui.theme.OrchaTheme
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The Quality screens on a drawn screen (code review of the read part): the list is at the
 * same rows after a detail screen and Back, and a picture download stops when the app leaves
 * the front.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class QualityScreenBehaviourTest {
    @get:Rule val rule = createComposeRule()

    private open class Reads : QaReads {
        var rows = List(40) { QaSessionDto(id = "sample-run-$it", name = "Sample run $it", status = "done", platform = "android", kind = "explore") }
        override suspend fun readiness(cid: String) = QaReadinessDto(available = true)
        override suspend fun overview(cid: String) = QaOverviewDto()
        override suspend fun targets(cid: String) = emptyList<QaTargetDto>()
        override suspend fun triage(cid: String) = QaTriageDto()
        override suspend fun sessions(cid: String, kind: String?, status: String?, platform: String?, limit: Int?) = rows
        override suspend fun scenarios(cid: String, status: String?, platform: String?) = emptyList<QaScenarioDto>()
        override suspend fun requests(cid: String, status: String?, limit: Int?) = emptyList<QaRequestDto>()
        override suspend fun session(sid: String) = QaSessionDto(id = sid)
        override suspend fun run(sid: String) = QaRunDto()
        override suspend fun scenario(scid: String) = QaScenarioDto(id = scid)
        override suspend fun request(rid: String) = QaRequestDto(id = rid)
        override suspend fun taskQa(tid: String) = QaTaskDto()
        override suspend fun frame(fid: String) = byteArrayOf()
    }

    private class Owner : LifecycleOwner {
        val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
    }

    @Test fun backFromADetailScreenShowsTheListAtTheSameRows() {
        val c = QualityController(Reads())
        var showsList by mutableStateOf(true)
        rule.setContent {
            OrchaTheme { if (showsList) QualityScreen(c, "sample-project", { showsList = false }, {}) else Text("Run details") }
        }
        rule.waitForIdle()
        rule.onNode(hasScrollToIndexAction()).performScrollToIndex(30)
        rule.onNode(hasContentDescription("Sample run 30", substring = true)).assertIsDisplayed().performClick()
        rule.onNodeWithText("Run details").assertExists()
        // The place was saved for this list when the screen left.
        val saved = c.scroll("sample-project", c.state("sample-project").filters.listKey(QaSection.Runs))
        assertTrue("the saved place is down the list, got $saved", saved.index >= 20)

        rule.runOnIdle { showsList = true }
        rule.waitForIdle()
        rule.onNode(hasContentDescription("Sample run 30", substring = true)).assertIsDisplayed()
        rule.onNode(hasContentDescription("Sample run 0,", substring = true)).assertDoesNotExist()
    }

    @Test fun theHomeCardLoadsAgainWhenTheProjectAnswersAgain() {
        var loads = 0
        var away = false
        val reads = object : Reads() {
            override suspend fun readiness(cid: String): QaReadinessDto {
                loads++
                if (away) throw java.io.IOException("the computer is away")
                return super.readiness(cid)
            }
            override suspend fun overview(cid: String) =
                QaOverviewDto(platforms = mapOf("android" to QaOverviewPlatformDto(scenarios = QaScenarioCountsDto(draft = 1), openFindings = 0)))
        }
        val c = QualityController(reads)
        var state by mutableStateOf(
            OrchaUiState(
                selectedContainer = StoredContainer(id = "sample-project", displayName = "Sample", baseUrl = "http://10.0.0.2:8004", humanAgentId = "h1"),
                snapshot = ContainerSnapshot(container = ContainerDto(id = "sample-project", name = "Sample")),
            ),
        )
        rule.setContent {
            OrchaTheme { HomeTab(state, emptyList(), emptyList(), emptyList(), {}, {}, {}, {}, {}, {}, quality = c) }
        }
        fun refresh(error: String?) {
            rule.runOnIdle { state = state.copy(loading = true, error = null) }
            rule.waitForIdle()
            rule.runOnIdle { state = state.copy(loading = false, error = error) }
            rule.waitForIdle()
        }
        rule.waitForIdle()
        assertEquals("the first draw loads the card one time", 1, loads)
        refresh(null)
        assertEquals("a good card stays out of the refresh", 1, loads)

        away = true
        runBlocking { c.loadHome("sample-project") }
        refresh("Can't reach the computer")
        assertEquals("the computer is still away", 2, loads)
        rule.onNodeWithText(QaFreshness.HOME_OFFLINE_BANNER).assertExists()

        away = false
        refresh(null)
        assertEquals("the project answers, so the card loads again", 3, loads)
        rule.onNodeWithText(QaFreshness.HOME_OFFLINE_BANNER).assertDoesNotExist()
        refresh(null)
        assertEquals("and then it is out of the refresh again", 3, loads)
    }

    @Test fun aListUnderOtherChipsStartsAtTheTop() {
        val c = QualityController(Reads())
        rule.setContent { OrchaTheme { QualityScreen(c, "sample-project", {}, {}) } }
        rule.waitForIdle()
        rule.onNode(hasScrollToIndexAction()).performScrollToIndex(30)
        rule.runOnIdle { c.setFilters("sample-project") { it.copy(runsKind = "explore") } }
        rule.waitForIdle()
        rule.onNode(hasContentDescription("Sample run 0,", substring = true)).assertIsDisplayed()
    }

    @Test fun aThumbnailDownloadStopsWhenTheAppLeavesTheFrontAndStartsAgainOnReturn() {
        val owner = Owner()
        var started = 0
        var cancelled = 0
        val reads = object : Reads() {
            override suspend fun frame(fid: String): ByteArray {
                started++
                try { awaitCancellation() } finally { cancelled++ }
            }
        }
        rule.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
        rule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                OrchaTheme { QaThumbnailStrip(QualityController(reads).frames, listOf("background-picture"), "No picture") {} }
            }
        }
        rule.waitForIdle()
        assertEquals("the download starts while the app is in front", 1, started)
        rule.runOnIdle { owner.registry.currentState = Lifecycle.State.STARTED }
        rule.waitForIdle()
        assertEquals("the download stops when the app leaves the front", 1, cancelled)
        // Not a failure: the tile still loads, and the download starts again on return.
        rule.onNodeWithContentDescription("Screenshot 1 of 1, loading").assertExists()
        rule.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
        rule.waitForIdle()
        assertEquals(2, started)
    }

    @Test fun aThumbnailThatRanOutOfTimeOffersTryAgainAndDoesNotRetryByItself() {
        val owner = Owner()
        val timeout = runBlocking { runCatching { withTimeout(1) { delay(1000) } }.exceptionOrNull()!! }
        var asked = 0
        val reads = object : Reads() {
            override suspend fun frame(fid: String): ByteArray {
                asked++
                throw timeout
            }
        }
        rule.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
        rule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                OrchaTheme { QaThumbnailStrip(QualityController(reads).frames, listOf("timeout-picture"), "No picture") {} }
            }
        }
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Screenshot 1 of 1, couldn't load picture").assertExists()
        assertEquals(1, asked)
        // Leaving and returning to the front does not ask again: the shown failure waits for the tap.
        rule.runOnIdle { owner.registry.currentState = Lifecycle.State.STARTED }
        rule.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
        rule.waitForIdle()
        assertEquals(1, asked)
        rule.onNodeWithContentDescription("Screenshot 1 of 1, couldn't load picture").performClick()
        rule.waitForIdle()
        assertEquals(2, asked)
    }

    /** A Home screen whose Quality readiness answer never comes once [hold] is set. */
    private class HeldHome {
        var hold = false
        var started = 0
        var cancelled = 0
        var refreshed = 0
        val reads = object : Reads() {
            override suspend fun readiness(cid: String): QaReadinessDto {
                if (hold) {
                    started++
                    try { awaitCancellation() } finally { cancelled++ }
                }
                return QaReadinessDto(available = true)
            }
            override suspend fun overview(cid: String) = QaOverviewDto(platforms = mapOf(
                "android" to QaOverviewPlatformDto(scenarios = QaScenarioCountsDto(draft = 0), openFindings = 0),
            ))
        }
        val controller = QualityController(reads)
        fun project(id: String) = OrchaUiState(
            selectedContainer = StoredContainer(id, "Sample project", "https://example.invalid"),
            snapshot = ContainerSnapshot(ContainerDto(id, "Sample project", status = "active")),
            selectedTab = WorkspaceTab.Home,
        )
    }

    private fun pullHomeToRefresh(home: HeldHome, state: () -> OrchaUiState, change: (OrchaUiState) -> Unit) {
        rule.setContent {
            OrchaTheme {
                WorkspaceScreen(state(), {}, { home.refreshed++ }, {}, {}, { change(state().copy(selectedTab = it)) },
                    {}, {}, {}, {}, { _, _, _, _ -> }, { _, _, _, _ -> }, {}, quality = home.controller)
            }
        }
        rule.waitForIdle()
        rule.runOnIdle { home.hold = true }
        rule.onRoot().performTouchInput { swipeDown(startY = height * 0.15f, endY = height * 0.8f, durationMillis = 600) }
        rule.waitForIdle()
        assertEquals("the pull refreshes the project as before", 1, home.refreshed)
        assertEquals("the pull starts one Quality load", 1, home.started)
        assertEquals(0, home.cancelled)
    }

    @Test fun theQualityLoadOfAHomePullToRefreshStopsWhenAnotherTabShows() {
        val home = HeldHome()
        var state by mutableStateOf(home.project("sample-project"))
        pullHomeToRefresh(home, { state }) { state = it }
        rule.runOnIdle { state = state.copy(selectedTab = WorkspaceTab.Search) }
        rule.waitForIdle()
        assertEquals("no Quality part shows: the pending Home load stops", 1, home.cancelled)
        assertEquals(1, home.started)
    }

    @Test fun theQualityLoadOfAHomePullToRefreshStopsWhenAnotherProjectShows() {
        val home = HeldHome()
        var state by mutableStateOf(home.project("sample-project"))
        pullHomeToRefresh(home, { state }) { state = it }
        rule.runOnIdle { state = home.project("other-project") }
        rule.waitForIdle()
        assertTrue("the load for the project that left stops", home.cancelled >= 1)
    }
}
