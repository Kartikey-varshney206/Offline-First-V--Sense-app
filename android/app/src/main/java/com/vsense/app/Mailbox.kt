package com.vsense.app

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationCompat
import androidx.room.Room
import androidx.room.withTransaction
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URL
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection

private const val DAY_MS = 86_400_000L

data class MailboxSession(
    val profile: String, val endpoint: String, val pin: String, val account: String,
    val username: String, val name: String, val role: Role, internal val token: String,
) {
    val scope get() = "$endpoint|$account"
}

data class MailboxLink(val id: String, val username: String, val name: String, val location: Boolean, val snapshot: Boolean)

class MailboxFailure(val code: Int, message: String) : Exception(message)

object Mailbox {
    private const val RESPONSE_LIMIT = 512_000
    private val syncLock = Mutex()
    private lateinit var secrets: SharedPreferences
    lateinit var db: MailboxDatabase
        private set

    var active by mutableStateOf<MailboxSession?>(null)
        private set

    @Synchronized fun init(ctx: Context) {
        if (::db.isInitialized) return
        val context = ctx.applicationContext
        RadioPackets.init(context)
        val key = MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        secrets = EncryptedSharedPreferences.create(context, "vsense_mailbox_credentials", key,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM)
        db = Room.databaseBuilder(context, MailboxDatabase::class.java, "vsense-mailbox.db").build()
    }

    fun savedAddress() = if (::secrets.isInitialized) secrets.getString("connection:address", BuildConfig.GUARDIAN_MAILBOX_URL).orEmpty()
        else BuildConfig.GUARDIAN_MAILBOX_URL
    fun savedPin() = if (::secrets.isInitialized) secrets.getString("connection:pin", "").orEmpty() else ""
    fun savedUsername(profile: String) =
        if (::secrets.isInitialized) secrets.getString("connection:username:$profile", "").orEmpty() else ""

    fun saveConnection(rawAddress: String, rawPin: String) {
        val address = endpoint(rawAddress)
        val pin = HubSecurity.normalizePin(rawPin)
        check(secrets.edit().putString("connection:address", address).putString("connection:pin", pin).commit())
    }

    fun importConnection(code: String) {
        require(code.length in 24..650)
        val value = JSONObject(String(android.util.Base64.decode(code.trim(), android.util.Base64.DEFAULT), Charsets.UTF_8))
        saveConnection(value.getString("address"), value.getString("pin"))
    }

    fun readSession(profile: String): MailboxSession? {
        if (!::secrets.isInitialized) return null
        val raw = secrets.getString(profile, null) ?: return null
        val value = JSONObject(raw)
        return MailboxSession(profile, value.getString("endpoint"), value.getString("pin"), value.getString("account"),
            value.getString("username"), value.getString("name"), Role.valueOf(value.getString("role")), value.getString("token"))
    }

    fun activate(profile: String?) {
        active = profile?.let(::readSession)
    }

    fun links(raw: String): List<MailboxLink> {
        val array = JSONArray(raw)
        return List(array.length()) { index ->
            val link = array.getJSONObject(index)
            MailboxLink(link.getString("id"), link.getString("peer"), link.getString("peer_name"),
                link.getBoolean("share_location"), link.getBoolean("share_snapshot"))
        }
    }

    private fun endpoint(raw: String): String {
        val uri = URI(raw.trim())
        require(uri.scheme == "https" && !uri.host.isNullOrBlank() && uri.userInfo == null
            && uri.rawQuery == null && uri.rawFragment == null && uri.rawPath in listOf("", "/")
            && (uri.port == -1 || uri.port in 1..65535)) { "Enter an HTTPS mailbox address." }
        return uri.toString().trimEnd('/')
    }

    private fun request(base: String, pin: String, token: String?, method: String, path: String, body: JSONObject? = null): JSONObject {
        return request(base, pin, token, method, path, body, null)
    }

