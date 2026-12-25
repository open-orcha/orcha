package io.openorcha.mobile.domain

import io.openorcha.mobile.data.DeliverableDto
import io.openorcha.mobile.data.DeliverableVersionDto
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DeliverablesUxTest {

    @Test
    fun formatBytesMatchesWeb() {
        assertEquals("—", DeliverablesUx.formatBytes(null))
        assertEquals("512\u00A0B", DeliverablesUx.formatBytes(512))
        assertEquals("1.5\u00A0KB", DeliverablesUx.formatBytes(1536))
        assertEquals("20\u00A0KB", DeliverablesUx.formatBytes(20 * 1024))
        assertEquals("2.5\u00A0MB", DeliverablesUx.formatBytes(2_621_440))
    }

    @Test
    fun sourceLabelNamesWhoProducedIt() {
        assertEquals("Run output · dev", DeliverablesUx.sourceLabel(DeliverableVersionDto(source = "run_output", authorAlias = "dev")))
        assertEquals("Run output · agent run", DeliverablesUx.sourceLabel(DeliverableVersionDto(source = "run_output")))
        assertEquals("Attached", DeliverablesUx.sourceLabel(DeliverableVersionDto(source = "attached")))
        assertEquals("", DeliverablesUx.sourceLabel(null))
    }

    @Test
    fun previewModeByKind() {
        assertEquals(DeliverablesUx.Preview.Pdf, DeliverablesUx.preview("pdf"))
        assertEquals(DeliverablesUx.Preview.Image, DeliverablesUx.preview("image"))
        assertEquals(DeliverablesUx.Preview.Csv, DeliverablesUx.preview("csv"))
        assertEquals(DeliverablesUx.Preview.Browser, DeliverablesUx.preview("video"))
    }

    @Test
    fun rowMetaShowsVersionOnlyWhenSeveral() {
        val v = DeliverableVersionDto(source = "attached", authorAlias = "Hussein", sizeBytes = 2048)
        val one = DeliverableDto(path = "a.md", latestVersion = 1, versionCount = 1, latest = v)
        assertEquals("Attached · Hussein · 2.0\u00A0KB", DeliverablesUx.rowMeta(one))
        assertTrue(DeliverablesUx.rowMeta(one.copy(latestVersion = 3, versionCount = 3)).startsWith("v3 · "))
    }

    @Test
    fun dirAndExtensions() {
        assertEquals("reports/", DeliverablesUx.dirOf("reports/q3.md"))
        assertEquals("", DeliverablesUx.dirOf("q3.md"))
        assertTrue(DeliverablesUx.extensionAllowed("Q3.PDF", listOf("pdf", "md")))
        assertFalse(DeliverablesUx.extensionAllowed("run.exe", listOf("pdf", "md")))
        assertFalse(DeliverablesUx.extensionAllowed("README", listOf("pdf")))
        assertTrue(DeliverablesUx.extensionAllowed("anything.bin", emptyList()))
    }

    @Test
    fun csvParsesQuotesAndTabs() {
        val rows = DeliverablesUx.parseCsv("name,note\r\n\"Smith, J\",\"said \"\"hi\"\"\"\nx,y", ',')
        assertEquals(listOf(listOf("name", "note"), listOf("Smith, J", "said \"hi\""), listOf("x", "y")), rows)
        assertEquals('\t', DeliverablesUx.delimiterFor("a.TSV"))
        assertEquals(2, DeliverablesUx.parseCsv("a\nb\nc\n", ',', maxRows = 2).size)
    }

    @Test
    fun compareCandidatesAreOlderNewestFirst() {
        val vs = (1..4).map { DeliverableVersionDto(version = it) }
        assertEquals(listOf(2, 1), DeliverablesUx.compareCandidates(vs, 3))
        assertEquals(emptyList(), DeliverablesUx.compareCandidates(vs, 1))
    }

    @Test
    fun prettyJsonFallsBackToRawText() {
        assertEquals("{\n    \"a\": 1\n}", DeliverablesUx.prettyJson("{\"a\":1}"))
        assertEquals("not json", DeliverablesUx.prettyJson("not json"))
    }

    @Test
    fun copyMatchesWeb() {
        assertEquals("No changes — identical to the latest version", DeliverablesUx.uploadNotice(0, 1))
        assertEquals("No changes — identical to the latest version", DeliverablesUx.uploadNotice(0, 3))
        assertEquals("Attached 1 file", DeliverablesUx.uploadNotice(1, 0))
        assertEquals("Attached 3 files", DeliverablesUx.uploadNotice(3, 0))
        assertEquals("Attached 2 files · 1 unchanged", DeliverablesUx.uploadNotice(2, 1))
        assertEquals("None yet. Agents publish files by writing to .orcha/outputs; you can also attach one.", DeliverablesUx.emptyCopy(".orcha/outputs", true))
        assertEquals(
            "v1 → v2: file changed (1.0\u00A0KB → 2.0\u00A0KB). Binary files have no text diff — preview each version to compare.",
            DeliverablesUx.binaryDiffCopy(DeliverableVersionDto(version = 1, sizeBytes = 1024), DeliverableVersionDto(version = 2, sizeBytes = 2048), true),
        )
    }

    @Test fun photoNamesMatchIphone() {
        assertEquals("photo-1700000000.jpg", DeliverablesUx.photoFileName(1700000000, 0, 1))
        assertEquals("photo-1700000000-1.jpg", DeliverablesUx.photoFileName(1700000000, 0, 3))
        assertEquals("photo-1700000000-3.jpg", DeliverablesUx.photoFileName(1700000000, 2, 3))
        assertEquals(10, DeliverablesUx.MAX_PHOTOS)
    }

    @Test fun everyExifOrientationTurnsUpright() {
        // mirror first, then turn clockwise (Glide's rotate-then-mirror, written the other way round)
        assertEquals(false to 0, DeliverablesUx.exifUpright(1))
        assertEquals(true to 0, DeliverablesUx.exifUpright(2))
        assertEquals(false to 180, DeliverablesUx.exifUpright(3))
        assertEquals(true to 180, DeliverablesUx.exifUpright(4))
        assertEquals(true to 270, DeliverablesUx.exifUpright(5))
        assertEquals(false to 90, DeliverablesUx.exifUpright(6))
        assertEquals(true to 90, DeliverablesUx.exifUpright(7))
        assertEquals(false to 270, DeliverablesUx.exifUpright(8))
        assertEquals(false to 0, DeliverablesUx.exifUpright(0)) // no tag
    }

    @Test
    fun reassignRulesMatchIos() {
        assertTrue(TaskInsightsUx.canReassign(false, "in_progress"))
        assertTrue(TaskInsightsUx.canReassign(false, "pending"))
        assertFalse(TaskInsightsUx.canReassign(true, "in_progress"))
        assertFalse(TaskInsightsUx.canReassign(false, "needs_verification"))
        assertFalse(TaskInsightsUx.canReassign(false, "completed"))
    }
}
