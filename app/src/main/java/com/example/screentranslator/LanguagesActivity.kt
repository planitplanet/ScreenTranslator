package com.example.screentranslator

import android.app.AlertDialog
import android.graphics.Typeface
import android.os.Bundle
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import com.google.android.gms.common.moduleinstall.ModuleInstall
import com.google.android.gms.common.moduleinstall.ModuleInstallRequest
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import java.util.Locale

/**
 * Language packs. A pack is a source language: tick it Active and only text in that language
 * gets translated. Any number can be active; saved sets of them are pack presets.
 */
class LanguagesActivity : ComponentActivity() {

    private val p by lazy { Prefs.sp(this) }
    private val mgr by lazy { RemoteModelManager.getInstance() }
    private val tags = TranslateLanguage.getAllLanguages().sortedBy { label(it) }

    private val scriptRows = ArrayList<Pair<ScriptPack, TextView>>()
    private val langRows = HashMap<String, TextView>()
    private val langChecks = HashMap<String, CheckBox>()
    private var downloaded = emptySet<String>()
    private val busy = HashSet<String>()
    private var updating = false
    private lateinit var presetSpinner: Spinner

    private fun label(tag: String) =
        Locale.forLanguageTag(tag).getDisplayName(Locale.getDefault()).replaceFirstChar { it.uppercase() }

    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()

    private fun heading(t: String) = TextView(this).apply {
        text = t
        textSize = 13f
        setTextColor(Ui.accent(this@LanguagesActivity))
        setTypeface(typeface, Typeface.BOLD)
        setPadding(0, dp(24), 0, dp(6))
    }

    private fun note(t: String) = TextView(this).apply {
        text = t
        textSize = 12f
        setTextColor(Ui.muted(this@LanguagesActivity))
        setPadding(0, 0, 0, dp(6))
    }

    private fun rowText(onClick: () -> Unit) = TextView(this).apply {
        textSize = 16f
        setTextColor(Ui.fg(this@LanguagesActivity))
        setPadding(dp(4), dp(12), dp(4), dp(12))
        setOnClickListener { onClick() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        Ui.apply(this)
        super.onCreate(savedInstanceState)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(32), dp(24), dp(32))
        }
        col.addView(TextView(this).apply {
            text = "Language packs"
            textSize = 26f
            setTextColor(Ui.fg(this@LanguagesActivity))
            setTypeface(typeface, Typeface.BOLD)
        })

        // ---- text scripts
        col.addView(heading("TEXT SCRIPTS (READING THE SCREEN)"))
        col.addView(note("Install the scripts used by the languages you pick. Needs Google Play services and internet once."))
        for (pack in Scripts.ALL) {
            val r = rowText { installScript(pack) }
            scriptRows += pack to r
            col.addView(r)
        }

        // ---- pack presets
        col.addView(heading("PACK PRESETS"))
        col.addView(note("Save the languages you have ticked Active below as a preset. The notification cycles through them."))
        presetSpinner = Spinner(this)
        col.addView(presetSpinner)
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(Button(this).apply { text = "Save active as preset"; setOnClickListener { askPresetName() } })
        row.addView(Button(this).apply { text = "Delete preset"; setOnClickListener { askDeletePreset() } })
        col.addView(row)
        setupPresetSpinner()