    private fun request(base: String, pin: String, token: String?, method: String, path: String,
                        body: JSONObject?, network: Network?): JSONObject {
        val url = URL(base + path)
        val connection = ((network?.openConnection(url) ?: url.openConnection()) as HttpsURLConnection).apply {
            instanceFollowRedirects = false
            useCaches = false
            connectTimeout = 4_000
            readTimeout = 6_000
            requestMethod = method
            setRequestProperty("Accept", "application/json")
            token?.let { setRequestProperty("Authorization", "Bearer $it") }
            if (pin.isNotEmpty()) sslSocketFactory = HubClient.pinnedSocketFactory(pin)
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
        }
        try {
            if (body != null) {
                val bytes = body.toString().toByteArray(Charsets.UTF_8)
                connection.setFixedLengthStreamingMode(bytes.size)
                connection.outputStream.use { it.write(bytes) }
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.use {
                val bytes = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(4096)
                while (true) {
                    val count = it.read(buffer)
                    if (count == -1) break
                    if (bytes.size() + count > RESPONSE_LIMIT) throw MailboxFailure(502, "Mailbox response was too large.")
                    bytes.write(buffer, 0, count)
                }
                bytes.toString(Charsets.UTF_8.name())
            }.orEmpty()
            val result = runCatching { JSONObject(text) }.getOrElse { JSONObject() }
            if (code !in 200..299) throw MailboxFailure(code, result.optString("detail", "Mailbox request failed ($code).")
                .take(150).let { if (it.startsWith("[") || it.startsWith("{")) "Check the information you entered." else it })
            return result
        } finally {
            connection.disconnect()
        }
    }

    private fun request(session: MailboxSession, method: String, path: String, body: JSONObject? = null) =
        request(session.endpoint, session.pin, session.token, method, "/v1$path", body)

    fun userError(error: Throwable): String = when (error) {
        is MailboxFailure, is IllegalArgumentException -> error.message ?: "Check the mailbox settings."
        is javax.net.ssl.SSLException -> "Could not verify mailbox HTTPS. Check the address and certificate pin."
        else -> "Could not reach or save the mailbox. Check internet access and try again."
    }

    suspend fun signIn(
        ctx: Context, user: User, address: String, fingerprint: String, username: String,
        password: String, displayName: String, enrollment: String, register: Boolean,
    ) = withContext(Dispatchers.IO) {
        val base = endpoint(address)
        val pin = if (fingerprint.isBlank()) "" else HubSecurity.normalizePin(fingerprint)
        val body = JSONObject().put("username", username.trim().lowercase()).put("password", password)
            .put("device", Build.MODEL.take(80))
        if (register) body.put("name", displayName.trim()).put("role", user.role.name).put("enrollment", enrollment.trim())
        val result = request(base, pin, null, "POST", if (register) "/v1/accounts" else "/v1/sessions", body)
        val account = result.getJSONObject("account")
        val token = result.getString("token")
        if (account.getString("role") != user.role.name) {
            request(base, pin, token, "DELETE", "/v1/session")
            throw IllegalArgumentException("Sign in with a mailbox account matching this app role.")
        }
        val record = JSONObject().put("endpoint", base).put("pin", pin).put("token", token)
            .put("account", account.getString("id")).put("username", account.getString("username"))
            .put("name", account.getString("name")).put("role", user.role.name)
        check(secrets.edit().putString(user.id, record.toString())
            .remove("radio-grant:${user.id}")
            .putString("connection:address", base).putString("connection:pin", pin)
            .putString("connection:username:${user.id}", account.getString("username")).commit())
        schedule(ctx, user.id)
        withContext(Dispatchers.Main.immediate) { if (Store.currentUser?.id == user.id) activate(user.id) }
    }

    suspend fun signOut(ctx: Context, session: MailboxSession) = withContext(Dispatchers.IO) {
        request(session, "DELETE", "/session")
        check(secrets.edit().remove(session.profile).remove("radio-grant:${session.profile}").commit())
        RadioPackets.removeGuardianOrigins(session.profile)
        WorkManager.getInstance(ctx).cancelAllWorkByTag(tag(session.profile))
        withContext(Dispatchers.Main.immediate) { if (active == session) activate(null) }
    }

    suspend fun invite(session: MailboxSession, username: String, location: Boolean, snapshot: Boolean): String =
        withContext(Dispatchers.IO) {
            request(session, "POST", "/invitations", JSONObject().put("guardian", username.trim().lowercase())
                .put("share_location", location).put("share_snapshot", snapshot)).getString("code")
        }

    suspend fun accept(ctx: Context, session: MailboxSession, code: String) {
        withContext(Dispatchers.IO) { request(session, "POST", "/invitations/accept", JSONObject().put("code", code.trim())) }
        sync(ctx, session)
    }

    suspend fun revoke(ctx: Context, session: MailboxSession, link: MailboxLink) {
        withContext(Dispatchers.IO) { request(session, "DELETE", "/links/${link.id}") }
        sync(ctx, session)
    }

    suspend fun acknowledge(session: MailboxSession, message: MailboxIncoming) = withContext(Dispatchers.IO) {
        request(session, "POST", "/inbox/${message.link}/${message.id}/acknowledged", JSONObject())
        db.mailbox().acknowledge(session.scope, message.id, message.link)
    }

    suspend fun snapshot(session: MailboxSession, message: MailboxIncoming): ByteArray? = withContext(Dispatchers.IO) {
        val response = request(session, "GET", "/inbox/${message.link}/${message.id}")
        if (response.isNull("snapshot")) null else Base64.decode(response.getString("snapshot"), Base64.DEFAULT)
    }

    suspend fun linked(session: MailboxSession): List<MailboxLink> =
        links(db.mailbox().index(session.scope)?.links ?: "[]")

    suspend fun enqueue(ctx: Context, session: MailboxSession, kind: String, body: String,
                        only: Set<String>? = null, capture: Boolean = true, radio: Boolean = false): Int = withContext(Dispatchers.IO) {
        require(body.isNotBlank() && body.length <= 2_000) { "Enter a message of up to 2,000 characters." }
        val targets = linked(session).filter { only == null || it.id in only }
        if (targets.isEmpty()) return@withContext 0
        if (radio) require(radioGrant(session) != null) {
            "Set up the hosted Guardian mailbox while connected to the internet before using nearby relay delivery."
        }
        val now = System.currentTimeMillis()
        val id = UUID.randomUUID().toString()
        val location = if (kind == "SOS" && capture && targets.any { it.location }) Loc.last(ctx)?.takeIf {
            it.hasAccuracy() && now - it.time in 0..DAY_MS
        }?.let {
            JSONObject().put("latitude", it.latitude).put("longitude", it.longitude)
                .put("captured_at", it.time).put("accuracy_m", it.accuracy.toDouble()).toString()
        } else null
        val snapshot = if (!radio && kind == "SOS" && capture && Store.shareFrameOnSos && targets.any { it.snapshot })
            FrameKeeper.recent(30_000)?.let { Base64.encodeToString(it.jpeg, Base64.NO_WRAP) } else null
        db.mailbox().insertOutgoing(targets.map {
            MailboxOutgoing(session.scope, id, it.id, it.name, kind, body.trim(), now,
                now + if (kind == "SOS") DAY_MS else 7 * DAY_MS,
                location.takeIf { _ -> it.location }, snapshot.takeIf { _ -> it.snapshot },
                status = if (radio) "RADIO_QUEUED" else "ONLINE_PILOT_QUEUED")
        })
        if (radio) {
            prepareRadio(ctx, session.profile)
            withContext(Dispatchers.Main.immediate) {
                if (Store.currentUser?.id == session.profile && RadioLinks.canUseRadio(ctx)) {
                    RadioSessionService.start(ctx)
                }
            }
        }
        schedule(ctx, session.profile)
        spur(ctx, session.profile)
        targets.size
    }

    private fun tag(profile: String) = "guardian-mailbox-$profile"
    private fun constraints() = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    fun supportsRadioEndpoint(address: String): Boolean = runCatching {
        val host = URI(endpoint(address)).host.lowercase().trimEnd('.')
        host.contains('.') && host.any { it.isLetter() } && !host.endsWith(".local") && !host.endsWith(".localhost")
    }.getOrDefault(false)

    private fun publicAddress(address: InetAddress): Boolean {
        val bytes = address.address.map { it.toInt() and 255 }
        return when (address) {
            is Inet4Address -> {
                val (a, b, c) = bytes
                a in 1..223 && a !in setOf(10, 127) && !(a == 100 && b in 64..127) &&
                    !(a == 169 && b == 254) && !(a == 172 && b in 16..31) && !(a == 192 && b == 168) &&
                    !(a == 192 && (b == 0 && c in setOf(0, 2) || b == 88 && c == 99)) &&
                    !(a == 198 && (b in 18..19 || b == 51 && c == 100)) && !(a == 203 && b == 0 && c == 113)
            }
            is Inet6Address -> bytes[0] in 0x20..0x3f && !address.isSiteLocalAddress &&
                !(bytes.take(4) == listOf(0x20, 0x01, 0x0d, 0xb8))
            else -> false
        }
    }

    private fun radioInternet(ctx: Context, base: String): Network? {
        if (!supportsRadioEndpoint(base)) return null
        val manager = ctx.getSystemService(ConnectivityManager::class.java) ?: return null
        val network = manager.activeNetwork ?: return null
        if (manager.getNetworkCapabilities(network)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) != true) return null
        val addresses = network.getAllByName(URI(base).host)
        return network.takeIf { addresses.isNotEmpty() && addresses.all(::publicAddress) }
    }

