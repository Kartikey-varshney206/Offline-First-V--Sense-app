package com.vsense.app.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.location.Geocoder
import android.net.Uri
import android.util.Base64
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshContainer
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.vsense.app.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import java.io.File

private fun visibleAlerts(gid: String, blindId: String? = null): List<Alert> = Store.alerts.mapNotNull { a ->
    if (blindId != null && a.blindId != blindId) null else Store.linksOfGuardian(gid).firstOrNull { it.blindId == a.blindId }?.let { SharePolicy.sanitize(a, it) }
}.sortedByDescending { it.time }
private fun lastLocation(gid: String, blindId: String): Alert? {
    val link = Store.linksOfGuardian(gid).firstOrNull { it.blindId == blindId && it.canLocation } ?: return null
    return Store.alerts.filter { it.blindId == blindId }.mapNotNull { SharePolicy.sanitize(it, link) }
        .filter { it.lat != null && it.lng != null && runCatching { MapsLinks.destination(it.lat, it.lng) }.isSuccess }.maxByOrNull { it.locTime ?: it.time }
}
private fun openMaps(ctx: Context, a: Alert) {
    try {
        val url = MapsLinks.destination(a.lat ?: return, a.lng ?: return)
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try { ctx.startActivity(Intent(intent).setPackage("com.google.android.apps.maps")) }
        catch (_: Exception) { ctx.startActivity(intent) }
    } catch (_: Exception) { Toast.makeText(ctx, "Could not open Maps for these coordinates", Toast.LENGTH_LONG).show() }
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
fun GuardianApp(onLogout: () -> Unit) {
    val ctx = LocalContext.current
    val me = Store.currentUser?.takeIf { it.role == Role.GUARDIAN } ?: return
    var selected by remember { mutableStateOf<String?>(null) }
    var profile by remember { mutableStateOf(false) }
    var radio by remember { mutableStateOf(false) }
    if (radio) {
        BackHandler { radio = false }
        Column(Modifier.fillMaxSize()) {
            TextButton(onClick = { radio = false }) { Text("Back to guardian inbox") }
            RadioFilesScreen(me)
        }
        return
    }
    var map by remember { mutableStateOf(false) }
    var online by remember(me.id) { mutableStateOf(true) }
    val refresh = rememberPullToRefreshState()
    val canRefresh = !profile && !map
    LaunchedEffect(me.id, Mailbox.active?.scope) {
        if (!GuardianSyncService.start(ctx)) {
            Toast.makeText(ctx, "Background inbox sync could not start. Pull down to refresh.", Toast.LENGTH_LONG).show()
        }
    }
    LaunchedEffect(me.id, refresh.isRefreshing) {
        if (refresh.isRefreshing) try {
            if (!Delivery.refreshGuardian(me.id)) Toast.makeText(ctx, "Could not reach the guardian relay.", Toast.LENGTH_SHORT).show()
        } finally {
            refresh.endRefresh()
        }
    }
    BackHandler(enabled = selected != null || profile) { selected = null; profile = false; map = false }
    Column(Modifier.fillMaxSize().background(VC.bg)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (selected != null || profile) IconButton(onClick = { selected = null; profile = false; map = false }) { Icon(Icons.Filled.ArrowBack, "Return to guardian profiles") }
            Logo(23); Spacer(Modifier.weight(1f))
            if (selected == null && !profile) TextButton(onClick = { radio = true }) { Text("Radio files") }
            TextButton(onClick = { online = !online; profile = false; selected = null }) { Text(if (online) "Demo circle" else "Online inbox") }
            if (canRefresh && !online) IconButton(onClick = { refresh.startRefresh() }, enabled = !refresh.isRefreshing) {
                Icon(Icons.Filled.Refresh, "Refresh guardian inbox")
            }
            IconButton(onClick = { profile = !profile; selected = null }) { Icon(Icons.Filled.Settings, "Guardian account settings") }
        }
        when {
            profile -> GuardianProfile(onLogout)
            online -> MailboxScreen(me, Modifier.weight(1f))
            selected == null -> Box(Modifier.weight(1f).nestedScroll(refresh.nestedScrollConnection)) {
                GuardianHome(me.id) { selected = it; map = false }
                PullToRefreshContainer(refresh, Modifier.align(Alignment.TopCenter))
            }
            Store.linksOfGuardian(me.id).none { it.blindId == selected } -> {
                Text("Access was revoked", Modifier.padding(24.dp)); TextButton(onClick = { selected = null }) { Text("Return to your circle") }
            }
            else -> {
                val id = selected!!
                Row(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    ProfileAvatar(id, 70)
                    Column { Text(Store.nameOf(id), fontSize = 30.sp, fontWeight = FontWeight.Light); Dim("Your linked person · sharing controlled by them") }
                }
                Row(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Pill("Activity & alerts", !map) { map = false }; Pill("Map", map) { map = true }
                }
                if (map) Box(Modifier.weight(1f)) { GuardianMap(me.id, id) }
                else Box(Modifier.weight(1f).nestedScroll(refresh.nestedScrollConnection)) {
                    GuardianMessages(me.id, id)
                    PullToRefreshContainer(refresh, Modifier.align(Alignment.TopCenter))
                }
            }
        }
    }
}

