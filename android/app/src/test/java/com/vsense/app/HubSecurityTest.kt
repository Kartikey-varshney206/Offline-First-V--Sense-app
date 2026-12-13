package com.vsense.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HubSecurityTest {
    @Test fun acceptsLiteralPrivateHttpsHub() {
        assertEquals("https://192.168.1.42:8766", HubSecurity.validateEndpoint("https://192.168.1.42:8766/"))
        assertEquals("https://127.0.0.1:8766", HubSecurity.validateEndpoint("https://127.0.0.1:8766"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsHostnameThatLooksPrivate() { HubSecurity.validateEndpoint("https://192.168.1.42.example.com:8766") }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsPublicIpv4() { HubSecurity.validateEndpoint("https://8.8.8.8:8766") }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsWrongPort() { HubSecurity.validateEndpoint("https://192.168.1.42:443") }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsHttp() { HubSecurity.validateEndpoint("http://192.168.1.42:8766") }

    @Test fun normalizesColonSeparatedPin() {
        val raw = "AA:bb:00:11:22:33:44:55:66:77:88:99:aa:bb:cc:dd:ee:ff:00:11:22:33:44:55:66:77:88:99:aa:bb:cc:dd"
        assertEquals("aabb00112233445566778899aabbccddeeff00112233445566778899aabbccdd", HubSecurity.normalizePin(raw))
    }

    @Test fun parsesOnlySupportedCapabilitySources() {
        val parsed = HubSecurity.parseCapabilities("""
            {"protocol":1,"policy":"OFFLINE_ONLY","capabilities":[
              {"task":"scene_description","source":"LOCAL_HUB","model_id":"vision"},
              {"task":"general_chat","source":"CLOUD_VIA_HUB","model_id":"cloud"},
              {"task":"ocr","source":"PUBLIC_LOOKALIKE","model_id":"bad"}
            ]}
        """.trimIndent())
        assertEquals("OFFLINE_ONLY", parsed.policy)
        assertEquals(2, parsed.capabilities.size)
        assertTrue(parsed.capabilities.any { it.task == "scene_description" && it.source == "LOCAL_HUB" })
        assertTrue(parsed.capabilities.any { it.task == "general_chat" && it.source == "CLOUD_VIA_HUB" })
    }
}
