package com.vsense.app

import java.net.URI

object ProviderConfig {
    fun normalize(raw: String): String {
        val u = URI(raw.trim().trimEnd('/'))
        require(u.host != null && u.userInfo == null && u.query == null && u.fragment == null) { "Enter an API base URL, without username, query or fragment." }
        require(u.scheme == "https" || (u.scheme == "http" && isLocal(u.host))) { "Use HTTPS for internet providers; HTTP is allowed only for a local Hub." }
        require(!u.path.endsWith("/chat/completions")) { "Remove /chat/completions. The app appends it automatically." }
        require(u.path.isNotBlank() && u.path != "/") { "Use the API base path (usually /v1), not the provider's website homepage." }
        return u.toASCIIString()
    }
    fun sameEndpoint(a: String, b: String): Boolean = runCatching { normalize(a) == normalize(b) }.getOrDefault(false)
    private fun isLocal(host: String): Boolean {
        val h = host.lowercase().trimEnd('.')
        if (h == "localhost" || h == "[::1]" || h == "::1" || h.endsWith(".local")) return true
        val parts = h.split('.')
        if (parts.size != 4 || parts.any { !Regex("[0-9]{1,3}").matches(it) }) return false
        val octets = parts.map { it.toInt() }
        if (octets.any { it !in 0..255 }) return false
        return octets[0] == 10 || octets[0] == 127 ||
            (octets[0] == 192 && octets[1] == 168) || (octets[0] == 172 && octets[1] in 16..31)
    }
}
