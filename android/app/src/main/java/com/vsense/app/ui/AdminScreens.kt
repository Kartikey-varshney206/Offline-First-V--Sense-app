package com.vsense.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vsense.app.*
import kotlinx.coroutines.*
import java.util.UUID

private val adminScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
private fun updateModel(id: String, transform: (ModelEntry) -> ModelEntry) {
    val index = Store.models.indexOfFirst { it.id == id }; if (index >= 0) { Store.models[index] = transform(Store.models[index]); Store.save() }
}
private fun testModel(id: String) {
    if (Store.currentUser?.role != Role.ADMIN) return
    updateModel(id) { it.copy(status = "UNTESTED", active = false, detail = "Testing endpoint…") }
    val entry = Store.models.firstOrNull { it.id == id } ?: return
    val key = Store.apiKey(id)
    adminScope.launch {
        val r = withContext(Dispatchers.IO) { AiClient.test(entry, key) }
        updateModel(id) { it.copy(status = if (r.ok) "READY" else "FAILED", detail = if (r.ok) "${if (entry.acceptsImages) "Image" else "Text"} test replied: ${r.text.take(70)}" else r.text, lastTestMs = System.currentTimeMillis()) }
    }
}

@Composable
fun AdminApp(onLogout: () -> Unit) {
    if (Store.currentUser?.role != Role.ADMIN) return
    var tab by remember { mutableIntStateOf(0) }
    val items = listOf(NavItem(Icons.Filled.Dns, "Hub"), NavItem(Icons.Filled.Tune, "Connectivity"), NavItem(Icons.Filled.Shield, "Access"), NavItem(Icons.Filled.Person, "Profile"))
    Box(Modifier.fillMaxSize().background(VC.bg)) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                Logo(); Spacer(Modifier.weight(1f)); Text("Hub console", color = VC.dim)
            }
            Box(Modifier.weight(1f)) { when (tab) {
                0 -> HubScreen()
                1 -> PolicyScreen()
                2 -> AccessScreen()
                else -> Column(Modifier.padding(24.dp)) {
                    Text("Super Admin", fontSize = 32.sp, fontWeight = FontWeight.Light)
                    Dim("Demo account. This is an in-app API console, not a deployed Raspberry Pi Hub. Admin has no access to private guardian data.")
                    Gap(18); GhostButton("Log out", onClick = onLogout)
                }
            } }
        }
        GlassNav(items, tab, Modifier.align(Alignment.BottomCenter)) { tab = it }
    }
}

