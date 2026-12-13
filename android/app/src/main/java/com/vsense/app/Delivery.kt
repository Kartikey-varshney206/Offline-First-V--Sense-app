package com.vsense.app

import android.content.Context
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** DEMO ONLY. Public account-ID-derived keys do not authenticate users or secure real private data. */
object LinkCrypto {
    private fun key(b: String, g: String) = SecretKeySpec(MessageDigest.getInstance("SHA-256").digest("vsense-demo-link:$b:$g".toByteArray()), "AES")
    fun encrypt(b: String, g: String, plain: ByteArray): ByteArray {
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE, key(b, g), GCMParameterSpec(128, iv)); return iv + c.doFinal(plain)
    }
    fun decrypt(b: String, g: String, data: ByteArray): ByteArray {
        require(data.size >= 28)
        val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.DECRYPT_MODE, key(b, g), GCMParameterSpec(128, data.copyOfRange(0, 12))); return c.doFinal(data, 12, data.size - 12)
    }
}

/** Unauthenticated development relay. Do not expose it on the public internet or send real private data. */
object Relay {
    fun onlineGuardians(base: String, ids: List<String>): Set<String>? {
        var connection: HttpURLConnection? = null
        return try {
            val query = ids.joinToString("&") { "guardian=${java.net.URLEncoder.encode(it, "UTF-8")}" }
            val c = URL(base.trimEnd('/') + "/presence?" + query).openConnection() as HttpURLConnection
            connection = c
            c.connectTimeout = 3000
            c.readTimeout = 3000
            val response = c.inputStream.bufferedReader().use { JSONObject(it.readText()).getJSONArray("online") }
            (0 until response.length()).map { response.getString(it) }.toSet()
        } catch (_: Exception) { null } finally { connection?.disconnect() }
    }
    fun post(base: String, to: String, alert: Alert): Boolean {
        var connection: HttpURLConnection? = null
        return try {
            val c = URL(base.trimEnd('/') + "/alerts").openConnection() as HttpURLConnection; connection = c
            c.requestMethod = "POST"; c.connectTimeout = 5000; c.readTimeout = 5000; c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(Store.alertJson(alert).put("to", to).toString().toByteArray()) }
            c.responseCode in 200..299 && c.inputStream.bufferedReader().use { JSONObject(it.readText()).optBoolean("ok") }
        } catch (_: Exception) { false } finally { connection?.disconnect() }
    }
    fun poll(base: String, to: String, since: Long): List<Alert> = fetch(base, to, since).orEmpty()
    fun fetch(base: String, to: String, since: Long = 0): List<Alert>? {
        var connection: HttpURLConnection? = null
        return try {
            val c = URL(base.trimEnd('/') + "/alerts?to=${java.net.URLEncoder.encode(to, "UTF-8")}&since=$since").openConnection() as HttpURLConnection; connection = c
            c.connectTimeout = 3000; c.readTimeout = 3000
            val text = c.inputStream.bufferedReader().use { it.readText() }; val a = JSONArray(text)
            (0 until a.length()).mapNotNull { i ->
                runCatching { Store.alertFrom(a.getJSONObject(i)).copy(via = "SERVER", status = "SENT_SERVER") }.getOrNull()
            }
        } catch (_: Exception) { null } finally { connection?.disconnect() }
    }
}

