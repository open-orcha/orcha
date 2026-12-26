package io.openorcha.mobile.widget

import android.content.Context
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import io.openorcha.mobile.R
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Builds the two Home Screen widgets for one size. Colours are resources, so the launcher picks light or dark. */
internal class WidgetViews(private val context: Context, private val now: Long = System.currentTimeMillis()) {
    private val density = context.resources.displayMetrics.density
    private val scale = widgetTextScale(context.resources.configuration.fontScale)
    private val ruler = PaintRuler(density)

    fun needs(s: WidgetState, width: Float, height: Float): RemoteViews {
        val f = fitNeeds(s, width, height, scale, ruler)
        val r = s.record
        return views(R.layout.widget_needs).apply {
            pad(R.id.widget_body, f.padding, f.padding)
            dot(r)
            text(R.id.widget_name, s.name, 12f)
            show(R.id.widget_label, f.label)
            size(R.id.widget_label, 11 * scale)
            count(r, f.count.toFloat())
            setViewPadding(R.id.widget_rule, 0, px(f.gap), 0, px(f.gap))
            text(R.id.widget_breakdown, f.breakdown, 11f)
            show(R.id.widget_others, f.others)
            text(R.id.widget_others, "+${s.others} in other workspaces", 11f)
            setContentDescription(android.R.id.background, WidgetText.smallSpoken(s))
        }
    }

    fun glance(s: WidgetState, width: Float, height: Float): RemoteViews {
        val r = s.record ?: return views(R.layout.widget_empty).apply {
            glyph(R.drawable.widget_glyph_backlog, 18f)
            size(R.id.widget_title, 13 * scale)
            size(R.id.widget_status, 11 * scale)
        }
        val f = fitGlance(r, width, height, scale, ruler)
        val outInHeader = r.signedOut && !f.footer
        val clock = android.text.format.DateFormat.getTimeFormat(context)
        val locale = context.resources.configuration.locales[0]
        return views(R.layout.widget_glance).apply {
            pad(R.id.widget_body, f.padding, f.padding)
            dot(r)
            text(R.id.widget_name, s.name, 13f)
            count(r, f.count * scale)
            // The dot is level with the name, which shares its baseline with the larger count.
            setViewPadding(R.id.widget_dot, 0, 0, 0, ((f.count * 0.244f + 13 * 0.265f) * scale * density - 3.5f * density).roundToInt())
            text(R.id.widget_label, if (outInHeader) WidgetText.SIGNED_OUT else "need you", 11f)
            setContentDescription(R.id.widget_header, WidgetText.headerSpoken(s, outInHeader))
            setViewPadding(R.id.widget_rule, 0, px(f.ruleGap), 0, 0)
            removeAllViews(R.id.widget_rows)
            fun add(row: RemoteViews) = addView(R.id.widget_rows, row)
            if (r.needsYou == 0) add(clearRow(f)) else WidgetText.needs(r).forEachIndexed { i, need ->
                if (i > 0) add(views(R.layout.widget_row_line))
                add(needRow(need, f))
            }
            if (f.agents > 0) {
                add(caption("Active work", WidgetText.activeCount(r.agents), f.blocks.captionTop, f.blocks.captionBottom))
                r.agents.sortedBy { WidgetText.agentRank(it.status) }.take(f.agents).forEach { add(agentRow(it, f)) }
            }
            if (f.headline) {
                if (f.headlineLines == 2) {
                    add(views(R.layout.widget_headline_plain).apply { text(R.id.widget_title, r.headline.orEmpty(), 12f) })
                } else {
                    add(caption("Headline · " + WidgetText.time(r.headlineAt, now, locale, clock::format), 0, f.blocks.headlineTop, f.blocks.captionBottom))
                    add(views(R.layout.widget_headline).apply {
                        pad(R.id.widget_row, f.blocks.boxX, f.blocks.boxY)
                        glyph(R.drawable.widget_glyph_sparkles, 11f)
                        text(R.id.widget_title, r.headline.orEmpty(), 12f)
                    })
                }
            }
            show(R.id.widget_footer, f.footer)
            if (f.footer) {
                val updated = WidgetText.updated(r.readAt, now, locale, clock::format)
                val inner = width - 2 * f.padding
                text(R.id.widget_footer, WidgetText.footer(s.others, r.signedOut, updated) { ruler.width(it, 11 * scale) <= inner }, 11f)
            }
        }
    }

