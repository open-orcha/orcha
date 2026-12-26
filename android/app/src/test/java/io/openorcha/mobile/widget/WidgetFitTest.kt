package io.openorcha.mobile.widget

import io.openorcha.mobile.data.AgentDto
import io.openorcha.mobile.data.ContainerDto
import io.openorcha.mobile.data.ContainerSnapshot
import io.openorcha.mobile.data.RequestDto
import io.openorcha.mobile.data.StoredContainer
import io.openorcha.mobile.data.TaskDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import kotlin.math.ceil

/** Rows 7 and 8: the words, the saved numbers and what leaves when there is less room. */
class WidgetFitTest {
    /** Close to the phone's font: 0.55 of the size for each letter, 1.17 for a line. */
    private val ruler = object : TextRuler {
        override fun width(text: String, size: Float) = text.length * size * 0.55f
        override fun lineHeight(size: Float) = size * 1.17f
        override fun lines(text: String, size: Float, width: Float) = ceil(width(text, size) / width).toInt()
    }
    private val agents = listOf("Ada" to "idle", "Bo" to "working", "Cy" to "blocked", "Di" to "needs_verification", "Ed" to "idle").map { WidgetAgent(it.first, it.second) }
    private val waiting = WidgetRecord(verify = 2, plans = 1, agents = agents, readAt = 1)
    private fun state(r: WidgetRecord?, others: Int = 0) = WidgetState("p", "Shop", r, others)
    private fun needs(s: WidgetState, w: Float, h: Float, scale: Float) = fitNeeds(s, w, h, scale, ruler)
    private fun glance(r: WidgetRecord, w: Float, h: Float, scale: Float) = fitGlance(r, w, h, scale, ruler)

    @Test
    fun wordsAreTheIPhoneWords() {
        assertEquals("Open the app to pair", WidgetText.breakdown(null))
        assertEquals("All clear", WidgetText.breakdown(WidgetRecord()))
        assertEquals("2 verify · 1 plan", WidgetText.loose(WidgetText.breakdown(waiting)))
        assertEquals("2 plans · 1 req", WidgetText.loose(WidgetText.breakdown(WidgetRecord(plans = 2, requests = 1))))
        assertEquals("Signed out", WidgetText.breakdown(waiting.copy(signedOut = true)))
        assertEquals(listOf("2 tasks to verify", "1 plan to approve", "No requests waiting"), WidgetText.needs(waiting).map { it.title })
        assertEquals("Shop, 3 need you: 2 verify · 1 plan. 2 more in other workspaces", WidgetText.smallSpoken(state(waiting, 2)))
        assertEquals("Shop, 3 need you: 2 verify · 1 plan. Signed out", WidgetText.smallSpoken(state(waiting.copy(signedOut = true))))
        assertEquals("Embodent. Open the app to pair a workspace.", WidgetText.smallSpoken(WidgetState()))
        assertEquals("Shop, all clear", WidgetText.headerSpoken(state(WidgetRecord()), false))
        assertEquals(2, WidgetText.activeCount(agents))
        assertEquals(listOf("Cy", "Di", "Bo", "Ada", "Ed"), agents.sortedBy { WidgetText.agentRank(it.status) }.map { it.alias })
    }

    @Test
    fun theDotSaysWhatWaits() {
        assertEquals(WidgetText.Dot.None, WidgetText.dot(null))
        assertEquals(WidgetText.Dot.None, WidgetText.dot(waiting.copy(signedOut = true)))
        assertEquals(WidgetText.Dot.Red, WidgetText.dot(waiting.copy(requests = 1)))
        assertEquals(WidgetText.Dot.Amber, WidgetText.dot(waiting))
        assertEquals(WidgetText.Dot.Green, WidgetText.dot(WidgetRecord()))
    }

    @Test
    fun theFooterKeepsSignedOutLongest() {
        fun foot(max: Int, out: Boolean = true) = WidgetText.footer(2, out, "Updated 14:05") { it.length <= max }
        assertEquals("+2 elsewhere · Signed out · Updated 14:05", foot(99))
        assertEquals("Signed out · Updated 14:05", foot(30))
        assertEquals("Signed out", foot(5))
        assertEquals("+2 elsewhere · Updated 14:05", foot(99, out = false))
        assertEquals("Updated 14:05", foot(20, out = false))
    }

    @Test
    fun anEarlierDayShowsItsDate() {
        val day = 86_400_000L
        val noon = java.util.Calendar.getInstance().apply { set(2026, 11, 22, 12, 0, 0) }.timeInMillis
        assertEquals("Updated clock", WidgetText.updated(noon, noon + 1000, Locale.UK) { "clock" })
        assertEquals("Updated 22 Dec, clock", WidgetText.updated(noon, noon + day, Locale.UK) { "clock" })
    }

    @Test
    fun theSmallWidgetLosesPartsInOrder() {
        assertEquals(NeedsFit(16, 48, 6, true, true, WidgetText.breakdown(waiting)), needs(state(waiting, 2), 184f, 184f, 1f))
        assertFalse(needs(state(waiting, 2), 184f, 184f, 1.5f).others)
        val min = needs(state(waiting, 2), 130f, 130f, 1f)
        assertEquals(listOf(12, 36, true, false), listOf(min.padding, min.count, min.label, min.others))
        val minLarge = needs(state(waiting, 2), 130f, 130f, 1.5f)
        assertEquals(listOf(12, 30, false, false), listOf(minLarge.padding, minLarge.count, minLarge.label, minLarge.others))
        // Three kinds do not fit in two lines with each number tied to its word.
        assertTrue(' ' in needs(state(WidgetRecord(1, 20, 20)), 60f, 130f, 1.5f).breakdown.substringBefore("verify"))
    }

