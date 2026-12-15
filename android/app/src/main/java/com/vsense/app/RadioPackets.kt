package com.vsense.app

import android.content.Context
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.MGF1ParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource
import javax.crypto.spec.SecretKeySpec

/** Compact JWE carried over direct radios. Relays hold ciphertext only. */
object RadioPackets {
    const val MAX_HOPS = 6
    const val MAX_PACKET = 320_000
    internal const val MAX_GUARDIAN_PACKET = 24_000
    private const val TTL = 7200L
    private const val MAX_FRAME = 1_390_000
    private const val MAX_STORED = 24
    private const val MAX_GUARDIAN_STORED = 48
    private const val GUARDIAN_TTL = 7 * 86400L
    private const val MAX_TRANSFERS = 12
    private val random = SecureRandom()
    private val hexId = Regex("[0-9a-f]{32}")
    private lateinit var ctx: Context

    data class Pairing(val hub: String, val publicKey: ByteArray, val ticket: String,
                       val config: HubConfig? = null, val httpsToken: String? = null, val mailbox: JSONObject? = null)
    data class Pending(val id: String, val replyTo: String, val key: ByteArray, val expires: Long,
                       val task: String = "scene_description")
    data class Description(val text: String, val source: String)
    data class Header(val id: String, val recipient: String, val type: String, val expires: Long)
    data class GuardianPacket(val header: Header, val envelope: String)

    private fun Header.isGuardian() = type == "guardian_sos" || type == "guardian_message"

