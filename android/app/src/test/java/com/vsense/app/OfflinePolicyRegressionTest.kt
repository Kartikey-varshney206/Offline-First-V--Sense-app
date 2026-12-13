package com.vsense.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflinePolicyRegressionTest {
    @Test fun offlineBlocksLegacyRequestsAndModelTestsBeforeNetworking() {
        val previous = Store.offlineOnly
        Store.offlineOnly = true
        try {
            for (location in listOf("CLOUD", "HUB")) {
                val entry = ModelEntry("offline-test", "general_chat", location,
                    "https://api.x.ai/v1", "unit-only", "READY", "unit fixture", true, 1)
                val ask = AiClient.ask(entry, "not-a-real-key", "unit test", null)
                val test = AiClient.test(entry, "not-a-real-key")
                assertFalse(ask.ok)
                assertFalse(test.ok)
                assertTrue(ask.text.contains("Offline-only"))
                assertTrue(test.text.contains("Offline-only"))
            }
        } finally {
            Store.offlineOnly = previous
        }
    }
}
