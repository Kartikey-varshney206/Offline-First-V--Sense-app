package com.vsense.app.ui

import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.vsense.app.*

@Composable
fun RadioFilesScreen(user: User) {
    val ctx = LocalContext.current
    val relay = user.role == Role.GUARDIAN
    var carry by remember(user.id) { mutableStateOf(RadioPackets.autoCarry(user.id)) }
    var savedName by remember(user.id) { mutableStateOf(RadioPackets.relayName(user.id)) }
    var hubAddress by remember(user.id) { mutableStateOf(RadioPackets.bluetoothHub(user.id)) }
    var enrolled by remember(user.id) { mutableStateOf(RadioPackets.enrollment(user.id) != null) }
    var editing by remember(user.id) { mutableStateOf(false) }
    var code by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var preferRelay by remember(user.id) { mutableStateOf(RadioPackets.routerless(user.id)) }

    fun startRadio() {
        if (relay) {
            RadioPackets.setAutoCarry(user.id, true)
            carry = true
        }
        if (!RadioSessionService.start(ctx)) message = "V-Sense could not start the radio service. Reopen this screen and try again."
    }

    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (RadioLinks.missingPermissions(ctx).isEmpty()) startRadio()
        else message = "Allow nearby device access to connect by radio."
    }

    fun enable() {
        val missing = RadioLinks.missingPermissions(ctx)
        if (missing.isEmpty()) startRadio() else permissions.launch(missing)
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(if (relay) "Radio relay" else "Radio files", style = MaterialTheme.typography.headlineSmall)
        if (relay) {
            Dim("Choose the paired laptop once. V-Sense forwards requests and brings back replies while the relay is on.")
            if (!carry || !RadioLinks.active) GradientButton("Turn on relay") { enable() }
            if (RadioLinks.active && RadioLinks.carrying) {
                Text(if (hubAddress == null) "Choose your laptop" else "Relay is on")
                val selected = RadioLinks.bluetoothPeers.firstOrNull { it.address == hubAddress }
                selected?.let { Text("Saved Hub: ${it.label}") }
                if (selected == null && hubAddress != null) Dim("Waiting for your saved Bluetooth Hub.")
                RadioLinks.bluetoothPeers.filter { it.address != hubAddress }.forEach { peer ->
                    GhostButton("Use ${peer.label} as Hub") {
                        RadioPackets.saveBluetoothHub(user.id, peer.address)
                        hubAddress = peer.address
                        message = "Hub saved. Requests will forward automatically."
                    }
                }
                if (hubAddress == null || selected == null) {
                    GhostButton("Open Android Bluetooth pairing") { ctx.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
                    GhostButton("Refresh paired laptops") { RadioLinks.refreshBluetooth(ctx) }
                }
                GhostButton("Turn off relay") {
                    RadioPackets.setAutoCarry(user.id, false)
                    carry = false
                    RadioSessionService.stop(ctx)
                }
            }
        } else {
            Dim("Choose your relay once. From the camera, say “describe the scene” or ask a question. V-Sense will route the request and speak the reply.")
            if (!enrolled || editing) {
                OutlinedTextField(code, { code = it.take(2200) }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("Hub setup code") }, visualTransformation = PasswordVisualTransformation())
                GhostButton("Save Hub setup") {
                    message = runCatching {
                        RadioPackets.saveEnrollment(user.id, code)
                        enrolled = true
                        editing = false
                        code = ""
                        "Hub setup saved."
                    }.getOrElse { "Check the setup code from Received Files and try again." }
                }
                if (enrolled) GhostButton("Cancel change") { editing = false; code = "" }
            } else {
                Text("Hub enrolled")
                GhostButton("Change Hub setup") { editing = true }
            }
            savedName?.let { Text("Saved relay: $it") }
            if (!RadioLinks.active) GradientButton(if (savedName == null) "Find my relay phone" else "Resume saved relay") { enable() }
            if (RadioLinks.active) {
                val peers = RadioLinks.wifiPeers.filter { it.relay && it.id != RadioPackets.preferredRelay(user.id) }
                if (savedName == null) Text("Choose your relay phone")
                peers.forEach { peer ->
                    GhostButton("Use ${peer.label} as my relay") {
                        RadioLinks.chooseRelay(ctx, user.id, peer)
                        savedName = peer.label
                        message = "Relay saved. You can return to the camera."
                        Assistant.say(message)
                    }
                }
                GhostButton("Scan for relay phones") { RadioLinks.scan(ctx) }
            }
            if (savedName != null) GhostButton("Forget saved relay") {
                RadioPackets.clearRelay(user.id)
                RadioSessionService.stop(ctx)
                savedName = null
            }
            SwitchRow("Prefer Wi-Fi Direct even when online", preferRelay) {
                RadioPackets.setRouterless(user.id, it)
                preferRelay = it
            }
        }
        Text(if (RadioLinks.active) RadioLinks.status else "Radio paused",
            Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        if (message.isNotBlank()) Text(message, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    }
}