    private fun needRow(need: WidgetText.Need, f: GlanceFit) =
        views(if (need.count == 0) R.layout.widget_row_quiet else R.layout.widget_row).apply {
            pad(R.id.widget_row, 0, f.rowPadding)
            glyph(
                if (need.count == 0) R.drawable.widget_glyph_done else when (need.kind) {
                    WidgetText.Need.Kind.Verify -> R.drawable.widget_glyph_verify
                    WidgetText.Need.Kind.Plan -> R.drawable.widget_glyph_working
                    WidgetText.Need.Kind.Request -> R.drawable.widget_glyph_blocked
                },
                13f,
            )
            text(R.id.widget_title, need.title, 12.5f)
            show(R.id.widget_tag, f.tags)
            text(R.id.widget_tag, need.kind.tag, 11f)
        }

    private fun clearRow(f: GlanceFit) = views(R.layout.widget_row_clear).apply {
        pad(R.id.widget_row, 0, f.clearPadding)
        glyph(R.drawable.widget_glyph_done, 13f)
        size(R.id.widget_title, 12.5f * scale)
    }

    private fun agentRow(a: WidgetAgent, f: GlanceFit) = views(R.layout.widget_agent).apply {
        pad(R.id.widget_row, 0, f.blocks.agentPadding)
        glyph(
            when (WidgetText.agentRank(a.status)) {
                0 -> R.drawable.widget_glyph_blocked
                1 -> R.drawable.widget_glyph_verify
                2 -> R.drawable.widget_glyph_working
                else -> R.drawable.widget_glyph_idle
            },
            13f,
        )
        text(R.id.widget_title, a.alias, 12.5f)
        text(R.id.widget_status, WidgetText.agentLabel(a.status), 11f)
        setContentDescription(R.id.widget_row, "${a.alias}, ${WidgetText.agentLabel(a.status)}")
    }

    private fun caption(title: String, count: Int, top: Int, bottom: Int) = views(R.layout.widget_caption).apply {
        setViewPadding(R.id.widget_row, 0, px(top), 0, px(bottom))
        text(R.id.widget_title, title, 11f)
        show(R.id.widget_status, count > 0)
        text(R.id.widget_status, "$count", 11f)
    }

    // ── one property each ──

    private fun views(layout: Int) = RemoteViews(context.packageName, layout)
    private fun px(dp: Int) = (dp * density).roundToInt()
    private fun RemoteViews.show(id: Int, on: Boolean) = setViewVisibility(id, if (on) View.VISIBLE else View.GONE)
    private fun RemoteViews.size(id: Int, dp: Float) = setTextViewTextSize(id, TypedValue.COMPLEX_UNIT_DIP, dp)
    private fun RemoteViews.pad(id: Int, x: Int, y: Int) = setViewPadding(id, px(x), px(y), px(x), px(y))

    private fun RemoteViews.text(id: Int, text: String, size: Float) {
        setTextViewText(id, text)
        size(id, size * scale)
    }

    private fun RemoteViews.glyph(drawable: Int, size: Float) {
        setImageViewResource(R.id.widget_glyph, drawable)
        setInt(R.id.widget_glyph, "setMaxWidth", (size * scale * density).roundToInt())
        setInt(R.id.widget_glyph, "setMaxHeight", (size * scale * density).roundToInt())
    }

    private fun RemoteViews.dot(r: WidgetRecord?) = setImageViewResource(
        R.id.widget_dot,
        when (WidgetText.dot(r)) {
            WidgetText.Dot.None -> R.drawable.widget_dot_none
            WidgetText.Dot.Red -> R.drawable.widget_dot_red
            WidgetText.Dot.Amber -> R.drawable.widget_dot_amber
            WidgetText.Dot.Green -> R.drawable.widget_dot_green
        },
    )

    /** Two texts, one of them hidden: a colour that follows light and dark can only be set in the layout before Android 12. */
    private fun RemoteViews.count(r: WidgetRecord?, size: Float) {
        val live = r != null && r.needsYou > 0 && !r.signedOut
        for ((id, on) in listOf(R.id.widget_count to live, R.id.widget_count_quiet to !live)) {
            show(id, on)
            setTextViewText(id, "${r?.needsYou ?: 0}")
            size(id, size)
        }
    }
}

/** Measures with the medium weight: the regular one is never wider. */
internal class PaintRuler(private val density: Float) : TextRuler {
    private val paint = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) }

    /** `density` alone is the field of [TextPaint], which is 1. */
    private fun at(size: Float) = paint.apply { textSize = size * this@PaintRuler.density }
    override fun width(text: String, size: Float): Float = ceil(at(size).measureText(text)) / density
    override fun lineHeight(size: Float): Float = at(size).fontMetricsInt.let { it.descent - it.ascent } / density
    override fun lines(text: String, size: Float, width: Float): Int =
        StaticLayout.Builder.obtain(text, 0, text.length, at(size), (width * density).toInt().coerceAtLeast(1))
            .setIncludePad(false)
            .setBreakStrategy(Layout.BREAK_STRATEGY_HIGH_QUALITY)
            .build().lineCount
}
