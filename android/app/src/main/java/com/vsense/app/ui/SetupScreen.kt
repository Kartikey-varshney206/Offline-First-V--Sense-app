package com.vsense.app.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vsense.app.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SetupScreen(user: User, onDone: () -> Unit) {
    var permissionStatus by remember { mutableStateOf("Permissions are requested only when you choose to grant them.") }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        permissionStatus = if (result.values.all { it }) "Selected permissions granted. You can change them in Android settings." else "Some permissions were declined. Related features will remain unavailable."
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp)) {
        ProfileAvatar(user.id, 80)
        Gap(18)
        Text("Make it yours,\n${user.name}.", fontSize = 40.sp, lineHeight = 43.sp, fontWeight = FontWeight.Light)
        Dim("First-time setup · ${user.role.name.lowercase().replaceFirstChar { it.uppercase() }} · local prototype")
        Gap(20)
        if (user.role == Role.BLIND) {
            ProfileOptions(startServices = false)
            Gap(18)
            Text("Choose your circle", fontSize = 25.sp, fontWeight = FontWeight.Light)
            Dim("Location and activity are separate permissions. Only enabled, active links can receive each type of update.")
            val links = Store.linksOfBlind(user.id)
            if (links.isEmpty()) Dim("No guardians linked. Add a demo guardian later in Settings → Guardians. Automatic updates cannot reach anyone until linked.")
            links.forEach { link ->
                Gap(10); VCard(Modifier.fillMaxWidth()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { ProfileAvatar(link.guardianId, 48); Text(Store.nameOf(link.guardianId), fontSize = 21.sp) }
                    SwitchRow("Allow location", link.canLocation) { Store.updateLink(link, link.copy(canLocation = it)) }
                    SwitchRow("Allow activity summaries", link.canActivity) { Store.updateLink(link, link.copy(canActivity = it)) }
                    SwitchRow("Allow emergency snapshot", link.canFrame) { Store.updateLink(link, link.copy(canFrame = it)) }
                }
            }
        } else if (user.role == Role.GUARDIAN) {
            Dim("Your landing page shows people who linked you. Tap a person to see only their permitted activity, alerts and coordinates. A received location opens Google Maps; no Google account integration is added to V-Sense.")
        } else Dim("Configure a provider in Hub → Add model after setup. One encrypted key can serve multiple models at the same API endpoint. Do not enter your key into a website homepage URL.")
        Gap(20)
        Text("Phone permissions", fontSize = 25.sp, fontWeight = FontWeight.Light)
        Dim("Camera stays in the blind interface. Location and microphone services show persistent notifications. Tracking is not guaranteed after force-stop, reboot or vendor battery restrictions.")
        Gap(10)
        GhostButton("Grant selected permissions") {
            val permissions = mutableListOf<String>()
            if (user.role == Role.BLIND) permissions += Manifest.permission.CAMERA
            if ((user.role == Role.BLIND && ProfilePrefs.wakeEnabled) || user.role == Role.GUARDIAN) permissions += Manifest.permission.RECORD_AUDIO
            if (user.role != Role.ADMIN) {
                permissions += Manifest.permission.ACCESS_FINE_LOCATION; permissions += Manifest.permission.ACCESS_COARSE_LOCATION
                if (Build.VERSION.SDK_INT >= 31) { permissions += Manifest.permission.BLUETOOTH_SCAN; permissions += Manifest.permission.BLUETOOTH_ADVERTISE; permissions += Manifest.permission.BLUETOOTH_CONNECT }
                if (Build.VERSION.SDK_INT >= 33) permissions += Manifest.permission.NEARBY_WIFI_DEVICES
            }
            if (Build.VERSION.SDK_INT >= 33) permissions += Manifest.permission.POST_NOTIFICATIONS
            if (permissions.isNotEmpty()) launcher.launch(permissions.toTypedArray())
        }
        Gap(6); Dim(permissionStatus)
        if (user.role == Role.ADMIN) { Gap(20); ConnectionCheck() }
        Gap(22)
        GradientButton("Save setup and continue", Modifier.fillMaxWidth()) { ProfilePrefs.save(); onDone() }
        Gap(12)
        Dim("No continuous camera or microphone recordings go to guardians. AI camera requests send a recent image only when you ask. Optional AI activity summaries send aggregate metrics, not your route.")
    }
}

