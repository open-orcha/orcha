package io.openorcha.mobile.ui

import android.app.Application
import android.appwidget.AppWidgetManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.openorcha.mobile.alerts.AppScreen
import io.openorcha.mobile.data.AgentDto
import io.openorcha.mobile.data.ContainerDto
import io.openorcha.mobile.data.ContainerSnapshot
import io.openorcha.mobile.data.ContainerStore
import io.openorcha.mobile.data.SeenStore
import io.openorcha.mobile.data.StoredContainer
import io.openorcha.mobile.data.TaskDto
import io.openorcha.mobile.widget.GlanceWidget
import io.openorcha.mobile.widget.Widgets
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** When a look counts, when "While you were away" shows, and when the widget gets a new headline. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FollowLooksTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val a = StoredContainer("a", "Alpha", "http://a", humanAgentId = "me")
    private val b = StoredContainer("b", "Beta", "http://b", humanAgentId = "me")
    private val prefs = app.getSharedPreferences(SeenStore.FILE, Context.MODE_PRIVATE)
    private val seen = SeenStore(app)
    private val model = FakePhoneModel()
    private val assist = PhoneAssist(model, CoroutineScope(Dispatchers.Unconfined)).also { runBlocking { it.refresh() } }
    private var vm = newVm()
    private lateinit var answer: ContainerSnapshot
    private lateinit var looks: kotlinx.coroutines.Job
    private val card get() = vm._uiState.value.catchUp

    private fun newVm() = EqualRefreshAlertActions(
        OrchaUiState(route = AppRoute.Workspace, containers = listOf(a, b), selectedContainer = a, selectedTab = WorkspaceTab.Home),
    ) { answer.copy() }

    init { ContainerStore(app).save(listOf(a, b)) }

    @After fun tearDown() {
        AppScreen.left()
        // Compose sends a change of its state through the main looper. Robolectric clears the looper after a test: with a
        // message still in it, no later Compose test in this process hears of a change (AppNotIdleException).
        shadowOf(android.os.Looper.getMainLooper()).idle()
    }

    private fun follow(body: suspend TestScope.() -> Unit) = runTest(UnconfinedTestDispatcher()) {
        vm.testScope = this
        looks = backgroundScope.launch { vm.followLooks(seen, assist, Widgets(app)) }
        AppScreen.shown()
        AppScreen.ready()
        body()
    }

    private fun digest() = prefs.getString("digest_a", null).orEmpty()

    /** The server answers with these finished tasks. The digest is made on another thread: wait for [until]. */
    private suspend fun TestScope.read(vararg done: String, until: () -> Boolean) {
        answer = ContainerSnapshot(
            ContainerDto("a", "Alpha"), agents = listOf(AgentDto("1", "Ada")),
            tasks = listOf("Paint", "Door").map { TaskDto(id = it, title = it, status = if (it in done) "completed" else "in_progress") },
        )
        vm.refreshSelected()
        advanceUntilIdle()
        val end = System.currentTimeMillis() + 5_000
        while (!until() && System.currentTimeMillis() < end) { Thread.sleep(10); yield(); advanceUntilIdle() }
        assertTrue(until(), "the look at ${done.toList()} did not arrive")
    }

    private fun awayFor(hours: Int) = prefs.edit().putLong("at_a", System.currentTimeMillis() - hours * 3_600_000L).commit()
    private fun lookAgeMs() = System.currentTimeMillis() - prefs.getLong("at_a", 0)

    @Test fun twoTimesAwayShowAllChangesInTheOpenCard() = follow {
        read { "IN PROGRESS: Paint" in digest() }
        assertNull(card, "the first look has nothing to compare")
        awayFor(8)
        read("Paint") { card != null }
        assertEquals("8 hours", card?.gap)
        awayFor(4)
        read("Paint", "Door") { "COMPLETED: Door" in card?.now.orEmpty() }
        assertTrue("COMPLETED: Paint" in card!!.now && "IN PROGRESS: Paint" in card!!.before)
        vm.dismissCatchUp()
        assertNull(card)
    }

    @Test fun aReadInTheBackgroundIsNoLook() = follow {
        read { "IN PROGRESS: Paint" in digest() }
        awayFor(8)
        AppScreen.left()
        read("Paint") { true }
        Thread.sleep(200)
        advanceUntilIdle()
        assertFalse("COMPLETED: Paint" in digest())
        assertNull(card)
        AppScreen.shown()
        read("Paint") { card != null }
    }

    /** Back closed the screen and the process stayed: the last answer of the old screen is no look on the new one. */
    @Test fun aNewScreenInTheSameProcessStillShowsTheCard() = follow {
        read { "IN PROGRESS: Paint" in digest() }
        AppScreen.left()
        looks.cancel()
        awayFor(8)
        vm = newVm()
        vm.testScope = this
        AppScreen.shown()
        backgroundScope.launch { vm.followLooks(seen, assist, Widgets(app)) }
        AppScreen.ready()
        Thread.sleep(200)
        advanceUntilIdle()
        read("Paint") { card != null }
        assertEquals("8 hours", card?.gap)
    }

    /** The person watches a project where nothing happens, and then something does: they were not away. */
    @Test fun aQuietProjectOnTheScreenIsNotTimeAway() = follow {
        read { "IN PROGRESS: Paint" in digest() }
        awayFor(8)
        read { lookAgeMs() < 60_000 }
        assertNull(card)
        read("Paint") { "COMPLETED: Paint" in digest() }
        assertNull(card)
    }

    @Test fun anotherProjectDoesNotGetTheCard() = follow {
        read { "IN PROGRESS: Paint" in digest() }
        awayFor(8)
        read("Paint") { card != null }
        runCatching { vm.openContainer("b") }
        assertEquals("b", vm._uiState.value.selectedContainer?.id)
        assertNull(card)
    }

    @Test fun theHeadlineOfAWidgetIsAskedOneTimeInThirtyMinutes() = follow {
        read { "IN PROGRESS: Paint" in digest() }
        assertEquals(0, model.prompts.size, "no widget, no question")
        shadowOf(AppWidgetManager.getInstance(app)).createWidget(GlanceWidget::class.java, io.openorcha.mobile.R.layout.widget_glance)
        read("Paint") { model.prompts.size == 1 }
        read("Paint", "Door") { "COMPLETED: Door" in digest() }
        Thread.sleep(200)
        assertEquals(1, model.prompts.size)
    }

    @Test fun theNoticeStaysReadWhenAProjectLeaves() {
        seen.hideOffer()
        seen.look("a", "A")
        seen.look("b", "B")
        seen.forgetAllExcept(setOf("b"))
        assertTrue(seen.offerHidden())
        assertEquals(setOf("offer_hidden", "digest_b", "at_b"), prefs.all.keys)
    }
}