@Composable
fun HubScreen() {
    val ctx = LocalContext.current
    var adding by remember { mutableStateOf<String?>(null) }
    var slot by remember { mutableStateOf("general_chat") }
    var prompt by remember { mutableStateOf("Say hello in five words.") }
    var result by remember { mutableStateOf("") }
    var running by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 110.dp)) {
        SectionTitle("Intelligence, connected.")
        VCard(Modifier.fillMaxWidth().padding(horizontal = 20.dp), brush = VC.teal) {
            Text("One provider. One saved key.", fontSize = 28.sp, fontWeight = FontWeight.Light)
            Dim("Reuse its key for compatible models and tasks. Different providers still need different credentials, unless you use a gateway supporting them.")
            Gap(8)
            Dim("API base URL ≠ website. Usually ends in /v1. The app adds /chat/completions.")
            SwitchRow("Simulate internet unavailable", Store.forceInternetOff) { Store.forceInternetOff = it }
            SwitchRow("Simulate Hub unavailable", Store.forceHubOff) { Store.forceHubOff = it }
        }
        Gap(12)
        Dim("DEMO: keys encrypted on this phone. Production keeps provider keys on the Hub/backend. Adding an API entry does not upload/install a local AI model.", Modifier.padding(horizontal = 20.dp))
        SLOTS.forEach { (s, title) ->
            VCard(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp)) {
                Text(title, fontSize = 21.sp, fontWeight = FontWeight.Light)
                Dim(Orchestrator.plan(ctx, s).second)
                if (s in listOf("object_detection", "asr", "tts")) Dim("Handled locally by YOLOv8n / Android in this build; remote runtime adapters are not implemented.")
                Store.models.filter { it.slot == s }.forEach { entry ->
                    Gap(12); Text(entry.modelName, fontWeight = FontWeight.Medium)
                    Dim("${entry.location} · ${entry.baseUrl}")
                    Dim(entry.detail)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        StatusChip(entry.status, if (entry.status == "READY") VC.ok else VC.warn)
                        Spacer(Modifier.weight(1f))
                        Text("Active"); Switch(entry.active, { on -> updateModel(entry.id) { it.copy(active = on) } }, enabled = entry.status == "READY")
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        GhostButton("Retest") { testModel(entry.id) }
                        GhostButton("Remove") { Store.removeModel(entry) }
                    }
                }
                Gap(10); GradientButton("+ Add model") { adding = s }
            }
        }
        SectionTitle("Test console")
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SLOTS.filter { it.first in listOf("general_chat", "scene_description", "ocr", "vqa") }.forEach { (s, label) -> Pill(label, slot == s) { slot = s } }
        }
        Column(Modifier.padding(20.dp)) {
            OutlinedTextField(prompt, { prompt = it }, Modifier.fillMaxWidth(), label = { Text("Prompt — text-only console") })
            Gap(10); GradientButton(if (running) "Checking…" else "Run through orchestrator", enabled = !running) {
                running = true; result = ""
                scope.launch { val r = withContext(Dispatchers.IO) { Orchestrator.run(ctx, slot, prompt, null) { null } }; result = "[${r.where}] ${r.text}\n${r.detail}"; running = false }
            }
            if (result.isNotBlank()) { Gap(12); Text(result) }
        }
        SectionTitle("Processing log")
        Store.aiLog.take(15).forEach { Dim(it, Modifier.padding(horizontal = 20.dp, vertical = 3.dp)) }
    }
    adding?.let { AddModelDialog(it) { adding = null } }
}

@Composable
private fun AddModelDialog(initialSlot: String, onClose: () -> Unit) {
    var url by remember { mutableStateOf(AiClient.DEFAULT_BASE) }
    var model by remember { mutableStateOf("") }
    var key by remember { mutableStateOf("") }
    var location by remember { mutableStateOf("CLOUD") }
    var images by remember { mutableStateOf(initialSlot in listOf("scene_description", "vqa", "ocr")) }
    var reuse by remember { mutableStateOf(true) }
    var slots by remember { mutableStateOf(setOf(initialSlot)) }
    var error by remember { mutableStateOf("") }
    val saved = Store.models.firstOrNull { ProviderConfig.sameEndpoint(it.baseUrl, url) }
    AlertDialog(onDismissRequest = onClose, containerColor = VC.card, title = { Text("Connect a model") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text("1 · API base URL", fontWeight = FontWeight.Medium)
            OutlinedTextField(url, { url = it; error = "" }, Modifier.fillMaxWidth(), label = { Text("https://provider-api.example/v1") }, singleLine = true)
            Dim("Not the website homepage. Copy the OpenAI-compatible API base from your provider's docs. Don't include /chat/completions.")
            Gap(10); Text("Saved providers")
            Store.models.distinctBy { it.baseUrl }.forEach { entry ->
                TextButton(onClick = { url = entry.baseUrl; key = ""; reuse = true }) { Text(entry.baseUrl, color = VC.orange) }
            }
            Gap(8); Text("2 · Model ID", fontWeight = FontWeight.Medium)
            OutlinedTextField(model, { model = it }, Modifier.fillMaxWidth(), label = { Text("Exact provider model ID") })
            Gap(8); Text("3 · Provider API key", fontWeight = FontWeight.Medium)
            if (saved != null) SwitchRow("Reuse this provider's encrypted key", reuse) { reuse = it }
            if (saved == null || !reuse) OutlinedTextField(key, { key = it }, Modifier.fillMaxWidth(), label = { Text("API key (blank only for keyless local Hub)") }, visualTransformation = PasswordVisualTransformation(), singleLine = true)
            SwitchRow("Model accepts images (real image test)", images) { images = it }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Pill("Cloud API", location == "CLOUD") { location = "CLOUD" }
                Pill("Local Hub", location == "HUB") { location = "HUB" }
            }
            Gap(10); Dim("Use this model for:")
            SLOTS.filter { it.first in listOf("general_chat", "scene_description", "vqa", "ocr") }.forEach { (s, label) ->
                SwitchRow(label, s in slots) { on -> slots = if (on) slots + s else slots - s }
            }
            Dim("One key is reused within this endpoint only. Image/OCR tasks require a vision model; ASR/TTS use different runtime APIs.")
            if (error.isNotBlank()) Text(error, color = VC.danger)
        }
    }, confirmButton = { TextButton(onClick = {
        try {
            val normalized = ProviderConfig.normalize(url)
            require(model.trim().isNotEmpty()) { "Enter the exact model ID." }
            require(slots.isNotEmpty()) { "Select at least one task." }
            require(images || slots.none { it in listOf("scene_description", "vqa", "ocr") }) { "Visual tasks require Image-capable to be enabled." }
            val existing = saved?.takeIf { reuse && ProviderConfig.sameEndpoint(it.baseUrl, normalized) }
            require(existing != null || key.isNotBlank() || location == "HUB") { "Enter your provider key." }
            val credential = existing?.credentialId ?: UUID.randomUUID().toString()
            if (existing == null) Store.setApiKey(credential, key.trim())
            for (s in slots) {
                val id = UUID.randomUUID().toString()
                val entry = ModelEntry(id, s, location, normalized, model.trim(), "UNTESTED", "Testing…", false,
                    Store.models.count { it.slot == s && it.modelName == model.trim() } + 1, credentialId = credential, acceptsImages = images)
                Store.models.add(entry); testModel(id)
            }
            Store.save(); onClose()
        } catch (e: Exception) { error = e.message ?: "Check the fields." }
    }) { Text("Save and test", color = VC.orange) } }, dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } })
}

