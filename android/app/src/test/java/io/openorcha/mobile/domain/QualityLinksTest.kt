package io.openorcha.mobile.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Each link shape of PRD 7.2 and the rules agreed for both apps. Ids are made up. */
class QualityLinksTest {
    private val sid = "11111111-2222-4333-8444-555555555555"
    private val scid = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee"
    private val rid = "99999999-8888-4777-8666-555555555555"
    private val cid = "0a0a0a0a-1b1b-4c2c-8d3d-4e4e4e4e4e4e"

    @Test
    fun `quality home opens the Runs section`() {
        assertEquals(QaLinkTarget.Section(QaSection.Runs), QaLinks.parse("/qa"))
        assertEquals(QaLinkTarget.Section(QaSection.Runs), QaLinks.parse("/qa/"))
        assertEquals(QaLinkTarget.Section(QaSection.Runs, "android"), QaLinks.parse("/qa?platform=android"))
        assertEquals(QaLinkTarget.Section(QaSection.Runs, "ios"), QaLinks.parse("/qa?platform=IOS"))
    }

    @Test
    fun `only a known platform sets the chip`() {
        assertEquals(QaLinkTarget.Section(QaSection.Runs), QaLinks.parse("/qa?platform=windows"))
        assertEquals(QaLinkTarget.Section(QaSection.Runs), QaLinks.parse("/qa?status=running&kind=check"))
    }

    @Test
    fun `a run link opens the run`() {
        assertEquals(QaLinkTarget.Run(sid), QaLinks.parse("/qa?view=sessions&session=$sid"))
        assertEquals(QaLinkTarget.Run(sid, part = "findings"), QaLinks.parse("/qa?view=sessions&session=$sid&part=findings"))
        assertEquals(QaLinkTarget.Run(sid, checkRun = true), QaLinks.parse("/qa?view=sessions&session=$sid&sub=run"))
    }

    @Test
    fun `a finding number opens that finding of the check run`() {
        assertEquals(QaLinkTarget.RunFinding(sid, 2), QaLinks.parse("/qa?view=sessions&session=$sid&sub=run&finding=2"))
    }

    @Test
    fun `a finding number that is no position opens the run`() {
        assertEquals(QaLinkTarget.Run(sid, checkRun = true), QaLinks.parse("/qa?view=sessions&session=$sid&sub=run&finding=0"))
        assertEquals(QaLinkTarget.Run(sid, checkRun = true), QaLinks.parse("/qa?view=sessions&session=$sid&sub=run&finding=abc"))
        assertEquals(QaLinkTarget.Run(sid), QaLinks.parse("/qa?view=sessions&session=$sid&finding=2"))
    }

    @Test
    fun `scenario and request links open the item`() {
        assertEquals(QaLinkTarget.Scenario(scid), QaLinks.parse("/qa?view=scenarios&scenario=$scid"))
        assertEquals(QaLinkTarget.Request(rid), QaLinks.parse("/qa?view=requests&request=$rid"))
    }

    @Test
    fun `a view without an item id selects the section only`() {
        assertEquals(QaLinkTarget.Section(QaSection.Runs), QaLinks.parse("/qa?view=sessions"))
        assertEquals(QaLinkTarget.Section(QaSection.Drafts), QaLinks.parse("/qa?view=scenarios"))
        assertEquals(QaLinkTarget.Section(QaSection.Requests, "web"), QaLinks.parse("/qa?view=requests&platform=web"))
        assertEquals(QaLinkTarget.Section(QaSection.Drafts), QaLinks.parse("/qa?view=scenarios&session=$sid"))
    }

    @Test
    fun `the retired triage view reads as sessions and an unknown view opens Runs`() {
        assertEquals(QaLinkTarget.Section(QaSection.Runs), QaLinks.parse("/qa?view=triage"))
        assertEquals(QaLinkTarget.Run(sid), QaLinks.parse("/qa?view=triage&session=$sid"))
        assertEquals(QaLinkTarget.Section(QaSection.Runs), QaLinks.parse("/qa?view=map"))
        assertEquals(QaLinkTarget.Run(sid), QaLinks.parse("/qa?session=$sid")) // no view = the web's default, Runs (row 409)
    }

    @Test
    fun `an id no item can have lands on no longer available`() {
        assertEquals(QaLinkTarget.Unavailable, QaLinks.parse("/qa?view=sessions&session=../../agents"))
        assertEquals(QaLinkTarget.Unavailable, QaLinks.parse("/qa?view=scenarios&scenario=12"))
        assertEquals(QaLinkTarget.Unavailable, QaLinks.parse("/qa?view=requests&request=$rid%2Fcancel"))
    }

    @Test
    fun `other portal paths are not Quality links`() {
        assertNull(QaLinks.parse("/tasks?task=$sid"))
        assertNull(QaLinks.parse("/qawesome"))
        assertNull(QaLinks.parse("/qa/setup"))
    }

    @Test
    fun `the OS link carries the project and the same query`() {
        assertEquals(QaOsLink(cid, QaLinkTarget.Section(QaSection.Runs)), QaLinks.parseOsLink("orcha://qa/$cid"))
        assertEquals(QaOsLink(cid, QaLinkTarget.Run(sid)), QaLinks.parseOsLink("orcha://qa/$cid?view=sessions&session=$sid"))
        assertEquals(
            QaOsLink(cid, QaLinkTarget.RunFinding(sid, 3)),
            QaLinks.parseOsLink("orcha://qa/$cid?view=sessions&session=$sid&sub=run&finding=3"),
        )
        assertEquals(QaOsLink(cid, QaLinkTarget.Request(rid)), QaLinks.parseOsLink("orcha://qa/$cid?view=requests&request=$rid"))
    }

    @Test
    fun `an OS link for another host or without a project is not a Quality link`() {
        assertNull(QaLinks.parseOsLink("orcha://auth/callback?code=x"))
        assertNull(QaLinks.parseOsLink("orcha://qa"))
        assertNull(QaLinks.parseOsLink("orcha://qa/$cid/extra"))
        assertNull(QaLinks.parseOsLink("https://example.test/qa/$cid"))
        assertNull(QaLinks.parseOsLink("not a link"))
    }

    @Test
    fun `an OS link with a project id no project can have is unavailable`() {
        assertEquals(QaOsLink("abc", QaLinkTarget.Unavailable), QaLinks.parseOsLink("orcha://qa/abc?view=sessions&session=$sid"))
    }

    @Test
    fun `a link chip says what it opens`() {
        assertEquals("Open Quality", QaLinks.label(QaLinks.parse("/qa")))
        assertEquals("Open Quality", QaLinks.label(QaLinks.parse("/qa?view=requests")))
        assertEquals("Open QA run", QaLinks.label(QaLinks.parse("/qa?view=sessions&session=$sid")))
        assertEquals("Open finding", QaLinks.label(QaLinks.parse("/qa?view=sessions&session=$sid&sub=run&finding=2")))
        assertEquals("Open scenario", QaLinks.label(QaLinks.parse("/qa?view=scenarios&scenario=$scid")))
        assertEquals("Open QA request", QaLinks.label(QaLinks.parse("/qa?view=requests&request=$rid")))
        assertEquals("Open Quality", QaLinks.label(QaLinks.parse("/qa?view=requests&request=nope")))
        assertEquals("Open Quality", QaLinks.label(null))
    }
}
