package io.openorcha.mobile.domain

import io.openorcha.mobile.data.InboxRequestListResponse
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Request detail parity rows 203, 204 and 221 (iPhone InboxRequestText + PortalLinks). */
class RequestDetailParityTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test fun closedTextNamesWhoClosedItAndWhy() {
        assertEquals("Atlas closed it — out of scope", RequestHumanText.closedText("Atlas", " out of scope "))
        assertEquals("Atlas closed it", RequestHumanText.closedText("Atlas", "  "))
        assertEquals("Closed — duplicate", RequestHumanText.closedText(null, "duplicate"))
        assertEquals("Closed — no further action", RequestHumanText.closedText("", null))
    }

    @Test fun threadLinkPrefersTheStoredDetailLink() {
        val detail = json.parseToJsonElement("""{"code_thread":{"thread_id":"t1","link":"/code?path=a.py&thread=t1"}}""")
        assertEquals("/code?path=a.py&thread=t1", RequestHumanText.threadLink("Why this loop?", detail))
    }

    @Test fun threadLinkReadsTheLegacyPortalLine() {
        val legacy = "[code thread — teach] local@8cf5234 src/a.py:1-1\nWhy?\n\nreply via POST /api/code/threads/0d3f/messages\nview/reply in the portal: /code?path=src/a.py&thread=0d3f"
        assertEquals("/code?path=src/a.py&thread=0d3f", RequestHumanText.threadLink(legacy, null))
    }

    @Test fun threadLinkIsNullForAPlainQuestion() {
        assertNull(RequestHumanText.threadLink("Which blue? view/reply in the portal: /code", null))
        assertNull(RequestHumanText.threadLink("Which blue?", json.parseToJsonElement("""{"code_thread":{"link":""}}""")))
    }

    @Test fun githubPortalPathsOpenTheAppScreens() {
        assertEquals(PortalTarget.GitHubPull(12), PortalLinks.target("/github?pr=12"))
        assertEquals(PortalTarget.GitHubIssue(7), PortalLinks.target("/github?issue=7"))
        assertEquals(PortalTarget.Page("/github?pr=abc"), PortalLinks.target("/github?pr=abc"))
        assertEquals(PortalTarget.Page("/github"), PortalLinks.target("/github"))
        val m = PortalLinks.find("See http://10.0.2.2:8004/github?pr=5.", "http://10.0.2.2:8004").single()
        assertEquals(PortalTarget.GitHubPull(5), m.target)
        assertEquals("Open PR #5", m.label)
    }

    @Test fun requestListRowDecodesCloseFields() {
        val body = """{"requests":[{"id":"r1","status":"closed","closed_by_alias":"Kedar","close_decision":{"reason":"done","actor":"Kedar","at":"x"},"detail":{"auto_resolved":null}}],"total":1,"has_more":false}"""
        val row = json.decodeFromString(InboxRequestListResponse.serializer(), body).requests.single()
        assertEquals("Kedar", row.closedByAlias)
        assertEquals("done", row.closeDecision?.reason)
        assertEquals(setOf("auto_resolved"), row.detail?.jsonObject?.keys)
    }
}
