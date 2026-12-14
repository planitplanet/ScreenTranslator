package com.example.screentranslator

import android.app.AlertDialog
import android.graphics.Typeface
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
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

/** Download / delete the OCR script packs and the translation languages. */
class LanguagesActivity : ComponentActivity() {

    private val p by lazy { Prefs.sp(this) }
    private val mgr by lazy { RemoteModelManager.getInstance() }
    private val tags = TranslateLanguage.getAllLanguages().sortedBy { label(it) }

    private val scriptRows = ArrayList<Pair<ScriptPack, TextView>>()
    private val langRows = HashMap<String, TextView>()
    private var downloaded = emptySet<String>()
    private val busy = HashSet<String>()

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

    private fun note(t: String) = TextView(this).apply { text = t; textSize = 12f; setTextColor(Ui.muted(this@LanguagesActivity)); setPadding(0, 0, 0, dp(6)) }

    private fun row(onClick: () -> Unit) = TextView(this).apply {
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

        col.addView(heading("TEXT SCRIPTS (READING THE SCREEN)"))
        col.addView(note("Install the scripts used by the text you read. Needs Google Play services and internet once."))
        for (pack in Scripts.ALL) {
            val r = row { installScript(pack) }
            scriptRows += pack to r
            col.addView(r)
        }

        col.addView(heading("TRANSLATION LANGUAGES"))
        col.addView(note("Tap to download (about 30 MB) or delete. English is downloaded too, because most pairs go through it."))
        for (tag in tags) {
            val r = row { onLanguageTap(tag) }
            langRows[tag] = r
            col.addView(r)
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
        for ((tag, v) in langRows) {
            val state = when {
                tag in busy -> "  …downloading"
                tag in downloaded -> "  ✓"
                else -> ""
            }
            v.text = "${label(tag)}$state"
            v.setTextColor(if (tag in downloaded) Ui.ok(this) else Ui.fg(this))
        }
    }

    // ---------------------------------------------------------------- actions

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
        val tasks = wanted.map {
            mgr.download(TranslateRemoteModel.Builder(it).build(), DownloadConditions.Builder().build())
        }
        com.google.android.gms.tasks.Tasks.whenAllComplete(tasks).addOnSuccessListener { done ->
            busy -= wanted.toSet()
            if (done.any { !it.isSuccessful }) {
                Toast.makeText(this, "Download failed. Check your connection.", Toast.LENGTH_LONG).show()
            }
            refresh()
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }
}
