package com.vsense.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.vsense.app.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max

@Composable
fun BlindApp(onLogout: () -> Unit) {
    val ctx = LocalContext.current
    var settings by remember { mutableStateOf(false) }
    var page by remember { mutableIntStateOf(0) }
    LaunchedEffect(Assistant.settingsRequested) {
        if (Assistant.settingsRequested) { settings = true; page = 1; Assistant.settingsRequested = false }
    }
    LaunchedEffect(Store.currentUser?.id) {
        if (ProfilePrefs.wakeEnabled && ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) VoiceService.start(ctx)
        if ((ProfilePrefs.trackActivity || ProfilePrefs.autoLocation || ProfilePrefs.hourlySummary) && ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED) ActivityService.start(ctx)
    }
    if (!settings) VisionScreen(onSettings = { settings = true }) else {
        BackHandler { settings = false }
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { settings = false }) { Icon(Icons.Filled.ArrowBack, "Return to camera") }
                Text("Your settings", fontSize = 28.sp, fontWeight = FontWeight.Light)
            }
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("Preferences", "Guardians", "Memory", "Contacts", "Online guardians").forEachIndexed { i, label -> Pill(label, page == i) { page = i } }
            }
            Box(Modifier.weight(1f)) {
                when (page) {
                    0 -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp)) {
                        ProfileOptions()
                        Gap(12)
                        HubConnectionCard()
                        Gap(12)
                        ConnectionCheck()
                        Gap(12)
                        ActivityPanel()
                        Gap(12)
                        GhostButton("Run first-time setup again") { ProfilePrefs.setupDone = false; ProfilePrefs.save() }
                        Gap(12)
                        GhostButton("Log out", onClick = onLogout)
                    }
                    1 -> BlindGuardians()
                    2 -> MemoryPanel()
                    3 -> BlindProfile(onLogout)
                    else -> Store.currentUser?.let { MailboxScreen(it, Modifier.fillMaxSize()) }
                }
            }
        }
    }
}

@Composable
fun HubConnectionCard() {
    val scope = rememberCoroutineScope()
    var endpoint by remember { mutableStateOf(Store.hubConfig?.endpoint ?: "") }
    var pin by remember { mutableStateOf(Store.hubConfig?.certSha256 ?: "") }
    var invitation by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("V-Sense phone") }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf("") }
    val config = Store.hubConfig
    VCard(Modifier.fillMaxWidth()) {
        Text("Laptop Hub connection", fontSize = 25.sp, fontWeight = FontWeight.Light)
        Dim("Pair only after the laptop dashboard creates a one-use invitation. The address must be a literal private IPv4 HTTPS:8766 endpoint; no radio or internet-sharing state is changed.")
        if (config != null) {
            Gap(8)
            Text("Paired/configured", color = VC.ok, fontWeight = FontWeight.Medium)
            Dim("${config.endpoint} · certificate pin ${config.certSha256.take(16)}… · policy ${config.policy}")
            Dim("This label does not claim that the Hub or a physical radio is reachable.")
        }
        Gap(8)
        OutlinedTextField(endpoint, { endpoint = it }, Modifier.fillMaxWidth(), label = { Text("Hub address (https://private-ip:8766)") }, singleLine = true)
        Gap(6)
        OutlinedTextField(pin, { pin = it }, Modifier.fillMaxWidth(), label = { Text("Server certificate SHA-256 pin") }, singleLine = true)
        Gap(6)
        OutlinedTextField(invitation, { invitation = it }, Modifier.fillMaxWidth(), label = { Text("One-use pairing invitation") }, singleLine = true)
        Gap(6)
        OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text("Device name (optional)") }, singleLine = true)
        Gap(8)
        GradientButton(if (busy) "Pairing…" else "Pair with invitation", enabled = !busy) {
            busy = true; result = ""
            scope.launch {
                val r = withContext(Dispatchers.IO) { HubClient.pair(endpoint, pin, invitation, name) }
                result = r.detail
                if (r.ok) invitation = ""
                busy = false
            }
        }
        if (config != null) {
            Gap(8)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GhostButton("Test capabilities") {
                    busy = true; result = ""
                    scope.launch {
                        val r = withContext(Dispatchers.IO) { HubClient.capabilities() }
                        result = if (r.ok && r.snapshot != null) {
                            val tasks = r.snapshot.capabilities.joinToString { it.task }
                            "Healthy response. Policy ${r.snapshot.policy}; capabilities: ${tasks.ifBlank { "none" }}"
                        } else r.detail
                        busy = false
                    }
                }
                GhostButton("Disconnect") {
                    scope.launch {
                        val removed = withContext(Dispatchers.IO) { HubClient.disconnect() }
                        result = if (removed) "Hub disconnected and its encrypted credential was removed."
                            else "Could not confirm removal of the saved Hub credential."
                    }
                }
            }
        }
        if (result.isNotBlank()) { Gap(8); Text(result, fontSize = 14.sp, color = if (result.startsWith("Healthy") || result.startsWith("Paired")) VC.ok else VC.warn) }
    }
}

