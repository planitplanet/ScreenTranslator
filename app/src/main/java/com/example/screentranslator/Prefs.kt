package com.example.screentranslator

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Typeface
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** How translated text is drawn. [highlight] is a colour block behind the text (null = off). */
data class Style(val textColor: Int, val highlight: Int?, val typeface: Typeface, val maxSizePx: Float,
                 val standard: Boolean = false, val rtl: Boolean = false, val vertical: Boolean = false)

object Prefs {
    const val TARGET = "target"
    const val LIVE = "live"
    const val TEXT_COLOR = "text_color"
    const val HL_ON = "hl_on"
    const val HL_COLOR = "hl_color"
    const val HL_ALPHA = "hl_alpha"
    const val FONT = "font"            // file name in the fonts folder, "" = phone default
    const val BOLD = "bold"
    const val ITALIC = "italic"
    const val VERT = "vertical_cjk"    // Chinese / Japanese targets: columns top to bottom, right to left
    const val FORCE_STD = "force_std"  // lay the translation out in the target language's normal reading direction, as whole words
    const val SIZE_PT = "size_pt"      // largest text size in points (like a Google Doc); text still shrinks to fit its box
    const val DEFAULT_PT = 12
    const val PRESETS = "presets"
    const val ENABLED = "enabled"              // master switch; swiping the notification away turns it off
    const val ACTIVE_PACKS = "active_packs"    // comma-separated source languages, e.g. "ja,zh"
    const val DOWNLOADED = "downloaded_langs"  // comma-separated languages whose model is on the phone
    const val CUR_LOOK = "cur_look"            // name of the look preset last applied
    const val THEME = "theme"          // 0 system, 1 light, 2 dark
    const val FIRST_RUN_DONE = "first_run_done"
    const val AUTO_UPDATE = "auto_update"
    const val MODE = "mode"                    // 0 on touch, 1 repeating, 2 per screenshot (button)
    const val BTN_X = "btn_x"
    const val BTN_Y = "btn_y"
    const val MOTION_FPS = "motion_fps"        // 0 = hide while scrolling, else follow the page at this many updates/second
    /** Bumped when a text-script pack is installed so the service reloads its recognisers. */
    const val SCRIPTS_REV = "scripts_rev"

    const val DEFAULT_TEXT = 0xFFFFFFFF.toInt()
    const val DEFAULT_HL = 0xFF000000.toInt()

    fun sp(c: Context): SharedPreferences = c.getSharedPreferences("screen_translator", Context.MODE_PRIVATE)

    // ---- fonts (only ones the user imported)

    fun fontsDir(c: Context): File = File(c.filesDir, "fonts").also { it.mkdirs() }

    fun fonts(c: Context): List<File> =
        fontsDir(c).listFiles()?.filter { it.isFile }?.sortedBy { it.name.lowercase() } ?: emptyList()

    fun typeface(c: Context): Typeface {
        val p = sp(c)
        val name = p.getString(FONT, "") ?: ""
        val base = if (name.isNotEmpty()) {
            File(fontsDir(c), name).takeIf { it.exists() }
                ?.let { runCatching { Typeface.createFromFile(it) }.getOrNull() }
                ?: Typeface.DEFAULT
        } else Typeface.DEFAULT
        val flags = (if (p.getBoolean(BOLD, false)) Typeface.BOLD else 0) or
            (if (p.getBoolean(ITALIC, false)) Typeface.ITALIC else 0)
        return Typeface.create(base, flags)
    }

    fun style(c: Context): Style {
        val p = sp(c)
        val hl = if (p.getBoolean(HL_ON, true)) {
            (p.getInt(HL_COLOR, DEFAULT_HL) and 0xFFFFFF) or (p.getInt(HL_ALPHA, 230) shl 24)
        } else null
        return Style(p.getInt(TEXT_COLOR, DEFAULT_TEXT), hl, typeface(c), android.util.TypedValue.applyDimension(
            android.util.TypedValue.COMPLEX_UNIT_PT, p.getInt(SIZE_PT, DEFAULT_PT).toFloat(), c.resources.displayMetrics),
            p.getBoolean(FORCE_STD, true), (p.getString(TARGET, "en") ?: "en") in setOf("ar", "he", "fa", "ur"),
            p.getBoolean(VERT, false) && (p.getString(TARGET, "en") ?: "en") in setOf("ja", "zh"))
    }

