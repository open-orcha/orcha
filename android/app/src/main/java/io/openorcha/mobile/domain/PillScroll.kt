package io.openorcha.mobile.domain

/* Pure scroll rule of the pill row (`LSegmented`), unit-tested. The selected pill stays in
   view when the row is wider than the screen: a link that selects the last section, or the
   largest text size (Quality README 6.2). */
object PillScroll {
    /**
     * The scroll offset that shows the pill from [start] to [end] (both in the row's own
     * pixels) in a window [viewport] wide that now starts at [scroll]. A pill that is in view
     * keeps the offset. A pill wider than the window shows from its start. The answer stays
     * between 0 and [maxScroll].
     */
    fun target(start: Int, end: Int, scroll: Int, viewport: Int, maxScroll: Int): Int {
        if (viewport <= 0) return scroll
        val wanted = when {
            start < scroll || end - start > viewport -> start
            end > scroll + viewport -> end - viewport
            else -> scroll
        }
        return wanted.coerceIn(0, maxOf(0, maxScroll))
    }
}