@Composable
fun ProfileOptions(startServices: Boolean = true) {
    val ctx = LocalContext.current
    fun persistAndSync() {
        ProfilePrefs.save()
        if (!startServices) return
        if (ProfilePrefs.wakeEnabled) VoiceService.start(ctx) else VoiceService.stop(ctx)
        if (ProfilePrefs.trackActivity || ProfilePrefs.autoLocation || ProfilePrefs.hourlySummary) ActivityService.start(ctx) else ActivityService.stop(ctx)
    }
    VCard(Modifier.fillMaxWidth()) {
        Text("Voice and privacy", fontSize = 25.sp, fontWeight = FontWeight.Light)
        SwitchRow("Hands-free: Hey Rubix / Hey V-Sense", ProfilePrefs.wakeEnabled) { ProfilePrefs.wakeEnabled = it; persistAndSync() }
        SwitchRow("Allow system/network speech when on-device speech is unavailable", ProfilePrefs.allowNetworkSpeech && !Store.offlineOnly) {
            if (!Store.offlineOnly) ProfilePrefs.allowNetworkSpeech = it
            persistAndSync()
            if (startServices && Assistant.wakeOn) { Assistant.setWake(ctx, false); Assistant.setWake(ctx, true) }
        }
        Dim(if (Store.offlineOnly) "Offline-only mode blocks network speech and cloud/provider calls. Install on-device speech packs or deliberately enable online mode below." else "On-device speech is preferred. A system recognizer may send speech to its provider if you enable network speech. This is a battery-using prototype, not a low-power keyword engine.")
        SwitchRow("Spatial stereo audio cues", ProfilePrefs.spatialAudio) { ProfilePrefs.spatialAudio = it; persistAndSync() }
        Gap(14); Text("AI network policy", fontSize = 25.sp, fontWeight = FontWeight.Light)
        SwitchRow("Allow online AI processing", !Store.offlineOnly) {
            Store.offlineOnly = !it
            if (!it) Store.currentUser?.id?.let(RadioPackets::cancelProviderIfNeeded)
            Store.save()
            if (startServices && Assistant.wakeOn) { Assistant.setWake(ctx, false); Assistant.setWake(ctx, true) }
        }
        Dim("When enabled, a requested camera image can go to NVIDIA or Groq from this phone, or to an online AI provider through the paired Hub. Network speech has its own setting. Offline-only uses local Hub processing.")
        Store.currentUser?.takeIf { it.role == Role.BLIND && startServices }?.let { profile ->
            PhoneVisionSettings("NVIDIA", profile.id, Store.phoneNvidiaKey(profile.id)) { Store.savePhoneNvidiaKey(profile.id, it) }
            PhoneVisionSettings("Groq", profile.id, Store.phoneGroqKey(), Store::savePhoneGroqKey)
        }
        Gap(14); Text("Activity and sharing", fontSize = 25.sp, fontWeight = FontWeight.Light)
        SwitchRow("Continuously observe GPS walking/movement speed on this phone", ProfilePrefs.trackActivity) {
            ProfilePrefs.trackActivity = it; if (!it) { ProfilePrefs.hourlySummary = false; ProfilePrefs.aiSummary = false }; persistAndSync()
        }
        SwitchRow("Send location to permitted guardians every 15 minutes", ProfilePrefs.autoLocation) { ProfilePrefs.autoLocation = it; persistAndSync() }
        SwitchRow("Send the last hour's concise activity summary", ProfilePrefs.hourlySummary) {
            ProfilePrefs.hourlySummary = it; if (it) ProfilePrefs.trackActivity = true else ProfilePrefs.aiSummary = false; persistAndSync()
        }
        if (ProfilePrefs.hourlySummary) SwitchRow("Use configured AI to summarize aggregate activity", ProfilePrefs.aiSummary) { ProfilePrefs.aiSummary = it; persistAndSync() }
        Dim("Activity uses actual GPS speed and measured coverage, not invented steps. Poor fixes and missing data stay unknown. Hourly summaries start after one hour of service operation. Optional AI receives only aggregate activity statistics.")
        Gap(10)
        GhostButton("Stop all automatic guardian sharing") { ProfilePrefs.stopSharing(); if (!ProfilePrefs.trackActivity) ActivityService.stop(ctx) }
        Gap(8)
        GhostButton("Stop activity tracking and sharing") {
            ProfilePrefs.trackActivity = false; ProfilePrefs.stopSharing(); ActivityService.stop(ctx)
        }
    }
}

