package com.example.screentranslator

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Typeface
import java.io.File

/** How translated text is drawn. A null colour means "automatic" (match the original). */
data class Style(val textColor: Int?, val bgColor: Int?, val typeface: Typeface, val sizeScale: Float)

object Prefs {
    const val TARGET = "target"
    const val LIVE = "live"
    const val TEXT_CUSTOM = "text_custom"
    const val TEXT_COLOR = "text_color"
    const val BG_CUSTOM = "bg_custom"
    const val BG_COLOR = "bg_color"
    const val BG_ALPHA = "bg_alpha"
    const val FONT = "font"
    const val BOLD = "bold"
    const val ITALIC = "italic"
    const val SIZE_PCT = "size_pct"
    const val FONT_NAME = "font_name"
    const val THEME = "theme"          // 0 system, 1 light, 2 dark
    const val FIRST_RUN_DONE = "first_run_done"
    const val AUTO_UPDATE = "auto_update"
    /** Bumped when a text-script pack is installed so the service reloads its recognisers. */
    const val SCRIPTS_REV = "scripts_rev"

    /** Label to Typeface family name. "file" is a user-imported font. */
    val FONTS = listOf(
        "Sans" to "sans-serif",
        "Sans light" to "sans-serif-light",
        "Sans medium" to "sans-serif-medium",
        "Condensed" to "sans-serif-condensed",
        "Serif" to "serif",
        "Monospace" to "monospace",
        "Casual" to "casual",
        "Cursive" to "cursive",
    )

    fun sp(c: Context): SharedPreferences = c.getSharedPreferences("screen_translator", Context.MODE_PRIVATE)

    fun fontFile(c: Context) = File(c.filesDir, "custom_font")

    fun style(c: Context): Style {
        val p = sp(c)
        val text = if (p.getBoolean(TEXT_CUSTOM, false)) p.getInt(TEXT_COLOR, 0xFFFFE066.toInt()) else null
        val bg = if (p.getBoolean(BG_CUSTOM, false)) {
            (p.getInt(BG_COLOR, 0xFF000000.toInt()) and 0xFFFFFF) or (p.getInt(BG_ALPHA, 230) shl 24)
        } else null
        return Style(text, bg, typeface(c), p.getInt(SIZE_PCT, 100) / 100f)
    }

    fun typeface(c: Context): Typeface {
        val p = sp(c)
        val family = p.getString(FONT, "sans-serif") ?: "sans-serif"
        val base = if (family == "file") {
            fontFile(c).takeIf { it.exists() }
                ?.let { runCatching { Typeface.createFromFile(it) }.getOrNull() }
                ?: Typeface.DEFAULT
        } else Typeface.create(family, Typeface.NORMAL)
        val flags = (if (p.getBoolean(BOLD, false)) Typeface.BOLD else 0) or
            (if (p.getBoolean(ITALIC, false)) Typeface.ITALIC else 0)
        return Typeface.create(base, flags)
    }
}