@Composable
fun GuardianHome(gid: String, onOpen: (String) -> Unit) {
    val links = Store.linksOfGuardian(gid).sortedByDescending { visibleAlerts(gid, it.blindId).firstOrNull()?.time ?: Long.MIN_VALUE }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp)) {
        Text("Your circle.\nCloser, wherever.", fontSize = 40.sp, lineHeight = 43.sp, fontWeight = FontWeight.Light)
        Gap(8); Dim("${links.size} linked ${if (links.size == 1) "person" else "people"}. Choose a profile for permitted updates.")
        Gap(18)
        if (links.isEmpty()) Dim("No one has linked this guardian account yet. This prototype uses explicit demo links; real invitation acceptance requires the backend.")
        links.forEach { link ->
            val alert = visibleAlerts(gid, link.blindId).firstOrNull()
            val location = lastLocation(gid, link.blindId)
            VCard(Modifier.fillMaxWidth().padding(vertical = 7.dp), brush = VC.teal, onClick = { onOpen(link.blindId) }) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    ProfileAvatar(link.blindId, 92)
                    Column(Modifier.weight(1f)) {
                        Text(Store.nameOf(link.blindId), fontSize = 28.sp, fontWeight = FontWeight.Light)
                        Dim(if (!link.canLocation) "Location permission off" else location?.let { Loc.freshness(it.locTime) } ?: "No location received")
                        if (alert != null) Dim("Last update: ${Store.fmt(alert.time)}") else Dim("No updates yet")
                    }
                    Icon(Icons.Filled.ChevronRight, "Open person details", tint = VC.orange)
                }
                if (alert?.kind == "SOS") { Gap(8); StatusChip("Emergency alert — open profile", VC.danger) }
            }
        }
        Gap(16)
        Dim("No simulated live locations, fitness readings or hardware statistics. An update labelled LOCAL is a same-phone demo record, not a message received from another device.")
    }
}

@Composable
private fun LocationCard(gid: String, blindId: String) {
    val ctx = LocalContext.current
    val link = Store.linksOfGuardian(gid).firstOrNull { it.blindId == blindId } ?: return
    val a = lastLocation(gid, blindId)
    VCard(Modifier.fillMaxWidth()) {
        Text("Last shared destination", fontSize = 23.sp, fontWeight = FontWeight.Light)
        if (!link.canLocation) Dim("Location sharing is disabled by this person.")
        else if (a == null) Dim("No valid coordinates have been received. Nothing is placed on the map as their location.")
        else {
            Dim(Loc.freshness(a.locTime))
            Text("%.6f, %.6f".format(java.util.Locale.US, a.lat, a.lng), fontSize = 20.sp)
            Dim("Fix: ${Store.fmt(a.locTime ?: a.time)} · ${if (a.via == "LOCAL") "same-phone demo" else a.via.lowercase()}")
            Gap(10); GradientButton("Open destination in Google Maps") { openMaps(ctx, a) }
        }
    }
}

