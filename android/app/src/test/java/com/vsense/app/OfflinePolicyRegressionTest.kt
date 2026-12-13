package com.vsense.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflinePolicyRegressionTest {
    @Test fun emptyHubSceneUsesAvailablePhoneDetections() {
        val hub = HubClient.InferenceOutcome(true, "No objects were detected.", "LOCAL_HUB", "", emptyDetections = true)
        val phone = "Phone detection only. I detected laptop ahead."
        val outcome = Orchestrator.pairedHubOutcome("scene_description", hub) { phone }
        assertEquals(Where.LOCAL, outcome.where)
        assertEquals(phone, outcome.text)
        val noPhoneDetections = Orchestrator.pairedHubOutcome("scene_description", hub) { null }
        assertEquals(Where.HUB, noPhoneDetections.where)
        assertEquals("Laptop Hub: No objects were detected.", noPhoneDetections.text)
    }

    @Test fun onlineAndNonemptyHubScenesKeepTheHubAnswer() {
        val hub = HubClient.InferenceOutcome(true, "A laptop is ahead.", "LOCAL_HUB", "")
        for (result in listOf(hub, hub.copy(source = "CLOUD_VIA_HUB"))) {
            val outcome = Orchestrator.pairedHubOutcome("scene_description", result) { error("Unexpected phone fallback") }
            assertEquals(Where.HUB, outcome.where)
            assertEquals(hub.text, outcome.text)
        }
    }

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