@Composable
fun VisionScreen(onSettings: () -> Unit = {}) {
    val ctx = LocalContext.current
    var has by remember { mutableStateOf(ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { has = it }
    var front by remember { mutableStateOf(false) }
    var dets by remember { mutableStateOf(emptyList<Det>()) }
    var status by remember { mutableStateOf(Detector.status) }
    var frameAspect by remember { mutableFloatStateOf(3f / 4f) }
    var network by remember { mutableStateOf(Orchestrator.internetUp(ctx)) }
    val hub = Store.hubConfig
    val relay = Store.relayUrl
    val guardians = Store.linksOfBlind(Store.currentUser?.id.orEmpty()).map { it.guardianId }.distinct()
    val onlineMailbox = Mailbox.active?.takeIf { it.profile == Store.currentUser?.id }
    val onlineIndexFlow = remember(onlineMailbox?.scope) {
        onlineMailbox?.let { Mailbox.db.mailbox().observeIndex(it.scope) } ?: kotlinx.coroutines.flow.flowOf(null)
    }
    val onlineIndex by onlineIndexFlow.collectAsState(initial = null)
    val onlineCount = remember(onlineIndex?.links) { Mailbox.links(onlineIndex?.links ?: "[]").size }
    val hubBadge by produceState("Checking Hub" to VC.orange, hub, Store.offlineOnly, Store.forceHubOff) {
        val offline = Store.offlineOnly
        if (hub == null || Store.forceHubOff) {
            value = "Hub disconnected" to VC.danger
            return@produceState
        }
        while (true) {
            val snapshot = withContext(Dispatchers.IO) { HubClient.capabilities().snapshot }
            val cloudTasks = snapshot?.capabilities.orEmpty().filter { it.source == "CLOUD_VIA_HUB" }.map { it.task }.toSet()
            value = when {
                snapshot == null -> "Hub unreachable" to VC.danger
                offline || snapshot.policy != "AUTO" -> "Hub · local only" to VC.orange
                HubClient.onlineSceneDegraded(hub) || !cloudTasks.containsAll(setOf("scene_description", "ocr", "vqa", "general_chat")) ->
                    "Hub · limited AI" to VC.orange
                else -> "Hub connected" to VC.ok
            }
            delay(10000)
        }
    }
    val guardianBadge by produceState("Checking guardians" to VC.orange, relay, guardians, onlineMailbox?.scope, onlineCount) {
        if (onlineMailbox != null) {
            value = if (onlineCount == 0) "No online guardians linked" to VC.orange else
                "Guardian mailbox · $onlineCount linked" to VC.ok
            return@produceState
        }
        if (guardians.isEmpty() || relay.isBlank()) {
            value = if (guardians.isEmpty()) "No linked guardians" to VC.danger else "Guardian relay not set" to VC.danger
            return@produceState
        }
        while (true) {
            val online = withContext(Dispatchers.IO) {
                val results = guardians.chunked(32).map { Relay.onlineGuardians(relay, it) }
                if (results.any { it == null }) null else results.filterNotNull().flatten().toSet()
            }
            val count = guardians.count { it in online.orEmpty() }
            value = when {
                online == null -> "Guardian relay unreachable" to VC.danger
                count == 0 -> "Guardians offline" to VC.danger
                count < guardians.size -> "$count of ${guardians.size} guardians online" to VC.orange
                else -> "$count of ${guardians.size} guardians online" to VC.ok
            }
            delay(3000)
        }
    }
    var downloadAttempt by remember { mutableIntStateOf(0) }
    val main = remember { Handler(Looper.getMainLooper()) }
    val audio by rememberUpdatedState(ProfilePrefs.spatialAudio)
    LaunchedEffect(Assistant.cameraFlipRequests) {
        if (Assistant.cameraFlipRequests > 0) { front = !front; dets = emptyList(); SpatialMemory.clear(); FrameKeeper.clear(); Assistant.cameraFlipRequests = 0 }
    }
    LaunchedEffect(downloadAttempt) {
        withContext(Dispatchers.IO) {
            if (!Store.offlineOnly && !Detector.hasModel(ctx)) Detector.download(ctx)
        }
        status = Detector.status
    }
    LaunchedEffect(Unit) { while (true) { network = Orchestrator.internetUp(ctx); delay(5000) } }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (has) key(front) {
            val executor = remember { Executors.newSingleThreadExecutor() }
            val alive = remember { AtomicBoolean(true) }
            var provider by remember { mutableStateOf<ProcessCameraProvider?>(null) }
            var previewUseCase by remember { mutableStateOf<Preview?>(null) }
            var analysisUseCase by remember { mutableStateOf<ImageAnalysis?>(null) }
            DisposableEffect(Unit) {
                onDispose {
                    alive.set(false)
                    analysisUseCase?.clearAnalyzer()
                    val uses = listOfNotNull(previewUseCase, analysisUseCase).toTypedArray()
                    if (uses.isNotEmpty()) provider?.unbind(*uses)
                    executor.shutdown()
                }
            }
            AndroidView(factory = { c ->
                val pv = PreviewView(c).apply { scaleType = PreviewView.ScaleType.FILL_CENTER; implementationMode = PreviewView.ImplementationMode.COMPATIBLE }
                pv.post {
                    val future = ProcessCameraProvider.getInstance(c)
                    future.addListener({
                        if (alive.get()) {
                            try {
                                val p = future.get(); provider = p
                                val selector = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
                                check(p.hasCamera(selector)) { "This camera is not available" }
                                val preview = Preview.Builder().build().also { it.setSurfaceProvider(pv.surfaceProvider) }; previewUseCase = preview
                                val analysis = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888).build(); analysisUseCase = analysis
                                var lastRun = 0L; var lastFrame = 0L; var lastCue = 0L; var spoken = ""; var lastSpeak = 0L
                                analysis.setAnalyzer(executor) { proxy ->
                                    try {
                                        val now = System.currentTimeMillis()
                                        if (alive.get() && now - lastRun >= 220) {
                                            lastRun = now
                                            val raw = proxy.toBitmap()
                                            val crop = proxy.cropRect
                                            var bmp = Bitmap.createBitmap(raw, crop.left, crop.top, crop.width(), crop.height())
                                            if (bmp !== raw) raw.recycle()
                                            val rot = proxy.imageInfo.rotationDegrees
                                            if (rot != 0 || front) {
                                                val matrix = Matrix().apply { postRotate(rot.toFloat()); if (front) postScale(-1f, 1f) }
                                                val rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, matrix, true)
                                                if (rotated !== bmp) bmp.recycle(); bmp = rotated
                                            }
                                            val found = Detector.detect(c, bmp)
                                            if (alive.get() && now - lastFrame >= 800) {
                                                lastFrame = now
                                                FrameKeeper.offer(bmp, found, now)
                                            }
                                            val aspect = bmp.width.toFloat() / bmp.height
                                            SpatialMemory.update(found, now)
                                            bmp.recycle()
                                            if (alive.get()) main.post { if (alive.get()) { dets = found; frameAspect = aspect; status = Detector.status } }
                                            val prominent = found.maxByOrNull { it.nearness * it.score }
                                            if (!front && audio && prominent != null && now - lastCue > 1800 && !Tts.isSpeaking() && !Assistant.voiceBusy) {
                                                lastCue = now; SpatialAudio.cue(prominent.box.centerX(), prominent.nearness, prominent.box.centerY())
                                                val description = "${prominent.label} ${prominent.zone}"
                                                if (description != spoken || now - lastSpeak > 10000) { spoken = description; lastSpeak = now; Tts.speak(description) }
                                            }
                                        }
                                    } catch (e: Exception) { if (alive.get()) main.post { status = "Camera/detection: ${e.message}" } }
                                    finally { proxy.close() }
                                }
                                val group = UseCaseGroup.Builder().addUseCase(preview).addUseCase(analysis)
                                pv.viewPort?.let { group.setViewPort(it) }
                                p.bindToLifecycle(ctx as ComponentActivity, selector, group.build())
                            } catch (e: Exception) { status = "Camera unavailable: ${e.message}" }
                        }
                    }, ContextCompat.getMainExecutor(c))
                }
                pv
            }, modifier = Modifier.fillMaxSize())
            Canvas(Modifier.fillMaxSize()) {
                // Shared CameraX viewport plus fill-center mapping: undo preview crop, not a stretched box.
                val width = frameAspect * 1000f; val height = 1000f
                val scale = max(size.width / width, size.height / height)
                val drawnW = width * scale; val drawnH = height * scale
                val dx = (size.width - drawnW) / 2f; val dy = (size.height - drawnH) / 2f
                dets.forEach { d ->
                    val x = dx + d.box.left * drawnW; val y = dy + d.box.top * drawnH
                    drawRect(VC.orange, Offset(x, y), Size(d.box.width() * drawnW, d.box.height() * drawnH), style = Stroke(3.dp.toPx()))
                    drawIntoCanvas { canvas ->
                        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                            color = android.graphics.Color.WHITE; textSize = 13.sp.toPx(); typeface = android.graphics.Typeface.DEFAULT_BOLD
                        }
                        val text = "${d.label} ${(d.score * 100).toInt()}% · ${d.zone}"
                        val tx = x.coerceIn(4f, (size.width - paint.measureText(text) - 8f).coerceAtLeast(4f))
                        val ty = (y - 8f).coerceIn(24.sp.toPx(), size.height - 10f)
                        val bg = android.graphics.Paint().apply { color = android.graphics.Color.argb(210, 20, 18, 16) }
                        canvas.nativeCanvas.drawRoundRect(tx - 4, ty - paint.textSize - 3, tx + paint.measureText(text) + 5, ty + 5, 8f, 8f, bg)
                        canvas.nativeCanvas.drawText(text, tx, ty, paint)
                    }
                }
            }
        }
        Column(Modifier.align(Alignment.TopCenter).fillMaxWidth().background(Color(0xB3141210)).padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("V-Sense", fontWeight = FontWeight.Light, fontSize = 27.sp, color = Color.White, modifier = Modifier.weight(1f))
                IconButton(onClick = onSettings) { Icon(Icons.Filled.Settings, "Open settings", tint = Color.White) }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                StatusChip(if (network) "Internet" else "Offline", if (network) VC.ok else VC.danger)
                StatusChip(hubBadge.first, hubBadge.second)
                StatusChip(guardianBadge.first, guardianBadge.second)
                val battery = (ctx.getSystemService(android.content.Context.BATTERY_SERVICE) as BatteryManager).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
                if (battery in 0..100) StatusChip("Phone $battery%", VC.dim)
            }
        }
        if (!has) Column(Modifier.align(Alignment.Center).padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Your camera is your view", fontSize = 28.sp)
            Gap(12); GradientButton("Allow camera") { launcher.launch(Manifest.permission.CAMERA) }
        }
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color(0xD9141210)).padding(16.dp)) {
            Text(status, color = VC.orange, fontSize = 13.sp)
            if (!Detector.hasModel(ctx)) {
                if (Store.offlineOnly) Text("Offline-only mode: no internet model download. Install a local model to enable detection.", color = VC.warn, fontSize = 12.sp)
                else TextButton(onClick = { downloadAttempt++ }) { Text("Retry YOLOv8n download", color = VC.orange) }
            }
            Text(if (front) "Front camera demo · spatial cues paused" else "View-relative cues only · not safe-navigation guidance", color = VC.dim, fontSize = 12.sp)
            if (Assistant.reply.isNotBlank()) {
                Gap(4)
                val replyScroll = rememberScrollState()
                LaunchedEffect(Assistant.reply) { replyScroll.scrollTo(0) }
                Text(Assistant.reply, fontSize = 16.sp, color = Color.White,
                    modifier = Modifier.heightIn(max = 180.dp).verticalScroll(replyScroll))
            }
            if (Assistant.pending != null) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GradientButton("Confirm") { Assistant.confirmButton(ctx, true) }; GhostButton("Cancel") { Assistant.confirmButton(ctx, false) }
            }
            if (Assistant.sosCountdown > 0) GradientButton("Cancel SOS · ${Assistant.sosCountdown}s") { Assistant.cancelSos() }
            if (Assistant.sceneRequestRunning) {
                TextButton(onClick = { Assistant.cancelScene(ctx) }) { Text("Cancel scene description", color = VC.orange) }
            } else if (Assistant.canReplayScene) {
                TextButton(onClick = { Assistant.replayScene() }, enabled = !Assistant.voiceBusy && Assistant.sosCountdown == 0) {
                    Text("Replay scene description", color = VC.orange)
                }
            }
            Gap(8)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                IconButton(onClick = { if (Assistant.wakeOn) { ProfilePrefs.wakeEnabled = false; ProfilePrefs.save(); VoiceService.stop(ctx) } else { ProfilePrefs.wakeEnabled = true; ProfilePrefs.save(); VoiceService.start(ctx) } }) {
                    Icon(if (Assistant.wakeOn) Icons.Filled.Mic else Icons.Filled.MicOff, if (Assistant.wakeOn) "Stop wake-word listening" else "Enable wake-word listening", tint = if (Assistant.wakeOn) VC.orange else VC.dim)
                }
                IconButton(onClick = { Assistant.tap(ctx) }) { Icon(Icons.Filled.RecordVoiceOver, "Speak a command without wake word", tint = Color.White) }
                IconButton(onClick = { Assistant.describe(ctx, PromptPolicy.SCENE) }, enabled = !Assistant.sceneRequestRunning) {
                    Icon(Icons.Filled.Visibility, "Describe the scene", tint = Color.White)
                }
                IconButton(onClick = { front = !front; dets = emptyList(); SpatialMemory.clear(); FrameKeeper.clear() }) { Icon(Icons.Filled.FlipCameraAndroid, "Switch front or back camera", tint = Color.White) }
                IconButton(onClick = { Assistant.startSos(ctx) }) { Icon(Icons.Filled.Warning, "Start five-second emergency countdown", tint = VC.danger) }
            }
            Text(if (Assistant.wakeOn) "Say Hey Rubix or Hey V-Sense" else "Wake listening is off", fontSize = 12.sp, color = VC.dim)
            if (Assistant.wakeOn || Assistant.listening) Text(Assistant.speechStatus, fontSize = 12.sp, color = if (Assistant.wakeArmed || Assistant.speechStatus.contains("Listening for")) VC.ok else VC.dim)
            if (Assistant.wakeChecking) {
                Text("Wake-only check: ${Assistant.wakeDetections} detections · commands disabled", color = VC.ok, fontSize = 13.sp)
                TextButton(onClick = { Assistant.stopWakeCheck(ctx) }) { Text("Finish wake check", color = VC.orange) }
            } else TextButton(onClick = { Assistant.startWakeCheck(ctx) }, enabled = Assistant.wakeOn) {
                Text("Check wake-word reliability", color = if (Assistant.wakeOn) VC.orange else VC.dim)
            }
        }
    }
}

