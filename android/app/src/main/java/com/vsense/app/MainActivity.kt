package com.vsense.app

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vsense.app.ui.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        Mailbox.init(this)
        RadioPackets.init(this)
        Tts.init(this)
        setContent {
            VSenseTheme {
                val user = Store.currentUser
                LaunchedEffect(user?.id) {
                    if (user != null && RadioPackets.activeProfile()?.let { it != user.id } == true) {
                        RadioSessionService.stop(this@MainActivity)
                    }
                    Mailbox.activate(user?.id)
                    if (user?.role == Role.BLIND) Assistant.resumeRadioScene(this@MainActivity, user.id)
                    if (user != null && RadioLinks.canUseRadio(this@MainActivity) &&
                        ((user.role == Role.BLIND && RadioPackets.preferredRelay(user.id) != null) ||
                            (user.role == Role.GUARDIAN && RadioPackets.autoCarry(user.id)) ||
                            RadioPackets.carryGuardians(user.id) ||
                            (user.role == Role.BLIND && Mailbox.active?.let(Mailbox::radioReady) == true))) {
                        RadioSessionService.start(this@MainActivity)
                    }
                    Mailbox.active?.let {
                        Mailbox.schedule(this@MainActivity, it.profile)
                        Mailbox.spur(this@MainActivity, it.profile)
                    }
                }
                Box(Modifier.fillMaxSize().background(VC.bg).statusBarsPadding().navigationBarsPadding()) {
                    when {
                        user == null -> LoginScreen()
                        !ProfilePrefs.setupDone -> SetupScreen(user) { ProfilePrefs.setupDone = true; ProfilePrefs.save() }
                        user.role == Role.BLIND -> BlindApp { logout() }
                        user.role == Role.GUARDIAN -> GuardianApp { logout() }
                        else -> AdminApp { logout() }
                    }
                }
            }
        }
    }
    private fun logout() {
        RadioSessionService.stop(this)
        VoiceService.stop(this)
        ActivityService.stop(this)
        GuardianSyncService.stop(this)
        Assistant.reset(this)
        FrameKeeper.clear()
        SpatialMemory.clear()
        Store.log("logout")
        Store.currentUser = null
    }
}

@Composable
fun LoginScreen() {
    var id by rememberSaveable { mutableStateOf("") }
    var pw by rememberSaveable { mutableStateOf("") }
    var name by rememberSaveable { mutableStateOf("") }
    var err by remember { mutableStateOf("") }
    var role by remember { mutableStateOf(Role.BLIND) }
    var create by remember { mutableStateOf(false) }
    var demos by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).imePadding().padding(24.dp), verticalArrangement = Arrangement.Center) {
        Logo(30)
        Gap(28)
        Text("Your world.\nA little clearer.", fontSize = 42.sp, lineHeight = 44.sp, fontWeight = FontWeight.Light)
        Gap(8)
        Dim("Choose your space to continue.")
        Gap(22)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(Role.BLIND to "Blind person", Role.GUARDIAN to "Guardian", Role.ADMIN to "AI Hub").forEach { (r, label) ->
                Pill(label, role == r) { role = r; err = ""; id = ""; pw = ""; create = false }
            }
        }
        Gap(18)
        if (create) {
            OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text("Your name") }, singleLine = true)
            Gap(8)
        }
        OutlinedTextField(id, { id = it.trim().lowercase() }, Modifier.fillMaxWidth(), label = { Text("User ID") }, singleLine = true)
        Gap(8)
        OutlinedTextField(pw, { pw = it }, Modifier.fillMaxWidth(), label = { Text("Password") }, singleLine = true, visualTransformation = PasswordVisualTransformation())
        Gap(16)
        GradientButton(if (busy) "Please wait…" else if (create) "Create local account" else "Log in", Modifier.fillMaxWidth(), enabled = !busy) {
            busy = true; err = ""
            scope.launch {
                if (create) {
                    // PBKDF2 runs off the UI thread; publish account state back on Main.
                    val validation = when {
                        !Regex("[a-z0-9_]{3,32}").matches(id) -> "Use 3–32 lowercase letters, digits or underscores."
                        name.trim().length !in 2..60 -> "Enter your name (2–60 characters)."
                        pw.length < 10 -> "Use a password of at least 10 characters."
                        Store.users.any { it.id == id } -> "That user ID already exists on this phone."
                        role == Role.ADMIN -> "Administrator accounts require provisioning."
                        else -> null
                    }
                    if (validation != null) err = validation else {
                        val hash = withContext(Dispatchers.Default) { LocalAccounts.encode(pw) }
                        Store.users.add(User(id, name.trim(), role, hash)); Store.save()
                        create = false; err = "Account created on this phone. Log in to complete setup."
                    }
                } else {
                    val u = withContext(Dispatchers.Default) { Store.authenticate(id, pw, role) }
                    if (u == null) err = "ID, password or selected role does not match."
                    else { ProfilePrefs.load(u.id); ActivityMonitor.load(u.id); Store.currentUser = u; Store.log("login ${u.role}"); pw = "" }
                }
                busy = false
            }
        }
        if (err.isNotEmpty()) { Gap(8); Text(err, color = VC.warn, fontSize = 14.sp) }
        Gap(12)
        if (role != Role.ADMIN) TextButton(onClick = { create = !create; err = "" }) {
            Text(if (create) "Already registered? Log in" else "New here? Create account", color = VC.orange)
        }
        Dim("Prototype: accounts are stored only on this phone. No Google login. Not backend authentication or cross-phone registration.")
        Gap(18)
        GhostButton(if (demos) "Hide demo profiles" else "Try demo profiles") { demos = !demos }
        if (demos) {
            Gap(10)
            Dim("Simulated accounts. Tap to fill, then log in.")
            Store.users.filter { it.id in Store.demoIds && it.role == role && (role != Role.BLIND || it.id == "aarav") }.forEach { u ->
                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ProfileAvatar(u.id, 48)
                    GhostButton(u.name) { id = u.id; pw = if (u.role == Role.ADMIN) "admin123" else "demo123" }
                }
            }
        }
    }
}