    private fun radioGrant(session: MailboxSession): JSONObject? {
        if (!supportsRadioEndpoint(session.endpoint)) return null
        val record = secrets.getString("radio-grant:${session.profile}", null)?.let(::JSONObject) ?: return null
        return record.takeIf { it.optString("account") == session.account && it.optString("endpoint") == session.endpoint &&
            it.optLong("expires_at") > System.currentTimeMillis() }
    }

    fun radioReady(session: MailboxSession) = radioGrant(session) != null

    fun radioCloudAddress(profile: String): String = RadioPackets.guardianCloud(profile)
        ?: readSession(profile)?.endpoint?.takeIf(::supportsRadioEndpoint)
        ?: savedAddress().takeIf(::supportsRadioEndpoint)
        ?: BuildConfig.GUARDIAN_MAILBOX_URL

    fun saveRadioCloudAddress(profile: String, address: String) {
        val base = endpoint(address)
        require(supportsRadioEndpoint(base)) { "Enter the public HTTPS Guardian mailbox address." }
        RadioPackets.saveGuardianCloud(profile, base)
    }

    private fun refreshRadioGrant(ctx: Context, session: MailboxSession) {
        if (session.role != Role.BLIND || !supportsRadioEndpoint(session.endpoint) || radioGrant(session) != null) return
        val network = radioInternet(ctx, session.endpoint) ?: return
        val result = try { request(session.endpoint, session.pin, session.token, "GET", "/v1/radio/grant", null, network) }
            catch (error: MailboxFailure) { if (error.code == 404) return else throw error }
        result.getString("grant")
        check(secrets.edit().putString("radio-grant:${session.profile}", result.put("account", session.account)
            .put("endpoint", session.endpoint).toString()).commit())
    }

