package com.vsense.app

import android.Manifest
import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

/** Offline keyword microphone service; command STT is separate. Started only from visible UI. */
class VoiceService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "STOP" || Store.currentUser?.role != Role.BLIND) { stopSelf(); return START_NOT_STICKY }
        try {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel("voice", "Hands-free microphone", NotificationManager.IMPORTANCE_LOW))
            val open = PendingIntent.getActivity(this, 10, Intent(this, MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val stop = PendingIntent.getService(this, 11, Intent(this, VoiceService::class.java).setAction("STOP"), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val n = NotificationCompat.Builder(this, "voice").setSmallIcon(android.R.drawable.ic_btn_speak_now).setContentTitle("V-Sense hands-free listening")
                .setContentText("Say Hey Rubix or Hey V-Sense. Stop here any time.").setContentIntent(open).setOngoing(true).addAction(0, "Stop microphone", stop).build()
            if (Build.VERSION.SDK_INT >= 29) startForeground(21, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) else startForeground(21, n)
            Assistant.setWake(this, true)
        } catch (e: Exception) { Assistant.reply = "Could not start wake listening: ${e.message}"; stopSelf() }
        return START_NOT_STICKY
    }
    override fun onDestroy() { Assistant.setWake(this, false); super.onDestroy() }
    companion object {
        fun start(ctx: Context) {
            if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) { Assistant.reply = "Allow microphone in first-time setup."; return }
            try { ContextCompat.startForegroundService(ctx, Intent(ctx, VoiceService::class.java)) }
            catch (e: Exception) { Assistant.reply = "Wake service unavailable: ${e.message}" }
        }
        fun stop(ctx: Context) { Assistant.setWake(ctx, false); ctx.stopService(Intent(ctx, VoiceService::class.java)) }
    }
}
