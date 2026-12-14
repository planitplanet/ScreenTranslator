package com.example.screentranslator

import android.Manifest
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.provider.Settings
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.io.File
import java.util.Locale

class MainActivity : ComponentActivity() {

    private companion object {
        const val SAMPLE_JA = "今日はとても良い天気ですね。散歩に行きませんか。"
        const val SAMPLE_ZH = "今天天气很好，我们一起去散步吧。"
    }

    private val p by lazy { Prefs.sp(this) }
    private val tags: List<String> = TranslateLanguage.getAllLanguages().sortedBy { label(it) }

    private lateinit var serviceStatus: TextView
    private lateinit var demoStatus: TextView
    private lateinit var updateStatus: TextView
    private lateinit var previewOriginal: TextView
    private lateinit var previewTranslated: TextView
    private lateinit var textColorBtn: Button
    private lateinit var hlColorBtn: Button
    private lateinit var fontSpinner: Spinner
    private lateinit var deleteFontBtn: Button
    private var previewJob: Job? = null

    private val notifPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private val fontPicker =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@registerForActivityResult
            val name = contentResolver.query(uri, null, null, null, null)?.use { c ->
                val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (c.moveToFirst() && i >= 0) c.getString(i) else null
            }?.replace(Regex("[^A-Za-z0-9._ -]"), "_") ?: "font-${System.currentTimeMillis()}.ttf"
            val out = File(Prefs.fontsDir(this), name)
            val ok = runCatching {
                contentResolver.openInputStream(uri)!!.use { i -> out.outputStream().use { o -> i.copyTo(o) } }
                Typeface.createFromFile(out) // throws if it isn't a font
                true
            }.getOrDefault(false)
            if (ok) {
                p.edit().putString(Prefs.FONT, name).apply()
                setupFontSpinner()
                updatePreview()
            } else {
                out.delete()
                Toast.makeText(this, "That file isn't a usable font (use .ttf or .otf).", Toast.LENGTH_LONG).show()
            }
        }

    private fun label(tag: String): String =
        Locale.forLanguageTag(tag).getDisplayName(Locale.getDefault())
            .replaceFirstChar { it.uppercase() } + " ($tag)"

    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()

    private fun heading(t: String) = TextView(this).apply {
        text = t
        textSize = 13f
        setTextColor(Ui.accent(this@MainActivity))
        setTypeface(typeface, Typeface.BOLD)
        setPadding(0, dp(24), 0, dp(6))
    }

    private fun body(t: String, size: Float = 14f, muted: Boolean = false) = TextView(this).apply {
        text = t
        textSize = size
        setTextColor(if (muted) Ui.muted(this@MainActivity) else Ui.fg(this@MainActivity))
        setPadding(0, dp(2), 0, dp(2))
    }

    private fun check(t: String, key: String, def: Boolean, after: (Boolean) -> Unit = {}) = CheckBox(this).apply {
        text = t
        setTextColor(Ui.fg(this@MainActivity))
        isChecked = p.getBoolean(key, def)
        setOnCheckedChangeListener { _, c -> p.edit().putBoolean(key, c).apply(); after(c) }
    }

    private fun slider(label: String, key: String, min: Int, max: Int, def: Int, fmt: (Int) -> String): LinearLayout {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val text = body("", 12f, true)
        fun show(v: Int) { text.text = "$label: ${fmt(v)}" }
        show(p.getInt(key, def))
        box.addView(text)
        box.addView(SeekBar(this).apply {
            this.max = max - min
            progress = p.getInt(key, def) - min
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, v: Int, user: Boolean) {
                    show(v + min)
                    if (user) { p.edit().putInt(key, v + min).apply(); updatePreview() }
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        })
        return box
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        Ui.apply(this)
        super.onCreate(savedInstanceState)

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(36), dp(24), dp(32))
        }

        col.addView(body("Screen Translator", 28f).apply { setTypeface(typeface, Typeface.BOLD) })
        col.addView(body("Translates foreign text right where you're reading it, on top of the original. All on your phone.", muted = true))

        // ---- 1 turn on
        col.addView(heading("1 · TURN ON"))
        serviceStatus = body("", 15f)
        col.addView(serviceStatus)
        col.addView(Button(this).apply {
            text = "Open Accessibility settings"
            setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        })
        col.addView(Switch(this).apply {
            text = "Translation on"
            textSize = 16f
            setTextColor(Ui.fg(this@MainActivity))
            isChecked = p.getBoolean(Prefs.ENABLED, true)
            setPadding(0, dp(12), 0, dp(4))
            setOnCheckedChangeListener { _, on -> p.edit().putBoolean(Prefs.ENABLED, on).apply() }
        })
        col.addView(body("Swiping the notification away turns this off. Switch it back on here.", 12f, true))

        // ---- 2 translate (language, live, packs)
        col.addView(heading("2 · TRANSLATE"))
        col.addView(body("Translate into (source language is detected automatically)", 12f, true))
        col.addView(Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, tags.map { label(it) })
            val saved = p.getString(Prefs.TARGET, null) ?: "en"
            setSelection(tags.indexOf(saved).coerceAtLeast(0))
            if (p.getString(Prefs.TARGET, null) == null) p.edit().putString(Prefs.TARGET, "en").apply()
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(a: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                    if (p.getString(Prefs.TARGET, null) != tags[pos]) {
                        p.edit().putString(Prefs.TARGET, tags[pos]).apply()
                        refreshPreviewTranslation()
                    }
                }
                override fun onNothingSelected(a: AdapterView<*>?) {}
            }
        })
        col.addView(Switch(this).apply {
            text = "Live translation"
            textSize = 16f
            setTextColor(Ui.fg(this@MainActivity))
            isChecked = p.getBoolean(Prefs.LIVE, true)
            setPadding(0, dp(12), 0, dp(4))
            setOnCheckedChangeListener { _, on -> p.edit().putBoolean(Prefs.LIVE, on).apply() }
        })
        col.addView(body("On: translates as the screen changes. Off: only when you tap Translate in the notification.", 12f, true))

        demoStatus = body(
            if (p.getBoolean(Prefs.FIRST_RUN_DONE, false)) "✓ Demo ready: Chinese and Japanese are installed." else "",
            13f
        )
        col.addView(demoStatus)
        col.addView(Button(this).apply {
            text = "Language packs"
            setOnClickListener { startActivity(Intent(this@MainActivity, LanguagesActivity::class.java)) }
        })
        col.addView(body("Pick the languages to translate (about 30 MB each). Only text in an active pack is translated. After downloading, everything works offline.", 12f, true))

        // ---- 3 look
        col.addView(heading("3 · LOOK"))
        col.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFFF1F1F1.toInt()) // stands in for the page being translated
            setPadding(dp(16), dp(14), dp(16), dp(16))
            previewOriginal = TextView(this@MainActivity).apply {
                textSize = 16f
                setTextColor(0xFF555555.toInt())
            }
            previewTranslated = TextView(this@MainActivity).apply {
                setPadding(dp(8), dp(6), dp(8), dp(6))
            }
            addView(previewOriginal)
            addView(previewTranslated, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(10) })
        })
        col.addView(body("Live preview: a Japanese or Chinese sentence translated with your settings.", 12f, true))

        // presets
        col.addView(body("Presets", 12f, true).apply { setPadding(0, dp(12), 0, 0) })
        val presets = Prefs.presets(this)
        col.addView(Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                listOf("Choose a preset…") + presets.map { it.getString("name") }
            )
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(a: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                    if (pos == 0) return
                    Prefs.applyPreset(this@MainActivity, presets[pos - 1])
                    recreate()
                }
                override fun onNothingSelected(a: AdapterView<*>?) {}
            }
        })
        val presetRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        presetRow.addView(Button(this).apply {
            text = "Save current look"
            setOnClickListener { askPresetName() }
        })
        presetRow.addView(Button(this).apply {
            text = "Delete preset"
            setOnClickListener { askDeletePreset() }
        })
        col.addView(presetRow)

        // text colour
        textColorBtn = Button(this).apply {
            setOnClickListener {
                ColorPicker.show(this@MainActivity, p.getInt(Prefs.TEXT_COLOR, Prefs.DEFAULT_TEXT)) { c ->
                    p.edit().putInt(Prefs.TEXT_COLOR, c).apply()
                    updatePreview()
                }
            }
        }
        col.addView(textColorBtn)

        // font: imported fonts only
        col.addView(body("Font", 12f, true))
        fontSpinner = Spinner(this)
        col.addView(fontSpinner)
        val fontRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fontRow.addView(Button(this).apply {
            text = "Import font (.ttf / .otf)"
            setOnClickListener { fontPicker.launch(arrayOf("*/*")) }
        })
        deleteFontBtn = Button(this).apply {
            text = "Remove"
            setOnClickListener {
                val name = p.getString(Prefs.FONT, "") ?: ""
                if (name.isNotEmpty()) {
                    File(Prefs.fontsDir(this@MainActivity), name).delete()
                    p.edit().putString(Prefs.FONT, "").apply()
                    setupFontSpinner()
                    updatePreview()
                }
            }
        }
        fontRow.addView(deleteFontBtn)
        col.addView(fontRow)
        setupFontSpinner()

        // size, bold, italic
        col.addView(slider("Text size", Prefs.SIZE_PCT, 50, 150, 100) { "$it%" })
        val styleRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        styleRow.addView(check("Bold", Prefs.BOLD, false) { updatePreview() })
        styleRow.addView(check("Italic", Prefs.ITALIC, false) { updatePreview() }.apply { setPadding(dp(16), 0, 0, 0) })
        col.addView(styleRow)

        // highlight
        col.addView(check("Highlight behind the text", Prefs.HL_ON, true) { updatePreview() }.apply { setPadding(0, dp(12), 0, 0) })
        hlColorBtn = Button(this).apply {
            setOnClickListener {
                ColorPicker.show(this@MainActivity, p.getInt(Prefs.HL_COLOR, Prefs.DEFAULT_HL)) { c ->
                    p.edit().putInt(Prefs.HL_COLOR, c).putBoolean(Prefs.HL_ON, true).apply()
                    updatePreview()
                }
            }
        }
        col.addView(hlColorBtn)
        col.addView(slider("Highlight opacity", Prefs.HL_ALPHA, 0, 255, 230) { "${it * 100 / 255}%" })

        // ---- app
        col.addView(heading("APP"))
        col.addView(body("Theme", 12f, true))
        col.addView(Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, listOf("Follow system", "Light", "Dark"))
            setSelection(p.getInt(Prefs.THEME, 0))
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(a: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                    if (p.getInt(Prefs.THEME, 0) != pos) {
                        p.edit().putInt(Prefs.THEME, pos).apply()
                        recreate()
                    }
                }
                override fun onNothingSelected(a: AdapterView<*>?) {}
            }
        })
        col.addView(Switch(this).apply {
            text = "Update automatically"
            textSize = 16f
            setTextColor(Ui.fg(this@MainActivity))
            isChecked = p.getBoolean(Prefs.AUTO_UPDATE, true)
            setPadding(0, dp(16), 0, dp(4))
            setOnCheckedChangeListener { _, on ->
                p.edit().putBoolean(Prefs.AUTO_UPDATE, on).apply()
                if (on && Updater.enabled) ensureInstallPermission()
            }
        })
        updateStatus = body(
            "Version ${BuildConfig.VERSION_NAME}" + if (Updater.enabled) "" else " · updates work in the build made by GitHub",
            12f, true
        )
        col.addView(updateStatus)
        col.addView(Button(this).apply {
            text = "Check for updates"
            setOnClickListener { checkUpdates() }
        })

        setContentView(ScrollView(this).apply {
            setBackgroundColor(Ui.bg(this@MainActivity))
            addView(col)
        })
        updatePreview()
        refreshPreviewTranslation()

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)

        Packs.setupDemo(this) { msg ->
            demoStatus.text = msg
            if (msg.startsWith("✓")) refreshPreviewTranslation()
        }
    }

    override fun onResume() {
        super.onResume()
        val on = isServiceEnabled()
        serviceStatus.text = if (on) "✓ Running. Open any app; controls are in your notifications." else "Not on yet. Enable it in Accessibility settings."
        serviceStatus.setTextColor(if (on) Ui.ok(this) else Ui.bad(this))
    }

    private fun isServiceEnabled(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        val cn = ComponentName(this, TranslatorService::class.java)
        return enabled.split(':').any { it.equals(cn.flattenToString(), true) || it.equals(cn.flattenToShortString(), true) }
    }

    // ---- fonts

    private fun setupFontSpinner() {
        val fonts = Prefs.fonts(this)
        val names = listOf("Phone default") + fonts.map { it.nameWithoutExtension }
        fontSpinner.onItemSelectedListener = null
        fontSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, names)
        val cur = p.getString(Prefs.FONT, "") ?: ""
        fontSpinner.setSelection(fonts.indexOfFirst { it.name == cur }.let { if (it >= 0) it + 1 else 0 })
        deleteFontBtn.isEnabled = cur.isNotEmpty() && fonts.any { it.name == cur }
        fontSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(a: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                val choice = if (pos == 0) "" else fonts[pos - 1].name
                if (choice != (p.getString(Prefs.FONT, "") ?: "")) {
                    p.edit().putString(Prefs.FONT, choice).apply()
                    deleteFontBtn.isEnabled = choice.isNotEmpty()
                    updatePreview()
                }
            }
            override fun onNothingSelected(a: AdapterView<*>?) {}
        }
    }

    // ---- preview (translates a real Japanese / Chinese sentence with the current settings)

    private fun updatePreview() {
        val s = Prefs.style(this)
        previewTranslated.setTextColor(s.textColor)
        previewTranslated.typeface = s.typeface
        previewTranslated.textSize = 18f * s.sizeScale
        previewTranslated.setBackgroundColor(s.highlight ?: 0x00000000)
        textColorBtn.text = "Text colour  #%06X".format(s.textColor and 0xFFFFFF)
        hlColorBtn.text = "Highlight colour  #%06X".format(p.getInt(Prefs.HL_COLOR, Prefs.DEFAULT_HL) and 0xFFFFFF)
    }

    private fun refreshPreviewTranslation() {
        val target = p.getString(Prefs.TARGET, "en") ?: "en"
        val (src, sample) = if (target == "ja") "zh" to SAMPLE_ZH else "ja" to SAMPLE_JA
        previewOriginal.text = sample
        previewTranslated.text = "Translating…"
        previewJob?.cancel()
        previewJob = lifecycleScope.launch {
            val tr = Translation.getClient(
                TranslatorOptions.Builder().setSourceLanguage(src).setTargetLanguage(target).build()
            )
            try {
                tr.downloadModelIfNeeded(DownloadConditions.Builder().build()).await()
                previewTranslated.text = tr.translate(sample).await()
            } catch (e: Exception) {
                previewTranslated.text = "Waiting for the language download (needs internet once)…"
            } finally {
                tr.close()
            }
        }
    }

    // ---- presets

    private fun askPresetName() {
        val input = EditText(this).apply { hint = "Preset name" }
        AlertDialog.Builder(this)
            .setTitle("Save current look")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) {
                    Prefs.savePreset(this, name)
                    recreate()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun askDeletePreset() {
        val presets = Prefs.presets(this)
        if (presets.isEmpty()) {
            Toast.makeText(this, "No presets saved yet.", Toast.LENGTH_SHORT).show()
            return
        }
        val names = presets.map { it.getString("name") }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Delete which preset?")
            .setItems(names) { _, i -> Prefs.deletePreset(this, names[i]); recreate() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ---- updates

    private fun ensureInstallPermission(): Boolean {
        if (packageManager.canRequestPackageInstalls()) return true
        Toast.makeText(this, "Allow \"Install unknown apps\" so updates can install.", Toast.LENGTH_LONG).show()
        startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
        return false
    }

    private fun checkUpdates() {
        if (Updater.enabled && !ensureInstallPermission()) return
        updateStatus.text = "Checking…"
        lifecycleScope.launch { updateStatus.text = Updater.checkAndInstall(this@MainActivity) }
    }

    override fun onDestroy() {
        previewJob?.cancel()
        super.onDestroy()
    }
}
