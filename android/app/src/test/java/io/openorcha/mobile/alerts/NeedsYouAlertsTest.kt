package io.openorcha.mobile.alerts

import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkManager
import io.openorcha.mobile.data.AgentDto
import io.openorcha.mobile.data.ContainerDto
import io.openorcha.mobile.data.ContainerSnapshot
import io.openorcha.mobile.data.ContainerStore
import io.openorcha.mobile.data.OrchaAuthRequiredException
import io.openorcha.mobile.data.PersonSource
import io.openorcha.mobile.data.RequestDto
import io.openorcha.mobile.data.StoredContainer
import io.openorcha.mobile.widget.WidgetStore
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The background check end to end on the phone's side: what is posted, kept and taken away. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NeedsYouAlertsTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val manager = app.getSystemService(NotificationManager::class.java)
    private val store = ContainerStore(app)

    /** The open requests of each address; no entry = the address does not answer. */
    private val servers = mutableMapOf<String, List<String>>()
    private val asked = mutableListOf<String>()
    private var whileAsking: () -> Unit = {}
    private val alerts = NeedsYouAlerts(app, store) { url, box ->
        asked += url
        whileAsking()
        snap(box.id, servers[url] ?: throw IOException("asleep"))
    }

    private val a = StoredContainer("a", "Alpha", "http://a", humanAgentId = "me", remoteBaseUrl = "http://a-remote")
    private val b = StoredContainer("b", "Beta", "http://b", humanAgentId = "me")

    private fun snap(cid: String, ids: List<String>) =
        ContainerSnapshot(ContainerDto(cid, cid), requests = ids.map { RequestDto(id = it, targetId = "me", payload = "Question $it") })

    private fun check() = runBlocking { alerts.check() }
    private fun posted() = manager.activeNotifications.filter { it.tag != null }
    private fun shown() = posted().map { it.tag }.toSet()
    private fun group() = manager.activeNotifications.firstOrNull { it.tag == null }?.notification

    @Before fun setUp() {
        store.save(listOf(a, b))
        store.saveAlertsEnabled(true)
        servers += mapOf("http://a" to listOf("1"), "http://b" to listOf("2"))
    }

    @After fun tearDown() { AppScreen.left() }

    @Test fun oneAlertForEachItemAndNoRepeat() {
        check()
        assertEquals(setOf("a|request|1", "b|request|2"), shown())
        val n = manager.activeNotifications.first { it.tag == "a|request|1" }.notification
        assertEquals("Request for you — Alpha", n.extras.getString(Notification.EXTRA_TITLE))
        assertEquals("Question 1", n.extras.getCharSequence(Notification.EXTRA_TEXT).toString())

        manager.cancelAll() // the person swiped them away
        check()
        assertEquals(emptySet(), shown())
    }

    @Test fun eachAlertOpensItsOwnItem() {
        check()
        val targets = posted()
            .map { NeedsYouAlerts.targetOf(shadowOf(it.notification.contentIntent).savedIntent) }.toSet()
        assertEquals(
            setOf(AlertTarget("a", AlertTarget.Kind.Request, "1"), AlertTarget("b", AlertTarget.Kind.Request, "2")),
            targets.toSet<AlertTarget?>(),
        )
        assertNull(NeedsYouAlerts.targetOf(Intent(Intent.ACTION_MAIN)))
    }

    /** A tap on the closed group opens the app; only the app itself takes alerts away. */
    @Test fun theGroupKeepsItsAlertsOnATapAndGoesWithTheLastOne() {
        check()
        val group = group()!!
        assertEquals(setOf(group.group), posted().map { it.notification.group }.toSet())
        assertEquals(0, group.flags and Notification.FLAG_AUTO_CANCEL)
        assertNull(NeedsYouAlerts.targetOf(shadowOf(group.contentIntent).savedIntent))

        alerts.markSeen(snap("a", listOf("1")), a, current = true)
        assertTrue(group() != null)
        alerts.markSeen(snap("b", listOf("2")), b, current = true)
        assertNull(group())
    }

    @Test fun aHandledItemLosesItsAlertButASleepingProjectKeepsIts() {
        check()
        servers["http://a"] = emptyList()
        servers -= "http://b"
        check()
        assertEquals(setOf("b|request|2"), shown())
        servers["http://b"] = listOf("2")
        manager.cancelAll()
        check()
        assertEquals(emptySet(), shown())
    }

    @Test fun aProjectThatWasNeverOpenedUsesThePersonOfItsServer() {
        val people = listOf(AgentDto(id = "x", alias = "Alex", kind = "human"), AgentDto(id = "k", alias = "Kedar", kind = "human"))
        store.save(listOf(a.copy(humanAlias = "Kedar"), StoredContainer("c", "Gamma", a.baseUrl)))
        val both = NeedsYouAlerts(app, store) { _, box ->
            snap(box.id, emptyList()).copy(agents = people, requests = listOf(RequestDto(id = "k1", targetId = "k"), RequestDto(id = "x1", targetId = "x")))
        }
        runBlocking { both.check() }
        assertEquals(setOf("c|request|k1"), shown())
    }

    /** The alerts and the projects list find the same person: the only human of a project is not a name. */
    @Test fun theOnlyHumanOfAnotherProjectIsNotThePersonToAlert() {
        val operator = AgentDto(id = "op", alias = "operator", kind = "human")
        store.save(
            listOf(
                StoredContainer("d", "Delta", a.baseUrl, humanAgentId = "op", humanAlias = "operator", personSource = PersonSource.OnlyHuman),
                a.copy(humanAlias = "Kedar", personSource = PersonSource.Confirmed),
                StoredContainer("c", "Gamma", a.baseUrl),
            ),
        )
        val all = NeedsYouAlerts(app, store) { _, box ->
            if (box.id != "c") snap(box.id, emptyList())
            else snap("c", emptyList()).copy(
                agents = listOf(operator, AgentDto(id = "k", alias = "Kedar", kind = "human")),
                requests = listOf(RequestDto(id = "k1", targetId = "k"), RequestDto(id = "op1", targetId = "op")),
            )
        }
        runBlocking { all.check() }
        assertEquals(setOf("c|request|k1"), shown())
    }

    @Test fun theRemoteAddressAnswersWhenTheFirstDoesNot() {
        servers["http://a-remote"] = servers.remove("http://a")!!
        check()
        assertEquals(listOf("http://a", "http://a-remote", "http://b"), asked)
        assertTrue("a|request|1" in shown())
        assertEquals("http://a", store.load().first { it.id == "a" }.baseUrl)
    }

    @Test fun nothingAlertsWhileTheAppIsOpenAndTheItemStaysNew() {
        AppScreen.shown()
        check()
        assertEquals(emptyList(), asked)
        AppScreen.left()
        whileAsking = { AppScreen.shown() }
        check()
        assertEquals(emptySet(), shown())
        AppScreen.left()
        whileAsking = {}
        check()
        assertEquals(2, shown().size)
    }

    /** Blocked: no alert and nothing counts as seen, but the Home Screen widgets still get the numbers. */
    @Test fun blockedReadsForTheWidgetsAndOffReadsNothing() {
        shadowOf(manager).setNotificationsEnabled(false)
        check()
        assertEquals(listOf("http://a", "http://b"), asked)
        assertEquals(emptySet(), shown())
        assertEquals(mapOf("a" to 1, "b" to 1), WidgetStore(app).load().mapValues { it.value.requests })
        assertEquals(emptySet(), store.loadSeenAlerts())
        shadowOf(manager).setNotificationsEnabled(true)
        asked.clear()
        store.saveAlertsEnabled(false)
        check()
        assertEquals(emptyList(), asked)
    }

    /** A project that asks for a new sign-in keeps its numbers, and its widget says so. A project that sleeps does not. */
    @Test fun aSignInAnswerMarksTheWidgetSignedOut() {
        check()
        val out = NeedsYouAlerts(app, store) { _, box ->
            throw if (box.id == "a") OrchaAuthRequiredException("http://a") else IOException("asleep")
        }
        runBlocking { out.check() }
        val saved = WidgetStore(app).load()
        assertEquals(mapOf("a" to true, "b" to false), saved.mapValues { it.value.signedOut })
        assertEquals(1, saved.getValue("a").requests)
    }

    @Test fun whatTheOpenAppShowsIsClearedAndDoesNotAlert() {
        check()
        alerts.markSeen(snap("a", listOf("1", "3")), a, current = true)
        assertEquals(setOf("b|request|2"), shown())
        servers["http://a"] = listOf("1", "3")
        check()
        assertEquals(setOf("b|request|2"), shown())
    }

    @Test fun oldDataKeepsTheAlertOfAnItemItDoesNotHave() {
        servers["http://a"] = listOf("1", "9")
        check()
        alerts.markSeen(snap("a", listOf("1")), a, current = false)
        assertEquals(setOf("a|request|9", "b|request|2"), shown())
        manager.cancelAll()
        check()
        assertEquals(emptySet(), shown())
    }

    @Test fun anAnswerOlderThanTheOpenAppsDataIsNotUsed() {
        // The check asks, the person opens the app, handles item 1 and leaves, then the answer comes.
        store.saveSeenAlerts(setOf("a|request|1"))
        whileAsking = { alerts.markSeen(snap("a", emptyList()), a, current = true) }
        check()
        assertEquals(emptySet(), shown())
    }

    private fun testAlert() = manager.activeNotifications.single { it.tag == "test" }.notification
    private fun wait3s() = shadowOf(Looper.getMainLooper()).idleFor(3, TimeUnit.SECONDS)

    @Test fun theTestAlertComesAfter3SecondsWhileTheAppIsOpenAndOpensTheFirstItem() {
        AppScreen.shown()
        assertEquals(TestAlertResult.SentItem, alerts.sendTest(snap("a", listOf("1", "2")), a))
        shadowOf(Looper.getMainLooper()).idleFor(2_900, TimeUnit.MILLISECONDS)
        assertEquals(emptySet(), shown())
        wait3s()
        assertEquals("Request for you — Alpha", testAlert().extras.getString(Notification.EXTRA_TITLE))
        val target = NeedsYouAlerts.targetOf(shadowOf(testAlert().contentIntent).savedIntent)
        assertEquals(AlertTarget("a", AlertTarget.Kind.Request, "1"), target)
        assertEquals(emptySet(), store.loadSeenAlerts())
    }

    @Test fun theTestAlertWithNothingWaitingOnlyOpensTheApp() {
        assertEquals(TestAlertResult.Sent, alerts.sendTest(snap("a", emptyList()), a))
        wait3s()
        assertEquals("Embodent — test", testAlert().extras.getString(Notification.EXTRA_TITLE))
        assertNull(NeedsYouAlerts.targetOf(shadowOf(testAlert().contentIntent).savedIntent))
        assertEquals(TestAlertResult.Sent, alerts.sendTest(null, null)) // no project is open
    }

    @Test fun aBlockedTestAlertSaysSoAndPostsNothing() {
        manager.createNotificationChannel(NotificationChannel("needs_you", "Needs you", NotificationManager.IMPORTANCE_NONE))
        assertEquals(TestAlertResult.Blocked, alerts.sendTest(null, null))
        shadowOf(manager).setNotificationsEnabled(false)
        assertEquals(TestAlertResult.Blocked, alerts.sendTest(null, null))
        wait3s()
        assertEquals(emptySet(), shown())
    }

    @Test fun aTestAlertThatCannotStartSaysWhy() {
        val result = alerts.sendTest(null, null) { throw IllegalStateException("no room") }
        assertEquals("Couldn't schedule the alert: no room", result.text)
        assertTrue(result.error)
    }

    @Test fun turningAlertsOffTakesTheTestAlertToo() {
        WorkManager.initialize(app, Configuration.Builder().build()) // "off" stops the checks
        alerts.sendTest(null, null)
        wait3s()
        assertEquals(setOf("test"), shown())
        alerts.sendTest(null, null)
        alerts.setEnabled(false)
        wait3s()
        assertEquals(emptySet(), shown())
    }

    /** The test alert is no waiting item: a check keeps it, and it does not hold the group open. */
    @Test fun theTestAlertStaysOutOfTheGroup() {
        check()
        alerts.sendTest(null, null)
        wait3s()
        assertNull(testAlert().group)
        servers["http://a"] = emptyList()
        servers["http://b"] = emptyList()
        check()
        assertEquals(setOf("test"), shown())
        assertNull(group())
    }

    @Test fun twoTapsGiveOneTestAlert() {
        alerts.sendTest(snap("a", listOf("1")), a)
        shadowOf(Looper.getMainLooper()).idleFor(1_500, TimeUnit.MILLISECONDS)
        alerts.sendTest(snap("a", listOf("1")), a)
        shadowOf(Looper.getMainLooper()).idleFor(2_900, TimeUnit.MILLISECONDS)
        assertEquals(emptySet(), shown())
        wait3s()
        assertEquals(setOf("test"), shown())
    }

    @Test fun theTestAlertGoesOnlyWithItsOwnProject() {
        alerts.sendTest(snap("a", listOf("1")), a)
        wait3s()
        alerts.forgetAllExcept(listOf(a)) // Beta is removed
        assertEquals(setOf("test"), shown())
        alerts.forgetAllExcept(listOf(b))
        assertEquals(emptySet(), shown())
    }

    @Test fun aProjectRemovedWithinThe3SecondsGivesNoTestAlert() {
        alerts.sendTest(snap("a", listOf("1")), a)
        store.save(listOf(b))
        wait3s()
        assertEquals(emptySet(), shown())
    }

    @Test fun alertsMarkTheAppIcon() {
        check()
        assertTrue(manager.notificationChannels.single().canShowBadge())
    }

    @Test fun aDisconnectedProjectLosesItsAlerts() {
        check()
        alerts.forgetAllExcept(listOf(a))
        assertEquals(setOf("a|request|1"), shown())
        assertEquals(setOf("a|request|1"), store.loadSeenAlerts())
    }
}
