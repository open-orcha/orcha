package io.openorcha.mobile.domain

import io.openorcha.mobile.data.QaFindingDto
import io.openorcha.mobile.data.QaStepDto
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The finding a screen names, the viewer's words and the zoom numbers agreed with iOS. */
class QualityPicturesTest {
    private val findings = listOf(QaFindingDto(id = "f-a"), QaFindingDto(id = "f-b"), QaFindingDto(id = "f-c"))

    @Test
    fun `a finding is found by its id, else by the number of a link`() {
        assertEquals(1, QaPictures.findingPosition(findings, findingId = "f-b", number = null))
        assertEquals(2, QaPictures.findingPosition(findings, findingId = null, number = 3))
        // The id wins; an id the run does not hold falls back to the number.
        assertEquals(0, QaPictures.findingPosition(findings, findingId = "f-a", number = 3))
        assertEquals(2, QaPictures.findingPosition(findings, findingId = "gone", number = 3))
        assertEquals(null, QaPictures.findingPosition(findings, findingId = "gone", number = null))
        assertEquals(null, QaPictures.findingPosition(findings, findingId = null, number = 0))
        assertEquals(null, QaPictures.findingPosition(findings, findingId = null, number = 4))
        assertEquals(null, QaPictures.findingPosition(emptyList(), findingId = null, number = 1))
    }

    @Test
    fun `finding screen title, counter and thumbnail label`() {
        assertEquals("Finding 2 of 5", QaPictures.findingScreenTitle(1, 5))
        assertEquals("Finding", QaPictures.findingScreenTitle(null, 5))
        assertEquals("Finding", QaPictures.findingScreenTitle(1, null))
        assertEquals("2 of 3", QaPictures.counter(1, 3))
        assertEquals("Picture 2 of 3", QaPictures.counterSpoken(1, 3))
        assertEquals("Screenshot 1 of 3", QaPictures.thumbLabel(0, 3))
        assertEquals("Screenshot 1 of 3", QaPictures.thumbLabel(0, 3, " "))
        assertEquals("Screenshot 2 of 3: Login page", QaPictures.thumbLabel(1, 3, "Login page"))
    }

    @Test
    fun `the caption names the step that took the picture`() {
        val steps = listOf(
            QaStepDto(seq = 3, kind = "launch", frameId = "fr-1"),
            QaStepDto(seq = 4, kind = "tap", args = buildJsonObject { put("target", "Pair") }, frameId = "fr-2"),
            QaStepDto(seq = 5, kind = "tap", result = JsonPrimitive("Tapped Save"), frameId = "fr-3"),
        )
        assertEquals("Step 3 · Open the app", QaPictures.stepCaption("fr-1", steps))
        assertEquals("Step 4 · Tap \"Pair\"", QaPictures.stepCaption("fr-2", steps))
        assertEquals("Step 5 · Tapped Save", QaPictures.stepCaption("fr-3", steps))
        assertEquals(null, QaPictures.stepCaption("fr-9", steps))
    }

    @Test
    fun `only a missing picture has no Try again`() {
        assertEquals("This picture is no longer on the laptop.", QaPictures.errorWords(QaLoadError.NotFound))
        assertEquals("Can't reach this Embodent. Pictures you opened before still show.", QaPictures.errorWords(QaLoadError.Offline))
        assertEquals("Couldn't load this picture.", QaPictures.errorWords(QaLoadError.Failed("HTTP 500")))
        assertEquals("Couldn't load this picture.", QaPictures.errorWords(QaLoadError.SignIn))
        assertFalse(QaPictures.canRetry(QaLoadError.NotFound))
        assertTrue(QaPictures.canRetry(QaLoadError.Offline))
        assertTrue(QaPictures.canRetry(QaLoadError.Failed("x")))
    }

    @Test
    fun `a caption takes at most three tenths of the viewer height`() {
        assertEquals(0.3f, QaPictures.CAPTION_SHARE)
        assertEquals(240f, QaPictures.captionMaxHeight(800f), 0.001f)
        assertEquals(0f, QaPictures.captionMaxHeight(0f), 0.001f)
        assertEquals(0f, QaPictures.captionMaxHeight(-10f), 0.001f)
    }

    @Test
    fun `double tap goes from fit to two and a half times and back, pinch stops at four times`() {
        assertEquals(2.5f, QaZoom.afterDoubleTap(1f))
        assertEquals(1f, QaZoom.afterDoubleTap(2.5f))
        assertEquals(1f, QaZoom.afterDoubleTap(1.3f))
        assertEquals(4f, QaZoom.clampScale(9f))
        assertEquals(1f, QaZoom.clampScale(0.4f))
        assertFalse(QaZoom.isZoomed(1f))
        assertFalse(QaZoom.isZoomed(1.005f))
        assertTrue(QaZoom.isZoomed(1.02f))
    }

    @Test
    fun `a zoomed picture pans only until its edge meets the stage`() {
        // Stage 1000 wide at 2.5x: the picture is 2500 wide, so it may move 750 each way.
        assertEquals(750f, QaZoom.maxOffset(1000f, 2.5f))
        assertEquals(0f, QaZoom.maxOffset(1000f, 1f))
        assertEquals(750f, QaZoom.clampOffset(2000f, 1000f, 2.5f))
        assertEquals(-750f, QaZoom.clampOffset(-2000f, 1000f, 2.5f))
        assertEquals(120f, QaZoom.clampOffset(120f, 1000f, 2.5f))
        // A double tap keeps the tapped point under the finger: the centre stays, a corner is clamped.
        assertEquals(0f, QaZoom.offsetForTap(500f, 1000f, 2.5f))
        assertEquals(300f, QaZoom.offsetForTap(300f, 1000f, 2.5f))
        assertEquals(750f, QaZoom.offsetForTap(0f, 1000f, 2.5f))
        assertEquals(-750f, QaZoom.offsetForTap(1000f, 1000f, 2.5f))
    }
}