    fun init(context: Context) { ctx = context.applicationContext }
    private val buffer get() = ctx.getSharedPreferences("radio_packet_carry", Context.MODE_PRIVATE)
    private val settings get() = ctx.getSharedPreferences("radio_choices", Context.MODE_PRIVATE)
    private fun now() = System.currentTimeMillis() / 1000
    private fun randomBytes(size: Int) = ByteArray(size).also(random::nextBytes)
    fun id() = UUID.randomUUID().toString().replace("-", "")
    private fun encode(value: ByteArray) = Base64.encodeToString(value, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
    private fun decode(value: String) = Base64.decode(value, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
    private fun profileKey(profile: String, field: String) = "radio:$profile:$field"
    private fun publicKey(value: ByteArray) = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(value))

    fun parseEnrollment(value: String): Pairing {
        require(value.length in 100..2000) { "Paste the enrollment code from Received Files on the intended Hub." }
        val data = JSONObject(String(decode(value.trim()), StandardCharsets.UTF_8))
        val hub = data.getString("hub")
        val key = decode(data.getString("pk"))
        val ticket = data.getString("ticket")
        val fingerprint = MessageDigest.getInstance("SHA-256").digest(key).take(16).joinToString("") { "%02x".format(it) }
        val version = data.getInt("v")
        require(version in 1..2 && hub == fingerprint && ticket.length in 32..100) { "Invalid Hub enrollment code." }
        publicKey(key)
        if (version == 1) return Pairing(hub, key, ticket)
        val https = data.getJSONObject("https")
        val token = https.getString("token")
        val device = https.getString("device")
        require(hexId.matches(device) && token.length in 32..100)
        val config = HubConfig(HubSecurity.validateEndpoint(https.getString("endpoint")),
            HubSecurity.normalizePin(https.getString("pin")), device, https.getString("policy"))
        return Pairing(hub, key, ticket, config, token, data.optJSONObject("mailbox"))
    }

    fun saveEnrollment(profile: String, value: String) {
        val pairing = parseEnrollment(value)
        if (pairing.config != null && pairing.httpsToken != null && Store.hubConfig?.deviceId != pairing.config.deviceId) {
            Store.setHubConfig(pairing.config, pairing.httpsToken)
        }
        pairing.mailbox?.let { Mailbox.saveConnection(it.getString("address"), it.getString("pin")) }
        check(Store.saveRadioSecret(profileKey(profile, "enrollment"), value.trim()))
    }

    fun enrollment(profile: String): Pairing? = Store.radioSecret(profileKey(profile, "enrollment"))
        ?.let { runCatching { parseEnrollment(it) }.getOrNull() }

    private fun remembered(profile: String, field: String) = settings.getString(profileKey(profile, field), null)
    private fun remember(profile: String, field: String, value: String?) =
        settings.edit().putString(profileKey(profile, field), value).apply()

    @Synchronized fun discoveryId(): String = settings.getString("discovery_id", null) ?: id().take(16).also {
        settings.edit().putString("discovery_id", it).commit()
    }
    fun preferredRelay(profile: String) = remembered(profile, "relay_id")
    fun relayName(profile: String) = remembered(profile, "relay_name")
    fun saveRelay(profile: String, id: String, name: String) {
        settings.edit().putString(profileKey(profile, "relay_id"), id)
            .putString(profileKey(profile, "relay_name"), name).apply()
    }
    fun clearRelay(profile: String) {
        settings.edit().remove(profileKey(profile, "relay_id")).remove(profileKey(profile, "relay_name")).apply()
    }
    fun bluetoothHub(profile: String) = remembered(profile, "bt_hub")
    fun saveBluetoothHub(profile: String, address: String?) = remember(profile, "bt_hub", address)
    fun autoCarry(profile: String) = settings.getBoolean(profileKey(profile, "carry"), false)
    fun setAutoCarry(profile: String, enabled: Boolean) =
        settings.edit().putBoolean(profileKey(profile, "carry"), enabled).apply()
    fun carryGuardians(profile: String) = settings.getBoolean(profileKey(profile, "guardian_carry"), false)
    fun setCarryGuardians(profile: String, enabled: Boolean) =
        settings.edit().putBoolean(profileKey(profile, "guardian_carry"), enabled).commit()
    fun guardianBluetooth(profile: String) = remembered(profile, "guardian_bluetooth")
    fun saveGuardianBluetooth(profile: String, address: String?) = remember(profile, "guardian_bluetooth", address)
    fun guardianCloud(profile: String) = remembered(profile, "guardian_cloud")
    fun saveGuardianCloud(profile: String, address: String?) = remember(profile, "guardian_cloud", address)
    fun activeProfile(): String? = settings.getString("active_profile", null)
    fun saveActiveProfile(profile: String?) = settings.edit().putString("active_profile", profile).commit()

    @Synchronized fun hasRelayRequest() = read().any { !it.optBoolean("origin") && parse(it)?.type == "scene" }

    @Synchronized fun hasGuardianTraffic(profile: String) = read().any { packet ->
        packet.optString("profile") == profile && !packet.optBoolean("finished") &&
            (packet.optBoolean("origin") || carryGuardians(profile)) &&
            packet.optInt("hops") < MAX_HOPS && packet.optInt("copies") < MAX_TRANSFERS && parse(packet)?.isGuardian() == true
    }

    @Synchronized fun guardianUploads(profile: String) = read().mapNotNull { packet ->
        val head = parse(packet) ?: return@mapNotNull null
        if (packet.optString("profile") == profile && !packet.optBoolean("origin") &&
            !packet.optBoolean("finished") && head.isGuardian()) GuardianPacket(head, packet.getString("jwe")) else null
    }.sortedBy { it.header.type != "guardian_sos" }

    @Synchronized fun finishGuardian(profile: String, id: String) {
        save(read().map { packet ->
            if (packet.optString("profile") == profile && parse(packet)?.let { it.isGuardian() && it.id == id } == true) {
                packet.put("finished", true)
            } else packet
        })
    }

    @Synchronized fun removeGuardianOrigins(profile: String) {
        save(read().filterNot { it.optString("profile") == profile && it.optBoolean("origin") && parse(it)?.isGuardian() == true })
    }

    fun guardianId(id: String, link: String) = MessageDigest.getInstance("SHA-256")
        .digest("$id/${link.replace("-", "")}".toByteArray()).take(16).joinToString("") { "%02x".format(it) }

    @Synchronized fun prepareGuardian(profile: String, row: MailboxOutgoing, grant: JSONObject) {
        val expires = row.expiresAt / 1000
        if (expires <= now()) return
        val id = guardianId(row.id, row.link)
        val packets = read().toMutableList()
        if (packets.any { it.optString("profile") == profile && parse(it)?.id == id }) return
        val type = if (row.kind == "SOS") "guardian_sos" else "guardian_message"
        val kid = grant.getString("kid")
        val public = decode(grant.getString("key"))
        require(MessageDigest.getInstance("SHA-256").digest(public).take(16).joinToString("") { "%02x".format(it) } == kid)
        val data = JSONObject().put("id", row.id).put("link_id", row.link).put("kind", row.kind)
            .put("body", row.body).put("sent_at", row.sentAt)
        row.location?.let { data.put("location", JSONObject(it)) }
        val wire = seal(public, protectedHeader(type, id, kid, expires),
            JSONObject().put("grant", grant.getString("grant")).put("message", data))
        require(wire.length <= MAX_GUARDIAN_PACKET)
        storeGuardian(packets, JSONObject().put("jwe", wire).put("profile", profile).put("origin", true).put("hops", 0), type)
        save(packets)
    }

    private fun storeGuardian(packets: MutableList<JSONObject>, packet: JSONObject, type: String) {
        val guardians = packets.filter { parse(it)?.isGuardian() == true }
        if (guardians.size >= MAX_GUARDIAN_STORED) {
            val discard = guardians.firstOrNull { it.optBoolean("finished") }
                ?: guardians.firstOrNull { !it.optBoolean("origin") && type == "guardian_sos" && parse(it)?.type == "guardian_message" }
                ?: guardians.firstOrNull { !it.optBoolean("origin") && packet.optBoolean("origin") && type == "guardian_sos" }
                ?: return
            packets.remove(discard)
        }
        packets.add(packet)
    }

    @Synchronized fun createScene(profile: String, jpeg: ByteArray?, prompt: String, offlineOnly: Boolean,
                                  task: String = "scene_description"): Pending {
        val pairing = enrollment(profile) ?: error("Set up the intended Hub in Radio files first.")
        require(task in setOf("scene_description", "ocr", "vqa", "general_chat"))
        require(if (task == "general_chat") jpeg == null else jpeg != null && jpeg.size in 1..145_000) {
            "The camera image could not be prepared for radio delivery."
        }
        val pending = Pending(id(), id(), randomBytes(32), now() + TTL, task)
        val header = protectedHeader("scene", pending.id, pairing.hub, pending.expires)
        val data = JSONObject().put("ticket", pairing.ticket).put("return", pending.replyTo)
            .put("reply_key", encode(pending.key)).put("task", task)
            .put("prompt", prompt).put("offline_only", offlineOnly)
        if (jpeg != null) data.put("image", Base64.encodeToString(jpeg, Base64.NO_WRAP))
        val wire = seal(pairing.publicKey, header, data)
        require(wire.length <= MAX_PACKET) { "The encrypted image is too large for radio delivery." }
        val packets = read().filterNot { it.optString("profile") == profile && it.optBoolean("origin") && parse(it)?.type == "scene" }.toMutableList()
        check(packets.count { parse(it)?.isGuardian() == false } < MAX_STORED) { "Scene radio storage is full." }
        packets.add(JSONObject().put("jwe", wire).put("hops", 0).put("origin", true).put("profile", profile))
        val privateRecord = JSONObject().put("id", pending.id).put("return", pending.replyTo).put("key", encode(pending.key))
            .put("expires", pending.expires).put("offline_only", offlineOnly).put("task", task)
        check(Store.saveRadioSecret(profileKey(profile, "pending"), privateRecord.toString()))
        save(packets)
        return pending
    }

    private fun protectedHeader(type: String, id: String, kid: String, expires: Long) =
        JSONObject().put("v", 1).put("alg", "RSA-OAEP-256").put("enc", "A256GCM")
            .put("type", type).put("id", id).put("kid", kid).put("exp", expires)

    private fun seal(public: ByteArray, header: JSONObject, data: JSONObject): String {
        val key = randomBytes(32)
        val oaep = Cipher.getInstance("RSA/ECB/OAEPPadding")
        oaep.init(Cipher.ENCRYPT_MODE, publicKey(public),
            OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT))
        val nonce = randomBytes(12)
        val aad = encode(header.toString().toByteArray())
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        cipher.updateAAD(aad.toByteArray())
        val encrypted = cipher.doFinal(data.toString().toByteArray())
        return listOf(aad, encode(oaep.doFinal(key)), encode(nonce),
            encode(encrypted.copyOfRange(0, encrypted.size - 16)), encode(encrypted.takeLast(16).toByteArray())).joinToString(".")
    }