@Composable
fun GuardianMessages(gid: String, blindId: String) {
    val ctx = LocalContext.current
    val link = Store.linksOfGuardian(gid).firstOrNull { it.blindId == blindId } ?: return
    val list = visibleAlerts(gid, blindId)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp)) {
        LocationCard(gid, blindId)
        Gap(14)
        if (link.canActivity) {
            val activity = list.firstOrNull { it.kind == "ACTIVITY" }
            VCard(Modifier.fillMaxWidth()) {
                Text("Last hour's activity", fontSize = 23.sp, fontWeight = FontWeight.Light)
                Text(activity?.text ?: "No hourly summary received yet. Tracking and summary sharing must be enabled by this person.")
                if (activity != null) Dim("Summary sent ${Store.fmt(activity.time)}; not a live speed reading.")
            }
        } else Dim("Activity permission is off for this guardian.")
        Gap(18); Text("Messages & safety", fontSize = 27.sp, fontWeight = FontWeight.Light)
        if (list.isEmpty()) { Gap(10); Dim("No permitted updates yet.") }
        list.forEach { a ->
            Gap(10); VCard(Modifier.fillMaxWidth(), brush = if (a.kind == "SOS") VC.sos else null) {
                Text(a.kind.replace('_', ' '), fontSize = 17.sp, fontWeight = FontWeight.Bold)
                Text(a.text, fontSize = 17.sp)
                Dim("${Store.fmt(a.time)} · ${if (a.via == "LOCAL") "same-phone demo only" else "received via ${a.via.lowercase()}"}")
                if (a.via == "LOCAL") { val status = statusLabel(a.status); StatusChip(status.first, status.second) }
                if (a.lat != null && a.lng != null && link.canLocation) {
                    Gap(6); GhostButton("Maps · %.5f, %.5f".format(java.util.Locale.US, a.lat, a.lng)) { openMaps(ctx, a) }
                }
                val bitmap = remember(a.id, a.frameB64, link.canFrame) {
                    if (!link.canFrame || a.kind != "SOS") null else runCatching {
                        val encoded = a.frameB64 ?: return@runCatching null
                        require(encoded.length < 50000)
                        val bytes = Base64.decode(encoded, Base64.NO_WRAP)
                        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }; BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                        require(bounds.outWidth in 1..1024 && bounds.outHeight in 1..2048)
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    }.getOrNull()
                }
                if (bitmap != null) {
                    Gap(8); Image(bitmap.asImageBitmap(), "Permitted last camera snapshot before emergency, not live", Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)), contentScale = ContentScale.FillWidth)
                    Dim("Snapshot captured ${Store.fmt(a.frameTime ?: a.time)}. Not a live stream.")
                }
            }
        }
    }
}