object NearbyLink {
    private const val SERVICE = "com.vsense.app.alert"
    private fun client(ctx: Context) = Nearby.getConnectionsClient(ctx.applicationContext)
    private val strategy = Strategy.P2P_CLUSTER
    @Volatile var guardianAdvertising = false
    @Volatile var lastEvent = "idle"
    private val radio = Mutex()
    fun startGuardian(ctx: Context, guardianId: String) {
        if (!Store.policy.enabled) return
        try {
            val cl = client(ctx); val names = HashMap<String, String>()
            val payloads = object : PayloadCallback() {
                override fun onPayloadReceived(endpoint: String, payload: Payload) {
                    val blind = names[endpoint] ?: return
                    val link = Store.linksOfGuardian(guardianId).firstOrNull { it.blindId == blind } ?: return
                    try {
                        val bytes = payload.asBytes() ?: return
                        val a = Store.alertFrom(JSONObject(String(LinkCrypto.decrypt(blind, guardianId, bytes))))
                        if (a.blindId != blind) return
                        val allowed = SharePolicy.sanitize(a, link) ?: return
                        Store.addAlertIfNew(allowed.copy(via = "NEARBY", status = "DELIVERED_NEARBY"))
                        cl.sendPayload(endpoint, Payload.fromBytes("ACK:${a.id}".toByteArray())); lastEvent = "Received ${a.kind}"
                    } catch (e: Exception) { lastEvent = "Invalid demo payload: ${e.message}" }
                }
                override fun onPayloadTransferUpdate(endpoint: String, update: PayloadTransferUpdate) {}
            }
            val life = object : ConnectionLifecycleCallback() {
                override fun onConnectionInitiated(endpoint: String, info: ConnectionInfo) {
                    val blind = info.endpointName.removePrefix("vsense:b:")
                    if (info.endpointName.startsWith("vsense:b:") && Store.linksOfGuardian(guardianId).any { it.blindId == blind }) {
                        names[endpoint] = blind; cl.acceptConnection(endpoint, payloads)
                    } else cl.rejectConnection(endpoint)
                }
                override fun onConnectionResult(endpoint: String, result: ConnectionResolution) {}
                override fun onDisconnected(endpoint: String) { names.remove(endpoint) }
            }
            cl.startAdvertising("vsense:g:$guardianId", SERVICE, life, AdvertisingOptions.Builder().setStrategy(strategy).build())
                .addOnSuccessListener { guardianAdvertising = true; lastEvent = "Demo receiver advertising" }
                .addOnFailureListener { guardianAdvertising = false; lastEvent = "Receiver unavailable: ${it.message}" }
        } catch (e: Exception) { guardianAdvertising = false; lastEvent = "Permission/service error: ${e.message}" }
    }
    fun stopGuardian(ctx: Context) { runCatching { client(ctx).stopAdvertising(); client(ctx).stopAllEndpoints() }; guardianAdvertising = false }
    suspend fun deliver(ctx: Context, alert: Alert, guardians: List<Link>, timeoutMs: Long): Set<String> = radio.withLock {
        if (!Store.policy.enabled || guardians.isEmpty() || !Delivery.stillAllowed(alert)) return@withLock emptySet()
        val cl = client(ctx); val wanted = guardians.map { it.guardianId }.toSet()
        val reached = HashSet<String>(); val names = HashMap<String, String>(); val done = CompletableDeferred<Unit>()
        val payloads = object : PayloadCallback() {
            override fun onPayloadReceived(endpoint: String, payload: Payload) {
                val s = payload.asBytes()?.let { String(it) } ?: return
                if (s == "ACK:${alert.id}") { names[endpoint]?.let { reached.add(it) }; cl.disconnectFromEndpoint(endpoint); if (reached.containsAll(wanted)) done.complete(Unit) }
            }
            override fun onPayloadTransferUpdate(endpoint: String, update: PayloadTransferUpdate) {}
        }
        val life = object : ConnectionLifecycleCallback() {
            override fun onConnectionInitiated(endpoint: String, info: ConnectionInfo) {
                val expected = names[endpoint]
                if (expected != null && info.endpointName == "vsense:g:$expected") cl.acceptConnection(endpoint, payloads) else cl.rejectConnection(endpoint)
            }
            override fun onConnectionResult(endpoint: String, result: ConnectionResolution) {
                if (!result.status.isSuccess || !Delivery.stillAllowed(alert)) return
                val guardian = names[endpoint] ?: return
                val link = Store.linksOfBlind(alert.blindId).firstOrNull { it.guardianId == guardian } ?: return
                val out = SharePolicy.sanitize(alert, link) ?: return
                val bytes = LinkCrypto.encrypt(alert.blindId, guardian, Store.alertJson(out).toString().toByteArray())
                if (bytes.size <= 32768) cl.sendPayload(endpoint, Payload.fromBytes(bytes)) else lastEvent = "Payload too large"
            }
            override fun onDisconnected(endpoint: String) {}
        }
        val discovery = object : EndpointDiscoveryCallback() {
            override fun onEndpointFound(endpoint: String, info: DiscoveredEndpointInfo) {
                if (!Delivery.stillAllowed(alert) || !info.endpointName.startsWith("vsense:g:")) return
                val guardian = info.endpointName.removePrefix("vsense:g:")
                if (guardian in wanted && guardian !in reached) { names[endpoint] = guardian; cl.requestConnection("vsense:b:${alert.blindId}", endpoint, life) }
            }
            override fun onEndpointLost(endpoint: String) {}
        }
        try {
            cl.startDiscovery(SERVICE, discovery, DiscoveryOptions.Builder().setStrategy(strategy).setLowPower(Store.policy.lowPower).build())
                .addOnFailureListener { lastEvent = "Discovery unavailable: ${it.message}"; done.complete(Unit) }
            withTimeoutOrNull(timeoutMs) { done.await() }
        } catch (e: Exception) { lastEvent = "Nearby error: ${e.message}" }
        finally { runCatching { cl.stopDiscovery(); cl.stopAllEndpoints() } }
        reached.toSet()
    }
}

