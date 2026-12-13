package com.vsense.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

object ActivityMonitor {
    var running by mutableStateOf(false)
    var speedKmh by mutableStateOf<Float?>(null)
    var lastFixMs by mutableStateOf(0L)
    var status by mutableStateOf("Activity tracking is off")
    var lastSummary by mutableStateOf("")
    private val samples = mutableListOf<SpeedSample>()
    private var user = ""
    private var savedAt = 0L
    private val prefs get() = Store.appContext.getSharedPreferences("activity_window", 0)
    fun load(id: String) {
        if (user == id) return
        user = id; samples.clear(); speedKmh = null; lastFixMs = 0
        runCatching { val a = JSONArray(prefs.getString("$id:speeds", "[]")); for (i in 0 until a.length()) {
            val o = a.getJSONObject(i); samples.add(SpeedSample(o.getLong("t"), o.getDouble("s").toFloat()))
        } }
        prune(); lastSummary = prefs.getString("$id:summary", "") ?: ""
    }
    private fun prune() { val now = System.currentTimeMillis(); samples.removeAll { it.timeMs !in (now - 3600000)..now } }
    fun record(l: Location) {
        val now = System.currentTimeMillis()
        if (!Loc.valid(l) || l.time <= lastFixMs || now - l.time !in 0..30000 || !l.hasAccuracy() || l.accuracy > 35f) return
        if (!l.hasSpeed() || !l.speed.isFinite() || l.speed !in 0f..8f || (Build.VERSION.SDK_INT >= 26 && l.hasSpeedAccuracy() && l.speedAccuracyMetersPerSecond > 1.5f)) {
            speedKmh = null; status = "Fix received; speed unavailable or outside walking range"; return
        }
        lastFixMs = l.time; speedKmh = l.speed * 3.6f; status = "Observing GPS speed · not a step counter"
        if (ProfilePrefs.trackActivity) { samples.add(SpeedSample(l.time, l.speed)); prune() }
        if (now - savedAt > 60000) save()
    }
    fun stats(): ActivityStats { prune(); return ActivityMath.summarize(samples, System.currentTimeMillis()) }
    fun setSummary(text: String) { lastSummary = text; save() }
    fun save() {
        if (user.isBlank()) return
        prune(); savedAt = System.currentTimeMillis()
        prefs.edit().putString("$user:speeds", JSONArray().also { a -> samples.takeLast(400).forEach { a.put(JSONObject().put("t", it.timeMs).put("s", it.speedMps)) } }.toString())
            .putString("$user:summary", lastSummary).apply()
    }
    fun clear() { samples.clear(); speedKmh = null; lastFixMs = 0; lastSummary = ""; save() }
}

