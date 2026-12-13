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

class GuardianSyncService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val guardian = Store.currentUser?.takeIf { it.role == Role.GUARDIAN }
        if (guardian == null || intent?.action == "STOP") {
            stopSelf()
            return START_NOT_STICKY
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("guardian_sync", "Guardian inbox sync", NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(this, 40, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 41, Intent(this, GuardianSyncService::class.java).setAction("STOP"), PendingIntent.FLAG_IMMUTABLE)
        val status = NotificationCompat.Builder(this, "guardian_sync")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("V-Sense guardian inbox")
            .setContentText("Syncing guardian alerts in the background")
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(0, "Stop sync", stop)
            .build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(42, status, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(42, status)
        Delivery.startGuardianRuntime(this, guardian.id)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        Delivery.stopGuardianRuntime(this)
        super.onDestroy()
    }

    companion object {
        fun start(context: Context) = runCatching {
            ContextCompat.startForegroundService(context, Intent(context, GuardianSyncService::class.java))
        }.isSuccess

        fun stop(context: Context) {
            context.stopService(Intent(context, GuardianSyncService::class.java))
        }
    }
}
