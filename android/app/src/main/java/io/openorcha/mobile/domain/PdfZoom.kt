package io.openorcha.mobile.domain

/** Zoom rules for the PDF reader (iPhone PDFKit lets the reader zoom in, never below fit-width). */
object PdfZoom {
    const val MIN = 1f

    /** Top zoom. Pages are drawn at the screen's own pixels up to this zoom, so text stays sharp. */
    const val MAX = 2f

    /** Double tap zooms in to this (iPhone PDFKit does the same), and a second double tap fits the width again. */
    const val DOUBLE_TAP = 2f

    /** Widest page bitmap (about 35 MB for a tall page); wider frames are rare (tablets) and scale the bitmap up a little. */
    const val MAX_RENDER_WIDTH = 2400

    /**
     * The new scroll position that keeps the point under the fingers in place when the zoom
     * grows by [factor]: the content point at [scroll] + [centroid] moves to ([scroll] + [centroid]) × [factor].
     */
    fun keepPoint(scroll: Float, centroid: Float, factor: Float): Float = (scroll + centroid) * factor - centroid

    /** The zoom after a double tap: fit-width zooms in, any zoom in goes back to fit-width. */
    fun afterDoubleTap(zoom: Float): Float = if (zoom > MIN) MIN else DOUBLE_TAP

    /**
     * Page bitmap width in pixels for a frame [frameWidthPx] wide. At fit-width one bitmap pixel is one
     * screen pixel; once zoomed in, the page is drawn for the top zoom, so no zoom level scales it up.
     */
    fun renderWidth(frameWidthPx: Int, zoomedIn: Boolean): Int =
        (frameWidthPx.coerceAtLeast(1) * if (zoomedIn) MAX else MIN).toInt().coerceAtMost(MAX_RENDER_WIDTH)
}
