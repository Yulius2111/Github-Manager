package com.example.ghmanager

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationCompat

class DlCancelled : Exception("Dibatalkan")

object Dl {
    var state by mutableStateOf("idle") // idle, running, paused, done, failed, cancelled
    var name by mutableStateOf("")
    var done by mutableStateOf(0L)
    var total by mutableStateOf(0L)
    var speed by mutableStateOf(0.0)
    @Volatile var pause = false
    @Volatile var cancel = false
}

object Notif {
    private const val CH = "dl"

    private fun pi(ctx: Context, a: String) = PendingIntent.getBroadcast(ctx, a.hashCode(),
        Intent(ctx, DlReceiver::class.java).setAction(a), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    fun show(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CH) == null)
            nm.createNotificationChannel(NotificationChannel(CH, "Download APK", NotificationManager.IMPORTANCE_LOW))
        val paused = Dl.state == "paused"
        val running = Dl.state == "running" || paused
        val pct = if (Dl.total > 0) (Dl.done * 100 / Dl.total).toInt() else 0
        val b = NotificationCompat.Builder(ctx, CH).setContentTitle(Dl.name).setOnlyAlertOnce(true)
        if (running) {
            b.setSmallIcon(android.R.drawable.stat_sys_download).setOngoing(true).setProgress(100, pct, Dl.total <= 0)
                .setContentText(if (paused) "Dijeda • $pct%" else "$pct% • ${fmtSpeed(Dl.speed)}")
                .addAction(0, if (paused) "Lanjut" else "Jeda", pi(ctx, if (paused) "resume" else "pause"))
                .addAction(0, "Batal", pi(ctx, "cancel"))
        } else {
            b.setSmallIcon(android.R.drawable.stat_sys_download_done).setOngoing(false).setAutoCancel(true)
                .setProgress(0, 0, false)
                .setContentText(when (Dl.state) { "done" -> "Selesai"; "cancelled" -> "Dibatalkan"; else -> "Gagal" })
        }
        runCatching { nm.notify(1, b.build()) }
    }
}

class DlReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        when (i.action) {
            "pause" -> { Dl.pause = true; Dl.state = "paused" }
            "resume" -> { Dl.pause = false; Dl.state = "running" }
            "cancel" -> { Dl.cancel = true; Dl.pause = false }
        }
        Notif.show(c)
    }
}
