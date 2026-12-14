package com.vsense.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.URL
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509TrustManager

/**
 * Device-side client for the separate Hub TLS listener. It never receives provider
 * credentials. All callers perform this blocking work from Dispatchers.IO.
 */
object HubClient {
    data class PairOutcome(val ok: Boolean, val detail: String)
    data class CapabilitiesOutcome(val ok: Boolean, val snapshot: HubSnapshot?, val detail: String)
    data class InferenceOutcome(
        val ok: Boolean, val text: String, val source: String, val detail: String,
        val emptyDetections: Boolean = false,
        val detectionOnly: Boolean = false,
    )

    private data class Response(val code: Int, val body: String)
    private const val MAX_RESPONSE_BYTES = 1_048_576
    @Volatile private var latestOnlineScene: Pair<HubConfig, Boolean>? = null

    fun onlineSceneDegraded(config: HubConfig): Boolean = latestOnlineScene == (config to false)

    fun pair(endpointInput: String, pinInput: String, invitation: String, name: String): PairOutcome {
        return try {
            val endpoint = HubSecurity.validateEndpoint(endpointInput)
            val pin = HubSecurity.normalizePin(pinInput)
            require(invitation.trim().isNotEmpty()) { "Enter the one-use pairing invitation from the Hub." }
            val response = request(endpoint, pin, "/api/v1/pair", "POST", null,
                JSONObject().put("invitation", invitation.trim()).put("name", name.trim().ifBlank { "V-Sense phone" }.take(80)).toString())
            if (response.code !in 200..299) return PairOutcome(false, httpDetail(response))
            val body = JSONObject(response.body)
            val token = body.optString("token").trim()
            val deviceId = body.optString("device_id").trim()
            require(token.isNotEmpty() && deviceId.isNotEmpty()) { "Hub pairing response did not include a device credential." }
            val policy = body.optString("policy", "OFFLINE_ONLY")
            require(policy == "OFFLINE_ONLY" || policy == "AUTO") { "Hub returned an unknown policy." }
            Store.setHubConfig(HubConfig(endpoint, pin, deviceId, policy), token)
            PairOutcome(true, "Paired/configured. The Hub radio and reachability are not claimed.")
        } catch (e: Exception) {
            PairOutcome(false, safeError(e))
        }
    }

    fun capabilities(): CapabilitiesOutcome {
        return capabilities(System.nanoTime() + 12_000_000_000L)
    }

    private fun capabilities(deadline: Long): CapabilitiesOutcome {
        val config = Store.hubConfig ?: return CapabilitiesOutcome(false, null, "No Hub is paired/configured.")
        val token = Store.hubToken()
        if (token.isBlank()) return CapabilitiesOutcome(false, null, "Hub credential is unavailable; pair again.")
        return try {
            val health = request(config.endpoint, config.certSha256, "/health", "GET", null, null, deadline)
            if (health.code !in 200..299 || !HubSecurity.parseHealth(health.body)) {
                CapabilitiesOutcome(false, null, "Hub health check failed: ${httpDetail(health)}")
            } else {
                val response = request(config.endpoint, config.certSha256, "/api/v1/capabilities", "GET", token, null, deadline)
                if (response.code !in 200..299) CapabilitiesOutcome(false, null, httpDetail(response))
                else CapabilitiesOutcome(true, HubSecurity.parseCapabilities(response.body), "Hub healthy; capabilities received.")
            }
        } catch (e: Exception) {
            CapabilitiesOutcome(false, null, safeError(e))
        }
    }

    fun infer(task: String, prompt: String, jpeg: ByteArray?, offlineOnly: Boolean): InferenceOutcome {
        val config = Store.hubConfig
        val result = requestInference(task, prompt, jpeg, offlineOnly)
        if (config != null && task == "scene_description" && !offlineOnly) {
            latestOnlineScene = config to (result.ok && result.source == "CLOUD_VIA_HUB")
        }
        return result
    }