@Composable
fun GuardianMap(gid: String, blindId: String) {
    val ctx = LocalContext.current
    val activity = ctx as androidx.activity.ComponentActivity
    val scope = rememberCoroutineScope()
    val stt = remember { Stt(ctx) }
    var cmd by remember { mutableStateOf("") }
    var info by remember { mutableStateOf("Say or type: go to a place, zoom in, zoom out") }
    var listening by remember { mutableStateOf(false) }
    val map = remember {
        Configuration.getInstance().userAgentValue = ctx.packageName
        Configuration.getInstance().osmdroidBasePath = File(ctx.cacheDir, "osm")
        Configuration.getInstance().osmdroidTileCache = File(ctx.cacheDir, "osm/tiles")
        MapView(ctx).apply { setTileSource(TileSourceFactory.MAPNIK); setMultiTouchControls(true); controller.setZoom(4.5); controller.setCenter(GeoPoint(22.5, 79.0)) }
    }
    val shared = lastLocation(gid, blindId)
    LaunchedEffect(shared?.id) { shared?.let { map.controller.setZoom(17.0); map.controller.setCenter(GeoPoint(it.lat!!, it.lng!!)) } }
    fun run(text: String) {
        when (val intent = IntentParser(Store.wakeWords).parse(text)) {
            is MapZoomIntent -> { if (intent.zoomIn) map.controller.zoomIn() else map.controller.zoomOut() }
            is MapGoToIntent -> {
                if (intent.place.equals(Store.nameOf(blindId), true) && shared != null) map.controller.animateTo(GeoPoint(shared.lat!!, shared.lng!!))
                else scope.launch {
                    info = "Searching ${intent.place}…"
                    val place = withContext(Dispatchers.IO) { runCatching { Geocoder(ctx).getFromLocationName(intent.place, 1)?.firstOrNull() }.getOrNull() }
                    if (place != null) { map.controller.animateTo(GeoPoint(place.latitude, place.longitude)); map.controller.setZoom(15.0); info = "Place search result — not the person's position." }
                    else info = "Place not found. Search may require internet."
                }
            }
            else -> info = "Try go to Delhi, zoom in, or zoom out."
        }
    }
    fun listen() { listening = true; stt.listen(onResult = { listening = false; cmd = it; run(it) }, onFail = { listening = false; info = it }) }
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> if (granted) listen() else info = "Microphone permission declined" }
    DisposableEffect(map) {
        val observer = LifecycleEventObserver { _, event -> when (event) { Lifecycle.Event.ON_RESUME -> map.onResume(); Lifecycle.Event.ON_PAUSE -> map.onPause(); else -> Unit } }
        activity.lifecycle.addObserver(observer); map.onResume()
        onDispose { stt.stop(); activity.lifecycle.removeObserver(observer); map.onPause(); map.onDetach() }
    }
    Column(Modifier.fillMaxSize()) {
        if (shared == null) Text("No permitted location received. Map is an overview only.", Modifier.padding(12.dp), color = VC.warn)
        AndroidView(factory = { map }, update = { m ->
            m.overlays.clear()
            shared?.let { a ->
                m.overlays.add(Marker(m).apply {
                    position = GeoPoint(a.lat!!, a.lng!!); title = "${Store.nameOf(blindId)} · ${Loc.freshness(a.locTime)}"
                    setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                    setOnMarkerClickListener { _, _ -> openMaps(ctx, a); true }
                })
            }
            m.invalidate()
        }, modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp).clip(RoundedCornerShape(20.dp)))
        Column(Modifier.padding(16.dp)) {
            Dim("© OpenStreetMap contributors · tiles need internet; cached tiles may be available offline")
            if (shared != null) GhostButton("Directions to shared coordinates") { openMaps(ctx, shared) }
            Dim(info)
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(cmd, { cmd = it }, Modifier.weight(1f), label = { Text("Go to place / zoom in") }, singleLine = true)
                IconButton(onClick = { micPermission.launch(Manifest.permission.RECORD_AUDIO) }) { Icon(Icons.Filled.Mic, "Voice map command", tint = if (listening) VC.danger else VC.orange) }
                TextButton(onClick = { run(if (cmd.startsWith("go ", true) || cmd.startsWith("zoom", true)) cmd else "go to $cmd") }) { Text("Go", color = VC.orange) }
            }
        }
    }
}

@Composable
fun GuardianProfile(onLogout: () -> Unit) {
    val me = Store.currentUser ?: return
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp)) {
        ProfileAvatar(me.id, 90); Gap(12); Text(me.name, fontSize = 36.sp, fontWeight = FontWeight.Light)
        Dim("Guardian · device-only demo account")
        Gap(16); Dim("Nearby receiver: ${if (NearbyLink.guardianAdvertising) "advertising" else NearbyLink.lastEvent}")
        Dim("Demo relay: ${Store.relayUrl.ifBlank { "not configured" }}")
        SwitchRow("Allow system/network speech for map commands", ProfilePrefs.allowNetworkSpeech) { ProfilePrefs.allowNetworkSpeech = it; ProfilePrefs.save() }
        Gap(12); Dim("No camera or microphone recordings are shared with guardians. Only explicitly permitted emergency snapshots are displayed. Backend account linking, authentication and reliable background push remain unfinished.")
        Gap(20); GhostButton("Run setup again") { ProfilePrefs.setupDone = false; ProfilePrefs.save() }
        Gap(12); GhostButton("Log out", onClick = onLogout)
    }
}