    @Test
    fun theWideWidgetLosesTagsThenItsFooter() {
        val normal = glance(waiting, 380f, 184f, 1f)
        assertEquals(listOf(16, 22, true, true, 0), listOf(normal.padding, normal.count, normal.tags, normal.footer, normal.agents))
        assertEquals(listOf(true, true), glance(waiting, 380f, 184f, 1.5f).let { listOf(it.tags, it.footer) })
        assertTrue(glance(waiting, 276f, 130f, 1f).footer)
        assertEquals(listOf(12, 18, false, false), glance(waiting, 276f, 130f, 1.5f).let { listOf(it.padding, it.count, it.tags, it.footer) })
        assertFalse(glance(waiting.copy(verify = 10), 250f, 184f, 1.5f).tags) // too narrow for the tags
    }

    @Test
    fun theTallWidgetKeepsTheHeadlineUpToTheLargestText() {
        val r = waiting.copy(headline = "Andrew works on the widget build. Ethan has the Workflows tab in review.")
        assertEquals(listOf(4, true), glance(r, 380f, 388f, 1f).let { listOf(it.agents, it.headline) })
        // A 4 × 4 place of a real phone is lower: agents leave, the headline stays.
        assertEquals(listOf(3, true), glance(r, 368f, 343f, 1f).let { listOf(it.agents, it.headline) })
        assertEquals(listOf(4, false), glance(r, 380f, 388f, 1.5f).let { listOf(it.agents, it.headline) })
        val clear = r.copy(verify = 0, plans = 0)
        assertTrue(glance(clear, 380f, 340f, 1.5f).headline)
        assertTrue(glance(clear, 380f, 340f, 1.5f).agents in 2..3)
        assertEquals(listOf(true, 2, 0), glance(clear, 380f, 184f, 1f).let { listOf(it.headline, it.headlineLines, it.agents) })
        assertFalse(glance(r, 380f, 184f, 1f).headline) // 4 × 2: only when nothing waits
        assertEquals(0, glance(waiting.copy(agents = emptyList()), 380f, 388f, 1f).agents)
    }

    // ── what is saved ──

    private val me = StoredContainer("p", "Shop", "http://p", humanAgentId = "me", lastOpenedAt = 3)
    private fun snap(vararg asks: RequestDto) = ContainerSnapshot(
        ContainerDto("p", "Shop"),
        agents = listOf(AgentDto("1", "Ada", status = "working"), AgentDto("2", "Kedar", kind = "human")),
        tasks = listOf(TaskDto(id = "t", title = "T", status = "needs_verification")),
        requests = asks.toList(),
    )

    @Test
    fun onlyRequestsForThePersonOrForNobodyCount() {
        val r = WidgetRules.record(
            snap(RequestDto(id = "1", targetId = "me"), RequestDto(id = "2"), RequestDto(id = "3", targetId = "other"), RequestDto(id = "4", status = "closed")),
            me, null, 5,
        )
        assertEquals(WidgetRecord(verify = 1, requests = 2, agents = listOf(WidgetAgent("Ada", "working")), readAt = 5), r)
    }

    @Test
    fun theTimeIsSavedOnceAMinuteAndTheHeadlineStays() {
        val first = WidgetRules.record(snap(), me, null, 1_000).copy(headline = "H")
        assertSame(first, WidgetRules.record(snap(), me, first, 30_000))
        assertEquals(first.copy(readAt = 61_000), WidgetRules.record(snap(), me, first, 61_000))
        val later = snap().copy(agents = listOf(AgentDto("1", "Ada", status = "idle")))
        assertEquals("the numbers are the same", "H", WidgetRules.record(later, me, first, 2_000).headline)
        val back = WidgetRules.record(snap(), me, first.copy(signedOut = true), 2_000)
        assertFalse(back.signedOut)
    }

    @Test
    fun aHeadlineShowsForOneDay() {
        val r = WidgetRecord(verify = 1, headline = "H", headlineAt = 1_000, readAt = 1_000)
        fun shown(now: Long) = WidgetRules.shown(listOf(me), mapOf("p" to r), now).record?.headline
        assertEquals("H", shown(WidgetRules.HEADLINE_LIFE_MS))
        assertEquals(null, shown(WidgetRules.HEADLINE_LIFE_MS + 1_000))
        assertEquals(1_000, WidgetRules.record(snap(), me, r, 90_000).headlineAt)
    }

    /** Made with one plan. The plan is approved: the headline would say that it still waits. */
    @Test
    fun aHeadlineLeavesWhenTheNumbersChange() {
        val r = WidgetRecord(plans = 1, headline = "The spring window waits for a plan decision.", headlineAt = 1_000, readAt = 1_000)
        val after = WidgetRules.record(snap(), me, r, 2_000)
        assertEquals(0, after.plans)
        assertEquals(null, after.headline)
        assertEquals(0, after.headlineAt)
    }

    @Test
    fun theProjectOpenedLastWithNumbersShows() {
        val b = me.copy(id = "b", displayName = "Beta")
        val c = me.copy(id = "c", displayName = "Gamma")
        val records = mapOf("b" to waiting, "c" to WidgetRecord(requests = 4))
        assertEquals(WidgetState("b", "Beta", waiting, 4), WidgetRules.shown(listOf(me, b, c), records))
        assertNull(WidgetRules.shown(listOf(me), records).record)
    }

    @Test
    fun otherWorkspacesAreTheEightOpenedLast() {
        val projects = (1..10).map { me.copy(id = "$it", displayName = "P$it") }
        val records = projects.associate { it.id to WidgetRecord(requests = 1) }
        assertEquals(7, WidgetRules.shown(projects, records).others)
    }
}
