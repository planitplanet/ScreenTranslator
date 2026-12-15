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
 * gets translated. The main screen and the notification pick one; tick several here if you want more.
 */
class LanguagesActivity : ComponentActivity() {

    private val p by lazy { Prefs.sp(this) }
    private val mgr by lazy { RemoteModelManager.getInstance() }
    private val tags = TranslateLanguage.getAllLanguages().sortedBy { label(it) }

    private val scriptRows = ArrayList<Pair<ScriptPack, TextView>>()
    private val langRows = HashMap<String, TextView>()
    private val langChecks = HashMap<String, CheckBox>()
    private val langLines = HashMap<String, LinearLayout>()
    private var downloaded = emptySet<String>()
    private val busy = HashSet<String>()
    private var updating = false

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

        // ---- translation languages
        col.addView(heading("LANGUAGES"))
        col.addView(note(
            "Tap a name to download (about 30 MB) or delete it. Tick Active to translate text in that language. " +
                "English is downloaded too, because most pairs go through it."
        ))
        val search = EditText(this).apply {
            hint = "Search languages"
            setSingleLine()
            textSize = 14f
            setTextColor(Ui.fg(this@LanguagesActivity)); setHintTextColor(Ui.muted(this@LanguagesActivity))
        }
        col.addView(search)
        for (tag in tags) {
            val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL }
            val cb = CheckBox(this).apply {
                setOnCheckedChangeListener { _, on -> if (!updating) setActive(tag, on) }
            }
            langChecks[tag] = cb
            langLines[tag] = line
            val r = rowText { onLanguageTap(tag) }
            langRows[tag] = r
            line.addView(cb)
            line.addView(r, LinearLayout.LayoutParams(0, -2, 1f))
            col.addView(line)
        }

        search.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                val q = s.toString().trim().lowercase()
                for ((tag, line) in langLines) {
                    line.visibility = if (q.isEmpty() || label(tag).lowercase().contains(q) || tag.contains(q)) View.VISIBLE else View.GONE
                }
            }
        })
        setContentView(ScrollView(this).apply { setBackgroundColor(Ui.bg(this@LanguagesActivity)); addView(col) })
        refresh()
    }

    // ---------------------------------------------------------------- state

    private fun refresh() {
        refreshScripts()
        mgr.getDownloadedModels(TranslateRemoteModel::class.java).addOnSuccessListener { set ->
            downloaded = set.map { it.language }.toSet()
            Prefs.setDownloaded(this, downloaded)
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
