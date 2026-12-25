package io.openorcha.mobile.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/** Rows 59 (pause until a chosen time), 388 (workflow links) and 409 (Quality links). */
class SettingsParityTest {
    private val now = ZonedDateTime.of(2026, 12, 25, 18, 30, 0, 0, ZoneId.of("America/New_York"))

    @Test
    fun pauseUntilAChosenTime() {
        val until = NotifPrefsLogic.pauseUntil(LocalDate.of(2026, 12, 27), 9, 15, now)
        assertEquals("Paused until Dec 27, 9:15 AM", NotifPrefsLogic.pauseText(io.openorcha.mobile.data.NotifPause(until!!.toDouble()), now))
        assertNull(NotifPrefsLogic.pauseUntil(LocalDate.of(2026, 12, 25), 18, 30, now)) // not in the future
        assertEquals("10:00 PM", NotifPrefsLogic.clock(22, 0, is24Hour = false))
        assertEquals("08:05", NotifPrefsLogic.clock(8, 5, is24Hour = true))
    }

    @Test
    fun workflowLinksOpenInTheApp() {
        val id = "1234abcd-0000-4000-8000-000000000000"
        val titles = mapOf(id to "Ship the login")
        val text = "See /workflows/$id?tab=review#workflow-task-t1, /workflows/other-one and /workflows. Not /workflows/new"
        val m = PortalLinks.find(text, null, emptyList(), titles)
        assertEquals(listOf("Open workflow · Ship the login", "Open workflow other-on", "Open Workflows"), m.map { it.label })
        assertEquals(PortalTarget.Workflows(id, "review", "t1"), m[0].target)
        assertEquals(PortalTarget.Workflows("other-one"), m[1].target)
        assertEquals(PortalTarget.Workflows(), m[2].target)
        val url = PortalLinks.find("http://h:1/workflows/$id#workflow-task-t2.", "http://h:1", emptyList(), titles).single()
        assertEquals(PortalTarget.Workflows(id, null, "t2"), url.target)
    }

    @Test
    fun aServerWithoutWorkflowsHasNoWorkflowLinks() {
        assertTrue(PortalLinks.find("/workflows/abc and http://h:1/workflows/abc", "http://h:1").isEmpty())
    }

    @Test
    fun aRunLinkWithNoViewOpensTheRun() {
        val sid = "1234abcd-0000-4000-8000-000000000000"
        assertEquals(QaLinkTarget.Run(sid), QaLinks.parse("/qa?session=$sid"))
        assertEquals(QaLinkTarget.Section(QaSection.Runs), QaLinks.parse("/qa?view=other&session=$sid"))
    }
}
