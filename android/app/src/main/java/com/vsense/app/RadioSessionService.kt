package com.vsense.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

class RadioSessionService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val user = Store.currentUser
        if (intent?.action == "PAUSE_RADIO") {
            if (user?.role == Role.GUARDIAN) RadioPackets.setAutoCarry(user.id, false)
            stopSelf()
            return START_NOT_STICKY
        }
        if (user == null || user.role == Role.ADMIN || RadioLinks.missingPermissions(this).isNotEmpty()) {
            stopSelf()
            return START_NOT_STICKY
        }
        val relay = user.role == Role.GUARDIAN
        if (relay && !RadioPackets.autoCarry(user.id)) {
            stopSelf()
            return START_NOT_STICKY
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("vsense_radio", "V-Sense radio", NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(this, 46, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val pause = PendingIntent.getService(this, 47, Intent(this, RadioSessionService::class.java).setAction("PAUSE_RADIO"),
            PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(this, "vsense_radio")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(if (relay) "V-Sense relay is on" else "V-Sense Wi-Fi Direct is on")
            .setContentText(if (relay) "Automatically carrying encrypted requests to your chosen Hub." else "Exchanging with your chosen relay.")
            .setContentIntent(open).setOngoing(true).addAction(0, "Pause radio", pause).build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(48, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        else startForeground(48, notification)
        RadioLinks.start(this, user.id, relay)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        RadioLinks.stop(this)
        super.onDestroy()
    }

    companion object {
        fun start(context: Context): Boolean = runCatching {
            ContextCompat.startForegroundService(context, Intent(context, RadioSessionService::class.java))
        }.isSuccess

        fun stop(context: Context) {
            if (!context.stopService(Intent(context, RadioSessionService::class.java))) RadioLinks.stop(context)
        }
    }
}