    suspend fun prepareRadio(ctx: Context, profile: String) {
        val session = readSession(profile) ?: return
        val grant = radioGrant(session) ?: return
        RadioPackets.init(ctx)
        for (row in db.mailbox().radioPending(session.scope)) RadioPackets.prepareGuardian(profile, row, grant)
    }

    fun scheduleRadioUpload(ctx: Context, profile: String) {
        if (!RadioPackets.carryGuardians(profile)) return
        val work = WorkManager.getInstance(ctx)
        val data = workDataOf("profile" to profile)
        work.enqueueUniqueWork("guardian-radio-upload-$profile", ExistingWorkPolicy.APPEND_OR_REPLACE,
            OneTimeWorkRequestBuilder<GuardianRadioWorker>().setConstraints(constraints()).setInputData(data).build())
    }

    internal fun uploadRadio(ctx: Context, profile: String): Boolean {
        val packets = RadioPackets.guardianUploads(profile)
        if (!RadioPackets.carryGuardians(profile) || packets.isEmpty()) return true
        val session = readSession(profile)
        val base = radioCloudAddress(profile)
        val pin = when (base) {
            session?.endpoint -> session.pin
            savedAddress() -> savedPin()
            else -> ""
        }
        if (!supportsRadioEndpoint(base)) return true
        val network = radioInternet(ctx, base) ?: return false
        val key = request(base, pin, null, "GET", "/v1/radio/key", null, network).getString("kid")
        for (packet in packets.filter { it.header.recipient == key }) {
            if (!RadioPackets.carryGuardians(profile)) return true
            try {
                val result = request(base, pin, null, "POST", "/v1/radio/messages",
                    JSONObject().put("envelope", packet.envelope), network)
                check(result.optBoolean("ok"))
            } catch (error: MailboxFailure) {
                if (error.code !in setOf(403, 422)) throw error
            }
            RadioPackets.finishGuardian(profile, packet.header.id)
        }
        return true
    }