@Composable
fun MemoryPanel() {
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(1000); tick++ } }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp)) {
        Text("Spatial memory", fontSize = 30.sp, fontWeight = FontWeight.Light)
        Dim("Multiple object tracks, confidence and scene context. Ten-minute TTL. Positions refer to the camera view when seen; they do not track your movement through the world.")
        Gap(12); GhostButton("Clear memory") { SpatialMemory.clear(); tick++ }
        @Suppress("UNUSED_VARIABLE") val redraw = tick
        val memory = SpatialMemory.all()
        if (memory.isEmpty()) { Gap(16); Dim("No recent sightings. Open the camera to detect objects.") }
        memory.take(25).forEach { m ->
            Gap(8); VCard(Modifier.fillMaxWidth()) {
                Text("${m.label.replaceFirstChar { it.uppercase() }} #${m.id}", fontWeight = FontWeight.Medium)
                Dim("${m.zone} · ${(m.confidence * 100).toInt()}% · ${(System.currentTimeMillis() - m.time) / 1000}s ago")
                Dim("${m.near}. Nearby in view: ${m.context}")
            }
        }
    }
}

@Composable
fun BlindGuardians() {
    val me = Store.currentUser ?: return
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp)) {
        Text("Your circle", fontSize = 32.sp, fontWeight = FontWeight.Light)
        Dim("You control each guardian's permissions. Revoking a link stops future transmissions; already received information cannot be recalled.")
        Store.links.filter { it.blindId == me.id }.forEach { l ->
            Gap(10); VCard(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ProfileAvatar(l.guardianId); Text(Store.nameOf(l.guardianId), fontSize = 22.sp)
                }
                if (l.active) {
                    SwitchRow("Share my location", l.canLocation) { Store.updateLink(l, l.copy(canLocation = it)) }
                    SwitchRow("Receive my messages", l.canMessages) { Store.updateLink(l, l.copy(canMessages = it)) }
                    SwitchRow("Receive activity summaries", l.canActivity) { Store.updateLink(l, l.copy(canActivity = it)) }
                    SwitchRow("Receive emergency snapshot", l.canFrame) { Store.updateLink(l, l.copy(canFrame = it)) }
                    GhostButton("Revoke access") { Store.updateLink(l, l.copy(active = false)) }
                } else GhostButton("Restore demo link") { Store.updateLink(l, l.copy(active = true)) }
            }
        }
        Gap(20); Text("Link a guardian", fontSize = 22.sp)
        Dim("DEMO ONLY: this grants immediate access to an account on this phone. Real invitation acceptance and cross-phone account linking still require the backend.")
        Store.users.filter { it.role == Role.GUARDIAN && Store.links.none { l -> l.blindId == me.id && l.guardianId == it.id } }.forEach { g ->
            Gap(8); GhostButton("Add ${g.name} (demo)") { Store.links.add(Link(me.id, g.id, canLocation = false, canFrame = false, canActivity = false)); Store.log("demo link added ${g.id}"); Store.save() }
        }
    }
}