@Composable
fun PolicyScreen() {
    var relay by remember { mutableStateOf(Store.relayUrl) }
    var wake by remember { mutableStateOf(Store.wakeWords) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp).padding(bottom = 110.dp)) {
        Text("Connectivity", fontSize = 32.sp, fontWeight = FontWeight.Light)
        Dim("Range profiles are hints, not distance limits or interference protection. Physical range depends on hardware and surroundings. Demo linking and key exchange are not production secure.")
        SwitchRow("Nearby phone-to-phone delivery", Store.policy.enabled) { Store.policy = Store.policy.copy(enabled = it); Store.save() }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("SHORT", "MEDIUM", "LONG").forEach { p -> Pill(p.lowercase(), Store.policy.profile == p) { Store.policy = Store.policy.copy(profile = p); Store.save() } }
        }
        Gap(18); Text("Demo relay API")
        OutlinedTextField(relay, { relay = it }, Modifier.fillMaxWidth(), label = { Text("http://laptop-LAN-IP:8000") })
        Gap(8); GhostButton("Save relay") { Store.relayUrl = relay.trim(); Store.save() }
        Gap(18); Text("Wake aliases")
        OutlinedTextField(wake, { wake = it }, Modifier.fillMaxWidth(), label = { Text("Comma-separated aliases") })
        Gap(8); GhostButton("Save wake words") { Store.wakeWords = wake.lowercase(); Store.save() }
    }
}

@Composable
fun AccessScreen() {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp).padding(bottom = 110.dp)) {
        Text("Permissions", fontSize = 32.sp, fontWeight = FontWeight.Light)
        Dim("B: blind person · G: guardian · A: Hub admin. This is device-side demo authorization, not backend RBAC.")
        Perm.entries.forEach { p -> Gap(6); Text("${p.name.lowercase().replace('_', ' ')}: ${Role.entries.filter { Rbac.can(it, p) }.joinToString { it.name }}", fontSize = 14.sp) }
        Gap(20); Text("Audit log", fontSize = 22.sp)
        Store.audit.take(40).forEach { Dim(it, Modifier.padding(vertical = 3.dp)) }
    }
}