    fun spur(ctx: Context, profile: String) {
        WorkManager.getInstance(ctx).enqueueUniqueWork("${tag(profile)}-send", ExistingWorkPolicy.APPEND_OR_REPLACE,
            OneTimeWorkRequestBuilder<MailboxWorker>().setConstraints(constraints())
                .setInputData(workDataOf("profile" to profile)).addTag(tag(profile)).build())
    }

    fun schedule(ctx: Context, profile: String) {
        WorkManager.getInstance(ctx).enqueueUniquePeriodicWork("${tag(profile)}-sync", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<MailboxWorker>(15, TimeUnit.MINUTES).setConstraints(constraints())
                .setInputData(workDataOf("profile" to profile)).addTag(tag(profile)).build())
    }

    suspend fun sync(ctx: Context, session: MailboxSession) = withContext(Dispatchers.IO) {
        syncLock.withLock {
            val dao = db.mailbox()
            val scope = session.scope
            val moment = System.currentTimeMillis()
            val prior = dao.index(scope) ?: MailboxIndex(scope)
            val linkJson = request(session, "GET", "/links").getJSONArray("links").toString()
            val current = links(linkJson).associateBy { it.id }
            db.withTransaction {
                dao.saveIndex(prior.copy(links = linkJson))
                if (current.isEmpty()) dao.clearInbox(scope) else dao.filterInbox(scope, moment, current.keys.toList())
            }
            if (session.role == Role.BLIND) {
                refreshRadioGrant(ctx, session)
                dao.moveLegacyQueueToRadio(scope)
                dao.expire(scope, moment)
                dao.pruneOutgoing(scope, moment - 7 * DAY_MS)
                prepareRadio(ctx, session.profile)
                for (row in dao.pending(scope)) syncOutgoing(session, row, current[row.link])
            } else {
                var index = prior.copy(links = linkJson)
                for (pageNumber in 0 until 5) {
                    val page = request(session, "GET", "/inbox?after=${index.cursor}")
                    val entries = page.getJSONArray("items")
                    val notices = mutableListOf<MailboxIncoming>()
                    db.withTransaction {
                        val rows = buildList {
                            for (i in 0 until entries.length()) {
                                val value = entries.getJSONObject(i)
                                val link = value.getString("link_id")
                                if (link !in current) continue
                                val row = MailboxIncoming(scope, value.getString("id"), link,
                                    value.getLong("sequence"), value.getString("kind"), value.getString("body"),
                                    value.getLong("sent_at"), value.getLong("expires_at"),
                                    value.optJSONObject("location")?.toString(), value.getBoolean("has_snapshot"),
                                    !value.isNull("acknowledged_at"), value.isNull("received_at"))
                                if (row.needsReceipt && !dao.incomingExists(scope, row.id, row.link)) notices.add(row)
                                add(row)
                            }
                        }
                        dao.insertIncoming(rows)
                        index = index.copy(cursor = page.getLong("cursor"))
                        dao.saveIndex(index)
                    }
                    notices.forEach { notify(ctx, it) }
                    if (!page.getBoolean("more")) break
                }
                for (row in dao.pendingReceipts(scope)) {
                    try {
                        request(session, "POST", "/inbox/${row.link}/${row.id}/received", JSONObject())
                        dao.receiptSent(scope, row.id, row.link, row.sequence)
                    } catch (error: MailboxFailure) {
                        if (error.code != 404) throw error
                    }
                }
            }
        }
    }