        // ---- translation languages
        col.addView(heading("LANGUAGES"))
        col.addView(note(
            "Tap a name to download (about 30 MB) or delete it. Tick Active to translate text in that language. " +
                "English is downloaded too, because most pairs go through it."
        ))
        for (tag in tags) {
            val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL }
            val cb = CheckBox(this).apply {
                setOnCheckedChangeListener { _, on -> if (!updating) setActive(tag, on) }
            }
            langChecks[tag] = cb
            val r = rowText { onLanguageTap(tag) }
            langRows[tag] = r
            line.addView(cb)
            line.addView(r, LinearLayout.LayoutParams(0, -2, 1f))
            col.addView(line)
        }

        setContentView(ScrollView(this).apply { setBackgroundColor(Ui.bg(this@LanguagesActivity)); addView(col) })
        refresh()
    }

    // ---------------------------------------------------------------- state

    private fun refresh() {
        refreshScripts()
        mgr.getDownloadedModels(TranslateRemoteModel::class.java).addOnSuccessListener { set ->
            downloaded = set.map { it.language }.toSet()
            renderLanguages()
        }
        renderLanguages()
    }

    private fun refreshScripts() {
        val client = ModuleInstall.getClient(this)
        for ((pack, view) in scriptRows) {
            view.text = "${pack.label}\n…"
            val rec = pack.create()
            client.areModulesAvailable(rec)
                .addOnSuccessListener { r -> renderScript(pack, view, r.areModulesAvailable()) }
                .addOnFailureListener { renderScript(pack, view, false, unavailable = true) }
                .addOnCompleteListener { rec.close() }
        }
    }

    private fun renderScript(pack: ScriptPack, v: TextView, installed: Boolean, unavailable: Boolean = false) {
        val state = when {
            unavailable -> "Needs Google Play services"
            installed -> "✓ Installed"
            pack.label in busy -> "Downloading…"
            else -> "Tap to download"
        }
        v.text = "${pack.label}\n$state"
        v.setTextColor(if (installed) Ui.ok(this) else Ui.fg(this))
    }

    private fun renderLanguages() {
        val active = Prefs.activePacks(this)
        updating = true
        for ((tag, v) in langRows) {
            val state = when {
                tag in busy -> "  …downloading"
                tag in downloaded -> "  ✓"
                else -> ""
            }
            v.text = "${label(tag)}$state"
            v.setTextColor(if (tag in downloaded) Ui.ok(this) else Ui.fg(this))
            langChecks[tag]?.apply {
                isEnabled = tag in downloaded
                isChecked = tag in active
            }
        }
        updating = false
    }

    private fun setActive(tag: String, on: Boolean) {
        val now = Prefs.activePacks(this).toMutableSet()
        if (on) now += tag else now -= tag
        Prefs.setActivePacks(this, now)
        p.edit().putString(Prefs.CUR_PACK, "").apply() // no longer exactly a saved preset
    }

    // ---------------------------------------------------------------- presets

    private fun setupPresetSpinner() {
        val presets = Prefs.packPresets(this)
        presetSpinner.onItemSelectedListener = null
        presetSpinner.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            listOf("Choose a pack preset…") + presets.map { it.getString("name") }
        )
        presetSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(a: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                if (pos == 0) return
                Prefs.applyPackPreset(this@LanguagesActivity, presets[pos - 1])
                renderLanguages()
            }
            override fun onNothingSelected(a: AdapterView<*>?) {}
        }
    }

    private fun askPresetName() {
        if (Prefs.activePacks(this).isEmpty()) {
            Toast.makeText(this, "Tick at least one language Active first.", Toast.LENGTH_SHORT).show()
            return
        }
        val input = EditText(this).apply { hint = "Preset name" }
        AlertDialog.Builder(this)
            .setTitle("Save active packs")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) {
                    Prefs.savePackPreset(this, name)
                    setupPresetSpinner()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun askDeletePreset() {
        val presets = Prefs.packPresets(this)
        if (presets.isEmpty()) {
            Toast.makeText(this, "No pack presets saved yet.", Toast.LENGTH_SHORT).show()
            return
        }
        val names = presets.map { it.getString("name") }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Delete which preset?")
            .setItems(names) { _, i -> Prefs.deletePackPreset(this, names[i]); setupPresetSpinner() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ---------------------------------------------------------------- downloads

    private fun installScript(pack: ScriptPack) {
        val rec = pack.create()
        busy += pack.label
        refreshScripts()
        ModuleInstall.getClient(this)
            .installModules(ModuleInstallRequest.newBuilder().addApi(rec).build())
            .addOnSuccessListener {
                p.edit().putInt(Prefs.SCRIPTS_REV, p.getInt(Prefs.SCRIPTS_REV, 0) + 1).apply()
            }
            .addOnFailureListener { Toast.makeText(this, "Install failed: ${it.message}", Toast.LENGTH_LONG).show() }
            .addOnCompleteListener {
                busy -= pack.label
                rec.close()
                refreshScripts()
            }
    }

    private fun onLanguageTap(tag: String) {
        if (tag in busy) return
        if (tag in downloaded) {
            AlertDialog.Builder(this)
                .setTitle("Delete ${label(tag)}?")
                .setMessage("You can download it again later.")
                .setPositiveButton("Delete") { _, _ ->
                    mgr.deleteDownloadedModel(TranslateRemoteModel.Builder(tag).build()).addOnCompleteListener { refresh() }
                }
                .setNegativeButton("Cancel", null)
                .show()
            return
        }
        val wanted = listOf(tag, TranslateLanguage.ENGLISH).distinct().filter { it !in downloaded }
        busy += wanted
        renderLanguages()
        Packs.downloadModels(wanted) { ok ->
            busy -= wanted.toSet()
            if (!ok) Toast.makeText(this, "Download failed. Check your connection.", Toast.LENGTH_LONG).show()
            refresh()
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }
}
