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
    var carryGuardian by remember(user.id) { mutableStateOf(RadioPackets.carryGuardians(user.id)) }
    var cloudAddress by remember(user.id) { mutableStateOf(Mailbox.radioCloudAddress(user.id)) }
    var editCloud by remember(user.id) { mutableStateOf(false) }
    var showBluetooth by remember(user.id) { mutableStateOf(false) }
    var guardianBluetooth by remember(user.id) { mutableStateOf(RadioPackets.guardianBluetooth(user.id)) }
    var enableSceneCarry by remember(user.id) { mutableStateOf(false) }

    fun startRadio() {
        if (relay && enableSceneCarry) {
            RadioPackets.setAutoCarry(user.id, true)
            carry = true
        }
        enableSceneCarry = false
        if (!RadioSessionService.start(ctx)) message = "V-Sense could not start the radio service. Reopen this screen and try again."
    }

    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (RadioLinks.canUseRadio(ctx)) startRadio()
        else message = "Allow nearby device access to connect by radio."
    }

    fun enable(forScenes: Boolean = false) {
        enableSceneCarry = forScenes
        val missing = RadioLinks.missingPermissions(ctx)
        if (missing.isEmpty()) startRadio() else permissions.launch(missing)
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(if (relay) "Radio relay" else "Radio files", style = MaterialTheme.typography.headlineSmall)
        Text("Guardian alerts", style = MaterialTheme.typography.titleLarge)
        Dim("Nearby phones exchange encrypted alerts by Wi-Fi Direct or paired Bluetooth. A relay uploads them to the Guardian mailbox when it has internet.")
        if (!relay && !RadioLinks.active) GradientButton("Enable nearby alert delivery") { enable() }
        SwitchRow("Carry Guardian alerts for nearby people", carryGuardian) { enabled ->
            if (RadioPackets.setCarryGuardians(user.id, enabled)) {
                carryGuardian = enabled
                if (enabled) {
                    enable()
                    if (RadioPackets.guardianUploads(user.id).isNotEmpty()) Mailbox.scheduleRadioUpload(ctx, user.id)
                } else if (!relay || carry) RadioSessionService.start(ctx)
                else RadioSessionService.stop(ctx)
            }
        }
        if (carryGuardian) {
            val configured = Mailbox.supportsRadioEndpoint(Mailbox.radioCloudAddress(user.id))
            if (!configured || editCloud) {
                OutlinedTextField(cloudAddress, { cloudAddress = it.take(300) }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("Hosted Guardian mailbox address") })
                GhostButton("Save mailbox address") {
                    message = runCatching {
                        Mailbox.saveRadioCloudAddress(user.id, cloudAddress)
                        if (RadioPackets.guardianUploads(user.id).isNotEmpty()) Mailbox.scheduleRadioUpload(ctx, user.id)
                        editCloud = false
                        "Mailbox address saved."
                    }.getOrElse { it.message ?: "Check the mailbox address." }
                }
            } else GhostButton("Change hosted mailbox address") { editCloud = true }
        }
        GhostButton(if (showBluetooth) "Hide Bluetooth fallback" else "Set up Bluetooth fallback") {
            showBluetooth = !showBluetooth
            if (showBluetooth) RadioLinks.refreshBluetooth(ctx)
        }
        if (showBluetooth) {
            Dim("Pair a nearby V-Sense phone once in Android settings. You can then save it as a fallback relay.")
            GhostButton("Open Android Bluetooth pairing") { ctx.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
            GhostButton("Refresh paired phones") { RadioLinks.refreshBluetooth(ctx) }
            RadioLinks.bluetoothPeers.forEach { peer ->
                if (guardianBluetooth == peer.address) {
                    Text("Saved Bluetooth relay: ${peer.label}")
                    GhostButton("Forget Bluetooth relay") {
                        RadioPackets.saveGuardianBluetooth(user.id, null)
                        guardianBluetooth = null
                    }
                } else GhostButton("Use ${peer.label} as Bluetooth relay") {
                    RadioPackets.saveGuardianBluetooth(user.id, peer.address)
                    guardianBluetooth = peer.address
                    message = "Bluetooth relay saved."
                }
            }
        }
        Text("Scene requests", style = MaterialTheme.typography.titleLarge)
        if (relay) {
            Dim("Choose the paired laptop once. V-Sense forwards requests and brings back replies while the relay is on.")
            if (!carry || !RadioLinks.active) GradientButton("Turn on the scene relay") { enable(forScenes = true) }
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
                    if (carryGuardian) RadioSessionService.start(ctx) else RadioSessionService.stop(ctx)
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
                if (RadioLinks.active) RadioLinks.restart(ctx, user.id, false)
                savedName = null
            }
        }
        Text(if (RadioLinks.active) RadioLinks.status else "Radio paused",
            Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        if (message.isNotBlank()) Text(message, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    }
}
