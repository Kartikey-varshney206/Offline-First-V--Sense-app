package com.vsense.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class GuardianRelayDeviceTest {
    @Test fun sendsSyntheticMessageThroughUsbRelay() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val base = "http://127.0.0.1:8000"
        val testId = UUID.randomUUID().toString()
        val sender = User("relay-test-$testId", "Relay test", Role.BLIND, "")
        val guardianId = "guardian-test-$testId"
        val link = Link(sender.id, guardianId, canLocation = false, canFrame = false)
        val message = "V-Sense guardian relay test $testId"
        val since = System.currentTimeMillis() - 1000
        assertEquals(emptySet<String>(), Relay.onlineGuardians(base, listOf(guardianId)))
        lateinit var previousRelay: String
        var previousUser: User? = null
        var passed = false
        instrumentation.runOnMainSync {
            Store.init(context)
            previousRelay = Store.relayUrl
            previousUser = Store.currentUser
            Store.currentUser = sender
            Store.relayUrl = base
            Store.links.add(link)
            Delivery.send(context, "MESSAGE", message, withFrame = false)
        }
        try {
            val deadline = android.os.SystemClock.elapsedRealtime() + 8000
            var received: Alert? = null
            while (received == null && android.os.SystemClock.elapsedRealtime() < deadline) {
                received = Relay.poll(base, guardianId, since).singleOrNull { it.text == message }
                if (received == null) Thread.sleep(250)
            }
            assertNotNull("Guardian inbox did not receive the demo message", received)
            assertEquals("SERVER", received?.via)
            assertNull(received?.lat)
            assertNull(received?.frameB64)
            assertEquals(setOf(guardianId), Relay.onlineGuardians(base, listOf(guardianId)))
            passed = true
        } finally {
            instrumentation.runOnMainSync {
                Store.currentUser = previousUser
                Store.links.remove(link)
                Store.alerts.removeAll { it.blindId == sender.id }
                Store.relayUrl = if (passed) base else previousRelay
                Store.save()
            }
        }
    }
}
