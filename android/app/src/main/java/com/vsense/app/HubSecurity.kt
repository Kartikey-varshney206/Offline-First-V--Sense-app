package com.vsense.app

import java.net.URI
import java.security.MessageDigest
import java.security.cert.X509Certificate

/** Persisted paired Hub address. The token is intentionally kept separately in encrypted storage. */
data class HubConfig(
    val endpoint: String,
    val certSha256: String,
    val deviceId: String,
    val policy: String = "OFFLINE_ONLY",
)

data class HubCapability(val task: String, val source: String, val modelId: String?)
data class HubSnapshot(val policy: String, val capabilities: List<HubCapability>)

/** Pure validation/parsing used by the network client and JVM tests. */
object HubSecurity {
    private val ipv4 = Regex("(?:0|[1-9][0-9]{0,2})(?:\\.(?:0|[1-9][0-9]{0,2})){3}")
    private val pin = Regex("[0-9a-f]{64}")
    private val allowedPolicies = setOf("OFFLINE_ONLY", "AUTO")
    private val allowedSources = setOf("LOCAL_HUB", "CLOUD_VIA_HUB")

    /** Only literal RFC1918/loopback IPv4, HTTPS, and the device API port are accepted. */
    fun validateEndpoint(raw: String): String {
        val uri = runCatching { URI(raw.trim()) }.getOrElse { throw IllegalArgumentException("Enter a valid Hub address.") }
        val host = uri.host ?: throw IllegalArgumentException("Hub address must use a literal IPv4 address.")
        require(uri.scheme.equals("https", ignoreCase = true)) { "Hub device API requires HTTPS." }
        require(uri.userInfo == null && uri.query == null && uri.fragment == null) { "Hub address cannot contain credentials, query, or fragment." }
        require(uri.port == 8766) { "Hub device API must use port 8766." }
        require(uri.path.isEmpty() || uri.path == "/") { "Hub address must not include an API path." }
        require(ipv4.matches(host) && host == host.trimEnd('.')) { "Use a literal private or loopback IPv4 address, not a hostname." }
        val octets = host.split('.').map(String::toInt)
        require(octets.all { it in 0..255 }) { "Hub IPv4 address is invalid." }
        val private = octets[0] == 10 ||
            (octets[0] == 172 && octets[1] in 16..31) ||
            (octets[0] == 192 && octets[1] == 168)
        val loopback = octets[0] == 127
        require(private || loopback) { "Hub address must be RFC1918 private or loopback." }
        return "https://$host:8766"
    }

    /** Accepts the 64-character SHA-256 hex form, optionally colon-separated or prefixed sha256/. */
    fun normalizePin(raw: String): String {
        val value = raw.trim().removePrefix("sha256/").replace(":", "").replace(" ", "").lowercase()
        require(pin.matches(value)) { "Certificate SHA-256 must be 64 hexadecimal characters." }
        return value
    }

    fun certificatePin(certificate: X509Certificate): String = MessageDigest.getInstance("SHA-256")
        .digest(certificate.encoded).joinToString("") { "%02x".format(it) }

    fun parseHealth(json: String): Boolean {
        return jsonString(json, "status") == "ok" && jsonInt(json, "protocol") == 1 &&
            allowedPolicies.contains(jsonString(json, "policy"))
    }

    fun parseCapabilities(json: String): HubSnapshot {
        val policy = jsonString(json, "policy") ?: ""
        require(allowedPolicies.contains(policy)) { "Hub returned an unknown policy." }
        require(jsonInt(json, "protocol") == 1) { "Hub protocol version is unsupported." }
        val arrayText = Regex("\\\"capabilities\\\"\\s*:\\s*\\[(.*?)]", setOf(RegexOption.DOT_MATCHES_ALL))
            .find(json)?.groupValues?.getOrNull(1).orEmpty()
        val capabilities = buildList {
            Regex("\\{(.*?)\\}", setOf(RegexOption.DOT_MATCHES_ALL)).findAll(arrayText).forEach { match ->
                val c = match.groupValues[1]
                val task = jsonString(c, "task").orEmpty().trim()
                val source = jsonString(c, "source").orEmpty().trim()
                if (task.isNotEmpty() && allowedSources.contains(source)) {
                    add(HubCapability(task, source, jsonString(c, "model_id").takeIf { !it.isNullOrBlank() }))
                }
            }
        }
        return HubSnapshot(policy, capabilities)
    }

    private fun jsonString(json: String, key: String): String? {
        val escapedKey = Regex.escape(key)
        val value = Regex("\\\"$escapedKey\\\"\\s*:\\s*\\\"((?:\\\\.|[^\\\"\\\\])*)\\\"")
            .find(json)?.groupValues?.getOrNull(1) ?: return null
        return value.replace("\\\\", "\\").replace("\\\"", "\"")
    }

    private fun jsonInt(json: String, key: String): Int? = Regex("\\\"${Regex.escape(key)}\\\"\\s*:\\s*(-?\\d+)")
        .find(json)?.groupValues?.getOrNull(1)?.toIntOrNull()
}
