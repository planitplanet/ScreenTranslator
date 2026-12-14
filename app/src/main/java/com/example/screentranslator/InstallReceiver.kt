package com.example.screentranslator

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import androidx.core.content.IntentCompat

/** Receives the result of an update install from the system PackageInstaller. */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        when (i.getIntExtra(PackageInstaller.EXTRA_STATUS, -1)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                // Android wants a tap to confirm: show it as a notification (and try directly).
                val confirm = IntentCompat.getParcelableExtra(i, Intent.EXTRA_INTENT, Intent::class.java) ?: return
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { ctx.startActivity(confirm) }
                val tap = PendingIntent.getActivity(ctx, 0, confirm, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                Updater.notify(ctx, "Update ready", "Tap to install the new version", tap)
            }
            PackageInstaller.STATUS_SUCCESS -> {}
            else -> Updater.notify(
                ctx, "Update failed", i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "Unknown error", null
            )
        }
    }
}
