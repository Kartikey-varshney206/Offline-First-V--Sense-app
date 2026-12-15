package com.vsense.app.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vsense.app.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import kotlin.math.roundToInt

@Composable
fun MailboxScreen(user: User, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val session = Mailbox.active?.takeIf { it.profile == user.id }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    val run: (suspend () -> String) -> Unit = { action ->
        if (!busy) {
            busy = true
            scope.launch {
                status = "Working…"
                try { status = action() }
                catch (error: CancellationException) { throw error }
                catch (error: Exception) { status = Mailbox.userError(error) }
                finally { busy = false }
            }
        }
    }

    Column(modifier.verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(if (user.role == Role.BLIND) "Online guardians" else "Online Guardian inbox", fontSize = 28.sp)
        if (session == null) {
            MailboxLogin(user, busy) { address, pin, username, password, name, code, create ->
                run {
                    Mailbox.signIn(context, user, address, pin, username, password, name, code, create)
                    "Signed in to the online mailbox."
                }
            }
        } else {
            Text("Signed in as ${session.name} (@${session.username})")
            LaunchedEffect(session.scope) {
                while (true) {
                    try { Mailbox.sync(context, session) }
                    catch (error: CancellationException) { throw error }
                    catch (error: Exception) { if (!busy) status = Mailbox.userError(error) }
                    delay(if (session.role == Role.GUARDIAN) 4_000 else 5_000)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(enabled = !busy, onClick = { run { Mailbox.sync(context, session); "Mailbox refreshed." } }) {
                    Text("Refresh mailbox")
                }
                TextButton(enabled = !busy, onClick = { run { Mailbox.signOut(context, session); "Mailbox signed out." } }) {
                    Text("Sign out of mailbox")
                }
            }
            if (session.role == Role.GUARDIAN) {
                val permission = androidx.activity.compose.rememberLauncherForActivityResult(
                    androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
                ) { granted -> status = if (granted) "Guardian notifications enabled." else "Use Refresh mailbox to check for alerts." }
                if (android.os.Build.VERSION.SDK_INT >= 33 &&
                    context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    GhostButton("Enable Guardian notifications") { permission.launch(android.Manifest.permission.POST_NOTIFICATIONS) }
                }
            }
            val indexFlow = remember(session.scope) { Mailbox.db.mailbox().observeIndex(session.scope) }
            val index by indexFlow.collectAsState(initial = null)
            val links = remember(index?.links) { Mailbox.links(index?.links ?: "[]") }
            if (session.role == Role.BLIND) SenderMailbox(session, links, busy, run)
            else GuardianMailbox(session, links, busy, run)
        }
        if (status.isNotBlank()) Text(status, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    }
}

@Composable
private fun MailboxLogin(
    user: User, busy: Boolean, onSubmit: (String, String, String, String, String, String, Boolean) -> Unit,
) {
    var address by remember { mutableStateOf(Mailbox.savedAddress()) }
    var pin by remember { mutableStateOf(Mailbox.savedPin()) }
    var username by remember { mutableStateOf(Mailbox.savedUsername(user.id)) }
    var password by remember { mutableStateOf("") }
    var displayName by remember { mutableStateOf(user.name) }
    var code by remember { mutableStateOf("") }
    var create by remember { mutableStateOf(false) }
    var connection by remember { mutableStateOf(false) }
    var setupCode by remember { mutableStateOf("") }
    var setupStatus by remember { mutableStateOf("") }
    if (address.isBlank() && !connection) {
        LabField("Mailbox setup code", setupCode) { setupCode = it.take(650) }
        GhostButton("Use setup code from laptop Hub") {
            setupStatus = runCatching {
                Mailbox.importConnection(setupCode)
                address = Mailbox.savedAddress()
                pin = Mailbox.savedPin()
                setupCode = ""
                "Mailbox connection saved."
            }.getOrElse { "Check the setup code or enter the connection manually." }
        }
        GhostButton("Enter mailbox connection manually") { connection = true }
    }
    if (connection) {
        LabField("Mailbox HTTPS address", address) { address = it }
        LabField("Certificate SHA-256 pin for laptop pilot", pin) { pin = it }
    } else if (address.isNotBlank()) {
        Text("Saved mailbox address")
        GhostButton("Change mailbox connection") { connection = true }
    }
    if (setupStatus.isNotBlank()) Text(setupStatus)
    LabField("Online username", username) { username = it }
    OutlinedTextField(password, { password = it }, Modifier.fillMaxWidth(),
        label = { Text("Online password") }, singleLine = true, visualTransformation = PasswordVisualTransformation())
    if (create) {
        LabField("Display name", displayName) { displayName = it }
        OutlinedTextField(code, { code = it }, Modifier.fillMaxWidth(),
            label = { Text("Pilot enrollment code") }, singleLine = true, visualTransformation = PasswordVisualTransformation())
    }
    GradientButton(if (create) "Create online account" else "Sign in to mailbox", enabled = !busy && address.isNotBlank()
        && username.isNotBlank() && password.length >= 12 && (!create || code.isNotBlank())) {
        val submittedPassword = password
        password = ""
        onSubmit(address, pin, username, submittedPassword, displayName, code, create)
    }
    GhostButton(if (create) "Use an existing online account" else "Register an online account") { create = !create }
}

@Composable
private fun LabField(label: String, value: String, change: (String) -> Unit) {
    OutlinedTextField(value, change, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true)
}

@Composable
private fun SenderMailbox(session: MailboxSession, links: List<MailboxLink>, busy: Boolean, run: (suspend () -> String) -> Unit) {
    val context = LocalContext.current
    var guardian by remember(session.scope) { mutableStateOf("") }
    var location by remember(session.scope) { mutableStateOf(false) }
    var snapshots by remember(session.scope) { mutableStateOf(false) }
    var invite by remember(session.scope) { mutableStateOf("") }
    var message by remember(session.scope) { mutableStateOf("") }
    var recipient by remember(session.scope) { mutableStateOf<String?>(null) }
    LabField("Guardian's online username", guardian) { guardian = it }
    SwitchRow("Share location with this guardian during SOS", location) { location = it }
    SwitchRow("Allow an SOS snapshot for this guardian", snapshots) { snapshots = it }
    GradientButton("Create guardian invitation", enabled = !busy && guardian.isNotBlank()) {
        run {
            invite = Mailbox.invite(session, guardian, location, snapshots)
            "Invitation created. Send the code privately to this guardian. It expires in 15 minutes."
        }
    }
    if (invite.isNotEmpty()) {
        val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
        Text("Invitation code $invite")
        TextButton(onClick = { clipboard.setText(androidx.compose.ui.text.AnnotatedString(invite)) }) { Text("Copy invitation code") }
    }
    links.forEach { link ->
        VCard {
            Text("${link.name} (@${link.username})")
            Dim("SOS location ${if (link.location) "allowed" else "off"} · snapshot ${if (link.snapshot) "allowed" else "off"}")
            Row {
                TextButton(onClick = { recipient = link.id }) { Text("Message ${link.name}") }
                TextButton(enabled = !busy, onClick = { run { Mailbox.revoke(context, session, link); "Guardian link revoked." } }) {
                    Text("Revoke ${link.name}")
                }
            }
        }
    }
    val selected = links.firstOrNull { it.id == recipient }
    if (selected != null) {
        OutlinedTextField(message, { message = it.take(2000) }, Modifier.fillMaxWidth(), label = { Text("Message to ${selected.name}") })
        GradientButton("Send to ${selected.name}", enabled = !busy && message.isNotBlank()) {
            run {
                val queued = Mailbox.enqueue(context, session, "MESSAGE", message, setOf(selected.id), radio = true)
                if (queued > 0) { message = ""; "Message queued for a nearby relay." } else "That guardian is no longer linked."
            }
        }
    }
    val outbox = remember(session.scope) { Mailbox.db.mailbox().observeOutbox(session.scope) }
    val outgoing by outbox.collectAsState(initial = emptyList())
    Text("Delivery status", fontSize = 22.sp)
    if (outgoing.isEmpty()) Dim("Sent messages and alerts will appear here.")
    for (row in outgoing.take(50)) {
        VCard {
            Text("${if (row.kind == "SOS") "SOS to" else "Message to"} ${row.recipient}")
            Dim(when (row.status) {
                "QUEUED", "ONLINE_PILOT_QUEUED" -> "Queued"
                "RADIO_QUEUED" -> "Queued for radio delivery. No cloud receipt yet."
                "SERVER_ACCEPTED" -> "Accepted by server"
                "RECEIVED" -> "Received on Guardian device"
                "ACKNOWLEDGED" -> "Acknowledged by Guardian"
                "REVOKED" -> "Guardian link revoked"
                "EXPIRED" -> "Expired"
                else -> "Unable to deliver"
            })
        }
    }
}

@Composable
private fun GuardianMailbox(session: MailboxSession, links: List<MailboxLink>, busy: Boolean, run: (suspend () -> String) -> Unit) {
    val context = LocalContext.current
    var code by remember(session.scope) { mutableStateOf("") }
    var imageFor by remember(session.scope) { mutableStateOf<String?>(null) }
    var image by remember(session.scope) { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
    LabField("One-use invitation code", code) { code = it }
    GradientButton("Accept guardian invitation", enabled = !busy && code.isNotBlank()) {
        run {
            Mailbox.accept(context, session, code)
            code = ""
            "Guardian invitation accepted."
        }
    }
    val inboxFlow = remember(session.scope) { Mailbox.db.mailbox().observeInbox(session.scope) }
    val inbox by inboxFlow.collectAsState(initial = emptyList())
    val byId = links.associateBy { it.id }
    Text("Recent messages", fontSize = 22.sp)
    val visible = inbox.filter { it.link in byId && it.expiresAt > System.currentTimeMillis() }
    if (visible.isEmpty()) Dim("Messages from linked senders will appear here.")
    for (row in visible.take(50)) {
        val peer = byId.getValue(row.link)
        VCard {
            Text(if (row.kind == "SOS") "SOS from ${peer.name}" else "Message from ${peer.name}")
            Text(row.body)
            Dim(Store.fmt(row.sentAt))
            row.location?.let { raw ->
                val value = JSONObject(raw)
                val age = (System.currentTimeMillis() - value.getLong("captured_at")).coerceAtLeast(0) / 60_000
                Dim("Location ${if (age > 5) "is stale · " else ""}${age} min old · ±${value.getDouble("accuracy_m").roundToInt()} m")
                TextButton(onClick = {
                    val coordinates = "${value.getDouble("latitude")},${value.getDouble("longitude")}"
                    val uri = android.net.Uri.parse("geo:$coordinates?q=$coordinates")
                    runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, uri)) }
                }) { Text("Open shared location") }
            }
            if (row.hasSnapshot) {
                TextButton(enabled = !busy, onClick = { run {
                    val bytes = Mailbox.snapshot(session, row)
                    val decoded = bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
                    image = decoded?.asImageBitmap()
                    imageFor = row.id
                    if (image != null) "Snapshot loaded." else "Snapshot unavailable."
                } }) { Text("View shared SOS snapshot") }
                if (imageFor == row.id) image?.let { Image(it, "Shared SOS camera snapshot", Modifier.heightIn(max = 200.dp)) }
            }
            if (row.acknowledged) Dim("Acknowledged")
            else TextButton(enabled = !busy, onClick = { run {
                Mailbox.acknowledge(session, row)
                "Acknowledgement sent."
            } }) { Text("Acknowledge alert") }
        }
    }
    links.forEach { link ->
        TextButton(enabled = !busy, onClick = { run { Mailbox.revoke(context, session, link); "Sender link removed." } }) {
            Text("Remove link to ${link.name}")
        }
    }
}