/** Runs only after explicit consent + OS permission; no boot receiver, no hidden collection. */
class ActivityService : Service(), LocationListener {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var manager: LocationManager? = null
    private var owner: String? = null
    private var timer: Job? = null
    private var lastLocationSend = 0L
    private var lastHourSend = 0L
    override fun onBind(intent: Intent?): IBinder? = null
    @SuppressLint("MissingPermission")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "STOP") {
            ProfilePrefs.trackActivity = false; ProfilePrefs.stopSharing(); ProfilePrefs.save(); stopSelf(); return START_NOT_STICKY
        }
        val user = Store.currentUser
        if (user?.role != Role.BLIND || !(ProfilePrefs.trackActivity || ProfilePrefs.autoLocation || ProfilePrefs.hourlySummary)) { stopSelf(); return START_NOT_STICKY }
        if (owner == user.id && timer?.isActive == true) return START_NOT_STICKY
        owner = user.id; ActivityMonitor.load(user.id)
        try {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel("activity", "Activity and location sharing", NotificationManager.IMPORTANCE_LOW))
            val open = PendingIntent.getActivity(this, 31, Intent(this, MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val stop = PendingIntent.getService(this, 32, Intent(this, ActivityService::class.java).setAction("STOP"), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val notification = NotificationCompat.Builder(this, "activity").setSmallIcon(android.R.drawable.ic_menu_mylocation)
                .setContentTitle("V-Sense activity service")
                .setContentText(if (ProfilePrefs.autoLocation || ProfilePrefs.hourlySummary) "Your chosen guardian sharing is enabled" else "Local GPS activity only · no automatic sharing")
                .setContentIntent(open).setOngoing(true).addAction(0, "Stop tracking & sharing", stop).build()
            if (Build.VERSION.SDK_INT >= 29) startForeground(22, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION) else startForeground(22, notification)
            manager = getSystemService(LocationManager::class.java)
            for (provider in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
                if (manager?.isProviderEnabled(provider) == true) manager?.requestLocationUpdates(provider, 10000, 0f, this)
            }
            ActivityMonitor.running = true; ActivityMonitor.status = "Waiting for a precise location fix and measured speed"
            val now = System.currentTimeMillis(); lastLocationSend = now; lastHourSend = now
            timer?.cancel(); timer = scope.launch {
                while (isActive && Store.currentUser?.id == owner) {
                    delay(30000)
                    if (System.currentTimeMillis() - ActivityMonitor.lastFixMs > 45000) ActivityMonitor.speedKmh = null
                    if (!(ProfilePrefs.trackActivity || ProfilePrefs.autoLocation || ProfilePrefs.hourlySummary)) { stopSelf(); break }
                    val time = System.currentTimeMillis()
                    if (ProfilePrefs.autoLocation && time - lastLocationSend >= 900000) {
                        lastLocationSend = time
                        val l = Loc.last(this@ActivityService)
                        if (l != null && time - l.time in 0..120000) Delivery.send(this@ActivityService, "AUTO_LOCATION", "Scheduled 15-minute location update", false)
                        else ActivityMonitor.status = "Location update skipped: no recent GPS fix"
                    }
                    if (ProfilePrefs.trackActivity && ProfilePrefs.hourlySummary && time - lastHourSend >= 3600000) {
                        lastHourSend = time
                        val facts = ActivityMonitor.stats().summary()
                        val summary = if (ProfilePrefs.aiSummary) {
                            val r = withContext(Dispatchers.IO) { Orchestrator.run(this@ActivityService, "general_chat", "${PromptPolicy.ACTIVITY}\n$facts", null) { null } }
                            if (r.where != Where.NONE) "AI summary: ${PromptPolicy.concise(r.text, 35)}\nMeasured facts: $facts" else "Activity summary (AI unavailable): $facts"
                        } else "Activity summary: $facts"
                        if (Store.currentUser?.id == owner && ProfilePrefs.hourlySummary) {
                            ActivityMonitor.setSummary(summary); Delivery.send(this@ActivityService, "ACTIVITY", summary, false)
                        }
                    }
                }
            }
        } catch (e: Exception) { ActivityMonitor.status = "Activity unavailable: ${e.message}"; stopSelf() }
        return START_NOT_STICKY
    }
    override fun onLocationChanged(location: Location) { if (Store.currentUser?.id == owner) ActivityMonitor.record(location) }
    override fun onProviderDisabled(provider: String) { ActivityMonitor.status = "Location provider disabled: $provider" }
    override fun onProviderEnabled(provider: String) {}
    @Deprecated("Legacy callback") override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    override fun onDestroy() {
        timer?.cancel(); scope.cancel(); runCatching { manager?.removeUpdates(this) }
        ActivityMonitor.running = false; ActivityMonitor.speedKmh = null; ActivityMonitor.save(); super.onDestroy()
    }
    companion object {
        fun start(ctx: Context) {
            if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) { ActivityMonitor.status = "Location permission is required. Use setup to grant it."; return }
            try { ContextCompat.startForegroundService(ctx, Intent(ctx, ActivityService::class.java)) }
            catch (e: Exception) { ActivityMonitor.status = "Could not start activity service: ${e.message}" }
        }
        fun stop(ctx: Context) { ctx.stopService(Intent(ctx, ActivityService::class.java)) }
    }
}
