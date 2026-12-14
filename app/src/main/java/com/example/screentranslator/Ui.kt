package com.example.screentranslator

import android.app.Activity
import android.content.Context
import android.content.res.Configuration

/** Light / dark theme helpers. Theme setting: 0 = follow system, 1 = light, 2 = dark. */
object Ui {
    fun dark(c: Context): Boolean = when (Prefs.sp(c).getInt(Prefs.THEME, 0)) {
        1 -> false
        2 -> true
        else -> (c.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    }

    /** Call before super.onCreate. */
    fun apply(a: Activity) = a.setTheme(if (dark(a)) R.style.AppDark else R.style.AppLight)

    fun bg(c: Context) = if (dark(c)) 0xFF121212.toInt() else 0xFFFFFFFF.toInt()
    fun fg(c: Context) = if (dark(c)) 0xFFE8EAED.toInt() else 0xFF202124.toInt()
    fun muted(c: Context) = if (dark(c)) 0xFF9AA0A6.toInt() else 0xFF5F6368.toInt()
    fun accent(c: Context) = if (dark(c)) 0xFF8AB4F8.toInt() else 0xFF1A73E8.toInt()
    fun ok(c: Context) = if (dark(c)) 0xFF81C995.toInt() else 0xFF188038.toInt()
    fun bad(c: Context) = if (dark(c)) 0xFFF28B82.toInt() else 0xFFD93025.toInt()
}
