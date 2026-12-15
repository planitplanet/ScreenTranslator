package com.example.screentranslator

import android.Manifest
import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.drawable.ColorDrawable
import android.view.Window
import android.content.ComponentName
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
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
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.PopupMenu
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

    private val isDark get() = Ui.dark(this)
    private fun rounded(fill: Int, stroke: Int?, r: Int = 8) = GradientDrawable().apply {
        setColor(fill); cornerRadius = dp(r).toFloat()
        if (stroke != null) setStroke(dp(1), stroke)
    }
    private val strokeCol get() = if (isDark) 0xFF3A3F4B.toInt() else 0xFFC4C8D0.toInt()
    private fun fieldBg() = rounded(if (isDark) 0xFF1F232B.toInt() else 0xFFFFFFFF.toInt(), strokeCol)
    private fun btnBg() = rounded(if (isDark) 0xFF252932.toInt() else 0xFFE6E9EF.toInt(), strokeCol)

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(if (isDark) 0xFF171A21.toInt() else 0xFFF1F3F7.toInt(), null, 14)
        setPadding(dp(12), dp(10), dp(12), dp(12))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }
    }

    /** Outlined rounded box around a spinner, with our own ▾ (the stock arrow comes with the stock look). */
    private fun field(sp: Spinner) = FrameLayout(this).apply {
        background = fieldBg()
        sp.background = null
        addView(sp, FrameLayout.LayoutParams(-1, dp(36)))
        addView(TextView(this@MainActivity).apply {
            text = "▾"; textSize = 14f; setTextColor(Ui.muted(this@MainActivity))
        }, FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.CENTER_VERTICAL).apply { marginEnd = dp(10) })
    }

    private fun adapt(items: List<String>) = object : ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, items) {
        init { setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
            (super.getView(position, convertView, parent) as TextView).apply {
                textSize = 14f
                setTextColor(Ui.fg(this@MainActivity))
                setPadding(dp(10), 0, dp(26), 0)
            }
    }

    /** App-styled pop-up: dark rounded card, blue main button. */
    private fun cardDialog(
        title: String, message: String?, content: View?, positive: String?, onPositive: () -> Unit = {},
        negative: String? = "Not now", onNegative: () -> Unit = {}
    ): Dialog {
        val dlg = Dialog(this)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(if (isDark) 0xFF2B3039.toInt() else 0xFFFFFFFF.toInt(), null, 20)
            setPadding(dp(20), dp(18), dp(20), dp(14))
        }
        card.addView(body(title, 17f).apply { setTypeface(typeface, Typeface.BOLD); setPadding(0, 0, 0, dp(8)) })
        if (message != null) card.addView(body(message, 13f, true).apply { setLineSpacing(0f, 1.15f) })
        if (content != null) card.addView(content)
        val btns = row().apply { gravity = Gravity.END; setPadding(0, dp(14), 0, 0) }
        if (negative != null) btns.addView(small(negative) { dlg.dismiss(); onNegative() }.apply { background = null })
        if (positive != null) btns.addView(small(positive) { dlg.dismiss(); onPositive() }.apply {
            background = rounded(0xFF4F8CFF.toInt(), 0xFF4F8CFF.toInt())
            setTextColor(0xFFFFFFFF.toInt())
            (layoutParams as LinearLayout.LayoutParams).marginStart = dp(8)
        })
        card.addView(btns)
        dlg.setContentView(card)
        dlg.window?.apply {
            setBackgroundDrawable(ColorDrawable(0))
            setLayout((resources.displayMetrics.widthPixels * 0.9).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        dlg.setOnCancelListener { onNegative() }
        return dlg
    }

    private fun heading(t: String) = TextView(this).apply {
        text = t
        textSize = 12f
        setTextColor(Ui.accent(this@MainActivity))
        setTypeface(typeface, Typeface.BOLD)
        setPadding(0, 0, 0, dp(6))
    }

    private fun body(t: String, size: Float = 14f, muted: Boolean = false) = TextView(this).apply {
        text = t
        textSize = size
        setTextColor(if (muted) Ui.muted(this@MainActivity) else Ui.fg(this@MainActivity))
        setPadding(0, dp(1), 0, dp(1))
    }

    /** Small button (about 36dp tall instead of the 48dp default). */
    private fun small(t: String, onClick: () -> Unit) = object : Button(this) {
        override fun setEnabled(enabled: Boolean) { super.setEnabled(enabled); alpha = if (enabled) 1f else 0.4f }
    }.apply {
        text = t
        background = btnBg()
        stateListAnimator = null
        setTextColor(Ui.fg(this@MainActivity))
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
        thumbTintList = ColorStateList.valueOf(0xFFFFFFFF.toInt())
        trackTintList = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(0xFF4F8CFF.toInt(), 0xFF6B7280.toInt())
        )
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
        stateListAnimator = null
        fun paint() {
            val on = p.getBoolean(key, false)
            background = if (on) rounded(0xFF4F8CFF.toInt(), 0xFF4F8CFF.toInt()) else btnBg()
            setTextColor(if (on) 0xFFFFFFFF.toInt() else Ui.fg(this@MainActivity))
        }
        paint()
        setOnClickListener { p.edit().putBoolean(key, !p.getBoolean(key, false)).apply(); paint(); updatePreview() }
    }

    /** Type a number or pick one from the ▾ list. [toShown]/[fromShown] convert to what is stored. */
    private fun combo(key: String, def: Int, opts: List<Int>, lo: Int, hi: Int, toShown: (Int) -> Int, fromShown: (Int) -> Int, unit: String = "%"): LinearLayout {
        val box = row().apply { background = fieldBg(); setPadding(dp(4), 0, dp(2), 0) }
        val edit = EditText(this).apply {
            background = null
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
        box.addView(body(unit, 13f, true))
        box.addView(TextView(this).apply {
            text = "▾"
            textSize = 16f
            setTextColor(Ui.fg(this@MainActivity))
            setPadding(dp(10), dp(6), dp(10), dp(6))
            setOnClickListener { v ->
                PopupMenu(this@MainActivity, v).apply {
                    opts.forEach { menu.add("$it$unit") }
                    setOnMenuItemClickListener { m -> edit.setText(m.title.toString().filter { it.isDigit() }); true }
                }.show()
            }
        })
        return box
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        Ui.apply(this)
        super.onCreate(savedInstanceState)
        AppLog.init(this)
        p.edit().putBoolean(Prefs.ENABLED, true).apply() // opening the app turns translation on

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(24), dp(18), dp(20))
        }
        col.addView(body("Screen Translator", 24f).apply { setTypeface(typeface, Typeface.BOLD) })
        col.addView(body("Translates what's on screen, on top of it. All on your phone.", 12f, true))

        // ---- translate
        val c1 = card(); col.addView(c1)
        c1.addView(heading("TRANSLATE"))
        val into = row()
        into.addView(body("Translate into", 13f, true).apply { layoutParams = LinearLayout.LayoutParams(dp(100), -2) })
        into.addView(field(Spinner(this).apply {
            adapter = adapt(tags.map { label(it) })
            val saved = p.getString(Prefs.TARGET, null) ?: "en"
            setSelection(tags.indexOf(saved).coerceAtLeast(0))
            if (p.getString(Prefs.TARGET, null) == null) p.edit().putString(Prefs.TARGET, "en").apply()
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(a: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                    if (p.getString(Prefs.TARGET, null) != tags[pos]) p.edit().putString(Prefs.TARGET, tags[pos]).apply()
                }
                override fun onNothingSelected(a: AdapterView<*>?) {}
            }
        }), LinearLayout.LayoutParams(0, dp(36), 1f))
        c1.addView(into)
        c1.addView(body("The language on screen is detected automatically.", 11f, true))

        val hints = listOf(
            "Scans after each touch. Lightest on battery.",
            "Keeps checking about twice a second while the screen changes.",
            "Nothing runs until you tap the small button (drag it anywhere) or Translate in the notification."
        )
        val trigHint = body(hints[Prefs.mode(p)], 11f, true)
        val trigRow = row()
        trigRow.addView(body("Trigger", 13f, true).apply { layoutParams = LinearLayout.LayoutParams(dp(100), -2) })
        trigRow.addView(field(Spinner(this).apply {
            adapter = adapt(listOf("On touch", "Repeating", "Per screenshot"))
            setSelection(Prefs.mode(p))
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(a: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                    trigHint.text = hints[pos]
                    if (Prefs.mode(p) != pos) p.edit().putInt(Prefs.MODE, pos).apply()
                }
                override fun onNothingSelected(a: AdapterView<*>?) {}
            }
        }), LinearLayout.LayoutParams(0, dp(36), 1f))
        c1.addView(trigRow)
        c1.addView(trigHint)

        val packRow = row()
        packRow.addView(body("Select pack", 13f, true).apply { layoutParams = LinearLayout.LayoutParams(dp(100), -2) })
        packSpinner = Spinner(this)
        packRow.addView(field(packSpinner), LinearLayout.LayoutParams(0, dp(36), 1f))
        c1.addView(packRow)
        setupPackSpinner()
        c1.addView(small("Find more languages…") {
            startActivity(Intent(this, LanguagesActivity::class.java))
        }.apply { layoutParams = LinearLayout.LayoutParams(-1, dp(36)).apply { topMargin = dp(4) } })

        // ---- look
        val c2 = card(); col.addView(c2)
        c2.addView(heading("LOOK"))
        preview = TextView(this).apply {
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(18), dp(12), dp(18))
        }
        // A full-width banner: the highlight colour fills the whole strip.
        c2.addView(LinearLayout(this).apply {
            setBackgroundColor(0xFFF1F1F1.toInt()) // stands in for the page when highlight is off
            addView(preview, LinearLayout.LayoutParams(-1, -2))
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(4) })

        // presets
        val presets = Prefs.presets(this)
        val presetRow = row()
        presetRow.addView(weighted(field(Spinner(this).apply {
            adapter = adapt(listOf("Preset…") + presets.map { it.getString("name") })
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(a: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                    if (pos == 0) return
                    Prefs.applyPreset(this@MainActivity, presets[pos - 1])
                    recreate()
                }
                override fun onNothingSelected(a: AdapterView<*>?) {}
            }
        })))
        presetRow.addView(small("Save") { askPresetName() })
        presetRow.addView(small("Delete") { askDeletePreset() }.apply { (layoutParams as LinearLayout.LayoutParams).marginStart = dp(4) })
        c2.addView(presetRow)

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
        fontRow.addView(weighted(field(fontSpinner)))
        fontRow.addView(small("Import") { fontPicker.launch(arrayOf("*/*")) })
        fontRow.addView(deleteFontBtn)
        c2.addView(fontRow)
        c2.addView(small("Find more fonts…") { startActivity(Intent(this, FontsActivity::class.java)) }
            .apply { layoutParams = LinearLayout.LayoutParams(-1, dp(36)).apply { topMargin = dp(4) } })
        setupFontSpinner()

        // size, bold, italic: one line
        val textRow = row()
        textRow.addView(body("Max size", 13f, true))
        textRow.addView(combo(Prefs.SIZE_PT, Prefs.DEFAULT_PT, listOf(6, 8, 9, 10, 11, 12, 14, 18, 24, 36, 48), 4, 96, { it }, { it }, "pt"))
        textRow.addView(toggle("B", Prefs.BOLD, Typeface.BOLD))
        textRow.addView(toggle("I", Prefs.ITALIC, Typeface.ITALIC))
        c2.addView(textRow)

        c2.addView(switchRow("Standard text layout", Prefs.FORCE_STD, true))
        c2.addView(body("Lays the translation out in the normal reading direction of the language you translate into, as whole words, even when the original is vertical.", 11f, true))

        c2.addView(switchRow("Vertical for Chinese and Japanese", Prefs.VERT, false))
        c2.addView(body("When you translate into Chinese or Japanese, write it top to bottom in columns from the right. Every other language keeps its own normal direction.", 11f, true))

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
        c2.addView(colourRow)

        val opRow = row()
        opRow.addView(body("Highlight opacity", 13f, true))
        opRow.addView(combo(Prefs.HL_ALPHA, 230, listOf(0, 25, 50, 75, 90, 100), 0, 100,
            { it * 100 / 255 }, { it * 255 / 100 }))
        c2.addView(opRow)

        // ---- motion
        val c4 = card(); col.addView(c4)
        c4.addView(heading("MOTION"))
        val hz = Math.round(display?.refreshRate ?: 60f)
        val stops = Prefs.motionStops(hz)
        val motionLabel = body("", 14f)
        fun showMotion(v: Int) {
            motionLabel.text = if (v == 0) "Stay put while moving" else "Keep up while moving: $v fps"
        }
        val cur = p.getInt(Prefs.MOTION_FPS, 10)
        showMotion(cur)
        c4.addView(motionLabel)
        c4.addView(SeekBar(this).apply {
            max = stops.size - 1
            progress = stops.indexOf(stops.minByOrNull { kotlin.math.abs(it - cur) } ?: 0).coerceAtLeast(0)
            progressTintList = ColorStateList.valueOf(0xFF4F8CFF.toInt())
            thumbTintList = ColorStateList.valueOf(0xFF4F8CFF.toInt())
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, v: Int, user: Boolean) {
                    showMotion(stops[v])
                    if (user) p.edit().putInt(Prefs.MOTION_FPS, stops[v]).apply()
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        })
        c4.addView(body("0 keeps the translation where it is while you scroll. 1 to 30 slides it along with the page that many times a second, in step with your ${hz} Hz screen. Either way it stays put until a new translation replaces it, or there's nothing left to translate.", 11f, true))

        // ---- app
        val c3 = card(); col.addView(c3)
        c3.addView(heading("APP"))
        val themeRow = row()
        themeRow.addView(body("Theme", 13f, true).apply { layoutParams = LinearLayout.LayoutParams(dp(100), -2) })
        themeRow.addView(field(Spinner(this).apply {
            adapter = adapt(listOf("Follow system", "Light", "Dark"))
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
        }), LinearLayout.LayoutParams(0, dp(36), 1f))
        c3.addView(themeRow)
        c3.addView(switchRow("Update automatically", Prefs.AUTO_UPDATE, true) { on ->
            if (on && Updater.enabled) ensureInstallPermission()
        })
        c3.addView(body("Accessibility lets the app read the screen and draw the translation on top. Turn on Screen Translator in Accessibility settings.", 11f, true)
            .apply { setPadding(0, dp(6), 0, dp(4)) })
        c3.addView(small("Open settings") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            .apply { layoutParams = LinearLayout.LayoutParams(-1, dp(36)) })
        val verRow = row()
        updateStatus = body(
            "Version ${BuildConfig.VERSION_NAME}" + if (Updater.enabled) "" else " · updates work in the GitHub build",
            12f, true
        )
        verRow.addView(updateStatus, LinearLayout.LayoutParams(0, -2, 1f))
        verRow.addView(small("Check for updates") { checkUpdates() })
        c3.addView(verRow)
        val fbRow = row()
        fbRow.addView(small("Send feedback") { askFeedback() })
        fbRow.addView(small("Clear log") { AppLog.clear(this); Toast.makeText(this, "Log cleared", Toast.LENGTH_SHORT).show() }
            .apply { (layoutParams as LinearLayout.LayoutParams).marginStart = dp(6) })
        c3.addView(fbRow)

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
            askNotifications()
        }
        if (::fontSpinner.isInitialized) setupFontSpinner() // fonts may have been added in Browse fonts
    }

    // ---- first-open pop-ups: Accessibility, then notifications

    private fun askNotifications() {
        if (notificationsAllowed()) return
        cardDialog(
            "Allow notifications",
            "The notification is your remote: it holds the Look and Pack buttons, and swiping it away turns translation off.",
            null, "Allow", { notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS) }, "Not now"
        ).show()
    }

    /** True if our accessibility service is on. Checks both Android's service list and the raw setting. */
    private fun isServiceEnabled(): Boolean {
        if (TranslatorService.running) return true
        val am = getSystemService(android.view.accessibility.AccessibilityManager::class.java)
        val viaManager = am?.getEnabledAccessibilityServiceList(android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            ?.any { it.resolveInfo?.serviceInfo?.packageName == packageName } == true
        if (viaManager) return true
        val raw = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        return raw.split(':').any { it.startsWith("$packageName/") }
    }

    private fun notificationsAllowed(): Boolean =
        androidx.core.app.NotificationManagerCompat.from(this).areNotificationsEnabled() &&
            (Build.VERSION.SDK_INT < 33 ||
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)

    // ---- pack drop-down

    private fun setupPackSpinner() {
        if (!::packSpinner.isInitialized) return
        packChoices = Prefs.packChoices(this)
        val active = Prefs.activePacks(this)
        val names = if (packChoices.isEmpty()) listOf("None downloaded") else packChoices.map { packLabel(it) }
        packSpinner.onItemSelectedListener = null
        packSpinner.adapter = adapt(names)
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
        fontSpinner.adapter = adapt(names)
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
        preview.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PT, p.getInt(Prefs.SIZE_PT, Prefs.DEFAULT_PT).toFloat())
        preview.setBackgroundColor(st.highlight ?: 0x00000000)
        fun dotted(label: String, c: Int) = SpannableString("● $label").apply {
            setSpan(ForegroundColorSpan(c or 0xFF000000.toInt()), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        textColorBtn.text = dotted("Text colour", st.textColor)
        hlColorBtn.text = dotted("Highlight colour", p.getInt(Prefs.HL_COLOR, Prefs.DEFAULT_HL))
    }

    // ---- presets

    private fun askPresetName() {
        val input = EditText(this).apply {
            hint = "Preset name"
            setTextColor(Ui.fg(this@MainActivity)); setHintTextColor(Ui.muted(this@MainActivity))
            background = fieldBg(); setPadding(dp(10), dp(8), dp(10), dp(8))
        }
        cardDialog("Save current look", null, input, "Save", {
            val name = input.text.toString().trim()
            if (name.isNotEmpty()) { Prefs.savePreset(this, name); recreate() }
        }, "Cancel").show()
    }

    private fun askDeletePreset() {
        val presets = Prefs.presets(this)
        if (presets.isEmpty()) {
            Toast.makeText(this, "No presets saved yet.", Toast.LENGTH_SHORT).show()
            return
        }
        var dlg: Dialog? = null
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        presets.map { it.getString("name") }.forEach { n ->
            list.addView(small(n) { dlg?.dismiss(); Prefs.deletePreset(this, n); recreate() }
                .apply { layoutParams = LinearLayout.LayoutParams(-1, dp(36)).apply { topMargin = dp(4) } })
        }
        dlg = cardDialog("Delete which preset?", null, list, null, {}, "Cancel")
        dlg.show()
    }

    // ---- feedback: opens a pre-filled GitHub issue (you review it and press Submit yourself)

    private fun askFeedback() {
        val input = EditText(this).apply {
            hint = "What went wrong? (optional)"
            minLines = 3; gravity = Gravity.TOP
            setTextColor(Ui.fg(this@MainActivity)); setHintTextColor(Ui.muted(this@MainActivity))
            background = fieldBg(); setPadding(dp(10), dp(8), dp(10), dp(8))
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(input)
            addView(body("Sends the app log (what the app did, never your screen's text), your phone model and Android version. You see it on GitHub and press Submit yourself.", 11f, true)
                .apply { setPadding(0, dp(8), 0, 0) })
        }
        cardDialog("Send feedback", null, box, "Open GitHub", { sendFeedback(input.text.toString().trim()) }, "Cancel").show()
    }

    private fun sendFeedback(text: String) {
        val repo = BuildConfig.UPDATE_REPO.ifEmpty { "planitplanet/ScreenTranslator" }
        val log = AppLog.read(this)
        val head = (if (text.isNotEmpty()) text + "\n\n" else "") +
            "Version ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}), ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}\n\n"
        fun report(l: String) = head + "<details><summary>Log</summary>\n\n```\n" + l + "\n```\n</details>"
        // The full report goes on the clipboard in case the link has to be shortened.
        (getSystemService(ClipboardManager::class.java)).setPrimaryClip(ClipData.newPlainText("Screen Translator log", report(log)))
        fun url(l: String) = "https://github.com/$repo/issues/new?title=" +
            java.net.URLEncoder.encode("Feedback: " + (text.take(50).ifEmpty { "app log" }), "UTF-8") +
            "&body=" + java.net.URLEncoder.encode(report(l), "UTF-8")
        var tail = 3500
        var link = url(log.takeLast(tail))
        while (link.length > 7500 && tail > 300) { tail /= 2; link = url(log.takeLast(tail)) }
        Toast.makeText(this, "Full log copied. If the issue looks cut short, paste it in.", Toast.LENGTH_LONG).show()
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link)))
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
