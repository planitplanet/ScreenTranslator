package com.example.screentranslator

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.view.View
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView

/** Small colour picker: preset swatches plus red/green/blue sliders. */
object ColorPicker {

    private val PRESETS = intArrayOf(
        0xFFFFFFFF.toInt(), 0xFF000000.toInt(), 0xFFFFE066.toInt(), 0xFFFFB347.toInt(),
        0xFF7CF29C.toInt(), 0xFF66D9FF.toInt(), 0xFFFF7A90.toInt(), 0xFFC792EA.toInt(),
    )

    fun show(ctx: Context, initial: Int, onPick: (Int) -> Unit) {
        val d = ctx.resources.displayMetrics.density
        fun dp(n: Int) = (n * d).toInt()
        var color = initial or 0xFF000000.toInt()

        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), 0)
        }
        val preview = View(ctx).apply { layoutParams = LinearLayout.LayoutParams(-1, dp(56)) }
        col.addView(preview)

        val bars = ArrayList<SeekBar>()
        var updating = false
        fun apply(c: Int, fromBars: Boolean) {
            color = c or 0xFF000000.toInt()
            preview.setBackgroundColor(color)
            if (!fromBars) {
                updating = true
                bars[0].progress = Color.red(color)
                bars[1].progress = Color.green(color)
                bars[2].progress = Color.blue(color)
                updating = false
            }
        }

        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(12), 0, dp(4))
        }
        for (p in PRESETS) {
            row.addView(View(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(0, dp(32), 1f).apply { setMargins(dp(2), 0, dp(2), 0) }
                setBackgroundColor(p)
                setOnClickListener { apply(p, false) }
            })
        }
        col.addView(row)

        for ((name, channel) in listOf("Red" to 0, "Green" to 1, "Blue" to 2)) {
            col.addView(TextView(ctx).apply { text = name; textSize = 12f })
            val bar = SeekBar(ctx).apply {
                max = 255
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar?, p: Int, user: Boolean) {
                        if (updating) return
                        apply(Color.rgb(bars[0].progress, bars[1].progress, bars[2].progress), true)
                    }
                    override fun onStartTrackingTouch(s: SeekBar?) {}
                    override fun onStopTrackingTouch(s: SeekBar?) {}
                })
            }
            bars.add(bar)
            col.addView(bar)
        }
        apply(color, false)

        AlertDialog.Builder(ctx)
            .setTitle("Pick a colour")
            .setView(col)
            .setPositiveButton("OK") { _, _ -> onPick(color) }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
