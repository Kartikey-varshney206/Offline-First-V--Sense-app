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
        Mailbox.init(this)
        val user = Store.currentUser ?: if (intent == null || intent.action == "PAUSE_RADIO") {
            RadioPackets.activeProfile()?.let { profile -> Store.init(this); Store.userById(profile) }
        } else null
        if (intent?.action == "PAUSE_RADIO") {
            if (user?.role == Role.GUARDIAN) RadioPackets.setAutoCarry(user.id, false)
            if (user != null) RadioPackets.setCarryGuardians(user.id, false)
            RadioPackets.saveActiveProfile(null)
            stopSelf()
            return START_NOT_STICKY
        }
        if (user == null || user.role == Role.ADMIN || !RadioLinks.canUseRadio(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        val relay = user.role == Role.GUARDIAN && RadioPackets.autoCarry(user.id)
        val guardianCarry = RadioPackets.carryGuardians(user.id)
        if (user.role == Role.GUARDIAN && !relay && !guardianCarry) {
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
            .setContentTitle(if (relay || guardianCarry) "V-Sense relay is on" else "V-Sense nearby delivery is on")
            .setContentText(when {
                guardianCarry -> "Carrying encrypted Guardian alerts until internet is available."
                relay -> "Relaying encrypted scene requests to your chosen Hub."
                else -> "Looking for nearby V-Sense relays."
            })
            .setContentIntent(open).setOngoing(true).addAction(0, "Pause radio", pause).build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(48, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        else startForeground(48, notification)
        RadioPackets.saveActiveProfile(user.id)
        RadioLinks.start(this, user.id, relay)
        if (guardianCarry && RadioPackets.guardianUploads(user.id).isNotEmpty()) Mailbox.scheduleRadioUpload(this, user.id)
        return START_STICKY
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
            RadioPackets.init(context)
            RadioPackets.saveActiveProfile(null)
            if (!context.stopService(Intent(context, RadioSessionService::class.java))) RadioLinks.stop(context)
        }
    }
}