    @Synchronized fun pending(profile: String): Pending? {
        val raw = Store.radioSecret(profileKey(profile, "pending")) ?: return null
        val value = JSONObject(raw)
        if (value.getLong("expires") <= now()) {
            forget(profile)
            return null
        }
        return Pending(value.getString("id"), value.getString("return"), decode(value.getString("key")),
            value.getLong("expires"), value.optString("task", "scene_description"))
    }

    @Synchronized fun cancelProviderIfNeeded(profile: String) {
        val raw = Store.radioSecret(profileKey(profile, "pending")) ?: return
        if (!JSONObject(raw).getBoolean("offline_only")) forget(profile)
    }

    @Synchronized fun forget(profile: String) {
        val replyTo = Store.radioSecret(profileKey(profile, "pending"))?.let { JSONObject(it).getString("return") }
        Store.saveRadioSecret(profileKey(profile, "pending"), null)
        save(read().filterNot { packet -> parse(packet)?.let { !it.isGuardian() &&
            (packet.optString("profile") == profile || it.recipient == replyTo) } == true })
    }

    internal fun parse(packet: JSONObject): Header? = runCatching {
        val jwe = packet.getString("jwe")
        require(jwe.length <= MAX_PACKET)
        val pieces = jwe.split('.', limit = 6)
        require(pieces.size == 5 && pieces[0].length <= 1400)
        val raw = JSONObject(String(decode(pieces[0]), StandardCharsets.UTF_8))
        val type = raw.getString("type")
        val id = raw.getString("id")
        val to = raw.getString("kid")
        val expiry = raw.getLong("exp")
        val guardian = type == "guardian_sos" || type == "guardian_message"
        require(raw.getInt("v") == 1 && raw.getString("enc") == "A256GCM" &&
            (((type == "scene" || guardian) && raw.getString("alg") == "RSA-OAEP-256") ||
                (type == "description" && raw.getString("alg") == "dir")) &&
            (!guardian || (jwe.length <= MAX_GUARDIAN_PACKET && pieces[1].length == 342 && pieces[2].length == 16 &&
                pieces[3].isNotEmpty() && pieces[4].length == 22)) &&
            hexId.matches(id) && hexId.matches(to) && expiry in (now() + 1)..(now() + (if (guardian) GUARDIAN_TTL else TTL) + 60))
        Header(id, to, type, expiry)
    }.getOrNull()