@Composable
fun SwitchRow(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp)
        .toggleable(value, role = androidx.compose.ui.semantics.Role.Switch, onValueChange = onChange)
        .padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), fontSize = 16.sp)
        Switch(value, null, colors = SwitchDefaults.colors(checkedTrackColor = VC.orange, checkedThumbColor = Color.Black))
    }
}

@Composable
fun BlindProfile(onLogout: () -> Unit) {
    var name by remember { mutableStateOf("") }; var phone by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp)) {
        Text("WhatsApp contacts", fontSize = 28.sp)
        Dim("Say: message Mom on WhatsApp saying… WhatsApp opens with the message ready; tap Send in WhatsApp.")
        Store.contacts.forEach { c ->
            Gap(8); VCard(Modifier.fillMaxWidth()) {
                Text(c.name); Dim(c.phone)
                TextButton(onClick = { Store.contacts.remove(c); Store.save() }) { Text("Remove", color = VC.orange) }
            }
        }
        Gap(12)
        OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text("Contact name") })
        OutlinedTextField(phone, { phone = it }, Modifier.fillMaxWidth(), label = { Text("Phone with country code") })
        Gap(10); GradientButton("Add contact") {
            if (name.isNotBlank() && phone.filter(Char::isDigit).length in 8..15) { Store.contacts.add(Contact(name.trim(), phone.trim())); Store.save(); name = ""; phone = "" }
        }
    }
}

fun statusLabel(s: String): Pair<String, Color> = when (s) {
    "QUEUED" -> "Pending delivery" to VC.warn
    "PARTIAL" -> "Sent to some guardians" to VC.warn
    "SENT_SERVER" -> "Accepted by demo relay" to VC.orange
    "DELIVERED_NEARBY" -> "Nearby acknowledgement received" to VC.ok
    "NO_GUARDIAN" -> "No permitted recipient" to VC.danger
    "FAILED_RETRIES" -> "Not delivered after retries" to VC.danger
    else -> s to VC.dim
}
