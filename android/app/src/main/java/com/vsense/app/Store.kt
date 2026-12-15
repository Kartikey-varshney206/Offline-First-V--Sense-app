package com.vsense.app

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/**
 * Local persistence + shared app state.
 * DEMO NOTE: users/links are seeded locally (SIMULATED accounts). They are replaced by the real backend later.
 */
object Store {
    private lateinit var prefs: SharedPreferences
    private lateinit var secure: SharedPreferences
    lateinit var appContext: Context

    fun hash(id: String, pw: String): String =
        MessageDigest.getInstance("SHA-256").digest("vsense:$id:$pw".toByteArray())
            .joinToString("") { "%02x".format(it) }

    // ---- SIMULATED seed accounts (demo only) ----
    val demoIds = setOf("aarav", "meera", "rohan", "priya", "dad", "admin")
    val users = mutableStateListOf(
        User("aarav", "Aarav", Role.BLIND, hash("aarav", "demo123")),
        User("meera", "Meera", Role.BLIND, hash("meera", "demo123")),
        User("rohan", "Rohan", Role.BLIND, hash("rohan", "demo123")),
        User("priya", "Priya", Role.GUARDIAN, hash("priya", "demo123")),
        User("dad", "Dad", Role.GUARDIAN, hash("dad", "demo123")),
        User("admin", "Super Admin", Role.ADMIN, hash("admin", "admin123")),
    )

    val links = mutableStateListOf<Link>()
    val alerts = mutableStateListOf<Alert>()
    val models = mutableStateListOf<ModelEntry>()
    val contacts = mutableStateListOf<Contact>()
    val audit = mutableStateListOf<String>()
    val aiLog = mutableStateListOf<String>()

    var currentUser by mutableStateOf<User?>(null)
    var policy by mutableStateOf(Policy())
    var relayUrl by mutableStateOf("")
    var shareFrameOnSos by mutableStateOf(true)
    var flipScreen by mutableStateOf(false)
    var wakeWords by mutableStateOf("hey v-sense, v-sense, hey rubix, rubix")
    var forceInternetOff by mutableStateOf(false) // testing switch (Hub screen)
    var forceHubOff by mutableStateOf(false) // testing switch (Hub screen)
    var offlineOnly by mutableStateOf(true)
    var hubConfig by mutableStateOf<HubConfig?>(null)

    fun userById(id: String) = users.firstOrNull { it.id == id }
    fun nameOf(id: String) = userById(id)?.name ?: id