    private fun requestInference(task: String, prompt: String, jpeg: ByteArray?, offlineOnly: Boolean): InferenceOutcome {
        val config = Store.hubConfig ?: return InferenceOutcome(false, "", "", "No Hub is paired/configured.")
        val token = Store.hubToken()
        if (token.isBlank()) return InferenceOutcome(false, "", "", "Hub credential is unavailable; pair again.")
        if (jpeg != null && jpeg.size > 1_000_000) return InferenceOutcome(false, "", "", "Image exceeds the Hub request limit.")
        val deadline = System.nanoTime() + 16_000_000_000L
        val caps = capabilities(deadline)
        if (!caps.ok || caps.snapshot == null) return InferenceOutcome(false, "", "", caps.detail)
        val capability = caps.snapshot.capabilities.firstOrNull { it.task == task }
            ?: return InferenceOutcome(false, "", "", "Hub has no ready capability for $task.")
        return try {
            val body = JSONObject().put("task", task).put("prompt", prompt)
                .put("offline_only", offlineOnly || caps.snapshot.policy == "OFFLINE_ONLY")
            if (jpeg != null) body.put("image_b64", Base64.encodeToString(jpeg, Base64.NO_WRAP))
            val response = request(config.endpoint, config.certSha256, "/api/v1/inference", "POST", token, body.toString(), deadline)
            if (response.code !in 200..299) InferenceOutcome(false, "", capability.source, httpDetail(response))
            else {
                val result = JSONObject(response.body)
                val ok = result.optBoolean("ok", false)
                val text = result.optString("text").trim()
                val source = result.optString("source", capability.source)
                val detail = result.optString("detail", if (ok) "Hub capability replied." else "Hub capability failed.")
                if (ok && text.isNotBlank()) {
                    val detections = result.optJSONArray("detections")
                    val detectionOnly = source == "LOCAL_HUB" && detections != null
                    InferenceOutcome(true, text, source, detail, detectionOnly && detections?.length() == 0, detectionOnly)
                }
                else InferenceOutcome(false, "", source, detail)
            }
        } catch (e: Exception) {
            InferenceOutcome(false, "", capability.source, safeError(e))
        }
    }

    fun disconnect(): Boolean = Store.clearHub()

    fun changeAddress(value: String) {
        val config = Store.hubConfig ?: error("Import a Hub setup code first.")
        val token = Store.hubToken()
        check(token.isNotBlank()) { "Import a fresh Hub setup code." }
        Store.setHubConfig(config.copy(endpoint = HubSecurity.validateEndpoint(value)), token)
    }

    private fun localConnection(url: URL): HttpsURLConnection {
        val manager = Store.appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val target = InetAddress.getByName(url.host) // Endpoint validator permits literal IPv4 only: no DNS.
        val wifi = manager.allNetworks.firstOrNull { network ->
            manager.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true &&
                manager.getLinkProperties(network)?.routes?.any { it.destination.prefixLength > 0 && it.destination.contains(target) } == true
        }
        // Local Wi-Fi is allowed without NET_CAPABILITY_VALIDATED. Never bind all app/process traffic.
        return (wifi?.openConnection(url) ?: url.openConnection()) as HttpsURLConnection
    }

    private fun request(endpoint: String, pin: String, path: String, method: String, bearer: String?, body: String?, deadline: Long = System.nanoTime() + 12_000_000_000L): Response {
        val normalizedEndpoint = HubSecurity.validateEndpoint(endpoint)
        val normalizedPin = HubSecurity.normalizePin(pin)
        val remaining = ((deadline - System.nanoTime()) / 1_000_000L).coerceAtMost(12_000L).toInt()
        require(remaining > 0) { "Hub request deadline exceeded." }
        val connection = localConnection(URL(normalizedEndpoint + path)).apply {
            sslSocketFactory = pinnedSocketFactory(normalizedPin)
            hostnameVerifier = strictHostnameVerifier()
            instanceFollowRedirects = false
            requestMethod = method
            connectTimeout = minOf(3_000, remaining)
            readTimeout = remaining
            useCaches = false
            setRequestProperty("Accept", "application/json")
            if (!bearer.isNullOrBlank()) setRequestProperty("Authorization", "Bearer $bearer")
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
        }
        return try {
            if (body != null) connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            val responseBody = readBounded(if (code in 200..299) connection.inputStream else connection.errorStream)
            if (bearer != null && code in 401..403) Store.clearHub(expectedToken = bearer)
            Response(code, responseBody)
        } finally {
            connection.disconnect()
        }
    }

    internal fun pinnedSocketFactory(pin: String): SSLSocketFactory {
        val trustManager = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                val leaf = chain?.firstOrNull() ?: throw CertificateException("Hub returned no server certificate.")
                leaf.checkValidity()
                if (HubSecurity.certificatePin(leaf) != pin) throw CertificateException("Hub certificate pin mismatch.")
            }
        }
        return SSLContext.getInstance("TLS").apply { init(null, arrayOf(trustManager), SecureRandom()) }.socketFactory
    }

    private fun strictHostnameVerifier(): HostnameVerifier {
        val default = HttpsURLConnection.getDefaultHostnameVerifier()
        return HostnameVerifier { host, session -> default.verify(host, session) }
    }

    private fun readBounded(input: InputStream?): String {
        if (input == null) return ""
        input.use {
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            var total = 0
            while (total < MAX_RESPONSE_BYTES) {
                val count = it.read(buffer, 0, minOf(buffer.size, MAX_RESPONSE_BYTES - total))
                if (count < 0) break
                output.write(buffer, 0, count)
                total += count
            }
            return output.toByteArray().toString(Charsets.UTF_8)
        }
    }

    private fun httpDetail(response: Response): String {
        val text = response.body.trim().replace(Regex("\\s+"), " ")
        return "Hub HTTP ${response.code}${if (text.isNotBlank()) ": ${text.take(240)}" else ""}"
    }

    private fun safeError(e: Exception): String = "${e.javaClass.simpleName}: ${(e.message ?: "Hub request failed").take(240)}"
}