@Composable
private fun PhoneVisionSettings(provider: String, profile: String, existingKey: String?, saveKey: (String?) -> Boolean) {
    var saved by remember(profile) { mutableStateOf(!existingKey.isNullOrBlank()) }
    var editing by remember(profile) { mutableStateOf(false) }
    var key by remember(profile) { mutableStateOf("") }
    var status by remember(profile) { mutableStateOf("") }
    Text("$provider on this phone", fontSize = 20.sp, fontWeight = FontWeight.Light)
    if (provider == "Groq") Dim("Online scene descriptions use ${AiClient.GROQ_VISION_MODEL} when NVIDIA is unavailable. The Groq key applies to this phone.")
    if (saved) Dim("$provider key saved.")
    if (editing) {
        OutlinedTextField(key, { key = it.take(512) }, Modifier.fillMaxWidth(), singleLine = true,
            label = { Text("$provider API key") }, visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
        GhostButton("Save $provider key") {
            val value = key.trim()
            if (value.length !in 12..512 || value.any { it !in '!'..'~' }) {
                status = "Enter a valid $provider API key without spaces."
            } else if (saveKey(value)) {
                key = ""
                saved = true
                editing = false
                status = "$provider key saved on this phone."
            } else status = "The phone could not save the key."
        }
        TextButton(onClick = { editing = false; key = "" }) { Text("Cancel") }
    } else {
        GhostButton(if (saved) "Change $provider key" else "Add $provider key") { editing = true; status = "" }
        if (saved) TextButton(onClick = {
            if (saveKey(null)) { saved = false; status = "$provider key removed." }
            else status = "The phone could not remove the key."
        }) { Text("Remove $provider key") }
    }
    if (status.isNotEmpty()) Text(status)
}

@Composable
fun ConnectionCheck() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf("") }
    VCard(Modifier.fillMaxWidth()) {
        Text("Try your AI connection", fontSize = 25.sp, fontWeight = FontWeight.Light)
        Dim("Model configured: ${Store.models.count { it.active && it.status == "READY" }} active entries. This is configuration, not a live health claim.")
        Dim("To add credentials, log in as AI Hub (demo admin / admin123). No keys are displayed in the blind or guardian interface.")
        Gap(8)
        GradientButton(if (busy) "Testing…" else "Test configured AI", enabled = !busy) {
            busy = true; result = ""
            scope.launch {
                val r = withContext(Dispatchers.IO) { Orchestrator.run(ctx, "general_chat", "Reply with the single word ready.", null) { null } }
                result = if (r.where == Where.NONE) "No AI connection succeeded. ${r.detail}" else "${r.where} replied: ${r.text}"
                busy = false
            }
        }
        if (result.isNotBlank()) { Gap(8); Text(result, fontSize = 14.sp) }
    }
}

@Composable
fun ActivityPanel() {
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(1000); tick++ } }
    VCard(Modifier.fillMaxWidth()) {
        Text("Your activity", fontSize = 25.sp, fontWeight = FontWeight.Light)
        Dim(ActivityMonitor.status)
        @Suppress("UNUSED_VARIABLE") val redraw = tick
        val speed = ActivityMonitor.speedKmh?.takeIf { System.currentTimeMillis() - ActivityMonitor.lastFixMs < 45000 }
        Text(speed?.let { "%.1f km/h".format(it) } ?: "Speed unavailable", fontSize = 30.sp, fontWeight = FontWeight.Light)
        Dim(ActivityMonitor.stats().summary())
        if (ActivityMonitor.lastSummary.isNotBlank()) { Gap(8); Text(ActivityMonitor.lastSummary) }
        Gap(10); GhostButton("Clear local activity history") { ActivityMonitor.clear() }
    }
}