    fun init(ctx: Context) {
        appContext = ctx.applicationContext
        prefs = appContext.getSharedPreferences("vsense", Context.MODE_PRIVATE)
        val mk = MasterKey.Builder(appContext).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        secure = EncryptedSharedPreferences.create(
            appContext, "vsense_keys", mk,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
        load()
    }

    // API keys live ONLY in encrypted storage. DEMO: on this device. Final design: Hub/backend only.
    fun apiKey(entryId: String): String {
        val id = models.firstOrNull { it.id == entryId }?.credentialId ?: entryId
        return secure.getString("key_$id", "") ?: ""
    }
    fun setApiKey(entryId: String, key: String) { secure.edit().putString("key_$entryId", key).apply() }
    fun hubToken(): String = secure.getString("hub_token", "") ?: ""
    internal fun radioSecret(key: String): String? = secure.getString(key, null)
    internal fun saveRadioSecret(key: String, value: String?): Boolean = secure.edit().putString(key, value).commit()
    internal fun faceProfiles(profile: String): String = secure.getString("faces:v1:$profile", "[]").orEmpty()
    internal fun saveFaceProfiles(profile: String, value: String): Boolean = secure.edit().putString("faces:v1:$profile", value).commit()
    internal fun phoneNvidiaKey(profile: String): String? = secure.getString("nvidia-vision:$profile", null)
    internal fun savePhoneNvidiaKey(profile: String, value: String?): Boolean =
        secure.edit().putString("nvidia-vision:$profile", value).commit()
    internal fun phoneGroqKey(): String? = secure.getString("groq-scene-vision", null)
    internal fun savePhoneGroqKey(value: String?): Boolean =
        secure.edit().putString("groq-scene-vision", value).commit()
    @Synchronized fun setHubConfig(config: HubConfig, token: String) {
        val saved = secure.edit()
            .putString("hub_endpoint", config.endpoint)
            .putString("hub_cert_sha256", config.certSha256)
            .putString("hub_device_id", config.deviceId)
            .putString("hub_policy", config.policy)
            .putString("hub_token", token)
            .commit()
        check(saved) { "Could not save the encrypted Hub credential." }
        hubConfig = config
    }
    @Synchronized fun clearHub(expectedToken: String? = null): Boolean {
        if (expectedToken != null && hubToken() != expectedToken) return false
        hubConfig = null
        return secure.edit().remove("hub_endpoint").remove("hub_cert_sha256").remove("hub_device_id")
            .remove("hub_policy").remove("hub_token").commit()
    }
    fun removeModel(entry: ModelEntry) {
        models.remove(entry)
        if (models.none { it.credentialId == entry.credentialId }) secure.edit().remove("key_${entry.credentialId}").apply()
        save()
    }

    fun authenticate(id: String, password: String, role: Role): User? = users.firstOrNull {
        it.id == id && it.role == role && LocalAccounts.verify(it, password)
    }

    fun log(action: String) {
        val who = currentUser?.id ?: "system"
        audit.add(0, "${fmt(System.currentTimeMillis())}  $who  $action")
        while (audit.size > 200) audit.removeAt(audit.size - 1)
        save()
    }

    fun fmt(t: Long): String = java.text.SimpleDateFormat("dd MMM HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date(t))

    // ---- link helpers ----
    fun linksOfGuardian(gid: String) = links.filter { it.guardianId == gid && it.active }
    fun linksOfBlind(bid: String) = links.filter { it.blindId == bid && it.active }
    fun updateLink(old: Link, new: Link) {
        val i = links.indexOf(old)
        if (i >= 0) { links[i] = new; log("link ${old.blindId}<->${old.guardianId} updated"); save() }
    }

    fun addAlertIfNew(a: Alert): Boolean {
        if (alerts.any { it.id == a.id }) return false
        alerts.add(0, a)
        while (alerts.size > 30) alerts.removeAt(alerts.size - 1)
        save()
        return true
    }

    fun updateAlertStatus(id: String, status: String) {
        val i = alerts.indexOfFirst { it.id == id }
        if (i >= 0) { alerts[i] = alerts[i].copy(status = status); save() }
    }

    fun mergeGuardianAlerts(received: List<Alert>) {
        if (received.isEmpty()) return
        val merged = (alerts + received).distinctBy { it.id }
            .sortedByDescending { it.time }.take(30)
        if (merged == alerts.toList()) return
        alerts.clear()
        alerts.addAll(merged)
        save()
    }

    // ---- persistence ----
    fun save() {
        val e = prefs.edit()
        e.putString("localUsers", JSONArray().also { a -> users.filter { it.id !in demoIds }.forEach {
            a.put(JSONObject().put("id", it.id).put("name", it.name).put("role", it.role.name).put("hash", it.passHash))
        } }.toString())
        e.putString("links", JSONArray().also { arr -> links.forEach { arr.put(linkJson(it)) } }.toString())
        e.putString("alerts", JSONArray().also { arr -> alerts.forEach { arr.put(alertJson(it)) } }.toString())
        e.putString("models", JSONArray().also { arr -> models.forEach { arr.put(modelJson(it)) } }.toString())
        e.putString("contacts", JSONArray().also { arr -> contacts.forEach { arr.put(JSONObject().put("n", it.name).put("p", it.phone)) } }.toString())
        e.putString("audit", JSONArray(audit.toList()).toString())
        e.putString("policy", JSONObject().put("en", policy.enabled).put("pr", policy.profile).put("to", policy.timeoutS)
            .put("rt", policy.retryS).put("mr", policy.maxRetries).put("ttl", policy.ttl).toString())
        e.putString("relay", relayUrl)
        e.putBoolean("shareFrame", shareFrameOnSos)
        e.putBoolean("flip", flipScreen)
        e.putString("wake", wakeWords)
        e.putBoolean("offlineOnly", offlineOnly)
        e.apply()
    }

    private fun load() {
        links.clear(); alerts.clear(); models.clear(); contacts.clear(); audit.clear()
        users.removeAll { it.id !in demoIds }
        runCatching {
            val a = JSONArray(prefs.getString("localUsers", "[]"))
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                val role = Role.valueOf(o.getString("role"))
                if (role != Role.ADMIN && users.none { it.id == o.getString("id") })
                    users.add(User(o.getString("id"), o.getString("name"), role, o.getString("hash")))
            }
        }
        val ls = prefs.getString("links", null)
        if (ls == null) seedLinks() else JSONArray(ls).let { a -> for (i in 0 until a.length()) links.add(linkFrom(a.getJSONObject(i))) }
        prefs.getString("alerts", null)?.let { s -> JSONArray(s).let { a -> for (i in 0 until a.length()) alerts.add(alertFrom(a.getJSONObject(i))) } }
        prefs.getString("models", null)?.let { s -> JSONArray(s).let { a -> for (i in 0 until a.length()) models.add(modelFrom(a.getJSONObject(i))) } }
        prefs.getString("contacts", null)?.let { s -> JSONArray(s).let { a -> for (i in 0 until a.length()) contacts.add(Contact(a.getJSONObject(i).getString("n"), a.getJSONObject(i).getString("p"))) } }
        prefs.getString("audit", null)?.let { s -> JSONArray(s).let { a -> for (i in 0 until a.length()) audit.add(a.getString(i)) } }
        prefs.getString("policy", null)?.let { s ->
            val o = JSONObject(s)
            policy = Policy(o.optBoolean("en", true), o.optString("pr", "MEDIUM"), o.optInt("to", 60), o.optInt("rt", 30), o.optInt("mr", 10), o.optInt("ttl", 1))
        }
        relayUrl = prefs.getString("relay", "") ?: ""
        shareFrameOnSos = prefs.getBoolean("shareFrame", true)
        flipScreen = prefs.getBoolean("flip", false)
        wakeWords = prefs.getString("wake", wakeWords) ?: wakeWords
        offlineOnly = prefs.getBoolean("offlineOnly", true)
        hubConfig = runCatching {
            val endpoint = secure.getString("hub_endpoint", "") ?: ""
            val pin = secure.getString("hub_cert_sha256", "") ?: ""
            val deviceId = secure.getString("hub_device_id", "") ?: ""
            val policy = secure.getString("hub_policy", "OFFLINE_ONLY") ?: "OFFLINE_ONLY"
            if (endpoint.isBlank() || pin.isBlank() || deviceId.isBlank() || hubToken().isBlank()) null
            else HubConfig(endpoint, pin, deviceId, policy)
        }.getOrNull()
    }

    /** SIMULATED links: Priya guards Aarav+Meera; Dad guards Aarav+Rohan. Aarav has 2 guardians. */
    private fun seedLinks() {
        links.add(Link("aarav", "priya")); links.add(Link("meera", "priya"))
        links.add(Link("aarav", "dad")); links.add(Link("rohan", "dad"))
    }

    private fun linkJson(l: Link) = JSONObject().put("b", l.blindId).put("g", l.guardianId).put("a", l.active)
        .put("loc", l.canLocation).put("msg", l.canMessages).put("fr", l.canFrame).put("activity", l.canActivity)
    private fun linkFrom(o: JSONObject) = Link(o.getString("b"), o.getString("g"), o.optBoolean("a", true),
        o.optBoolean("loc", true), o.optBoolean("msg", true), o.optBoolean("fr", true), o.optBoolean("activity", false))

    fun alertJson(a: Alert): JSONObject = JSONObject().put("id", a.id).put("b", a.blindId).put("k", a.kind).put("t", a.text)
        .put("time", a.time).put("lat", a.lat ?: JSONObject.NULL).put("lng", a.lng ?: JSONObject.NULL)
        .put("lt", a.locTime ?: JSONObject.NULL).put("fr", a.frameB64 ?: JSONObject.NULL)
        .put("ft", a.frameTime ?: JSONObject.NULL).put("st", a.status).put("via", a.via)
    fun alertFrom(o: JSONObject) = Alert(
        o.getString("id"), o.getString("b"), o.getString("k"), o.getString("t"), o.getLong("time"),
        if (o.isNull("lat")) null else o.getDouble("lat"), if (o.isNull("lng")) null else o.getDouble("lng"),
        if (o.isNull("lt")) null else o.getLong("lt"), if (o.isNull("fr")) null else o.getString("fr"),
        if (o.isNull("ft")) null else o.getLong("ft"), o.optString("st", "QUEUED"), o.optString("via", "LOCAL"),
    )
    private fun modelJson(m: ModelEntry) = JSONObject().put("id", m.id).put("slot", m.slot).put("loc", m.location)
        .put("url", m.baseUrl).put("name", m.modelName).put("st", m.status).put("d", m.detail)
        .put("act", m.active).put("v", m.version).put("lt", m.lastTestMs)
        .put("credential", m.credentialId).put("images", m.acceptsImages)
    private fun modelFrom(o: JSONObject) = ModelEntry(o.getString("id"), o.getString("slot"), o.getString("loc"),
        o.getString("url"), o.getString("name"), o.getString("st"), o.optString("d"), o.optBoolean("act"), o.optInt("v", 1), o.optLong("lt"),
        o.optString("credential", o.getString("id")), o.optBoolean("images", false))
}
