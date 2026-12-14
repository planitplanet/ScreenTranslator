package com.example.screentranslator

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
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
import com.google.mlkit.nl.translate.TranslateLanguage
import kotlinx.coroutines.launch
import java.util.Locale

class MainActivity : ComponentActivity() {

    private val p by lazy { Prefs.sp(this) }
    private val tags: List<String> = TranslateLanguage.getAllLanguages().sortedBy { label(it) }

    private lateinit var serviceStatus: TextView
    private lateinit var preview: TextView
    private lateinit var demoStatus: TextView
    private lateinit var updateStatus: TextView
    private lateinit var fontSpinner: Spinner
    private lateinit var textColorBtn: Button
    private lateinit var bgColorBtn: Button

    private val notifPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private val fontPicker =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@registerForActivityResult
            val ok = runCatching {
                contentResolver.openInputStream(uri)!!.use { i ->
                    Prefs.fontFile(this).outputStream().use { o -> i.copyTo(o) }
                }
                Typeface.createFromFile(Prefs.fontFile(this)) // throws if it isn't a font
                true
            }.getOrDefault(false)
            if (ok) {
                val name = contentResolver.query(uri, null, null, null, null)?.use { c ->
                    val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (c.moveToFirst() && i >= 0) c.getString(i) else null
                } ?: "custom font"
                p.edit().putString(Prefs.FONT, "file").putString(Prefs.FONT_NAME, name).apply()
                setupFontSpinner()
            } else {
                Prefs.fontFile(this).delete()
                Toast.makeText(this, "That file isn't a usable font (use .ttf or .otf).", Toast.LENGTH_LONG).show()
            }
            updatePreview()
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
        col.addView(body(
            "Find Screen Translator and switch it on. The controls (Translate, Live, Clear) then appear in your " +
                "notifications. If the switch is greyed out (Android 13+): App info → ⋮ → Allow restricted settings.", 12f, true
        ))
        col.addView(Button(this).apply {
            text = "Open App info"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }
        })

        // ---- 2 translate
        col.addView(heading("2 · TRANSLATE"))
        col.addView(body("Translate into (source language is detected automatically)", 12f, true))
        col.addView(Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, tags.map { label(it) })
            val saved = p.getString(Prefs.TARGET, null) ?: "en"
            setSelection(tags.indexOf(saved).coerceAtLeast(0))
            if (p.getString(Prefs.TARGET, null) == null) p.edit().putString(Prefs.TARGET, "en").apply()
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(a: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                    if (p.getString(Prefs.TARGET, null) != tags[pos]) p.edit().putString(Prefs.TARGET, tags[pos]).apply()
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

        // ---- 3 look
        col.addView(heading("3 · LOOK"))
        preview = TextView(this).apply {
            text = "Hello! This is how the translation will look."
            textSize = 18f
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        col.addView(preview)

        col.addView(CheckBox(this).apply {
            text = "Custom text colour (otherwise black or white, whichever is readable)"
            setTextColor(Ui.fg(this@MainActivity))
            isChecked = p.getBoolean(Prefs.TEXT_CUSTOM, false)
            setOnCheckedChangeListener { _, c -> p.edit().putBoolean(Prefs.TEXT_CUSTOM, c).apply(); updatePreview() }
        })
        textColorBtn = Button(this).apply {
            setOnClickListener {
                ColorPicker.show(this@MainActivity, p.getInt(Prefs.TEXT_COLOR, 0xFFFFE066.toInt())) { c ->
                    p.edit().putInt(Prefs.TEXT_COLOR, c).putBoolean(Prefs.TEXT_CUSTOM, true).apply()
                    updatePreview()
                }
            }
        }
        col.addView(textColorBtn)

        col.addView(body("Font", 12f, true))
        fontSpinner = Spinner(this)
        col.addView(fontSpinner)
        setupFontSpinner()
        col.addView(Button(this).apply {
            text = "Upload a font (.ttf / .otf)"
            setOnClickListener { fontPicker.launch(arrayOf("*/*")) }
        })

        val sizeLabel = body("", 12f, true)
        col.addView(sizeLabel)
        fun showSize(pct: Int) { sizeLabel.text = "Text size: $pct%" }
        showSize(p.getInt(Prefs.SIZE_PCT, 100))
        col.addView(SeekBar(this).apply {
            max = 100 // 50% .. 150%
            progress = p.getInt(Prefs.SIZE_PCT, 100) - 50
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, v: Int, user: Boolean) {
                    showSize(v + 50)
                    if (user) { p.edit().putInt(Prefs.SIZE_PCT, v + 50).apply(); updatePreview() }
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        })

        val styleRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        styleRow.addView(CheckBox(this).apply {
            text = "Bold"
            setTextColor(Ui.fg(this@MainActivity))
            isChecked = p.getBoolean(Prefs.BOLD, false)
            setOnCheckedChangeListener { _, c -> p.edit().putBoolean(Prefs.BOLD, c).apply(); updatePreview() }
        })
        styleRow.addView(CheckBox(this).apply {
            text = "Italic"
            setTextColor(Ui.fg(this@MainActivity))
            isChecked = p.getBoolean(Prefs.ITALIC, false)
            setPadding(dp(16), 0, 0, 0)
            setOnCheckedChangeListener { _, c -> p.edit().putBoolean(Prefs.ITALIC, c).apply(); updatePreview() }
        })
        col.addView(styleRow)

        col.addView(CheckBox(this).apply {
            text = "Custom background colour (otherwise matches the original)"
            setTextColor(Ui.fg(this@MainActivity))
            isChecked = p.getBoolean(Prefs.BG_CUSTOM, false)
            setOnCheckedChangeListener { _, c -> p.edit().putBoolean(Prefs.BG_CUSTOM, c).apply(); updatePreview() }
        })
        bgColorBtn = Button(this).apply {
            setOnClickListener {
                ColorPicker.show(this@MainActivity, p.getInt(Prefs.BG_COLOR, 0xFF000000.toInt())) { c ->
                    p.edit().putInt(Prefs.BG_COLOR, c).putBoolean(Prefs.BG_CUSTOM, true).apply()
                    updatePreview()
                }
            }
        }
        col.addView(bgColorBtn)
        col.addView(body("Background opacity", 12f, true))
        col.addView(SeekBar(this).apply {
            max = 255
            progress = p.getInt(Prefs.BG_ALPHA, 230)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, v: Int, user: Boolean) {
                    if (user) { p.edit().putInt(Prefs.BG_ALPHA, v).apply(); updatePreview() }
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        })

        // ---- language packs
        col.addView(heading("LANGUAGE PACKS"))
        demoStatus = body(
            if (p.getBoolean(Prefs.FIRST_RUN_DONE, false)) "✓ Demo ready: Chinese and Japanese are installed, translating into English." else "",
            13f
        )
        col.addView(demoStatus)
        col.addView(body("Download text scripts and translation languages (about 30 MB each). After that everything works offline.", 12f, true))
        col.addView(Button(this).apply {
            text = "Manage language packs"
            setOnClickListener { startActivity(Intent(this@MainActivity, LanguagesActivity::class.java)) }
        })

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
                if (on) ensureInstallPermission()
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

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)

        Packs.setupDemo(this) { msg -> demoStatus.text = msg }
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

    private fun fontItems(): List<Pair<String, String>> {
        val items = Prefs.FONTS.toMutableList()
        if (Prefs.fontFile(this).exists()) {
            items += "Uploaded: ${p.getString(Prefs.FONT_NAME, "custom font")}" to "file"
        }
        return items
    }

    private fun setupFontSpinner() {
        val items = fontItems()
        fontSpinner.onItemSelectedListener = null
        fontSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, items.map { it.first })
        val cur = p.getString(Prefs.FONT, "sans-serif")
        fontSpinner.setSelection(items.indexOfFirst { it.second == cur }.coerceAtLeast(0))
        fontSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(a: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                val family = items[pos].second
                if (family != p.getString(Prefs.FONT, "sans-serif")) {
                    p.edit().putString(Prefs.FONT, family).apply()
                    updatePreview()
                }
            }
            override fun onNothingSelected(a: AdapterView<*>?) {}
        }
    }

    private fun updatePreview() {
        val s = Prefs.style(this)
        preview.setBackgroundColor(s.bgColor ?: 0xFFEDEDED.toInt())
        preview.setTextColor(s.textColor ?: Color.BLACK)
        preview.typeface = s.typeface
        preview.textSize = 18f * s.sizeScale
        textColorBtn.text = "Text colour  #%06X".format(p.getInt(Prefs.TEXT_COLOR, 0xFFFFE066.toInt()) and 0xFFFFFF)
        bgColorBtn.text = "Background colour  #%06X".format(p.getInt(Prefs.BG_COLOR, 0xFF000000.toInt()) and 0xFFFFFF)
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
}
