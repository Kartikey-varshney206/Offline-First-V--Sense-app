package com.vsense.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Per-account consent, never shared between demo profiles. All telemetry sharing starts OFF. */
object ProfilePrefs {
    var setupDone by mutableStateOf(false)
    var wakeEnabled by mutableStateOf(true)
    var allowNetworkSpeech by mutableStateOf(false)
    var trackActivity by mutableStateOf(false)
    var autoLocation by mutableStateOf(false)
    var hourlySummary by mutableStateOf(false)
    var aiSummary by mutableStateOf(false)
    var spatialAudio by mutableStateOf(true)
    var announceKnownFaces by mutableStateOf(true)
    private var id = ""
    private val prefs get() = Store.appContext.getSharedPreferences("profile_choices", 0)
    fun load(userId: String) {
        id = userId
        setupDone = prefs.getBoolean("$id:setup", false)
        wakeEnabled = prefs.getBoolean("$id:wake", true)
        allowNetworkSpeech = prefs.getBoolean("$id:networkSpeech", false)
        trackActivity = prefs.getBoolean("$id:activity", false)
        autoLocation = prefs.getBoolean("$id:location15", false)
        hourlySummary = prefs.getBoolean("$id:hourly", false)
        aiSummary = prefs.getBoolean("$id:aiSummary", false)
        spatialAudio = prefs.getBoolean("$id:audio", true)
        announceKnownFaces = prefs.getBoolean("$id:announceKnownFaces", true)
        Store.shareFrameOnSos = prefs.getBoolean("$id:sosFrame", false)
    }
    fun save() {
        if (id.isBlank()) return
        prefs.edit().putBoolean("$id:setup", setupDone).putBoolean("$id:wake", wakeEnabled)
            .putBoolean("$id:networkSpeech", allowNetworkSpeech).putBoolean("$id:activity", trackActivity)
            .putBoolean("$id:location15", autoLocation).putBoolean("$id:hourly", hourlySummary)
            .putBoolean("$id:aiSummary", aiSummary).putBoolean("$id:audio", spatialAudio)
            .putBoolean("$id:announceKnownFaces", announceKnownFaces)
            .putBoolean("$id:sosFrame", Store.shareFrameOnSos).apply()
    }
    fun stopSharing() { autoLocation = false; hourlySummary = false; aiSummary = false; save() }
}