    // ---- presets (text colour, size, font, bold/italic, highlight)

    fun presets(c: Context): List<JSONObject> {
        val arr = runCatching { JSONArray(sp(c).getString(PRESETS, "[]")) }.getOrDefault(JSONArray())
        return (0 until arr.length()).map { arr.getJSONObject(it) }
    }

    private fun writePresets(c: Context, list: List<JSONObject>) {
        val arr = JSONArray()
        list.forEach { arr.put(it) }
        sp(c).edit().putString(PRESETS, arr.toString()).apply()
    }

    fun savePreset(c: Context, name: String) {
        val p = sp(c)
        val o = JSONObject()
            .put("name", name)
            .put("text", p.getInt(TEXT_COLOR, DEFAULT_TEXT))
            .put("sizePt", p.getInt(SIZE_PT, DEFAULT_PT))
            .put("font", p.getString(FONT, "") ?: "")
            .put("bold", p.getBoolean(BOLD, false))
            .put("italic", p.getBoolean(ITALIC, false))
            .put("hlOn", p.getBoolean(HL_ON, true))
            .put("hlColor", p.getInt(HL_COLOR, DEFAULT_HL))
            .put("hlAlpha", p.getInt(HL_ALPHA, 230))
        writePresets(c, presets(c).filter { it.getString("name") != name } + o)
        p.edit().putString(CUR_LOOK, name).apply()
    }

    fun applyPreset(c: Context, o: JSONObject) {
        sp(c).edit()
            .putInt(TEXT_COLOR, o.optInt("text", DEFAULT_TEXT))
            .putInt(SIZE_PT, o.optInt("sizePt", o.optInt("size", 100) * DEFAULT_PT / 100)) // old presets were percentages
            .putString(FONT, o.optString("font", ""))
            .putBoolean(BOLD, o.optBoolean("bold", false))
            .putBoolean(ITALIC, o.optBoolean("italic", false))
            .putBoolean(HL_ON, o.optBoolean("hlOn", true))
            .putInt(HL_COLOR, o.optInt("hlColor", DEFAULT_HL))
            .putInt(HL_ALPHA, o.optInt("hlAlpha", 230))
            .putString(CUR_LOOK, o.optString("name", ""))
            .apply()
    }

    fun deletePreset(c: Context, name: String) = writePresets(c, presets(c).filter { it.getString("name") != name })

    // ---- language packs: which source languages are active

    fun activePacks(c: Context): Set<String> =
        (sp(c).getString(ACTIVE_PACKS, "ja,zh") ?: "").split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()

    fun setActivePacks(c: Context, langs: Set<String>) {
        sp(c).edit().putString(ACTIVE_PACKS, langs.sorted().joinToString(",")).apply()
    }

    /** Source languages the user can pick as the pack (downloaded, English excluded), Japanese and Chinese first. */
    fun packChoices(c: Context): List<String> {
        val got = (sp(c).getString(DOWNLOADED, "ja,zh") ?: "").split(',').map { it.trim() }.filter { it.isNotEmpty() && it != "en" }
        return got.sortedBy { listOf("ja", "zh").indexOf(it).let { i -> if (i < 0) 99 else i } }
    }

    fun setDownloaded(c: Context, langs: Set<String>) {
        sp(c).edit().putString(DOWNLOADED, langs.sorted().joinToString(",")).apply()
    }

    /** Trigger mode. Older installs migrate from the old Live switch (off = per screenshot). */
    fun mode(sp: SharedPreferences): Int = sp.getInt(MODE, if (sp.getBoolean(LIVE, true)) 0 else 2)

    /** Every rate that fits the screen's refresh evenly (so updates land on real frames), plus 0 = hide. */
    fun motionStops(hz: Int): List<Int> = listOf(0) + (1..30).filter { hz % it == 0 }

    /** The one pack the main screen and notification choose. */
    fun selectPack(c: Context, lang: String) = setActivePacks(c, setOf(lang))
}
