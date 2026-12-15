package com.example.screentranslator

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Small on-device log (about 200 KB, oldest lines dropped). It records what the app did and
 * errors, never the text on your screen. The Send feedback button shares it on request.
 */
object AppLog {
    private const val MAX = 200_000
    private var file: File? = null
    private val fmt = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)

    @Synchronized
    fun init(c: Context) {
        if (file != null) return
        file = File(c.filesDir, "app.log")
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            err("crash", e)
            prev?.uncaughtException(t, e)
        }
        i("app", "start v${BuildConfig.VERSION_NAME}")
    }

    fun i(tag: String, msg: String) = write("I", tag, msg)

    fun err(tag: String, t: Throwable) =
        write("E", tag, t.toString() + "\n" + t.stackTrace.take(8).joinToString("\n") { "  at $it" })

    @Synchronized
    private fun write(level: String, tag: String, msg: String) {
        val f = file ?: return
        runCatching {
            if (f.length() > MAX) f.writeText(f.readText().takeLast(MAX / 2))
            f.appendText("${fmt.format(Date())} $level/$tag $msg\n")
        }
    }

    @Synchronized
    fun read(c: Context): String = runCatching { File(c.filesDir, "app.log").readText() }.getOrDefault("")

    @Synchronized
    fun clear(c: Context) { runCatching { File(c.filesDir, "app.log").writeText("") } }
}
