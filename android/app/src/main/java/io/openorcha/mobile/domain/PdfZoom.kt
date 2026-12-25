package io.openorcha.mobile.domain

/** Pinch-zoom rules for the PDF reader (iPhone PDFKit lets the reader zoom in, never below fit-width). */
object PdfZoom {
    const val MIN = 1f
    const val MAX = 4f

    /**
     * The new scroll position that keeps the point under the fingers in place when the zoom
     * grows by [factor]: the content point at [scroll] + [centroid] moves to ([scroll] + [centroid]) × [factor].
     */
    fun keepPoint(scroll: Float, centroid: Float, factor: Float): Float = (scroll + centroid) * factor - centroid
}
