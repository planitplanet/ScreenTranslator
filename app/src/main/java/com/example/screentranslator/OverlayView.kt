package com.example.screentranslator

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.view.View
import kotlin.math.max
import kotlin.math.min

/** Full-screen, touch-transparent view that paints translated text over the original text. */
class OverlayView(ctx: Context) : View(ctx) {

    private class Item(val rect: RectF, val layout: StaticLayout, val cover: Int, val highlight: Int?)

    private var blocks: List<TBlock> = emptyList()
    private var sx = 1f
    private var sy = 1f
    private var style = Style(0xFFFFFFFF.toInt(), null, android.graphics.Typeface.DEFAULT, 1f)
    private var items: List<Item> = emptyList()
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val d = resources.displayMetrics.density

    private var offX = 0f
    private var offY = 0f

    val hasContent: Boolean get() = blocks.isNotEmpty()

    fun setBlocks(blocks: List<TBlock>, sx: Float, sy: Float, style: Style) {
        this.blocks = blocks
        this.sx = sx
        this.sy = sy
        this.style = style
        offX = 0f; offY = 0f
        rebuild()
    }

    /** Slide everything by a few pixels (page scrolling) without re-reading the screen. */
    fun shiftBy(dx: Float, dy: Float) {
        offX += dx; offY += dy
        invalidate()
    }

    /** Re-style what is already on screen (user changed colour or font). */
    fun setStyle(style: Style) {
        this.style = style
        rebuild()
    }

    fun clear() {
        blocks = emptyList()
        items = emptyList()
        offX = 0f; offY = 0f
        invalidate()
    }

    private fun rebuild() {
        items = blocks.map { b ->
            val r = RectF(b.rect.left * sx, b.rect.top * sy, b.rect.right * sx, b.rect.bottom * sy)
            r.inset(-2f * d, -1f * d)
            val (layout, rect) = place(b.text, r, style.textColor)
            Item(rect, layout, b.bg, style.highlight)
        }
        invalidate()
    }

    /** Fits the translation into the original box, then applies the user's size scale. */
    private fun place(text: String, r: RectF, fg: Int): Pair<StaticLayout, RectF> {
        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = fg; typeface = this@OverlayView.style.typeface }
        val w = max(1, (r.width() - 4 * d).toInt())
        val floor = 9 * d
        var size = min(r.height(), 28 * d)
        var fitted: StaticLayout? = null
        while (size > floor) {
            tp.textSize = size
            val l = build(text, tp, w, Int.MAX_VALUE)
            if (l.height <= r.height()) { fitted = l; break }
            size -= d
        }
        var layout = fitted ?: run {
            size = floor
            tp.textSize = floor
            val l = build(text, tp, w, Int.MAX_VALUE)
            if (l.height <= r.height()) l else {
                val perLine = l.height / l.lineCount.toFloat()
                build(text, tp, w, max(1, (r.height() / perLine).toInt()))
            }
        }
        val scale = style.sizeScale
        if (scale != 1f) {
            tp.textSize = size * scale
            layout = build(text, tp, w, Int.MAX_VALUE)
        }
        // Bigger text may need a taller box: grow it around the original centre.
        val h = max(r.height(), layout.height + 2 * d)
        return layout to RectF(r.left, r.centerY() - h / 2, r.right, r.centerY() + h / 2)
    }

    private fun build(text: String, tp: TextPaint, w: Int, maxLines: Int): StaticLayout =
        StaticLayout.Builder.obtain(text, 0, text.length, tp, w)
            .setMaxLines(maxLines)
            .setEllipsize(TextUtils.TruncateAt.END)
            .build()

    override fun onDraw(canvas: Canvas) {
        canvas.translate(offX, offY)
        for (item in items) {
            // Cover the original text with its own background, then lay the highlight on top.
            bgPaint.color = item.cover
            canvas.drawRoundRect(item.rect, 4 * d, 4 * d, bgPaint)
            item.highlight?.let {
                bgPaint.color = it
                canvas.drawRoundRect(item.rect, 4 * d, 4 * d, bgPaint)
            }
            canvas.save()
            canvas.translate(
                item.rect.left + 2 * d,
                item.rect.top + (item.rect.height() - item.layout.height) / 2f
            )
            item.layout.draw(canvas)
            canvas.restore()
        }
    }
}
