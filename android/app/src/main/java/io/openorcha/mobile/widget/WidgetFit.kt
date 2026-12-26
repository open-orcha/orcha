package io.openorcha.mobile.widget

import kotlin.math.max

/* What a widget shows at its real size. Launchers have many cell sizes: parts leave in the order of the
   design (docs/design/mobile/android-widgets, section 3) until the rest fits. All sizes are dp. */

/** Text sizes on the phone that draws the widget. */
internal interface TextRuler {
    fun width(text: String, size: Float): Float
    fun lineHeight(size: Float): Float
    fun lines(text: String, size: Float, width: Float): Int
}

/** The widget follows the text size setting up to 1.5 times: above that the lines do not fit. */
internal fun widgetTextScale(fontScale: Float): Float = fontScale.coerceIn(0.85f, 1.5f)

/** From this scale the layout uses the smaller gaps of the largest text. */
private const val LARGE = 1.3f

internal data class NeedsFit(
    val padding: Int,
    val count: Int,
    val gap: Int,
    val label: Boolean,
    val others: Boolean,
    val breakdown: String,
)

internal fun fitNeeds(s: WidgetState, width: Float, height: Float, scale: Float, ruler: TextRuler): NeedsFit {
    val large = scale >= LARGE
    val text = WidgetText.breakdown(s.record)
    fun option(padding: Int, label: Boolean, others: Boolean): Pair<NeedsFit, Float> {
        val inner = width - 2 * padding
        val small = padding < 16
        val count = if (!small) 48 else if (large) 30 else 36
        val gap = if (small) (if (large) 2 else 3) else if (large) 4 else 6
        val tied = ruler.lines(text, 11 * scale, inner) <= 2
        val shown = if (tied) text else WidgetText.loose(text)
        val used = 2 * padding + ruler.lineHeight(12 * scale) + (if (label) ruler.lineHeight(11 * scale) else 0f) +
            ruler.lineHeight(count.toFloat()) + 2 * gap + 1 +
            ruler.lines(shown, 11 * scale, inner).coerceAtMost(2) * ruler.lineHeight(11 * scale) +
            (if (others) 1 + ruler.lineHeight(11 * scale) else 0f)
        return NeedsFit(padding, count, gap, label, others, shown) to used
    }
    val withOthers = s.others > 0 && !large && s.record?.signedOut != true
    val options = listOfNotNull(
        option(16, label = true, others = true).takeIf { withOthers },
        option(16, label = true, others = false),
        option(12, label = true, others = false),
        option(12, label = false, others = false),
    )
    return (options.firstOrNull { it.second <= height } ?: options.last()).first
}

internal data class GlanceFit(
    val padding: Int,
    /** Count in the header, before the text scale. */
    val count: Int,
    val ruleGap: Int,
    val rowPadding: Int,
    val clearPadding: Int,
    val tags: Boolean,
    /** False: the footer left, and the header says "Signed out" when that is so. */
    val footer: Boolean,
    val headline: Boolean,
    val headlineLines: Int,
    /** How many agents show; 0 = no "Active work" block. */
    val agents: Int,
    val blocks: Blocks,
) {
    /** Gaps of the 4 × 4 blocks. */
    data class Blocks(val captionTop: Int, val headlineTop: Int, val captionBottom: Int, val agentPadding: Int, val boxX: Int, val boxY: Int)
}

/** From this height the "Workspace glance" widget also shows the agents. */
internal const val GLANCE_TALL_DP = 340f

internal fun fitGlance(r: WidgetRecord, width: Float, height: Float, scale: Float, ruler: TextRuler): GlanceFit {
    val large = scale >= LARGE
    val clear = r.needsYou == 0
    val hasHeadline = !r.headline.isNullOrBlank()
    val blocks = if (large) GlanceFit.Blocks(6, 6, 2, 2, 8, 6) else GlanceFit.Blocks(12, 10, 4, 4, 10, 10)
    fun line(size: Float) = ruler.lineHeight(size * scale)

    fun tagsFit(padding: Int): Boolean = clear || WidgetText.needs(r).all {
        // glyph 13, gaps 8 and 8, tag padding 5 + 5 and its line 1 + 1
        ruler.width(it.title, 12.5f * scale) + 13 * scale + 16 + ruler.width(it.kind.tag, 11 * scale) + 12 <= width - 2 * padding
    }

    fun used(f: GlanceFit): Float {
        val inner = width - 2 * f.padding
        val head = max(line(f.count.toFloat()), line(13f)) + f.ruleGap + 1
        val rowText = max(line(12.5f), 13 * scale)
        val rows = if (clear) rowText + 2 * f.clearPadding
        else 3 * (max(rowText, if (f.tags) line(11f) + 2 else 0f) + 2 * f.rowPadding) + 2
        val b = f.blocks
        val agents = if (f.agents == 0) 0f else b.captionTop + line(11f) + b.captionBottom + f.agents * (max(line(12.5f), 13 * scale) + 2 * b.agentPadding)
        val headline = when {
            !f.headline -> 0f
            f.headlineLines == 2 -> ruler.lines(r.headline!!, 12 * scale, inner).coerceAtMost(2) * line(12f)
            else -> b.headlineTop + line(11f) + b.captionBottom + 2 * b.boxY +
                ruler.lines(r.headline!!, 12 * scale, inner - 2 * b.boxX - 11 * scale - 6).coerceAtMost(3) * line(12f)
        }
        return 2 * f.padding + head + rows + agents + headline + if (f.footer) 4 + line(11f) else 0f
    }

    if (height >= GLANCE_TALL_DP) {
        val all = r.agents.size.coerceAtMost(4)
        fun tall(agents: Int, headline: Boolean) =
            GlanceFit(16, 22, if (large) 4 else 8, 6, 8, tagsFit(16), true, headline, 3, agents.coerceAtMost(all), blocks)
        val order = listOf(4, 3, 2)
        val steps = if (clear) order.map { tall(it, true) } + tall(2, false)
        // At the largest text sizes the headline shows only when nothing waits. Below them it stays, and agents 4 and 3 leave first.
        else (if (large) listOf(tall(4, true)) else order.map { tall(it, true) }) + order.map { tall(it, false) }
        steps.map { if (hasHeadline) it else it.copy(headline = false) }.firstOrNull { used(it) <= height }?.let { return it }
    }
    val wide = GlanceFit(
        16, 22, if (large) 4 else 8, if (large) 1 else 3, if (large) 5 else 8, tagsFit(16), true,
        headline = clear && hasHeadline, headlineLines = 2, agents = 0, blocks = blocks,
    )
    val tight = wide.copy(padding = 12, count = 18, ruleGap = if (large) 3 else 4, rowPadding = if (large) 0 else 1, clearPadding = 5, tags = tagsFit(12), headline = false)
    val steps = listOf(wide, wide.copy(headline = false), tight, tight.copy(tags = false), tight.copy(tags = false, footer = false))
    return steps.firstOrNull { used(it) <= height } ?: steps.last()
}