object Delivery {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var polling: Job? = null
    private val inboxLock = Mutex()
    fun recipients(blindId: String, kind: String = "MESSAGE") = Store.linksOfBlind(blindId).filter { SharePolicy.permits(it, kind) }
    fun stillAllowed(a: Alert): Boolean = Store.currentUser?.id == a.blindId && Store.currentUser?.role == Role.BLIND && when (a.kind) {
        "AUTO_LOCATION" -> ProfilePrefs.autoLocation
        "ACTIVITY" -> ProfilePrefs.hourlySummary && ProfilePrefs.trackActivity
        else -> true
    }
    fun send(ctx: Context, kind: String, text: String, withFrame: Boolean) {
        val me = Store.currentUser?.takeIf { it.role == Role.BLIND } ?: return
        val loc = Loc.last(ctx)?.takeIf { kind != "AUTO_LOCATION" || System.currentTimeMillis() - it.time in 0..120000 }
        val frame = if (kind == "SOS" && withFrame && Store.shareFrameOnSos && System.currentTimeMillis() - FrameKeeper.time < 30000) FrameKeeper.asB64() else null
        val a = Alert(java.util.UUID.randomUUID().toString(), me.id, kind, text, System.currentTimeMillis(), loc?.latitude, loc?.longitude, loc?.time,
            frame, if (frame != null) FrameKeeper.time else null, "QUEUED", "LOCAL")
        if (!stillAllowed(a)) return
        Store.addAlertIfNew(a)
        scope.launch { deliverLoop(ctx.applicationContext, a) }
    }
    private suspend fun deliverLoop(ctx: Context, alert: Alert) {
        val server = HashSet<String>(); val nearby = HashSet<String>()
        repeat(Store.policy.maxRetries) {
            if (!stillAllowed(alert)) { Store.updateAlertStatus(alert.id, "CANCELLED"); return }
            val permitted = recipients(alert.blindId, alert.kind) // Re-read consent on EVERY retry.
            if (permitted.isEmpty()) { Store.updateAlertStatus(alert.id, "NO_GUARDIAN"); return }
            val relay = Store.relayUrl
            if (relay.isNotBlank() && !Store.forceInternetOff) {
                val recipients = permitted.filter { it.guardianId !in server && it.guardianId !in nearby }
                server.addAll(coroutineScope {
                    recipients.map { link ->
                        async {
                            if (!stillAllowed(alert)) return@async null
                            val current = Store.linksOfBlind(alert.blindId).firstOrNull { it.guardianId == link.guardianId }
                            val outgoing = current?.let { SharePolicy.sanitize(alert, it) } ?: return@async null
                            if (withContext(Dispatchers.IO) { Relay.post(relay, link.guardianId, outgoing) }) link.guardianId else null
                        }
                    }.awaitAll().filterNotNull()
                })
            }
            val waiting = recipients(alert.blindId, alert.kind).filter { it.guardianId !in server && it.guardianId !in nearby }
            if (waiting.isNotEmpty() && Store.policy.enabled) nearby.addAll(NearbyLink.deliver(ctx, alert, waiting, Store.policy.timeoutS * 1000L))
            val current = recipients(alert.blindId, alert.kind)
            val covered = current.isNotEmpty() && current.all { it.guardianId in server || it.guardianId in nearby }
            Store.updateAlertStatus(alert.id, when { covered && nearby.isNotEmpty() -> "DELIVERED_NEARBY"; covered -> "SENT_SERVER"; server.isNotEmpty() || nearby.isNotEmpty() -> "PARTIAL"; else -> "QUEUED" })
            if (covered) return
            delay(Store.policy.retryS * 1000L)
        }
        Store.updateAlertStatus(alert.id, "FAILED_RETRIES")
    }
    suspend fun refreshGuardian(guardianId: String): Boolean = inboxLock.withLock {
        if (Store.currentUser?.id != guardianId) return@withLock false
        Mailbox.readSession(guardianId)?.let { session ->
            return@withLock try {
                Mailbox.sync(Store.appContext, session)
                true
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                false
            }
        }
        val relay = Store.relayUrl
        if (relay.isBlank() || Store.currentUser?.id != guardianId) return@withLock false
        // Relay inbox is bounded. Read it in full so equal timestamps, clock skew, and
        // out-of-order delivery cannot skip a message from another linked profile.
        val received = withContext(Dispatchers.IO) { Relay.fetch(relay, guardianId) } ?: return@withLock false
        if (Store.currentUser?.id != guardianId || Store.relayUrl != relay) return@withLock false
        val links = Store.linksOfGuardian(guardianId).associateBy { it.blindId }
        Store.mergeGuardianAlerts(received.mapNotNull { alert -> links[alert.blindId]?.let { SharePolicy.sanitize(alert, it) } })
        true
    }

    fun startGuardianRuntime(ctx: Context, guardianId: String) {
        if (Mailbox.readSession(guardianId) == null) NearbyLink.startGuardian(ctx, guardianId)
        else NearbyLink.stopGuardian(ctx)
        polling?.cancel()
        polling = scope.launch {
            while (isActive && Store.currentUser?.id == guardianId) {
                val connected = refreshGuardian(guardianId)
                delay(if (connected) 2000 else 5000)
            }
        }
    }
    fun stopGuardianRuntime(ctx: Context) { polling?.cancel(); polling = null; NearbyLink.stopGuardian(ctx) }
}