    private suspend fun syncOutgoing(session: MailboxSession, original: MailboxOutgoing, link: MailboxLink?) {
        val dao = db.mailbox()
        if (link == null) {
            dao.updateOutgoing(original.copy(status = "REVOKED", location = null, snapshot = null))
            return
        }
        var row = original
        val key = "${row.link}/${row.id}"
        try {
            val radio = row.status == "RADIO_QUEUED"
            val result = if (row.acceptedAt == null && !radio) {
                val body = JSONObject().put("id", row.id).put("link_id", row.link).put("kind", row.kind)
                    .put("body", row.body).put("sent_at", row.sentAt)
                if (link.location && row.location != null) body.put("location", JSONObject(row.location))
                request(session, "POST", "/messages", body)
            } else request(session, "GET", "/sent/$key")
            val accepted = result.getLong("accepted_at")
            val received = result.optLong("received_at", 0).takeIf { it > 0 }
            val acknowledged = result.optLong("acknowledged_at", 0).takeIf { it > 0 }
            row = row.copy(acceptedAt = accepted, receivedAt = received, acknowledgedAt = acknowledged,
                status = when { acknowledged != null -> "ACKNOWLEDGED"; received != null -> "RECEIVED"; else -> "SERVER_ACCEPTED" },
                location = null)
            dao.updateOutgoing(row)
            if (radio) RadioPackets.finishGuardian(session.profile, RadioPackets.guardianId(row.id, row.link))
            if (row.snapshot != null) {
                if (link.snapshot) {
                    try { request(session, "PUT", "/messages/$key/snapshot", JSONObject().put("jpeg", requireNotNull(row.snapshot))) }
                    catch (error: MailboxFailure) { if (error.code !in listOf(403, 422)) throw error }
                }
                dao.updateOutgoing(row.copy(snapshot = null))
            }
        } catch (error: MailboxFailure) {
            if (row.status == "RADIO_QUEUED" && error.code == 404) return
            if (row.acceptedAt == null && error.code in listOf(403, 422)) {
                dao.updateOutgoing(row.copy(status = if (error.code == 403) "REVOKED" else "FAILED",
                    location = null, snapshot = null))
            } else throw error
        }
    }

    private fun notify(ctx: Context, row: MailboxIncoming) {
        if (Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED) return
        val manager = ctx.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("online_guardian", "Online Guardian alerts", NotificationManager.IMPORTANCE_HIGH))
        val open = PendingIntent.getActivity(ctx, 45, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        manager.notify((row.id + row.link).hashCode(), NotificationCompat.Builder(ctx, "online_guardian")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(if (row.kind == "SOS") "V-Sense Guardian SOS" else "New V-Sense Guardian message")
            .setContentText("Open the Guardian inbox to view the alert.").setContentIntent(open)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setAutoCancel(true).build())
    }
}

class MailboxWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val profile = inputData.getString("profile") ?: return Result.failure()
        return try {
            Mailbox.init(applicationContext)
            val session = Mailbox.readSession(profile) ?: return Result.success()
            Mailbox.sync(applicationContext, session)
            Result.success()
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: MailboxFailure) {
            if (error.code == 401) Result.failure() else Result.retry()
        } catch (_: Exception) {
            Result.retry()
        }
    }
}

class GuardianRadioWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val profile = inputData.getString("profile") ?: return@withContext Result.failure()
        try {
            Mailbox.init(applicationContext)
            RadioPackets.init(applicationContext)
            if (Mailbox.uploadRadio(applicationContext, profile)) Result.success() else Result.retry()
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (_: Exception) {
            Result.retry()
        }
    }
}
