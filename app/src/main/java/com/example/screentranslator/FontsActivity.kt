package com.example.screentranslator

import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Browse and download free fonts (Google Fonts, open licences). The list is a small JSON file kept in the
 * GitHub repo, so new fonts can be added without updating the app; a copy is built in for offline use.
 */
class FontsActivity : ComponentActivity() {

    private class Entry(val name: String, val forText: String, val url: String, val file: String, val bytes: Long)

    private val busy = HashSet<String>()
    private lateinit var list: LinearLayout
    private var entries = emptyList<Entry>()

    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        Ui.apply(this)
        super.onCreate(savedInstanceState)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(28), dp(18), dp(24))
        }
        col.addView(TextView(this).apply {
            text = "Browse fonts"
            textSize = 24f
            setTextColor(Ui.fg(this@FontsActivity))
            setTypeface(typeface, Typeface.BOLD)
        })
        col.addView(TextView(this).apply {
            text = "Free fonts from Google Fonts under open licences. Tap Get to download; it then shows in your Font list."
            textSize = 12f
            setTextColor(Ui.muted(this@FontsActivity))
            setPadding(0, dp(2), 0, dp(10))
        })
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(list)
        setContentView(ScrollView(this).apply { setBackgroundColor(Ui.bg(this@FontsActivity)); addView(col) })

        entries = parse(resources.openRawResource(R.raw.fonts).bufferedReader().readText()) // built-in copy
        render()
        // Newer list from the repo, if we're online.
        lifecycleScope.launch {
            val fresh = withContext(Dispatchers.IO) {
                runCatching {
                    val repo = BuildConfig.UPDATE_REPO.ifEmpty { "planitplanet/ScreenTranslator" }
                    val c = URL("https://raw.githubusercontent.com/$repo/main/app/src/main/res/raw/fonts.json")
                        .openConnection() as HttpURLConnection
                    c.connectTimeout = 6000; c.readTimeout = 6000
                    c.inputStream.bufferedReader().readText()
                }.getOrNull()
            }
            val parsed = fresh?.let { runCatching { parse(it) }.getOrNull() }
            if (!parsed.isNullOrEmpty()) { entries = parsed; render() }
        }
    }

    private fun parse(json: String): List<Entry> {
        val arr = JSONObject(json).getJSONArray("fonts")
        return (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            Entry(o.getString("name"), o.optString("for"), o.getString("url"),
                o.getString("file").replace(Regex("[^A-Za-z0-9._-]"), "_"), o.optLong("bytes"))
        }.filter { it.url.startsWith("https://") }
    }

    private fun installed(e: Entry) = File(Prefs.fontsDir(this), e.file).exists()

    private fun render() {
        list.removeAllViews()
        for (e in entries) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(8), 0, dp(8))
            }
            val text = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            text.addView(TextView(this).apply {
                this.text = e.name; textSize = 16f; setTextColor(Ui.fg(this@FontsActivity))
            })
            text.addView(TextView(this).apply {
                this.text = "${e.forText} · ${if (e.bytes > 0) "%.1f MB".format(e.bytes / 1_000_000.0) else "size varies"}"
                textSize = 12f; setTextColor(Ui.muted(this@FontsActivity))
            })
            row.addView(text, LinearLayout.LayoutParams(0, -2, 1f))
            val have = installed(e)
            row.addView(Button(this).apply {
                isAllCaps = false; textSize = 13f
                minHeight = 0; minimumHeight = 0; minWidth = 0; minimumWidth = 0
                setPadding(dp(14), 0, dp(14), 0)
                this.text = when { e.file in busy -> "…"; have -> "Remove"; else -> "Get" }
                isEnabled = e.file !in busy
                setOnClickListener { if (have) remove(e) else download(e) }
            }, LinearLayout.LayoutParams(-2, dp(36)))
            list.addView(row)
        }
    }

    private fun remove(e: Entry) {
        File(Prefs.fontsDir(this), e.file).delete()
        val p = Prefs.sp(this)
        if (p.getString(Prefs.FONT, "") == e.file) p.edit().putString(Prefs.FONT, "").apply()
        render()
    }

    private fun download(e: Entry) {
        busy += e.file
        render()
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                val tmp = File(Prefs.fontsDir(this@FontsActivity), e.file + ".part")
                runCatching {
                    val c = URL(e.url).openConnection() as HttpURLConnection
                    c.connectTimeout = 10000; c.readTimeout = 20000
                    require(c.responseCode == 200)
                    require(c.contentLengthLong < 40_000_000)
                    c.inputStream.use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
                    Typeface.createFromFile(tmp) // throws if it isn't a usable font
                    tmp.renameTo(File(Prefs.fontsDir(this@FontsActivity), e.file))
                }.onFailure { AppLog.err("fonts", it); tmp.delete() }.isSuccess
            }
            busy -= e.file
            if (!ok) Toast.makeText(this@FontsActivity, "Download failed. Check your connection.", Toast.LENGTH_LONG).show()
            else AppLog.i("fonts", "installed ${e.file}")
            render()
        }
    }
}