    private fun read(): List<JSONObject> {
        val items = JSONArray(buffer.getString("packets", "[]"))
        return (0 until items.length()).mapNotNull { items.optJSONObject(it) }.filter { parse(it) != null }
    }
    private fun save(items: List<JSONObject>) {
        val serialized = JSONArray(items).toString()
        if (serialized != buffer.getString("packets", "[]")) check(buffer.edit().putString("packets", serialized).commit())
    }
    @Synchronized fun count() = read().size

    @Synchronized fun description(profile: String, pending: Pending): Description? {
        if (this.pending(profile)?.id != pending.id) return null
        for (packet in read()) {
            val head = parse(packet) ?: continue
            if (head.type != "description" || head.recipient != pending.replyTo) continue
            val description = runCatching {
                val parts = packet.getString("jwe").split('.')
                require(parts[1].isEmpty() && decode(parts[2]).size == 12 && decode(parts[4]).size == 16)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(pending.key, "AES"), GCMParameterSpec(128, decode(parts[2])))
                cipher.updateAAD(parts[0].toByteArray())
                val content = JSONObject(String(cipher.doFinal(decode(parts[3]) + decode(parts[4])), StandardCharsets.UTF_8))
                require(content.getString("request") == pending.id)
                val source = content.getString("source")
                require(source in listOf("LOCAL_HUB", "CLOUD_VIA_HUB") && (!Store.offlineOnly || source == "LOCAL_HUB"))
                val text = content.getString("text")
                require(text.isNotBlank() && text.length <= 12000)
                Description(text, source)
            }.getOrNull()
            if (description != null) return description
        }
        return null
    }

    @Synchronized private fun offer(profile: String, direct: Boolean, scenePeer: Boolean, guardianPeer: Boolean,
                                    seen: Set<String>): List<JSONObject> =
        read().filter { packet ->
            val head = parse(packet) ?: return@filter false
            if (packet.optInt("hops") >= MAX_HOPS || packet.optInt("copies") >= MAX_TRANSFERS || head.id in seen) return@filter false
            if (head.isGuardian()) guardianPeer && packet.optString("profile") == profile && !packet.optBoolean("finished") &&
                (packet.optBoolean("origin") || carryGuardians(profile))
            else scenePeer && (!packet.optBoolean("origin") || (direct && packet.optString("profile") == profile))
        }.sortedWith(compareBy<JSONObject> { when (parse(it)?.type) { "guardian_sos" -> 0; "guardian_message" -> 1; else -> 2 } }
            .thenBy { it.optInt("copies") }.thenBy { it.optInt("hops") }).take(4)

    @Synchronized private fun receive(profile: String, carry: Boolean, scenePeer: Boolean, packets: JSONArray): Boolean {
        val local = read().toMutableList()
        val ids = local.filter { !it.has("profile") || it.optString("profile") == profile }.mapNotNull { parse(it)?.id }.toMutableSet()
        val myResult = pending(profile)?.replyTo
        var newGuardian = false
        for (index in 0 until minOf(4, packets.length())) {
            val packet = packets.optJSONObject(index) ?: continue
            val header = parse(packet) ?: continue
            val hop = packet.optInt("hops", -1)
            if (hop !in 0 until MAX_HOPS || header.id in ids) continue
            if (header.isGuardian()) {
                if (carryGuardians(profile)) {
                    val saved = JSONObject().put("jwe", packet.getString("jwe")).put("hops", hop + 1).put("profile", profile)
                    storeGuardian(local, saved, header.type)
                    if (saved in local) { ids.add(header.id); newGuardian = true }
                }
                continue
            }
            val forMe = header.type == "description" && header.recipient == myResult
            if (!scenePeer || (!forMe && !carry) || !ids.add(header.id)) continue
            val sceneCount = local.count { parse(it)?.isGuardian() == false }
            if (sceneCount >= MAX_STORED && forMe) {
                val disposable = local.indexOfFirst { !it.optBoolean("origin") && parse(it)?.let { head -> !head.isGuardian() && head.recipient != myResult } == true }
                if (disposable >= 0) local.removeAt(disposable)
            }
            if (local.count { parse(it)?.isGuardian() == false } < MAX_STORED) local.add(JSONObject().put("jwe", packet.getString("jwe")).put("hops", hop + 1))
        }
        save(local)
        return newGuardian
    }

    @Synchronized private fun markOffered(profile: String, packets: List<JSONObject>, guardianAck: Set<String>) {
        val ids = packets.mapNotNull { parse(it)?.id }.toSet()
        save(read().map { packet ->
            val head = parse(packet)
            if (head != null && head.id in ids && (!head.isGuardian() ||
                    (packet.optString("profile") == profile && head.id in guardianAck))) {
                packet.put("copies", packet.optInt("copies") + 1)
            } else packet
        })
    }

    private fun frame(input: DataInputStream): JSONObject {
        val length = input.readInt()
        require(length in 2..MAX_FRAME) { "Invalid radio exchange length." }
        val bytes = ByteArray(length)
        input.readFully(bytes)
        return JSONObject(String(bytes, StandardCharsets.UTF_8)).also { require(it.getInt("v") == 1) }
    }

    private fun send(output: DataOutputStream, data: JSONObject) {
        val bytes = data.toString().toByteArray()
        require(bytes.size <= MAX_FRAME)
        output.writeInt(bytes.size)
        output.write(bytes)
        output.flush()
    }

    fun exchange(profile: String, carry: Boolean, direct: Boolean, initiator: Boolean,
                 input: DataInputStream, output: DataOutputStream): Boolean {
        val known = synchronized(this) { read().filter { !it.has("profile") || it.optString("profile") == profile }
            .mapNotNull { parse(it)?.id }.take(96) }
        val guardianPending = hasGuardianTraffic(profile)
        val local = JSONObject().put("v", 1).put("seen", JSONArray(known)).put("guardian_carry", carryGuardians(profile))
            .put("guardian_pending", guardianPending)
        val selected = if (direct) preferredRelay(profile) else null
        if (direct) local.put("peer", discoveryId()).put("target", selected).put("repeat", true)
        if (initiator) send(output, local)
        val hello = frame(input)
        if (!initiator) send(output, local)
        val seen = hello.optJSONArray("seen") ?: JSONArray()
        val scenePeer = !direct || (carry && (hello.optString("target") == discoveryId() || !hello.has("guardian_carry"))) ||
            (selected != null && hello.optString("peer") == selected)
        val offered = offer(profile, direct, scenePeer, hello.optBoolean("guardian_carry"),
            (0 until minOf(96, seen.length())).map { seen.optString(it) }.toSet())
        val batch = JSONObject().put("v", 1).put("packets", JSONArray(offered.map {
            JSONObject().put("jwe", it.getString("jwe")).put("hops", it.getInt("hops"))
        }))
        if (initiator) send(output, batch)
        val incoming = frame(input).getJSONArray("packets")
        val received = receive(profile, carry, scenePeer, incoming)
        if (received) Mailbox.scheduleRadioUpload(ctx, profile)
        if (!initiator) send(output, batch)
        val guardianAck = if (hello.has("guardian_carry")) {
            val incomingIds = (0 until minOf(4, incoming.length())).mapNotNull { index ->
                incoming.optJSONObject(index)?.let(::parse)?.takeIf { it.isGuardian() }?.id
            }.toSet()
            val stored = synchronized(this) { read().filter { it.optString("profile") == profile }
                .mapNotNull { parse(it)?.id }.filter { it in incomingIds } }
            val ack = JSONObject().put("v", 1).put("stored", JSONArray(stored))
            if (initiator) send(output, ack)
            val remote = frame(input).getJSONArray("stored")
            if (!initiator) send(output, ack)
            (0 until minOf(4, remote.length())).map { remote.optString(it) }.toSet()
        } else emptySet()
        markOffered(profile, offered, guardianAck)
        return direct && scenePeer && hello.optBoolean("repeat") &&
            (!guardianPending || hello.optBoolean("guardian_carry")) &&
            (!hello.optBoolean("guardian_pending") || carryGuardians(profile))
    }
}
