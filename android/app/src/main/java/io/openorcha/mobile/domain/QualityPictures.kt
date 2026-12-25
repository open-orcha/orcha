package io.openorcha.mobile.domain

/* Pure rules of the Quality pictures (unit-tested): which finding a screen shows, the viewer's
   captions and counter, and the zoom numbers agreed with iOS (double tap fit <-> 2.5x, pinch
   up to 4x, pan only while zoomed). */

import io.openorcha.mobile.data.QaFindingDto
import io.openorcha.mobile.data.QaStepDto

/** One picture of the full-screen viewer. */
data class QaViewerFrame(val id: String, val caption: String? = null)

object QaPictures {
    /**
     * The 0-based place of the finding a screen names in its run's findings: by [findingId]
     * (a list row), else by [number], the 1-based number of a link. Null when the run has none.
     */
    fun findingPosition(findings: List<QaFindingDto>, findingId: String?, number: Int?): Int? {
        if (findingId != null) findings.indexOfFirst { it.id == findingId }.takeIf { it >= 0 }?.let { return it }
        return number?.takeIf { it in 1..findings.size }?.minus(1)
    }

    /** "Finding 2 of 5"; "Finding" while the run is not loaded or holds no such finding. */
    fun findingScreenTitle(position: Int?, count: Int?): String =
        if (position == null || count == null) "Finding" else "Finding ${position + 1} of $count"

    /** "Step 4 · Tap "Pair"": the step that took picture [frameId]; null when the run names none. */
    fun stepCaption(frameId: String, steps: List<QaStepDto>): String? {
        val step = steps.firstOrNull { it.frameId == frameId } ?: return null
        val line = QaRules.stepLine(step)
        return step.seq?.let { "Step $it · $line" } ?: line
    }

    /** The viewer's counter: "2 of 3". TalkBack reads [counterSpoken]. */
    fun counter(page: Int, count: Int): String = "${page + 1} of $count"
    fun counterSpoken(page: Int, count: Int): String = "Picture ${page + 1} of $count"

    /** The label of thumbnail [index] (0-based): "Screenshot 1 of 3". */
    fun thumbLabel(index: Int, count: Int, caption: String? = null): String =
        "Screenshot ${index + 1} of $count" + caption?.trim().orEmpty().let { if (it.isEmpty()) "" else ": $it" }

    const val NOT_FOUND = "This picture is no longer on the laptop."
    const val OFFLINE = "Can't reach this Embodent. Pictures you opened before still show."
    const val FAILED = "Couldn't load this picture."

    /** The words of a picture that did not load; only a missing picture has no "Try again". */
    fun errorWords(error: QaLoadError): String = when (error) {
        QaLoadError.NotFound -> NOT_FOUND
        QaLoadError.Offline -> OFFLINE
        else -> FAILED
    }

    fun canRetry(error: QaLoadError): Boolean = error != QaLoadError.NotFound

    /**
     * The viewer's caption takes at most this share of the viewer's height; a longer caption
     * scrolls inside it. The same share as iOS.
     */
    const val CAPTION_SHARE = 0.3f

    /** The most height a caption may take in a viewer of [viewerHeight]. */
    fun captionMaxHeight(viewerHeight: Float): Float = maxOf(0f, viewerHeight) * CAPTION_SHARE
}

/** The viewer's zoom: scale 1 is "fit". */
object QaZoom {
    const val MAX = 4f
    const val DOUBLE_TAP = 2.5f

    /** Above this the picture counts as zoomed: a swipe pans it and does not change the page. */
    const val ZOOMED_FROM = 1.01f

    fun isZoomed(scale: Float): Boolean = scale > ZOOMED_FROM

    fun clampScale(scale: Float): Float = scale.coerceIn(1f, MAX)

    /** A double tap zooms a fitted picture to 2.5x and a zoomed picture back to fit. */
    fun afterDoubleTap(scale: Float): Float = if (isZoomed(scale)) 1f else DOUBLE_TAP

    /** How far the picture may move from the centre on one axis, so no edge comes inside the stage. */
    fun maxOffset(stage: Float, scale: Float): Float = maxOf(0f, stage * (scale - 1f) / 2f)

    fun clampOffset(offset: Float, stage: Float, scale: Float): Float = maxOffset(stage, scale).let { offset.coerceIn(-it, it) }

    /** The offset on one axis that keeps the point under the finger ([tap], from the stage start) in place at [scale]. */
    fun offsetForTap(tap: Float, stage: Float, scale: Float): Float = clampOffset((stage / 2f - tap) * (scale - 1f), stage, scale)
}
