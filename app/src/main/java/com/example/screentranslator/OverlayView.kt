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

    private class Item(
        val orig: RectF, val rect: RectF, val layout: StaticLayout?, val cover: Int, val highlight: Int?,
        val glyphs: List<String> = emptyList(), val rows: Int = 0, val cell: Float = 0f, val fg: Int = 0,
    )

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
            // Tall narrow box = vertical writing. In standard layout the translation goes horizontal, as whole words.
            if (style.vertical && b.text.isNotEmpty()) placeVertical(b.text, r, b.bg)?.let { return@map it }
            val vertical = style.standard && b.text.isNotEmpty() && r.height() > 1.6f * r.width()
            val (layout, rect) = if (vertical) placeWide(b.text, r, style.textColor) else place(b.text, r, style.textColor)
            Item(RectF(r), rect, layout, b.bg, style.highlight)
        }
        invalidate()
    }

    /** Fits the translation into the original box, then applies the user's size scale. */
    private fun place(text: String, r: RectF, fg: Int): Pair<StaticLayout, RectF> {
        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = fg; typeface = this@OverlayView.style.typeface }
        val w = max(1, (r.width() - 4 * d).toInt())
        val maxPx = style.maxSizePx
        val floor = min(9 * d, maxPx)
        var size = min(r.height(), maxPx)
        var fitted: StaticLayout? = null
        while (size > floor) {
            tp.textSize = size
            val l = build(text, tp, w, Int.MAX_VALUE)
            if (l.height <= r.height() && wordsFit(text, tp, w)) { fitted = l; break }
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
        val h = max(r.height(), layout.height + 2 * d)
        return layout to RectF(r.left, r.centerY() - h / 2, r.right, r.centerY() + h / 2)
    }

    /** Vertical writing (Chinese / Japanese): characters top to bottom, columns right to left. */
    private fun placeVertical(text: String, r: RectF, cover: Int): Item? {
        val sw = resources.displayMetrics.widthPixels.toFloat()
        val sh = resources.displayMetrics.heightPixels.toFloat()
        val glyphs = ArrayList<String>()
        text.codePoints().forEach { if (!Character.isWhitespace(it)) glyphs += String(Character.toChars(it)) }
        if (glyphs.isEmpty()) return null
        var cell = min(style.maxSizePx, 18 * d) * 1.1f
        val floorCell = min(9 * d, style.maxSizePx) * 1.1f
        val maxH = min(sh * 0.6f, max(r.height(), 8 * cell))
        val maxW = min(sw * 0.5f, max(r.width() * 3f, 6 * cell))
        var rows: Int
        var cols: Int
        while (true) {
            rows = max(1, (maxH / cell).toInt())
            cols = (glyphs.size + rows - 1) / rows
            if (cols * cell <= maxW || cell <= floorCell) break
            cell = max(floorCell, cell - d)
        }
        if (cols * cell > maxW + 0.5f) return null // won't fit even at the smallest size: fall back to fitting the box
        rows = min(rows, glyphs.size)
        val bw = cols * cell + 4 * d
        val bh = rows * cell + 2 * d
        val left = (r.centerX() - bw / 2).coerceIn(0f, max(0f, sw - bw))
        val top = (r.centerY() - bh / 2).coerceIn(0f, max(0f, sh - bh))
        return Item(RectF(r), RectF(left, top, left + bw, top + bh), null, cover, style.highlight, glyphs, rows, cell, style.textColor)
    }

    /** Horizontal layout for a tall narrow (vertical-writing) box, centred on it and kept on screen. */
    private fun placeWide(text: String, r: RectF, fg: Int): Pair<StaticLayout, RectF> {
        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = fg; typeface = this@OverlayView.style.typeface }
        val sw = resources.displayMetrics.widthPixels.toFloat()
        val sh = resources.displayMetrics.heightPixels.toFloat()
        val w = max(1, (min(sw * 0.7f, max(r.width() * 5f, 160 * d)) - 4 * d).toInt())
        val floor = min(9 * d, style.maxSizePx)
        val allowed = max(r.height() * 1.2f, 40 * d)
        var size = min(style.maxSizePx, 18 * d)
        var layout: StaticLayout
        while (true) {
            tp.textSize = size
            layout = build(text, tp, w, Int.MAX_VALUE)
            if ((layout.height <= allowed && wordsFit(text, tp, w)) || size <= floor) break
            size = max(floor, size - d)
        }
        val bw = layout.width + 4 * d
        val bh = layout.height + 2 * d
        val left = (r.centerX() - bw / 2).coerceIn(0f, max(0f, sw - bw))
        val top = (r.centerY() - bh / 2).coerceIn(0f, max(0f, sh - bh))
        return layout to RectF(left, top, left + bw, top + bh)
    }

    /** With forced formatting, no word may be broken across lines. */
    private fun wordsFit(text: String, tp: TextPaint, w: Int): Boolean =
        !style.standard || text.split(Regex("\\s+")).all { tp.measureText(it) <= w }

    private fun build(text: String, tp: TextPaint, w: Int, maxLines: Int): StaticLayout =
        StaticLayout.Builder.obtain(text, 0, text.length, tp, w)
            .setTextDirection(
                if (!style.standard) android.text.TextDirectionHeuristics.FIRSTSTRONG_LTR
                else if (style.rtl) android.text.TextDirectionHeuristics.RTL else android.text.TextDirectionHeuristics.LTR
            )
            .setBreakStrategy(android.text.Layout.BREAK_STRATEGY_HIGH_QUALITY)
            .setHyphenationFrequency(android.text.Layout.HYPHENATION_FREQUENCY_NONE)
            .setMaxLines(maxLines)
            .setEllipsize(TextUtils.TruncateAt.END)
            .build()

    private val glyphPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }

    private fun drawVertical(canvas: Canvas, item: Item) {
        glyphPaint.color = item.fg
        glyphPaint.typeface = style.typeface
        glyphPaint.textSize = item.cell / 1.1f
        val fm = glyphPaint.fontMetrics
        val baseOffset = (item.cell - (fm.descent - fm.ascent)) / 2f - fm.ascent
        val right = item.rect.right - 2 * d
        item.glyphs.forEachIndexed { i, g ->
            val col = i / item.rows       // column 0 is the rightmost
            val row = i % item.rows
            var cx = right - col * item.cell - item.cell / 2f
            var cy = item.rect.top + d + row * item.cell + baseOffset
            if (g in "、。，．,.") { cx += item.cell * 0.28f; cy -= item.cell * 0.3f } // punctuation sits top right in vertical text
            canvas.drawText(g, cx, cy, glyphPaint)
        }
    }

    override fun onDraw(canvas: Canvas) {
        canvas.translate(offX, offY)
        for (item in items) {
            // Cover the original text with its own background, then lay the highlight on top.
            bgPaint.color = item.cover
            canvas.drawRoundRect(item.orig, 4 * d, 4 * d, bgPaint)
            if (item.rect != item.orig) canvas.drawRoundRect(item.rect, 4 * d, 4 * d, bgPaint)
            item.highlight?.let {
                bgPaint.color = it
                canvas.drawRoundRect(item.rect, 4 * d, 4 * d, bgPaint)
            }
            if (item.layout != null) {
                canvas.save()
                canvas.translate(
                    item.rect.left + 2 * d,
                    item.rect.top + (item.rect.height() - item.layout.height) / 2f
                )
                item.layout.draw(canvas)
                canvas.restore()
            } else if (item.glyphs.isNotEmpty()) drawVertical(canvas, item)
        }
    }
}
