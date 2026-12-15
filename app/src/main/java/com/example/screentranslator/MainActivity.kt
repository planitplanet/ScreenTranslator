package com.example.screentranslator

import android.Manifest
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.SpannableString
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import com.google.mlkit.nl.translate.TranslateLanguage
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

class MainActivity : ComponentActivity() {

    private companion object {
        const val SAMPLE_JA = "今日はとても良い天気ですね。"
        const val SAMPLE_ZH = "今天天气很好，我们一起去散步吧。"
    }

    private val p by lazy { Prefs.sp(this) }
    private val tags: List<String> = TranslateLanguage.getAllLanguages().sortedBy { label(it) }

    private lateinit var updateStatus: TextView
    private lateinit var preview: TextView
    private lateinit var textColorBtn: Button
    private lateinit var hlColorBtn: Button
    private lateinit var fontSpinner: Spinner
    private lateinit var deleteFontBtn: Button
    private lateinit var packSpinner: Spinner
    private var promptsShown = false
    private var packChoices = emptyList<String>()

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == Prefs.ACTIVE_PACKS) { updatePreview(); setupPackSpinner() }
        if (key == Prefs.DOWNLOADED) setupPackSpinner()
    }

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

    private fun packLabel(tag: String): String =
        Locale.forLanguageTag(tag).getDisplayName(Locale.getDefault()).replaceFirstChar { it.uppercase() }

    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()

    private fun heading(t: String) = TextView(this).apply {
        text = t
        textSize = 12f
        setTextColor(Ui.accent(this@MainActivity))
        setTypeface(typeface, Typeface.BOLD)
        setPadding(0, dp(14), 0, dp(4))
    }

    private fun body(t: String, size: Float = 14f, muted: Boolean = false) = TextView(this).apply {
        text = t
        textSize = size
        setTextColor(if (muted) Ui.muted(this@MainActivity) else Ui.fg(this@MainActivity))
        setPadding(0, dp(1), 0, dp(1))
    }

    /** Small button (about 36dp tall instead of the 48dp default). */
    private fun small(t: String, onClick: () -> Unit) = Button(this).apply {
        text = t
        textSize = 13f
        isAllCaps = false
        minHeight = 0; minimumHeight = 0; minWidth = 0; minimumWidth = 0
        setPadding(dp(10), 0, dp(10), 0)
        layoutParams = LinearLayout.LayoutParams(-2, dp(36))
        setOnClickListener { onClick() }
    }

    private fun row() = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(2), 0, dp(2))
    }

    private fun weighted(v: View) = v.apply { layoutParams = LinearLayout.LayoutParams(0, dp(36), 1f).apply { marginEnd = dp(4) } }

    private fun switchRow(t: String, key: String, def: Boolean, after: (Boolean) -> Unit = {}) = Switch(this).apply {
        text = t
        textSize = 15f
        setTextColor(Ui.fg(this@MainActivity))
        isChecked = p.getBoolean(key, def)
        setPadding(0, dp(4), 0, dp(2))
        setOnCheckedChangeListener { _, on -> p.edit().putBoolean(key, on).apply(); after(on) }
    }

    private fun toggle(t: String, key: String, style: Int) = Button(this).apply {
        text = t
        isAllCaps = false
        textSize = 14f
        setTypeface(Typeface.DEFAULT, style)
        minHeight = 0; minimumHeight = 0; minWidth = 0; minimumWidth = 0
        setPadding(0, 0, 0, 0)
        layoutParams = LinearLayout.LayoutParams(dp(40), dp(36)).apply { marginStart = dp(4) }
        fun paint() { alpha = if (p.getBoolean(key, false)) 1f else 0.45f }
        paint()
        setOnClickListener { p.edit().putBoolean(key, !p.getBoolean(key, false)).apply(); paint(); updatePreview() }
    }

    /** Type a number or pick one from the ▾ list. [toShown]/[fromShown] convert to what is stored. */
    private fun combo(key: String, def: Int, opts: List<Int>, lo: Int, hi: Int, toShown: (Int) -> Int, fromShown: (Int) -> Int): LinearLayout {
        val box = row()
        val edit = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            textSize = 14f
            setSingleLine()
            setTextColor(Ui.fg(this@MainActivity))
            setPadding(dp(6), 0, dp(6), 0)
            setText(toShown(p.getInt(key, def)).toString())
            layoutParams = LinearLayout.LayoutParams(dp(52), dp(36))
        }
        edit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val v = s.toString().toIntOrNull() ?: return
                p.edit().putInt(key, fromShown(v.coerceIn(lo, hi))).apply()
                updatePreview()
            }
        })
        box.addView(edit)
        box.addView(body("%", 13f, true))
        box.addView(TextView(this).apply {
            text = "▾"
            textSize = 16f
            setTextColor(Ui.fg(this@MainActivity))
            setPadding(dp(10), dp(6), dp(10), dp(6))
            setOnClickListener { v ->
                PopupMenu(this@MainActivity, v).apply {
                    opts.forEach { menu.add("$it%") }
                    setOnMenuItemClickListener { m -> edit.setText(m.title.toString().trimEnd('%')); true }
                }.show()
            }
        })
        return box
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        Ui.apply(this)
        super.onCreate(savedInstanceState)
        p.edit().putBoolean(Prefs.ENABLED, true).apply() // opening the app turns translation on

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(24), dp(18), dp(20))
        }
        col.addView(body("Screen Translator", 24f).apply { setTypeface(typeface, Typeface.BOLD) })
        col.addView(body("Translates what's on screen, on top of it. All on your phone.", 12f, true))

        // ---- translate
        col.addView(heading("TRANSLATE"))
        val into = row()
        into.addView(body("Translate into", 13f, true).apply { layoutParams = LinearLayout.LayoutParams(dp(100), -2) })
        into.addView(Spinner(this).apply {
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
        }, LinearLayout.LayoutParams(0, -2, 1f))
        col.addView(into)
        col.addView(body("The language on screen is detected automatically.", 11f, true))

        col.addView(switchRow("Live translation", Prefs.LIVE, true))
        col.addView(body("Off: translate only when you tap Translate in the notification.", 11f, true))

        val packRow = row()
        packRow.addView(body("Select pack", 13f, true).apply { layoutParams = LinearLayout.LayoutParams(dp(100), -2) })
        packSpinner = Spinner(this)
        packRow.addView(packSpinner, LinearLayout.LayoutParams(0, -2, 1f))
        col.addView(packRow)
        setupPackSpinner()
        col.addView(small("Language packs…") {
            startActivity(Intent(this, LanguagesActivity::class.java))
        }.apply { layoutParams = LinearLayout.LayoutParams(-1, dp(36)).apply { topMargin = dp(4) } })

        // ---- look
        col.addView(heading("LOOK"))
        preview = TextView(this).apply {
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }
        col.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER
            setBackgroundColor(0xFFF1F1F1.toInt()) // stands in for the page being translated
            setPadding(dp(12), dp(14), dp(12), dp(14))
            addView(preview)
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(4) })

        // presets
        val presets = Prefs.presets(this)
        val presetRow = row()
        presetRow.addView(weighted(Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                listOf("Preset…") + presets.map { it.getString("name") }
            )
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(a: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                    if (pos == 0) return
                    Prefs.applyPreset(this@MainActivity, presets[pos - 1])
                    recreate()
                }
                override fun onNothingSelected(a: AdapterView<*>?) {}
            }
        }))
        presetRow.addView(small("Save") { askPresetName() })
        presetRow.addView(small("Delete") { askDeletePreset() }.apply { (layoutParams as LinearLayout.LayoutParams).marginStart = dp(4) })
        col.addView(presetRow)

        // font
        fontSpinner = Spinner(this)
        deleteFontBtn = small("Remove") {
            val name = p.getString(Prefs.FONT, "") ?: ""
            if (name.isNotEmpty()) {
                File(Prefs.fontsDir(this), name).delete()
                p.edit().putString(Prefs.FONT, "").apply()
                setupFontSpinner()
                updatePreview()
            }
        }.apply { (layoutParams as LinearLayout.LayoutParams).marginStart = dp(4) }
        val fontRow = row()
        fontRow.addView(weighted(fontSpinner))
        fontRow.addView(small("Import") { fontPicker.launch(arrayOf("*/*")) })
        fontRow.addView(deleteFontBtn)
        col.addView(fontRow)
        setupFontSpinner()

        // size, bold, italic: one line
        val textRow = row()
        textRow.addView(body("Size", 13f, true))
        textRow.addView(combo(Prefs.SIZE_PCT, 100, listOf(50, 75, 100, 125, 150, 200), 30, 300, { it }, { it }))
        textRow.addView(toggle("B", Prefs.BOLD, Typeface.BOLD))
        textRow.addView(toggle("I", Prefs.ITALIC, Typeface.ITALIC))
        col.addView(textRow)

        // colours side by side
        val colourRow = row()
        textColorBtn = small("") {
            ColorPicker.show(this, p.getInt(Prefs.TEXT_COLOR, Prefs.DEFAULT_TEXT)) { c ->
                p.edit().putInt(Prefs.TEXT_COLOR, c).apply(); updatePreview()
            }
        }
        hlColorBtn = small("") {
            ColorPicker.show(this, p.getInt(Prefs.HL_COLOR, Prefs.DEFAULT_HL)) { c ->
                p.edit().putInt(Prefs.HL_COLOR, c).putBoolean(Prefs.HL_ON, true).apply(); updatePreview()
            }
        }
        colourRow.addView(weighted(textColorBtn))
        colourRow.addView(weighted(hlColorBtn))
        col.addView(colourRow)

        val opRow = row()
        opRow.addView(body("Highlight opacity", 13f, true))
        opRow.addView(combo(Prefs.HL_ALPHA, 230, listOf(0, 25, 50, 75, 90, 100), 0, 100,
            { it * 100 / 255 }, { it * 255 / 100 }))
        col.addView(opRow)

        // ---- app
        col.addView(heading("APP"))
        val themeRow = row()
        themeRow.addView(body("Theme", 13f, true).apply { layoutParams = LinearLayout.LayoutParams(dp(100), -2) })
        themeRow.addView(Spinner(this).apply {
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
        }, LinearLayout.LayoutParams(0, -2, 1f))
        col.addView(themeRow)
        col.addView(switchRow("Update automatically", Prefs.AUTO_UPDATE, true) { on ->
            if (on && Updater.enabled) ensureInstallPermission()
        })
        val verRow = row()
        updateStatus = body(
            "Version ${BuildConfig.VERSION_NAME}" + if (Updater.enabled) "" else " · updates work in the GitHub build",
            12f, true
        )
        verRow.addView(updateStatus, LinearLayout.LayoutParams(0, -2, 1f))
        verRow.addView(small("Check for updates") { checkUpdates() })
        col.addView(verRow)

        setContentView(ScrollView(this).apply {
            setBackgroundColor(Ui.bg(this@MainActivity))
            addView(col)
        })
        updatePreview()
        p.registerOnSharedPreferenceChangeListener(prefListener)

        Packs.setupDemo(this) { msg ->
            if (!msg.startsWith("✓") && !msg.startsWith("Setting")) Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
        }
    }

    override fun onResume() {
        super.onResume()
        p.edit().putBoolean(Prefs.ENABLED, true).apply()
        setupPackSpinner()
        if (!promptsShown) {
            promptsShown = true
            askAccessibility()
        } else if (needNotifAfter) askNotifications() // back from Accessibility settings
    }

    // ---- first-open pop-ups: Accessibility, then notifications

    private fun askAccessibility() {
        if (isServiceEnabled()) { askNotifications(); return }
        AlertDialog.Builder(this)
            .setTitle("Turn on Accessibility")
            .setMessage("Screen Translator reads the screen through Android Accessibility. Open Settings, pick Screen Translator, and switch it on. Nothing is recorded or sent anywhere.")
            .setPositiveButton("Open settings") { _, _ ->
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                needNotifAfter = true
            }
            .setNegativeButton("Not now") { _, _ -> askNotifications() }
            .setOnCancelListener { askNotifications() }
            .show()
    }

    private var needNotifAfter = false

    private fun askNotifications() {
        needNotifAfter = false
        if (Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        ) return
        AlertDialog.Builder(this)
            .setTitle("Allow notifications")
            .setMessage("The notification is your remote: it holds the Look and Pack buttons, and swiping it away turns translation off.")
            .setPositiveButton("Allow") { _, _ -> notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS) }
            .setNegativeButton("Not now", null)
            .show()
    }

    private fun isServiceEnabled(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        val cn = ComponentName(this, TranslatorService::class.java)
        return enabled.split(':').any { it.equals(cn.flattenToString(), true) || it.equals(cn.flattenToShortString(), true) }
    }

    // ---- pack drop-down

    private fun setupPackSpinner() {
        if (!::packSpinner.isInitialized) return
        packChoices = Prefs.packChoices(this)
        val active = Prefs.activePacks(this)
        val names = if (packChoices.isEmpty()) listOf("None downloaded") else packChoices.map { packLabel(it) }
        packSpinner.onItemSelectedListener = null
        packSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, names)
        packSpinner.setSelection(packChoices.indexOfFirst { it in active }.coerceAtLeast(0))
        packSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(a: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                val lang = packChoices.getOrNull(pos) ?: return
                if (Prefs.activePacks(this@MainActivity) != setOf(lang)) Prefs.selectPack(this@MainActivity, lang)
            }
            override fun onNothingSelected(a: AdapterView<*>?) {}
        }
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

    // ---- preview: the sample follows the selected pack (Japanese or Chinese)

    private fun updatePreview() {
        val st = Prefs.style(this)
        preview.text = if ("zh" in Prefs.activePacks(this) && "ja" !in Prefs.activePacks(this)) SAMPLE_ZH else SAMPLE_JA
        preview.setTextColor(st.textColor)
        preview.typeface = st.typeface
        preview.textSize = 18f * st.sizeScale
        preview.setBackgroundColor(st.highlight ?: 0x00000000)
        fun dotted(label: String, c: Int) = SpannableString("● $label").apply {
            setSpan(ForegroundColorSpan(c or 0xFF000000.toInt()), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        textColorBtn.text = dotted("Text colour", st.textColor)
        hlColorBtn.text = dotted("Highlight colour", p.getInt(Prefs.HL_COLOR, Prefs.DEFAULT_HL))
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
        p.unregisterOnSharedPreferenceChangeListener(prefListener)
        super.onDestroy()
    }
}
