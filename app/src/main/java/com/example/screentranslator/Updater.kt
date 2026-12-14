package com.example.screentranslator

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Self-updater. The GitHub Actions build bakes in its repository (BuildConfig.UPDATE_REPO) and tags
 * each release "v<versionCode>". We look at the latest release, and if its number is higher than ours
 * we download the APK and hand it to the system installer.
 */
object Updater {
    const val ACTION_INSTALL_STATUS = "com.example.screentranslator.INSTALL_STATUS"
    private const val CHANNEL = "updates"

    class Release(val code: Int, val url: String)

    val enabled: Boolean get() = BuildConfig.UPDATE_REPO.isNotBlank()

    private suspend fun latest(): Release? = withContext(Dispatchers.IO) {
        val c = URL("https://api.github.com/repos/${BuildConfig.UPDATE_REPO}/releases/latest")
            .openConnection() as HttpURLConnection
        c.setRequestProperty("Accept", "application/vnd.github+json")
        c.connectTimeout = 15000
        c.readTimeout = 15000
        try {
            if (c.responseCode != 200) return@withContext null
            val j = JSONObject(c.inputStream.bufferedReader().readText())
            val code = j.getString("tag_name").trimStart('v', 'V').toIntOrNull() ?: return@withContext null
            val assets = j.getJSONArray("assets")
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                if (a.getString("name").endsWith(".apk")) return@withContext Release(code, a.getString("browser_download_url"))
            }
            null
        } finally {
            c.disconnect()
        }
    }

    /** Checks for a newer release and installs it. Returns a message for the user. */
    suspend fun checkAndInstall(ctx: Context): String {
        if (!enabled) return "Updates work in the build made by GitHub (see README)."
        val release = try {
            latest()
        } catch (e: Exception) {
            return "Couldn't reach GitHub."
        } ?: return "No release found yet."
        if (release.code <= BuildConfig.VERSION_CODE) return "You're up to date (version ${BuildConfig.VERSION_NAME})."
        if (!ctx.packageManager.canRequestPackageInstalls()) {
            return "Allow \"Install unknown apps\" for Screen Translator first."
        }
        return try {
            val file = download(ctx, release.url)
            install(ctx, file)
            "Installing version 1.${release.code}…"
        } catch (e: Exception) {
            "Update failed: ${e.message}"
        }
    }

    private suspend fun download(ctx: Context, url: String): File = withContext(Dispatchers.IO) {
        val out = File(ctx.cacheDir, "update.apk")
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15000
        c.readTimeout = 60000
        try {
            c.inputStream.use { i -> out.outputStream().use { o -> i.copyTo(o) } }
        } finally {
            c.disconnect()
        }
        out
    }

    private fun install(ctx: Context, apk: File) {
        val installer = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        if (Build.VERSION.SDK_INT >= 31) {
            // Lets Android update silently when we installed the previous version.
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            apk.inputStream().use { i ->
                session.openWrite("update", 0, apk.length()).use { o ->
                    i.copyTo(o)
                    session.fsync(o)
                }
            }
            val intent = Intent(ctx, InstallReceiver::class.java).setAction(ACTION_INSTALL_STATUS)
            val pending = PendingIntent.getBroadcast(ctx, id, intent, PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            session.commit(pending.intentSender)
        }
    }

    fun notify(ctx: Context, title: String, text: String, tap: PendingIntent?) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "App updates", NotificationManager.IMPORTANCE_DEFAULT))
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .apply { if (tap != null) setContentIntent(tap) }
            .build()
        nm.notify(2, n)
    }
}
